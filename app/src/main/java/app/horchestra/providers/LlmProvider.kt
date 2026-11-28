package app.horchestra.providers

import app.horchestra.core.AdapterResult
import app.horchestra.core.ErrorKind
import app.horchestra.core.ProviderId
import app.horchestra.data.SettingsRepository
import app.horchestra.net.ProviderException
import app.horchestra.security.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout

interface LlmProvider {
    val id: ProviderId
    fun isConfigured(): Boolean

    /** Никогда не бросает исключений (кроме отмены корутины): ошибка возвращается в AdapterResult. */
    suspend fun complete(prompt: String, system: String?): AdapterResult
}

/** Circuit breaker: N подряд ошибок → разомкнут на cooldown; затем один пробный вызов. */
class Breaker(private val threshold: Int = 3, private val cooldownMs: Long = 60_000) {
    private var fails = 0
    private var openedAt = 0L
    private var probing = false

    private fun nowMs() = System.nanoTime() / 1_000_000

    @Synchronized
    fun allow(): Boolean {
        if (fails < threshold) return true
        if (nowMs() - openedAt >= cooldownMs && !probing) {
            probing = true
            return true
        }
        return false
    }

    @Synchronized
    fun success() {
        fails = 0
        probing = false
    }

    @Synchronized
    fun failure() {
        fails++
        probing = false
        if (fails >= threshold) openedAt = nowMs()
    }
}

/**
 * Общая часть: единый дедлайн на весь вызов (включая повторы), retry с backoff для
 * сетевых/5xx/429, circuit breaker, ограничение параллелизма.
 */
abstract class BaseProvider(
    final override val id: ProviderId,
    protected val settings: SettingsRepository,
) : LlmProvider {
    private val breaker = Breaker()
    private val gate = Semaphore(4)

    override fun isConfigured(): Boolean = settings.isAvailable(id)

    /** Возвращает (текст, total_tokens). Ошибки — только ProviderException. */
    protected abstract suspend fun call(prompt: String, system: String?): Pair<String, Int?>

    override suspend fun complete(prompt: String, system: String?): AdapterResult {
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000

        fun failure(kind: ErrorKind, message: String, attempts: Int) = AdapterResult(
            provider = id, ok = false, content = Redactor.redact(message),
            errorKind = kind, latencyMs = elapsed(), attempts = attempts,
        )

        if (!isConfigured()) return failure(ErrorKind.NOT_CONFIGURED, "Провайдер не настроен или выключен", 0)
        if (!breaker.allow()) {
            return failure(ErrorKind.CIRCUIT_OPEN, "Провайдер временно исключён после серии ошибок", 0)
        }

        val timeoutSec = settings.timeoutSec
        var attempts = 0
        var lastError: ProviderException? = null

        val outcome: AdapterResult? = try {
            withTimeout(timeoutSec * 1000L) {
                gate.withPermit {
                    var result: AdapterResult? = null
                    while (result == null && attempts < MAX_ATTEMPTS) {
                        attempts++
                        try {
                            val (text, tokens) = call(prompt, system)
                            result = AdapterResult(
                                provider = id, ok = true, content = text.trim(),
                                tokens = tokens, latencyMs = elapsed(), attempts = attempts,
                            )
                        } catch (e: ProviderException) {
                            lastError = e
                            if (!e.kind.retriable) break
                            if (attempts < MAX_ATTEMPTS) delay(BACKOFF_MS * attempts)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            lastError = ProviderException(ErrorKind.NETWORK, e.message ?: e.javaClass.simpleName)
                            break
                        }
                    }
                    result
                }
            }
        } catch (e: TimeoutCancellationException) {
            lastError = ProviderException(ErrorKind.TIMEOUT, "Таймаут $timeoutSec с")
            null
        }

        if (outcome != null) {
            breaker.success()
            return outcome
        }
        val err = lastError ?: ProviderException(ErrorKind.NETWORK, "Неизвестная ошибка")
        if (err.kind.countsForBreaker) breaker.failure()
        return failure(err.kind, err.message.orEmpty(), attempts)
    }

    private companion object {
        const val MAX_ATTEMPTS = 2
        const val BACKOFF_MS = 600L
    }
}

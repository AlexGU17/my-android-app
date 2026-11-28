package app.horchestra.orchestrator

import app.horchestra.aggregation.Agreement
import app.horchestra.aggregation.ArbiterOutput
import app.horchestra.aggregation.ArbiterPrompt
import app.horchestra.core.AdapterResult
import app.horchestra.core.ErrorKind
import app.horchestra.core.Mode
import app.horchestra.core.OrchestrationResult
import app.horchestra.core.OrchestratorEvent
import app.horchestra.core.ProviderId
import app.horchestra.core.Reliability
import app.horchestra.data.SettingsRepository
import app.horchestra.providers.ProviderRegistry
import app.horchestra.routing.QueryRouter
import app.horchestra.security.PromptGuard
import app.horchestra.security.Redactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * route → fan-out (параллельно, с таймаутами и деградацией) → арбитраж (если ≥2 ответов)
 * → проверка вывода → итог с оценкой согласованности.
 */
class Orchestrator(
    private val registry: ProviderRegistry,
    private val settings: SettingsRepository,
) {
    private sealed interface ArbiterAttempt {
        data class Success(val output: ArbiterOutput, val arbiter: ProviderId) : ArbiterAttempt
        data class Failure(val reason: String, val arbiter: ProviderId) : ArbiterAttempt
    }

    fun run(rawPrompt: String, mode: Mode): Flow<OrchestratorEvent> = channelFlow {
        val prompt = rawPrompt.trim().take(PromptGuard.MAX_PROMPT_CHARS)
        val cls = QueryRouter.classify(prompt)
        val available = registry.available(settings.russianOnly)
        val notes = mutableListOf<String>()
        val resultId = UUID.randomUUID().toString()
        val createdAt = System.currentTimeMillis()

        fun build(
            answers: List<AdapterResult>,
            finalAnswer: String,
            reliability: Reliability,
            agreed: List<String> = emptyList(),
            conflicts: List<String> = emptyList(),
            arbiter: ProviderId? = null,
            lexical: Double = 0.0,
        ) = OrchestrationResult(
            id = resultId, createdAt = createdAt, prompt = prompt, mode = mode,
            taskType = cls.taskType, complexity = cls.complexity, answers = answers,
            finalAnswer = finalAnswer, reliability = reliability, agreed = agreed,
            conflicts = conflicts, arbiter = arbiter, notes = notes.toList(), lexicalSimilarity = lexical,
        )

        if (PromptGuard.riskSignals(prompt).isNotEmpty()) {
            notes += "В запросе есть конструкции, похожие на prompt injection. Арбитр получает запрос только как данные."
        }

        if (available.isEmpty()) {
            notes += "Нет настроенных провайдеров. Откройте «Настройки», включите провайдера и добавьте API-ключ."
            send(OrchestratorEvent.Finished(build(emptyList(), "", Reliability.UNKNOWN)))
            return@channelFlow
        }

        val selection = QueryRouter.select(cls, mode, available)
        send(OrchestratorEvent.Routed(cls.taskType, cls.complexity, selection.providers, selection.skipped))
        if (selection.skipped.isNotEmpty()) {
            notes += "Рекомендованы роутером, но недоступны: ${selection.skipped.keys.joinToString { it.title }}."
        }

        // ---- fan-out ----
        val total = selection.providers.size
        val done = AtomicInteger(0)
        val answers: List<AdapterResult> = coroutineScope {
            selection.providers.map { id ->
                async {
                    val r = safeComplete(id, prompt, null)
                    this@channelFlow.send(OrchestratorEvent.ModelDone(r, done.incrementAndGet(), total))
                    r
                }
            }.awaitAll()
        }

        answers.filter { !it.ok }.forEach { notes += "${it.provider.title}: ${it.errorKind ?: ErrorKind.NETWORK}" }
        val ok = answers.filter { it.ok && it.content.isNotBlank() }
        ok.filter { PromptGuard.riskSignals(it.content).isNotEmpty() }.forEach {
            notes += "Ответ ${it.provider.title} содержит инструкции-подозрения; арбитр обрабатывает их как данные."
        }

        when {
            ok.isEmpty() -> {
                notes += "Ни одна модель не ответила."
                send(OrchestratorEvent.Finished(build(answers, "", Reliability.UNKNOWN)))
            }

            ok.size == 1 -> {
                if (total > 1) notes += "Ответила только одна модель — сравнение невозможно."
                send(OrchestratorEvent.Finished(build(answers, ok[0].content, Reliability.SINGLE_SOURCE)))
            }

            else -> {
                send(OrchestratorEvent.Arbitrating)
                val texts = ok.map { it.content }
                val conflict = Agreement.numberConflict(texts)
                val lexical = Agreement.lexicalSimilarity(texts)
                if (conflict) notes += "В ответах моделей расходятся числовые значения — проверьте цифры по первоисточнику."

                when (val attempt = arbitrate(prompt, ok, available)) {
                    is ArbiterAttempt.Success -> {
                        var rel = Reliability.fromArbiter(attempt.output.agreement)
                        if (conflict) rel = Reliability.downgrade(rel)
                        send(
                            OrchestratorEvent.Finished(
                                build(
                                    answers, attempt.output.answer.trim(), rel,
                                    attempt.output.agreed, attempt.output.conflicts, attempt.arbiter, lexical,
                                )
                            )
                        )
                    }

                    is ArbiterAttempt.Failure -> {
                        notes += "Арбитраж не выполнен: ${attempt.reason}. Показан ответ ${ok.first().provider.title}; сравните ответы моделей вручную."
                        val rel = if (conflict) Reliability.LOW else Reliability.UNKNOWN
                        send(
                            OrchestratorEvent.Finished(
                                build(answers, ok.first().content, rel, arbiter = attempt.arbiter, lexical = lexical)
                            )
                        )
                    }
                }
            }
        }
    }

    private suspend fun safeComplete(id: ProviderId, prompt: String, system: String?): AdapterResult =
        try {
            registry.get(id).complete(prompt, system)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AdapterResult(id, false, Redactor.redact(e.message ?: "ошибка"), ErrorKind.NETWORK)
        }

    private fun pickArbiter(available: List<ProviderId>): ProviderId {
        val preferred = settings.arbiter
        return if (preferred in available) preferred else available.first()
    }

    private suspend fun arbitrate(prompt: String, ok: List<AdapterResult>, available: List<ProviderId>): ArbiterAttempt {
        val arbiter = pickArbiter(available)
        val system = ArbiterPrompt.system()
        val user = ArbiterPrompt.user(prompt, ok)
        var reason = "неизвестная ошибка"

        for (attempt in 0 until 2) {
            val message = if (attempt == 0) user
            else user + "\n\nПовтори ответ строго в формате: только один JSON-объект по схеме, без текста вокруг."
            val r = safeComplete(arbiter, message, system)
            if (!r.ok) {
                reason = "${arbiter.title}: ${r.errorKind ?: "ошибка"}"
                if (r.errorKind?.retriable != true) break
                continue
            }
            val out = ArbiterPrompt.parse(r.content).getOrNull()
            if (out == null) {
                reason = "${arbiter.title} вернул невалидный JSON"
                continue
            }
            val problems = PromptGuard.checkOutput((listOf(out.answer) + out.agreed + out.conflicts).joinToString("\n"))
            return if (problems.isEmpty()) ArbiterAttempt.Success(out, arbiter)
            else ArbiterAttempt.Failure("ответ арбитра отклонён проверкой безопасности (${problems.joinToString()})", arbiter)
        }
        return ArbiterAttempt.Failure(reason, arbiter)
    }
}

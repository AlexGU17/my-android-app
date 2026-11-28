package app.horchestra.providers

import app.horchestra.core.AppJson
import app.horchestra.core.ErrorKind
import app.horchestra.core.ProviderId
import app.horchestra.data.CertStore
import app.horchestra.data.SettingsRepository
import app.horchestra.net.JSON_MEDIA_TYPE
import app.horchestra.net.ProviderException
import app.horchestra.net.executeText
import app.horchestra.net.parseChatCompletion
import app.horchestra.net.statusToKind
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/**
 * GigaChat: двухшаговый OAuth 2.0.
 * 1) POST ngw.devices.sberbank.ru:9443/api/v2/oauth: Basic <ключ авторизации>, RqUID (новый uuid4 на каждый обмен),
 *    тело form-urlencoded scope=...; в ответе access_token (живёт ~30 мин, кэшируем 25).
 * 2) POST /chat/completions с Bearer <access_token>; при 401 один принудительный refresh.
 * Один Mutex на обновление токена: параллельные вызовы не делают N обменов.
 * Проверка TLS не отключается: нужен корневой сертификат НУЦ Минцифры (импорт в настройках).
 */
class GigaChatProvider(
    settings: SettingsRepository,
    private val certs: CertStore,
    private val baseHttp: OkHttpClient,
) : BaseProvider(ProviderId.GIGACHAT, settings) {

    private val mutex = Mutex()

    @Volatile
    private var token: String? = null

    @Volatile
    private var tokenExpiresAt: Long = 0L

    private suspend fun exec(request: Request): Pair<Int, String> =
        try {
            certs.clientFor(baseHttp).executeText(request)
        } catch (e: ProviderException) {
            if (e.kind == ErrorKind.TLS) {
                throw ProviderException(
                    ErrorKind.TLS,
                    "${e.message}. Импортируйте корневой сертификат НУЦ Минцифры в настройках GigaChat."
                )
            }
            throw e
        }

    private suspend fun accessToken(force: Boolean, stale: String?): String = mutex.withLock {
        val now = System.currentTimeMillis()
        val current = token
        if (current != null && now < tokenExpiresAt) {
            if (!force) return@withLock current
            // другой вызов уже обновил токен, пока мы ждали Mutex
            if (stale != null && current != stale) return@withLock current
        }

        val key = settings.apiKey(id)?.removePrefix("Basic ")?.trim()
            ?: throw ProviderException(ErrorKind.AUTH, "Ключ авторизации не задан")
        val request = Request.Builder()
            .url(OAUTH_URL)
            .header("Authorization", "Basic $key")
            .header("RqUID", UUID.randomUUID().toString())
            .header("Accept", "application/json")
            .post(FormBody.Builder().add("scope", settings.gigaScope()).build())
            .build()

        val (code, body) = exec(request)
        if (code !in 200..299) {
            val kind = if (code in 400..499) ErrorKind.AUTH else statusToKind(code)
            throw ProviderException(kind, "OAuth HTTP $code: ${body.take(200)}")
        }
        val parsed: Pair<String, Long> = try {
            val json = AppJson.parseToJsonElement(body).jsonObject
            val accessTokenValue = json["access_token"]?.jsonPrimitive?.content
                ?: throw ProviderException(ErrorKind.PARSE, "В ответе OAuth нет access_token")
            var expiresAt = now + TOKEN_TTL_MS
            json["expires_at"]?.jsonPrimitive?.longOrNull?.let { exp ->
                expiresAt = minOf(expiresAt, exp - SKEW_MS)
            }
            accessTokenValue to expiresAt
        } catch (e: ProviderException) {
            throw e
        } catch (e: Exception) {
            throw ProviderException(ErrorKind.PARSE, "Неожиданный формат ответа OAuth")
        }
        val fresh = parsed.first
        val expiresAt = parsed.second
        token = fresh
        tokenExpiresAt = expiresAt
        fresh
    }

    override suspend fun call(prompt: String, system: String?): Pair<String, Int?> {
        val cfg = settings.config(id)
        if (!cfg.baseUrl.startsWith("https://")) {
            throw ProviderException(ErrorKind.CLIENT, "Разрешён только HTTPS")
        }
        val payload = buildJsonObject {
            put("model", cfg.model)
            put("temperature", 0.3)
            put("max_tokens", settings.maxTokens)
            putJsonArray("messages") {
                if (!system.isNullOrBlank()) {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", system)
                    })
                }
                add(buildJsonObject {
                    put("role", "user")
                    put("content", prompt)
                })
            }
        }.toString()

        var tok = accessToken(force = false, stale = null)
        var refreshed = false
        while (true) {
            val request = Request.Builder()
                .url(cfg.baseUrl.trimEnd('/') + "/chat/completions")
                .header("Authorization", "Bearer $tok")
                .header("Accept", "application/json")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val (code, body) = exec(request)
            if (code == 401 && !refreshed) {
                refreshed = true
                tok = accessToken(force = true, stale = tok)
                continue
            }
            return parseChatCompletion(code, body)
        }
    }

    private companion object {
        const val OAUTH_URL = "https://ngw.devices.sberbank.ru:9443/api/v2/oauth"
        const val TOKEN_TTL_MS = 25 * 60 * 1000L
        const val SKEW_MS = 60 * 1000L
    }
}

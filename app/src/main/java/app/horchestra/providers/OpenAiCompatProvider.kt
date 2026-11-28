package app.horchestra.providers

import app.horchestra.core.ErrorKind
import app.horchestra.core.ProviderId
import app.horchestra.data.ProviderConfig
import app.horchestra.data.SettingsRepository
import app.horchestra.net.JSON_MEDIA_TYPE
import app.horchestra.net.ProviderException
import app.horchestra.net.executeText
import app.horchestra.net.parseChatCompletion
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** DeepSeek и Qwen: OpenAI-совместимый /chat/completions, статический ключ (Bearer). */
open class OpenAiCompatProvider(
    id: ProviderId,
    settings: SettingsRepository,
    private val http: OkHttpClient,
) : BaseProvider(id, settings) {

    protected open fun authHeaders(key: String): Map<String, String> = mapOf("Authorization" to "Bearer $key")
    protected open fun modelName(cfg: ProviderConfig): String = cfg.model

    override suspend fun call(prompt: String, system: String?): Pair<String, Int?> {
        val cfg = settings.config(id)
        val key = settings.apiKey(id) ?: throw ProviderException(ErrorKind.AUTH, "API-ключ не задан")
        if (!cfg.baseUrl.startsWith("https://")) {
            throw ProviderException(ErrorKind.CLIENT, "Разрешён только HTTPS")
        }

        val payload = buildJsonObject {
            put("model", modelName(cfg))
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

        val builder = Request.Builder()
            .url(cfg.baseUrl.trimEnd('/') + "/chat/completions")
            .header("Accept", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        authHeaders(key).forEach { (k, v) -> builder.header(k, v) }

        val (code, body) = http.executeText(builder.build())
        return parseChatCompletion(code, body)
    }
}

/**
 * YandexGPT через OpenAI-совместимый API Yandex AI Studio:
 * Authorization: Api-Key, заголовок OpenAI-Project = ID каталога, модель gpt://<folder>/<model>.
 */
class YandexProvider(
    settings: SettingsRepository,
    http: OkHttpClient,
) : OpenAiCompatProvider(ProviderId.YANDEX, settings, http) {

    override fun authHeaders(key: String): Map<String, String> {
        val headers = linkedMapOf(
            "Authorization" to "Api-Key $key",
            "OpenAI-Project" to settings.folderId(),
        )
        // Отключение логирования запросов на стороне Yandex (см. документацию Yandex Cloud).
        if (settings.noLogging()) headers["x-data-logging-enabled"] = "false"
        return headers
    }

    override fun modelName(cfg: ProviderConfig): String =
        if (cfg.model.startsWith("gpt://")) cfg.model else "gpt://${settings.folderId()}/${cfg.model}"
}

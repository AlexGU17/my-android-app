package app.horchestra.providers

import app.horchestra.core.ProviderId
import app.horchestra.data.CertStore
import app.horchestra.data.SettingsRepository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class ProviderRegistry(
    private val settings: SettingsRepository,
    certs: CertStore,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS) // реальный дедлайн задаёт BaseProvider.complete
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val providers: Map<ProviderId, LlmProvider> = mapOf(
        ProviderId.DEEPSEEK to OpenAiCompatProvider(ProviderId.DEEPSEEK, settings, http),
        ProviderId.QWEN to OpenAiCompatProvider(ProviderId.QWEN, settings, http),
        ProviderId.GIGACHAT to GigaChatProvider(settings, certs, http),
        ProviderId.YANDEX to YandexProvider(settings, http),
    )

    fun get(id: ProviderId): LlmProvider = providers.getValue(id)

    /** Доступные провайдеры в стабильном порядке; при russianOnly — только российские. */
    fun available(russianOnly: Boolean): List<ProviderId> =
        ProviderId.entries.filter { settings.isAvailable(it) && (!russianOnly || it.russian) }
}

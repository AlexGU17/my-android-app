package app.horchestra.data

import android.content.Context
import app.horchestra.core.ProviderId
import app.horchestra.security.SecretStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Значения по умолчанию. Имена моделей меняются у провайдеров часто — они редактируются в настройках.
 * Проверьте актуальные имена в документации провайдера (в частности GigaChat).
 */
object Defaults {
    const val TIMEOUT_SEC = 30
    const val MAX_TOKENS = 2048
    const val GIGA_SCOPE = "GIGACHAT_API_PERS"

    fun baseUrl(id: ProviderId): String = when (id) {
        ProviderId.DEEPSEEK -> "https://api.deepseek.com"
        ProviderId.QWEN -> "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"
        ProviderId.GIGACHAT -> "https://gigachat.devices.sberbank.ru/api/v1"
        ProviderId.YANDEX -> "https://ai.api.cloud.yandex.net/v1"
    }

    fun model(id: ProviderId): String = when (id) {
        ProviderId.DEEPSEEK -> "deepseek-v4-flash"
        ProviderId.QWEN -> "qwen-plus"
        ProviderId.GIGACHAT -> "GigaChat-Pro"
        ProviderId.YANDEX -> "yandexgpt/latest"
    }
}

data class ProviderConfig(val baseUrl: String, val model: String)

/** Данные формы настроек одного провайдера. Пустой key = не менять сохранённый ключ. */
data class ProviderForm(
    val enabled: Boolean,
    val key: String,
    val baseUrl: String,
    val model: String,
    val scope: String,
    val folderId: String,
    val noLogging: Boolean,
)

data class ProviderUi(
    val enabled: Boolean,
    val hasKey: Boolean,
    val baseUrl: String,
    val model: String,
    val scope: String,
    val folderId: String,
    val noLogging: Boolean,
    val ready: Boolean,
)

data class SettingsSnapshot(
    val providers: Map<ProviderId, ProviderUi>,
    val timeoutSec: Int,
    val maxTokens: Int,
    val arbiter: ProviderId,
    val russianOnly: Boolean,
    val saveHistory: Boolean,
)

class SettingsRepository(context: Context, private val secrets: SecretStore) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _snapshot = MutableStateFlow(read())
    val snapshot: StateFlow<SettingsSnapshot> = _snapshot.asStateFlow()

    // ---- глобальные ----
    val timeoutSec: Int get() = prefs.getInt("timeoutSec", Defaults.TIMEOUT_SEC).coerceIn(5, 120)
    val maxTokens: Int get() = prefs.getInt("maxTokens", Defaults.MAX_TOKENS).coerceIn(128, 8192)
    val russianOnly: Boolean get() = prefs.getBoolean("russianOnly", false)
    val saveHistory: Boolean get() = prefs.getBoolean("saveHistory", true)
    val arbiter: ProviderId
        get() {
            val name = prefs.getString("arbiter", null)
            return ProviderId.entries.firstOrNull { it.name == name } ?: ProviderId.DEEPSEEK
        }

    // ---- по провайдерам ----
    private fun k(id: ProviderId, field: String) = "${id.name}.$field"
    private fun keyName(id: ProviderId) = "key.${id.name}"

    fun enabled(id: ProviderId): Boolean = prefs.getBoolean(k(id, "enabled"), false)
    fun baseUrl(id: ProviderId): String =
        prefs.getString(k(id, "baseUrl"), null)?.takeIf { it.isNotBlank() } ?: Defaults.baseUrl(id)
    fun model(id: ProviderId): String =
        prefs.getString(k(id, "model"), null)?.takeIf { it.isNotBlank() } ?: Defaults.model(id)
    fun config(id: ProviderId) = ProviderConfig(baseUrl(id), model(id))

    fun gigaScope(): String =
        prefs.getString("GIGACHAT.scope", null)?.takeIf { it.isNotBlank() } ?: Defaults.GIGA_SCOPE
    fun folderId(): String = prefs.getString("YANDEX.folderId", "").orEmpty()
    fun noLogging(): Boolean = prefs.getBoolean("YANDEX.noLogging", true)

    fun hasKey(id: ProviderId): Boolean = secrets.has(keyName(id))
    fun apiKey(id: ProviderId): String? = secrets.get(keyName(id))?.takeIf { it.isNotBlank() }

    /** Провайдер включён, имеет ключ и корректные параметры. */
    fun isAvailable(id: ProviderId): Boolean =
        enabled(id) && hasKey(id) && baseUrl(id).startsWith("https://") &&
            (id != ProviderId.YANDEX || folderId().isNotBlank())

    // ---- запись ----
    fun saveProvider(id: ProviderId, form: ProviderForm) {
        val e = prefs.edit()
        e.putBoolean(k(id, "enabled"), form.enabled)
        e.putString(k(id, "baseUrl"), form.baseUrl.trim())
        e.putString(k(id, "model"), form.model.trim())
        if (id == ProviderId.GIGACHAT) e.putString("GIGACHAT.scope", form.scope.trim())
        if (id == ProviderId.YANDEX) {
            e.putString("YANDEX.folderId", form.folderId.trim())
            e.putBoolean("YANDEX.noLogging", form.noLogging)
        }
        e.apply()
        if (form.key.isNotBlank()) secrets.put(keyName(id), form.key.trim())
        refresh()
    }

    fun clearKey(id: ProviderId) {
        secrets.put(keyName(id), "")
        refresh()
    }

    fun saveGlobal(timeoutSec: Int, maxTokens: Int, arbiter: ProviderId, russianOnly: Boolean, saveHistory: Boolean) {
        prefs.edit()
            .putInt("timeoutSec", timeoutSec.coerceIn(5, 120))
            .putInt("maxTokens", maxTokens.coerceIn(128, 8192))
            .putString("arbiter", arbiter.name)
            .putBoolean("russianOnly", russianOnly)
            .putBoolean("saveHistory", saveHistory)
            .apply()
        refresh()
    }

    private fun refresh() {
        _snapshot.value = read()
    }

    private fun read(): SettingsSnapshot = SettingsSnapshot(
        providers = ProviderId.entries.associateWith { id ->
            ProviderUi(
                enabled = enabled(id),
                hasKey = hasKey(id),
                baseUrl = baseUrl(id),
                model = model(id),
                scope = gigaScope(),
                folderId = folderId(),
                noLogging = noLogging(),
                ready = isAvailable(id),
            )
        },
        timeoutSec = timeoutSec,
        maxTokens = maxTokens,
        arbiter = arbiter,
        russianOnly = russianOnly,
        saveHistory = saveHistory,
    )
}

package app.horchestra.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val AppJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
enum class ProviderId(val title: String, val russian: Boolean) {
    DEEPSEEK("DeepSeek", false),
    QWEN("Qwen", false),
    GIGACHAT("GigaChat", true),
    YANDEX("YandexGPT", true),
}

@Serializable
enum class TaskType(val title: String) {
    CODE("Код"),
    FACTS("Факты"),
    ANALYSIS("Аналитика"),
    CREATIVE("Креатив"),
}

@Serializable
enum class Mode(val title: String, val hint: String) {
    AUTO("Авто", "Роутер выбирает модели по типу и сложности запроса"),
    FAST("Быстро", "Одна модель, без арбитража"),
    EXPERT("Эксперт", "Все доступные модели и арбитраж"),
}

@Serializable
enum class ErrorKind(val retriable: Boolean, val countsForBreaker: Boolean) {
    TIMEOUT(false, true),
    AUTH(false, false),
    CLIENT(false, false),
    RATE_LIMIT(true, true),
    SERVER(true, true),
    NETWORK(true, true),
    TLS(false, false),
    CIRCUIT_OPEN(false, false),
    NOT_CONFIGURED(false, false),
    PARSE(false, false),
}

@Serializable
data class AdapterResult(
    val provider: ProviderId,
    val ok: Boolean,
    val content: String,
    val errorKind: ErrorKind? = null,
    val tokens: Int? = null,
    val latencyMs: Long = 0,
    val attempts: Int = 0,
)

@Serializable
enum class Reliability(val label: String) {
    HIGH("Высокая согласованность"),
    MEDIUM("Средняя согласованность"),
    LOW("Низкая — требуется проверка"),
    SINGLE_SOURCE("Один источник"),
    UNKNOWN("Не оценена");

    companion object {
        fun fromArbiter(value: String): Reliability = when (value.trim().lowercase()) {
            "high" -> HIGH
            "medium" -> MEDIUM
            "low" -> LOW
            else -> UNKNOWN
        }

        fun downgrade(r: Reliability): Reliability = when (r) {
            HIGH -> MEDIUM
            MEDIUM -> LOW
            else -> r
        }
    }
}

@Serializable
data class OrchestrationResult(
    val id: String,
    val createdAt: Long,
    val prompt: String,
    val mode: Mode,
    val taskType: TaskType,
    val complexity: Double,
    val answers: List<AdapterResult>,
    val finalAnswer: String,
    val reliability: Reliability,
    val agreed: List<String> = emptyList(),
    val conflicts: List<String> = emptyList(),
    val arbiter: ProviderId? = null,
    val notes: List<String> = emptyList(),
    val lexicalSimilarity: Double = 0.0,
)

sealed interface OrchestratorEvent {
    data class Routed(
        val taskType: TaskType,
        val complexity: Double,
        val providers: List<ProviderId>,
        val skipped: Map<ProviderId, String>,
    ) : OrchestratorEvent

    data class ModelDone(val result: AdapterResult, val done: Int, val total: Int) : OrchestratorEvent
    data object Arbitrating : OrchestratorEvent
    data class Finished(val result: OrchestrationResult) : OrchestratorEvent
}

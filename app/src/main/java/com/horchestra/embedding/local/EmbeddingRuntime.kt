package com.horchestra.embedding.local

/**
 * Абстракция конкретного on-device inference runtime (ONNX Runtime Mobile,
 * TensorFlow Lite, и т.п.). ТЗ (§9.6) прямо говорит: "конкретная модель и runtime
 * выбираются после испытаний по русскоязычному качеству, размеру, RAM, скорости,
 * CPU/ускорению, лицензии и совместимости с API 35" — то есть выбор runtime
 * намеренно НЕ зафиксирован в ТЗ на момент написания этого каркаса. Поэтому здесь —
 * только интерфейс; конкретная реализация подключается отдельно (не часть этого
 * каркаса), когда испытания выберут runtime.
 *
 * Обязательные свойства реализации (§9.6): работает без интернета, не передаёт
 * текст наружу, поддерживает отмену и освобождение ресурсов.
 */
interface EmbeddingRuntime {
    /** Сырой (не обязательно L2-нормализованный) вектор — нормализацию делает EmbeddingProvider (§9.7). */
    suspend fun embed(text: String): FloatArray

    fun dimensions(): Int
    fun modelId(): String
    fun modelVersion(): String
    fun maxInputTokens(): Int

    /**
     * Фоновый прогрев при запуске приложения (§9.1) — загрузка весов в память.
     * НЕ должен блокировать главный экран; вызывающий код (EmbeddingModelManager)
     * запускает это в фоновой корутине.
     */
    suspend fun warmUp()

    /** Поддержка отмены текущей операции embed() (§9.6). */
    fun cancel()

    /** Освобождение ресурсов runtime (§9.6) — вызывается при переключении/остановке модели. */
    fun release()
}

/**
 * Manifest версионируемого пакета локальной модели (§36): embeddingModelId,
 * modelVersion, dimensions, maxInputTokens, дата/версия подготовки, SHA-256.
 */
data class LocalModelManifest(
    val embeddingModelId: String,
    val modelVersion: String,
    val dimensions: Int,
    val maxInputTokens: Int,
    /** SHA-256 файла(ов) модели в HEX, как заявлено в manifest — сверяется с фактическим расчётом (§36). */
    val sha256: String,
    /** Минимальный поддерживаемый API уровень Android — проверяется на совместимость (§36). */
    val minApiLevel: Int,
    val license: String?,
    val preparedAtIso8601: String?
)

sealed class LocalModelValidationResult {
    data class Valid(val manifest: LocalModelManifest) : LocalModelValidationResult()
    /** Пакет отклонён — предыдущая модель НЕ переключается и остаётся активной (§36). */
    data class Invalid(val reason: String) : LocalModelValidationResult()
}

package com.horchestra.domain

/**
 * Коды ошибок системы (ТЗ §29).
 * Хранятся как стабильные строковые enum-коды (см. §23, §39.2).
 * Для нестандартных ситуаций используется UNKNOWN_ERROR с пояснением (§39.2).
 */
enum class ErrorCode {
    PROVIDER_UNAVAILABLE,
    AUTH_ERROR,
    RATE_LIMITED,
    TIMEOUT,
    INVALID_REQUEST,
    MODEL_NOT_FOUND,
    MODEL_INCOMPATIBLE,
    MODEL_LOAD_ERROR,
    INVALID_VECTOR,
    CANCELLED,
    STORAGE_ERROR,
    NETWORK_ERROR,
    UNKNOWN_ERROR,
    /** Informational lifecycle/UI event; not an error. */
    INFO_EVENT
}

/** Уровни записи журнала (§39.2). */
enum class LogLevel {
    DEBUG, INFO, WARNING, ERROR, CRITICAL
}

/**
 * Допустимые semantic_status (§23). Хранить как стабильные строковые enum-коды.
 */
enum class SemanticStatus {
    DISABLED,
    OK,
    UNAVAILABLE,
    MODEL_NOT_FOUND,
    MODEL_INCOMPATIBLE,
    MODEL_LOAD_ERROR,
    INVALID_VECTOR,
    TIMEOUT,
    RATE_LIMITED,
    AUTH_ERROR,
    CANCELLED,
    ERROR
}

/**
 * Допустимые fallback_reason (§23). Поле nullable, если fallback не применялся.
 */
enum class FallbackReason {
    EMBEDDINGS_DISABLED,
    LOCAL_MODEL_MISSING,
    LOCAL_MODEL_LOAD_FAILED,
    MODEL_INCOMPATIBLE,
    REMOTE_NOT_CONFIGURED,
    REMOTE_NOT_ALLOWED,
    PROVIDER_UNAVAILABLE,
    AUTH_ERROR,
    RATE_LIMITED,
    TIMEOUT,
    INVALID_VECTOR,
    EMPTY_PROTOTYPE_SET,
    LOW_SEMANTIC_CONFIDENCE,
    CLASSIFIER_DISAGREEMENT,
    STORAGE_OR_RUNTIME_ERROR
}

/** Уровень уверенности лексической/семантической классификации (§7, §9.3). */
enum class ConfidenceLevel { HIGH, MEDIUM, LOW }

/** Статусы результата сравнения утверждений/ответов (§18). */
enum class ConflictStatus { CONFLICT, POSSIBLE_CONFLICT, NO_CONFLICT, AMBIGUOUS, NOT_CHECKED }

/** Статусы числовой проверки (§19, §33). CONVERTIBLE зарезервирован — не формируется в коде версии 2.7. */
enum class NumericStatus { MATCH, CONVERTIBLE, CONFLICT, AMBIGUOUS, NOT_CHECKED }

/** Пользовательские режимы эмбеддингов (§9.6). SEMANTIC_ONLY не входит — только тестовый стенд. */
enum class EmbeddingMode { DISABLED, LOCAL, REMOTE, HYBRID }

/** Режимы обработки запроса, выбираемые RouteManager (§10). */
enum class RouteMode { SINGLE_MODEL, DUAL_MODEL, MULTI_MODEL, MULTI_MODEL_JUDGE, EXPERT_MODE }

/** Профили выбора маршрута (§10). */
enum class RouteProfile { ECONOMY, BALANCED, HIGH_QUALITY, EXPERT }

/** Категории LexicalRouter/SemanticRouter (§7). unknown — результат недостаточной уверенности. */
enum class Category {
    TECHNICAL, PROGRAMMING, SCIENCE, LEGAL, FINANCE, GENERAL, CREATIVE, ANALYTICAL, UNKNOWN
}

/** Стратегия агрегации векторов чанков для SemanticRouter (§37). */
enum class ChunkAggregationStrategy { MEAN_NORMALIZED, MAX_SIMILARITY }

package com.horchestra.domain

/**
 * Начальные пороговые значения из ТЗ. Все помечены как "начальные" / "стартовые" —
 * подлежат обучению/подбору на train и выбору по validation (§9.2, §31).
 * Централизовано, чтобы не дублировать магические числа по модулям.
 */
object Thresholds {

    /** LexicalRouter (§7). */
    object Lexical {
        const val MIN_PRIMARY_SCORE = 0.35
        const val HIGH = 0.65
        const val MEDIUM = 0.40
        const val MIN_GAP_UNAMBIGUOUS = 0.20
        const val MAX_GAP_COMPETING = 0.15
    }

    /** ComplexityEstimator (§8). Значение ровно EXTENDED_ROUTE_THRESHOLD включает расширенный маршрут. */
    object Complexity {
        const val EXTENDED_ROUTE_THRESHOLD = 0.60
    }

    /** SemanticRouter — сырой балл S_c до калибровки (§9.2, §9.3). */
    object Semantic {
        const val ACCEPT_S_C = 0.50
        const val HIGH_S_C = 0.70
        const val MEDIUM_GAP = 0.05
        const val HIGH_GAP = 0.10
    }

    /** HybridRouter — H_c, использует пороги §7 (общие с Lexical). */
    object Hybrid {
        const val MIN_PRIMARY_SCORE = Lexical.MIN_PRIMARY_SCORE
        const val HIGH = Lexical.HIGH
        const val MEDIUM = Lexical.MEDIUM
        const val MIN_GAP_UNAMBIGUOUS = Lexical.MIN_GAP_UNAMBIGUOUS
        const val MAX_GAP_COMPETING = Lexical.MAX_GAP_COMPETING

        /** Начальные веса DataStore (§26): α=1, β=1 (симметрично). Неотрицательны, сумма > 0. */
        const val DEFAULT_ALPHA = 1.0
        const val DEFAULT_BETA = 1.0
    }

    /** SemanticSimilarityAnalyzer (§16). */
    object Similarity {
        const val GROUPING_COSINE_THRESHOLD = 0.87
    }

    /** NumericConsistencyChecker (§19). */
    object Numeric {
        const val INTEGER_TOLERANCE = 0.01
        const val ROUNDED_TOLERANCE = 0.02
        const val EPSILON_ABS = 1e-9
    }

    /** EmbeddingPreprocessor — чанкинг (§37). */
    object Chunking {
        const val CHUNK_TOKENS = 256
        const val OVERLAP_TOKENS = 32
    }

    /** RemoteEmbeddingProvider — сетевые тайм-ауты (§9.6). */
    object RemoteEmbedding {
        const val TIMEOUT_SECONDS = 15L
        const val MAX_RETRIES = 1
        const val BACKOFF_MIN_SECONDS = 1L
        const val BACKOFF_MAX_SECONDS = 2L
    }

    /** ParallelExecutor — повторы запросов к LLM (§12). */
    object LlmRetry {
        const val MAX_RETRIES = 2
        const val BACKOFF_MIN_SECONDS = 1L
        const val BACKOFF_MAX_SECONDS = 8L
    }

    /** RouteManager — параллельные модели (§12). */
    object Execution {
        const val MAX_CONCURRENT_MODELS = 5
        val ROUTE_MODEL_RANGE = 2..5 // Multi Model (§10)
    }

    /** ErrorLogManager — лимиты ротации по умолчанию (§39.5), настраиваемые. */
    object ErrorLogRetention {
        const val RETENTION_DAYS = 30
        const val MAX_RECORDS = 5000
        const val MAX_TOTAL_BYTES = 10L * 1024 * 1024 // 10 МБ
    }

    /** RetentionManager — общие сроки хранения (§24). */
    object Retention {
        const val RAW_RESPONSES_DAYS = 90
        const val REPORTS_DAYS = 90
        const val USAGE_RECORDS_DAYS = 180
        const val LOGS_DAYS = 30 // audit_logs; error_logs — см. ErrorLogRetention
        const val CLEANUP_INTERVAL_HOURS = 24L
        const val DB_SIZE_WARNING_MB = 500L
    }
}

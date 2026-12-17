package com.horchestra.application

import com.horchestra.domain.ErrorCode
import com.horchestra.domain.LogLevel
import com.horchestra.domain.RouteProfile
import com.horchestra.embedding.api.EmbeddingConfig
import com.horchestra.embedding.api.EmbeddingProvider
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.logging.LogEntry
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.LogEvent
import com.horchestra.logging.LogEventCategory
import com.horchestra.logging.LogEventStatus
import com.horchestra.logging.OperationContext
import com.horchestra.logging.mechanisms.OrchestratorDecisionLogger
import com.horchestra.logging.mechanisms.StreamingLifecycleLogger
import com.horchestra.logging.mechanisms.StreamTerminalState
import com.horchestra.logging.mechanisms.PerformanceMetricsCollector
import com.horchestra.logging.mechanisms.PerformanceSnapshot
import com.horchestra.providers.LLMRequest
import com.horchestra.providers.LLMResponse
import com.horchestra.providers.ModelInfo
import com.horchestra.routing.*
import java.util.UUID

/**
 * Контекст одной операции (§11: "Orchestrator создаёт операцию").
 */
data class OrchestrationContext(
    val requestId: String,
    val conversationId: String,
    val query: String,
    val createdAt: Long,
    val operationContext: OperationContext = OperationContext.newSystemOperation()
)

data class OrchestrationResult(
    val requestId: String,
    val lexical: LexicalClassificationResult,
    val complexity: ComplexityResult,
    val semantic: SemanticClassificationResult?,
    val hybrid: HybridClassificationResult,
    val route: RouteSelection,
    val responses: List<LLMResponse>,
    val report: QualityReportDraft,
    /** Exact Core context that a downstream HODS handoff must reuse. */
    val operationContext: OperationContext? = null
)

/**
 * Orchestrator (§11): создаёт операцию, получает настройки, запускает классификацию
 * и оценку сложности, при необходимости — семантический анализ, получает маршрут,
 * формирует индивидуальные запросы, передаёт их ParallelExecutor, сохраняет
 * результаты, запускает анализ и арбитраж (через [AnalysisPipeline]), формирует отчёт.
 *
 * Реализация HTTP-протоколов провайдеров НЕ находится внутри Orchestrator (§11) —
 * Orchestrator зависит только от [com.horchestra.providers.LLMProvider] через
 * [com.horchestra.providers.ProviderManager] и [ParallelExecutor].
 *
 * Общий алгоритм (§6, §28, Приложение А.1):
 * USER REQUEST -> LEXICAL ROUTER -> COMPLEXITY ESTIMATOR -> (при включении) SEMANTIC
 * ROUTER -> HYBRID ROUTER -> ROUTE MANAGER -> PARALLEL EXECUTOR -> [дальше —
 * AnalysisPipeline, §35 следующий этап].
 * Если эмбеддинги отключены/недоступны — семантические этапы пропускаются, остальные
 * продолжают работу (§6).
 */
class Orchestrator(
    private val lexicalRouter: LexicalRouter,
    private val complexityEstimator: ComplexityEstimator,
    private val embeddingProvider: EmbeddingProvider?, // null, если эмбеддинги не настроены
    private val prototypeRepository: PrototypeRepository?,
    private val routeManager: RouteManager,
    private val parallelExecutor: ParallelExecutor,
    private val repository: OrchestrationRepository,
    private val analysisPipeline: AnalysisPipeline,
    private val errorLogManager: ErrorLogManager,
    private val exceptionSanitizer: ExceptionSanitizer,
    private val appVersion: String,
    private val centralLoggingManager: CentralLoggingManager? = null,
    /** Индивидуальный тайм-аут одной модели по умолчанию (§12) — настраивается выше по стеку. */
    private val defaultModelTimeoutMs: Long = 30_000
) {

    suspend fun processQuery(
        conversationId: String,
        query: String,
        embeddingConfig: EmbeddingConfig,
        profile: RouteProfile,
        availableModels: List<ModelInfo>,
        manualRouteOverride: RouteSelection? = null,
        modelTimeoutMs: Long = defaultModelTimeoutMs,
        conversationContext: String? = null,
        onStreamDelta: suspend (ModelInfo, String) -> Unit = { _, _ -> }
    ): OrchestrationResult {
        val requestId = UUID.randomUUID().toString()
        val operationContext = OperationContext.newUserOperation(conversationId).forRequest(requestId)
        val context = OrchestrationContext(requestId, conversationId, query, System.currentTimeMillis(), operationContext)
        val effectivePrompt = conversationContext?.takeIf(String::isNotBlank)?.let {
            "Контекст предыдущего общения в этом чате:\n$it\n\nТекущий запрос пользователя:\n$query"
        } ?: query
        emitCentralEvent(context, "orchestration.started", "Обработка пользовательского запроса начата", LogEventStatus.STARTED)

        repository.saveRequest(requestId, conversationId, query, context.createdAt)
        // Отображаемая история чата (экспорт/архивация — см. export.ChatExportService,
        // data.repository.ConversationRepository). role="user" сразу, role="assistant" —
        // ниже, после готовности report.finalResponse (п.7).
        repository.appendMessage(conversationId, requestId, "user", query, context.createdAt)

        // 1) LexicalRouter — обязателен, выполняется всегда (§6, §28, §9.6).
        val lexical = lexicalRouter.classify(effectivePrompt)

        // 2) ComplexityEstimator — отдельная величина от классификации (§8, §9.6).
        val complexity = complexityEstimator.estimate(effectivePrompt)
        repository.saveComplexity(requestId, complexity.score, complexity.usesExtendedRoute)

        // 3) SemanticRouter — только если эмбеддинги включены и доступны (§6: "если
        // эмбеддинги отключены или недоступны, семантические этапы пропускаются").
        val semantic = tryClassifySemantic(operationContext, effectivePrompt, embeddingConfig)

        // 4) HybridRouter — объединяет лексику и семантику; если семантика
        // недоступна, H_c = L_c (§9.6).
        val hybridRouter = HybridRouter(
            alpha = embeddingConfig.hybridLexicalWeight,
            beta = embeddingConfig.hybridSemanticWeight
        )
        val hybrid = hybridRouter.combine(lexical, semantic)
        repository.saveClassification(requestId, hybrid, lexical.scoresByCategory[lexical.primaryCategory])

        // 5) RouteManager — выбор маршрута (§10).
        val route = routeManager.selectRoute(complexity, hybrid, profile, availableModels, manualRouteOverride)
        repository.saveRoutingDecision(requestId, route, hybrid)
        emitRoutingEvent(context, route)

        // 6) Формируем индивидуальные LLMRequest (каждый — свой providerId/modelId, §4)
        // и передаём в ParallelExecutor (§12). judgeModel сюда НЕ включается — он
        // вызывается отдельно JudgeValidator'ом на следующем этапе анализа (§20, §35).
        val llmRequests = route.selectedModels.map { model ->
            LLMRequest(
                requestId = UUID.randomUUID().toString(),
                providerId = model.providerId,
                modelId = model.modelId,
                prompt = effectivePrompt,
                timeoutMs = modelTimeoutMs.coerceIn(5_000L, 300_000L),
                operationId = operationContext.operationId.value
            )
        }

        val streamStartedAt = System.currentTimeMillis()
        safelyRecordMechanism {
            centralLoggingManager?.let { StreamingLifecycleLogger(it).started(operationContext) }
        }
        val responses = try {
            val streamResponses = parallelExecutor.executeStreaming(
                requests = llmRequests,
                onDelta = { request, delta ->
                    val model = route.selectedModels.firstOrNull {
                        it.providerId == request.providerId && it.modelId == request.modelId
                    }
                    if (model != null) onStreamDelta(model, delta)
                },
                onResponseReady = { response ->
                    // Persist each model as soon as its stream completes.
                    repository.saveModelResponse(requestId, response)
                }
            )
            safelyRecordMechanism {
                centralLoggingManager?.let { manager ->
                    StreamingLifecycleLogger(manager).terminal(
                        operationContext, StreamTerminalState.COMPLETED,
                        durationMs = System.currentTimeMillis() - streamStartedAt
                    )
                }
            }
            streamResponses
        } catch (e: kotlinx.coroutines.CancellationException) {
            safelyRecordMechanism {
                centralLoggingManager?.let { manager ->
                    StreamingLifecycleLogger(manager).terminal(
                        operationContext, StreamTerminalState.CANCELLED,
                        durationMs = System.currentTimeMillis() - streamStartedAt,
                        reasonCode = "OPERATION_CANCELLED", error = e
                    )
                }
            }
            log(requestId, ErrorCode.CANCELLED, LogLevel.WARNING, "Операция отменена пользователем")
            emitCentralEvent(context, "orchestration.cancelled", "Операция отменена", LogEventStatus.CANCELLED)
            throw e // внешняя отмена передаётся дальше (§12)
        } catch (e: Exception) {
            safelyRecordMechanism {
                centralLoggingManager?.let { manager ->
                    StreamingLifecycleLogger(manager).terminal(
                        operationContext, StreamTerminalState.FAILED,
                        durationMs = System.currentTimeMillis() - streamStartedAt,
                        reasonCode = "STREAM_EXECUTION_FAILED", error = e
                    )
                }
            }
            throw e
        }

        safelyRecordMechanism {
            centralLoggingManager?.let { manager ->
                val decisionLogger = OrchestratorDecisionLogger(manager)
                responses.filter { it.status != com.horchestra.providers.ResponseStatus.SUCCESS }
                    .forEach { response ->
                        decisionLogger.providerUnavailable(
                            operationContext,
                            response.providerId,
                            response.errorCode?.name ?: response.status.name
                        )
                    }
            }
        }

        // 7) Анализ и арбитраж (§6: ResponseNormalizer...QualityReportGenerator) —
        // вынесены за интерфейс AnalysisPipeline (см. DefaultAnalysisPipeline).
        // Ошибка одного провайдера/анализа не должна останавливать всю систему
        // (§29) — оборачиваем в try/catch.
        val report = try {
            analysisPipeline.process(context, hybrid, complexity, route, responses)
        } catch (e: Exception) {
            log(requestId, ErrorCode.UNKNOWN_ERROR, LogLevel.ERROR, e.message)
            QualityReportDraft(requestId = requestId, finalResponse = null, note = "Ошибка на этапе анализа ответов")
        }

        report.finalResponse?.let {
            val now = System.currentTimeMillis()
            repository.saveQualityReport(requestId, it, now)
            repository.appendMessage(conversationId, requestId, "assistant", it, now)
        }

        emitCentralEvent(
            context,
            if (report.finalResponse.isNullOrBlank()) "orchestration.failed" else "orchestration.completed",
            if (report.finalResponse.isNullOrBlank()) "Обработка завершена без итогового ответа" else "Обработка завершена успешно",
            if (report.finalResponse.isNullOrBlank()) LogEventStatus.FAILED else LogEventStatus.SUCCESS
        )

        emitPerformanceEvent(context, System.currentTimeMillis() - context.createdAt)

        return OrchestrationResult(
            requestId = requestId,
            lexical = lexical,
            complexity = complexity,
            semantic = semantic,
            hybrid = hybrid,
            route = route,
            responses = responses,
            report = report,
            operationContext = operationContext
        )
    }

    /**
     * §9.1: если запрос поступил до завершения прогрева локальной модели, система
     * ожидает готовность в пределах тайм-аута, затем применяет обычный fallback.
     * Здесь это выражено как: исключение/таймаут embeddingProvider -> semantic=null,
     * HybridRouter сам трактует null как H_c=L_c с fallback_reason (§9.6).
     */
    private suspend fun tryClassifySemantic(
        operationContext: OperationContext,
        query: String,
        embeddingConfig: EmbeddingConfig
    ): SemanticClassificationResult? {
        val requestId = requireNotNull(operationContext.requestId) { "Embedding operation context requires request_id" }
        if (!embeddingConfig.enabled || embeddingConfig.mode != com.horchestra.domain.EmbeddingMode.LOCAL) {
            return null
        }
        val provider = embeddingProvider ?: return null
        val protoRepo = prototypeRepository ?: return null

        return try {
            val modelInfo = provider.getModelInfo()
            val installedPrototypes = protoRepo.loadPrototypes(modelInfo.embeddingModelId, modelInfo.modelVersion)
                ?: return null
            val prototypeSetVersion = installedPrototypes.values.flatten().firstOrNull()?.prototypeSetVersion
                ?: return null
            // Do not spend device CPU on semantic routing until matching calibration exists.
            if (protoRepo.loadCalibration(modelInfo.embeddingModelId, modelInfo.modelVersion, prototypeSetVersion) == null) {
                return null
            }
            val embeddingResult = provider.generateEmbedding(query, operationContext)
            if (embeddingResult.status != com.horchestra.domain.SemanticStatus.OK) {
                log(requestId, ErrorCode.MODEL_LOAD_ERROR, LogLevel.WARNING, embeddingResult.status.name)
                return null
            }
            if (embeddingResult.modelId != modelInfo.embeddingModelId || embeddingResult.modelVersion != modelInfo.modelVersion) {
                log(requestId, ErrorCode.MODEL_INCOMPATIBLE, LogLevel.WARNING, "Идентичность активной embedding-модели изменилась во время запроса")
                return null
            }
            val vector = embeddingResult.vector
            if (vector == null || !embeddingResult.normalized) {
                log(requestId, ErrorCode.INVALID_VECTOR, LogLevel.WARNING, "Эмбеддинг запроса невалиден/ненормализован")
                return null
            }
            val router = SemanticRouter(protoRepo, embeddingResult.modelId, embeddingResult.modelVersion)
            router.classify(vector)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log(requestId, ErrorCode.UNKNOWN_ERROR, LogLevel.WARNING, e.message)
            null // fallback на лексику — обрабатывается HybridRouter (§9.6)
        }
    }

        /** Diagnostic persistence must not fail the user's orchestration; cancellation still propagates. */
    private suspend fun safelyRecordMechanism(block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The primary operation remains authoritative when the diagnostics store is unavailable.
        }
    }

    private suspend fun emitRoutingEvent(context: OrchestrationContext, route: RouteSelection) {
        try {
            centralLoggingManager?.emit(LogEvent(
                operationId = context.operationContext.operationId,
                parentOperationId = context.operationContext.parentOperationId,
                traceId = context.operationContext.traceId, requestId = context.requestId,
                conversationId = context.conversationId, level = LogLevel.INFO,
                category = LogEventCategory.ROUTING, component = "Orchestrator",
                eventName = "orchestration.route.selected",
                message = "Orchestration route selected", status = LogEventStatus.SUCCESS,
                attributes = mapOf(
                    "route_mode" to route.mode.name,
                    "selected_model_count" to route.selectedModels.size.toString(),
                    "selected_providers" to route.selectedModels.map { it.providerId }.distinct().sorted().joinToString(",").take(256),
                    "judge_enabled" to (route.judgeModel != null).toString()
                )
            ))
            centralLoggingManager?.let { manager ->
                val decisionLogger = OrchestratorDecisionLogger(manager)
                route.selectedModels.forEach { model ->
                    decisionLogger.providerSelected(
                        context.operationContext,
                        providerId = model.providerId,
                        modelId = model.modelId,
                        reasonCode = "ROUTE_SELECTED"
                    )
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Routing must remain independent from diagnostics. */ }
    }

    private suspend fun emitPerformanceEvent(context: OrchestrationContext, durationMs: Long) {
        val runtime = Runtime.getRuntime()
        val usedHeap = runtime.totalMemory() - runtime.freeMemory()
        try {
            centralLoggingManager?.let { manager ->
                PerformanceMetricsCollector(manager).record(
                    context.operationContext,
                    component = "Orchestrator",
                    snapshot = PerformanceSnapshot(
                        memoryBytes = usedHeap,
                        durationMs = durationMs,
                        cpuTimeMs = android.os.Process.getElapsedCpuTime(),
                        freeMemoryBytes = runtime.freeMemory(),
                        maxMemoryBytes = runtime.maxMemory()
                    )
                )
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Metrics must not affect the user operation.
        }
    }
    private suspend fun emitCentralEvent(
        context: OrchestrationContext,
        eventName: String,
        message: String,
        status: LogEventStatus
    ) {
        try {
            centralLoggingManager?.emit(
                LogEvent(
                    operationId = context.operationContext.operationId,
                    parentOperationId = context.operationContext.parentOperationId,
                    requestId = context.requestId,
                    conversationId = context.conversationId,
                    level = if (status == LogEventStatus.FAILED) LogLevel.ERROR else LogLevel.INFO,
                    category = LogEventCategory.LIFECYCLE,
                    component = "Orchestrator",
                    eventName = eventName,
                    message = message,
                    status = status
                )
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Legacy error logging remains the fallback if the central diagnostic sink is unavailable.
        }
    }

    private fun log(requestId: String, code: ErrorCode, level: LogLevel, message: String?) {
        errorLogManager.log(
            LogEntry(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                level = level,
                errorCode = code,
                component = "Orchestrator",
                requestId = requestId,
                message = code.name,
                sanitizedExceptionMessage = message?.let { exceptionSanitizer.sanitizeMessage(it, emptySet()) },
                appVersion = appVersion,
                relatedToUserOperation = true
            )
        )
    }
}

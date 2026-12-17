package com.horchestra.di

import com.horchestra.analysis.ClaimExtractor
import com.horchestra.analysis.ConsensusAnalyzer
import com.horchestra.analysis.JudgeValidator
import com.horchestra.analysis.NumericConsistencyChecker
import com.horchestra.analysis.ResponseNormalizer
import com.horchestra.analysis.ConflictDetector as AnalysisConflictDetector
import com.horchestra.application.AnalysisPipeline
import com.horchestra.application.DefaultAnalysisPipeline
import com.horchestra.application.DefaultParallelExecutor
import com.horchestra.application.OrchestrationRepository
import com.horchestra.application.Orchestrator
import com.horchestra.application.ParallelExecutor
import com.horchestra.embedding.analysis.SemanticSimilarityAnalyzer
import com.horchestra.embedding.api.EmbeddingProvider
import com.horchestra.logging.ErrorLogManager
import com.horchestra.logging.CentralLoggingManager
import com.horchestra.logging.ExceptionSanitizer
import com.horchestra.providers.ProviderManager
import com.horchestra.routing.FilePrototypeRepository
import com.horchestra.routing.ComplexityEstimator
import com.horchestra.routing.LexicalRouter
import com.horchestra.routing.PrototypeRepository
import com.horchestra.routing.RouteManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object OrchestrationModule {

    /**
     * PrototypeRepository = null до поставки версионируемого набора эталонов
     * категорий (§9.1) — SemanticRouter возвращает UNAVAILABLE в этом случае
     * (§9.4), HybridRouter корректно откатывается на лексику (§9.6).
     */
    @Provides
    @Singleton
    fun providePrototypeRepository(repository: FilePrototypeRepository): PrototypeRepository = repository

    @Provides
    @Singleton
    fun provideParallelExecutor(
        providerManager: ProviderManager,
        errorLogManager: ErrorLogManager,
        exceptionSanitizer: ExceptionSanitizer,
        appVersion: String,
        centralLoggingManager: CentralLoggingManager
    ): ParallelExecutor = DefaultParallelExecutor(
        providerManager, errorLogManager, exceptionSanitizer, appVersion,
        centralLoggingManager = centralLoggingManager
    )

    /**
     * Реальный экземпляр, не заглушка — JudgeValidator сам по себе дёшев и
     * ничего не делает, пока RouteManager не выставит route.judgeModel
     * (MULTI_MODEL_JUDGE/EXPERT_MODE); DefaultAnalysisPipeline уже умеет
     * принимать и null здесь (на случай будущего отключения арбитража целиком),
     * поэтому тип параметра остаётся nullable, хотя биндинг всегда непустой.
     */
    @Provides
    @Singleton
    fun provideJudgeValidator(
        providerManager: ProviderManager,
        errorLogManager: ErrorLogManager,
        appVersion: String
    ): JudgeValidator = JudgeValidator(providerManager, errorLogManager, appVersion)

    @Provides
    @Singleton
    fun provideAnalysisPipeline(
        responseNormalizer: ResponseNormalizer,
        claimExtractor: ClaimExtractor,
        similarityAnalyzer: SemanticSimilarityAnalyzer,
        consensusAnalyzer: ConsensusAnalyzer,
        numericConsistencyChecker: NumericConsistencyChecker,
        conflictDetector: AnalysisConflictDetector,
        judgeValidator: JudgeValidator,
        repository: OrchestrationRepository,
        errorLogManager: ErrorLogManager,
        appVersion: String,
        centralLoggingManager: CentralLoggingManager
    ): AnalysisPipeline = DefaultAnalysisPipeline(
        responseNormalizer, claimExtractor, similarityAnalyzer, consensusAnalyzer,
        numericConsistencyChecker, conflictDetector, judgeValidator, repository,
        errorLogManager, appVersion, centralLoggingManager
    )

    @Provides
    @Singleton
    fun provideOrchestrator(
        lexicalRouter: LexicalRouter,
        complexityEstimator: ComplexityEstimator,
        embeddingProvider: EmbeddingProvider,
        prototypeRepository: PrototypeRepository,
        routeManager: RouteManager,
        parallelExecutor: ParallelExecutor,
        repository: OrchestrationRepository,
        analysisPipeline: AnalysisPipeline,
        errorLogManager: ErrorLogManager,
        exceptionSanitizer: ExceptionSanitizer,
        appVersion: String,
        centralLoggingManager: CentralLoggingManager
    ): Orchestrator = Orchestrator(
        lexicalRouter, complexityEstimator, embeddingProvider, prototypeRepository,
        routeManager, parallelExecutor, repository, analysisPipeline,
        errorLogManager, exceptionSanitizer, appVersion, centralLoggingManager
    )
}

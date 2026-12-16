package com.horchestra.di

import com.horchestra.analysis.ClaimExtractor
import com.horchestra.analysis.ConsensusAnalyzer
import com.horchestra.analysis.DefaultConflictDetector
import com.horchestra.analysis.DefaultConsensusAnalyzer
import com.horchestra.analysis.DefaultNumericConsistencyChecker
import com.horchestra.analysis.DefaultResponseNormalizer
import com.horchestra.analysis.HeuristicClaimExtractor
import com.horchestra.analysis.NumericConsistencyChecker
import com.horchestra.analysis.ResponseNormalizer
import com.horchestra.analysis.ConflictDetector as AnalysisConflictDetector
import com.horchestra.embedding.analysis.DefaultSemanticSimilarityAnalyzer
import com.horchestra.embedding.analysis.SemanticSimilarityAnalyzer
import com.horchestra.embedding.api.EmbeddingProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AnalysisModule {

    @Provides
    @Singleton
    fun provideResponseNormalizer(): ResponseNormalizer = DefaultResponseNormalizer()

    @Provides
    @Singleton
    fun provideClaimExtractor(): ClaimExtractor = HeuristicClaimExtractor()

    @Provides
    @Singleton
    fun provideConsensusAnalyzer(): ConsensusAnalyzer = DefaultConsensusAnalyzer()

    @Provides
    @Singleton
    fun provideNumericConsistencyChecker(): NumericConsistencyChecker = DefaultNumericConsistencyChecker()

    @Provides
    @Singleton
    fun provideConflictDetector(): AnalysisConflictDetector = DefaultConflictDetector()

    /**
     * EmbeddingProvider = null до подключения Этапа D (Embedding Engine, ONNX
     * Runtime) — SemanticSimilarityAnalyzer сам корректно трактует null как
     * "сравнение не запускалось" (NOT_CHECKED), а не как ошибку (§16).
     */
    @Provides
    @Singleton
    fun provideSemanticSimilarityAnalyzer(embeddingProvider: EmbeddingProvider?): SemanticSimilarityAnalyzer =
        DefaultSemanticSimilarityAnalyzer(embeddingProvider)

    @Provides
    @Singleton
    fun provideOptionalEmbeddingProvider(): EmbeddingProvider? = null
}

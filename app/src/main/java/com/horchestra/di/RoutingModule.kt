package com.horchestra.di

import com.horchestra.routing.ComplexityEstimator
import com.horchestra.routing.DefaultLexicalRouter
import com.horchestra.routing.DefaultRouteManager
import com.horchestra.routing.LexicalRouter
import com.horchestra.routing.RouteManager
import com.horchestra.routing.StructuredComplexityFeatureExtractor
import com.horchestra.routing.VersionedFeatureScorer
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * LexicalRouter/ComplexityEstimator здесь собраны на placeholder-реализациях
 * (SimpleFeatureScorer/SimpleComplexityFeatureExtractor, см. их KDoc) — НЕ
 * калиброванные ресурсы §7/§8/§31. Граф DI собирается и приложение работает
 * end-to-end, но реальная точность классификации требует замены этих двух
 * биндингов на откалиброванные данные перед реальным тестированием.
 */
@Module
@InstallIn(SingletonComponent::class)
object RoutingModule {

    @Provides
    @Singleton
    fun provideLexicalRouter(): LexicalRouter = DefaultLexicalRouter(VersionedFeatureScorer())

    @Provides
    @Singleton
    fun provideComplexityEstimator(): ComplexityEstimator = ComplexityEstimator(StructuredComplexityFeatureExtractor())

    @Provides
    @Singleton
    fun provideRouteManager(): RouteManager = DefaultRouteManager()
}

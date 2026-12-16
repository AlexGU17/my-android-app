package com.horchestra.di

import com.horchestra.application.OrchestrationRepository
import com.horchestra.data.dao.*
import com.horchestra.data.repository.ConversationRepository
import com.horchestra.data.repository.RoomConversationRepository
import com.horchestra.data.repository.RoomOrchestrationRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RepositoryModule {

    @Provides
    @Singleton
    fun provideOrchestrationRepository(
        requestDao: RequestDao,
        classificationResultDao: ClassificationResultDao,
        complexityScoreDao: ComplexityScoreDao,
        routingDecisionDao: RoutingDecisionDao,
        modelResponseDao: ModelResponseDao,
        usageRecordDao: UsageRecordDao,
        qualityReportDao: QualityReportDao,
        conversationMessageDao: ConversationMessageDao,
        modelClaimDao: ModelClaimDao,
        claimConflictDao: ClaimConflictDao,
        numericCheckDao: NumericCheckDao,
        judgeResultDao: JudgeResultDao
    ): OrchestrationRepository = RoomOrchestrationRepository(
        requestDao, classificationResultDao, complexityScoreDao, routingDecisionDao,
        modelResponseDao, usageRecordDao, qualityReportDao, conversationMessageDao,
        modelClaimDao, claimConflictDao, numericCheckDao, judgeResultDao
    )

    @Provides
    @Singleton
    fun provideConversationRepository(
        conversationDao: ConversationDao,
        conversationMessageDao: ConversationMessageDao
    ): ConversationRepository = RoomConversationRepository(conversationDao, conversationMessageDao)
}

package com.horchestra.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.horchestra.data.AppDatabase
import com.horchestra.data.dao.*
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * §23: миграции обязательны, fallbackToDestructiveMigration() ЗАПРЕЩЁН. Схема
 * сейчас версии 1 и ещё не поставлялась пользователям (см. KDoc AppDatabase.kt)
 * — поэтому .addMigrations(...) пока пуст; как только появится первая реальная
 * миграция (версия 2), она добавляется сюда, а НЕ через fallbackToDestructiveMigration.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    private val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE conversations ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE conversations ADD COLUMN project_id TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS chat_projects (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS chat_attachments (id TEXT NOT NULL PRIMARY KEY, conversation_id TEXT, display_name TEXT NOT NULL, mime_type TEXT, stored_path TEXT NOT NULL, size_bytes INTEGER NOT NULL, extracted_text TEXT, added_at INTEGER NOT NULL)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_attachments_conversation_id ON chat_attachments(conversation_id)")
        }
    }

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db")
            .addMigrations(MIGRATION_1_2)
            .build()

    @Provides fun provideConversationDao(db: AppDatabase): ConversationDao = db.conversationDao()
    @Provides fun provideChatProjectDao(db: AppDatabase): ChatProjectDao = db.chatProjectDao()
    @Provides fun provideChatAttachmentDao(db: AppDatabase): ChatAttachmentDao = db.chatAttachmentDao()
    @Provides fun provideConversationMessageDao(db: AppDatabase): ConversationMessageDao = db.conversationMessageDao()
    @Provides fun provideRequestDao(db: AppDatabase): RequestDao = db.requestDao()
    @Provides fun provideProviderDao(db: AppDatabase): ProviderDao = db.providerDao()
    @Provides fun provideModelDao(db: AppDatabase): ModelDao = db.modelDao()
    @Provides fun provideModelResponseDao(db: AppDatabase): ModelResponseDao = db.modelResponseDao()
    @Provides fun provideClassificationResultDao(db: AppDatabase): ClassificationResultDao = db.classificationResultDao()
    @Provides fun provideRoutingDecisionDao(db: AppDatabase): RoutingDecisionDao = db.routingDecisionDao()
    @Provides fun provideComplexityScoreDao(db: AppDatabase): ComplexityScoreDao = db.complexityScoreDao()
    @Provides fun provideModelClaimDao(db: AppDatabase): ModelClaimDao = db.modelClaimDao()
    @Provides fun provideClaimConflictDao(db: AppDatabase): ClaimConflictDao = db.claimConflictDao()
    @Provides fun provideNumericCheckDao(db: AppDatabase): NumericCheckDao = db.numericCheckDao()
    @Provides fun provideJudgeResultDao(db: AppDatabase): JudgeResultDao = db.judgeResultDao()
    @Provides fun provideUsageRecordDao(db: AppDatabase): UsageRecordDao = db.usageRecordDao()
    @Provides fun provideQualityReportDao(db: AppDatabase): QualityReportDao = db.qualityReportDao()
    @Provides fun provideAuditLogDao(db: AppDatabase): AuditLogDao = db.auditLogDao()
    @Provides fun provideErrorLogDao(db: AppDatabase): ErrorLogDao = db.errorLogDao()

    // --- HODS (§10) ---
    @Provides fun provideDevelopmentProjectDao(db: AppDatabase): com.horchestra.hods.data.dao.DevelopmentProjectDao = db.developmentProjectDao()
    @Provides fun provideGitConnectionDao(db: AppDatabase): com.horchestra.hods.data.dao.GitConnectionDao = db.gitConnectionDao()
    @Provides fun provideDevelopmentTaskDao(db: AppDatabase): com.horchestra.hods.data.dao.DevelopmentTaskDao = db.developmentTaskDao()
    @Provides fun provideDevelopmentAgentDao(db: AppDatabase): com.horchestra.hods.data.dao.DevelopmentAgentDao = db.developmentAgentDao()
    @Provides fun provideWorkspaceSnapshotDao(db: AppDatabase): com.horchestra.hods.data.dao.WorkspaceSnapshotDao = db.workspaceSnapshotDao()
    @Provides fun provideCodeChangeDao(db: AppDatabase): com.horchestra.hods.data.dao.CodeChangeDao = db.codeChangeDao()
    @Provides fun provideBuildExecutionDao(db: AppDatabase): com.horchestra.hods.data.dao.BuildExecutionDao = db.buildExecutionDao()
    @Provides fun provideTestExecutionDao(db: AppDatabase): com.horchestra.hods.data.dao.TestExecutionDao = db.testExecutionDao()
    @Provides fun providePullRequestDao(db: AppDatabase): com.horchestra.hods.data.dao.PullRequestDao = db.pullRequestDao()
    @Provides fun provideAgentAuditDao(db: AppDatabase): com.horchestra.hods.data.dao.AgentAuditDao = db.agentAuditDao()
}

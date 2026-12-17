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
 * Non-destructive schema history. The legacy tables are never dropped; every
 * schema change is applied through an explicit migration. Destructive fallback
 * is intentionally not configured.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    internal val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE conversations ADD COLUMN is_pinned INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE conversations ADD COLUMN project_id TEXT")
            db.execSQL("CREATE TABLE IF NOT EXISTS chat_projects (id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS chat_attachments (id TEXT NOT NULL PRIMARY KEY, conversation_id TEXT, display_name TEXT NOT NULL, mime_type TEXT, stored_path TEXT NOT NULL, size_bytes INTEGER NOT NULL, extracted_text TEXT, added_at INTEGER NOT NULL)")
        }
    }

    internal val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS log_events (
                event_id TEXT NOT NULL PRIMARY KEY, operation_id TEXT NOT NULL, timestamp INTEGER NOT NULL,
                level TEXT NOT NULL, category TEXT NOT NULL, component TEXT NOT NULL, event_name TEXT NOT NULL,
                message TEXT NOT NULL, status TEXT NOT NULL, parent_event_id TEXT, trace_id TEXT NOT NULL,
                span_id TEXT, request_id TEXT, conversation_id TEXT, project_id TEXT, task_id TEXT,
                agent_id TEXT, provider_id TEXT, model_id TEXT, build_id TEXT, test_execution_id TEXT,
                git_operation_id TEXT, duration_ms INTEGER, error_code TEXT, exception_class TEXT,
                operation_stage TEXT, attributes_json TEXT NOT NULL, schema_version INTEGER NOT NULL
            )""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS log_operations (
                operation_id TEXT NOT NULL PRIMARY KEY, trace_id TEXT NOT NULL, parent_operation_id TEXT,
                conversation_id TEXT, project_id TEXT, task_id TEXT, request_id TEXT,
                started_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, finished_at INTEGER,
                status TEXT NOT NULL, last_component TEXT, last_event_name TEXT, event_count INTEGER NOT NULL
            )""")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_operation_id_timestamp ON log_events(operation_id, timestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_trace_id_timestamp ON log_events(trace_id, timestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_category_timestamp ON log_events(category, timestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_component_timestamp ON log_events(component, timestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_level_timestamp ON log_events(level, timestamp)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_task_id ON log_events(task_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_operations_started_at ON log_operations(started_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_operations_status_updated_at ON log_operations(status, updated_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_operations_trace_id ON log_operations(trace_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_operations_task_id ON log_operations(task_id)")
        }
    }

    internal val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE development_tasks ADD COLUMN operation_id TEXT")
            db.execSQL("ALTER TABLE agent_audit ADD COLUMN operation_id TEXT")
            db.execSQL("ALTER TABLE agent_audit ADD COLUMN event_id TEXT")
            val uuidExpression = "lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' || substr(lower(hex(randomblob(2))), 2, 3) || '-' || substr('89ab', abs(random()) % 4 + 1, 1) || substr(lower(hex(randomblob(2))), 2, 3) || '-' || lower(hex(randomblob(6)))"
            // Legacy tasks receive stable correlation IDs; legacy audit rows inherit
            // their task's ID, or receive their own when the task was already deleted.
            db.execSQL("UPDATE development_tasks SET operation_id = $uuidExpression WHERE operation_id IS NULL")
            db.execSQL("UPDATE agent_audit SET operation_id = (SELECT operation_id FROM development_tasks WHERE development_tasks.id = agent_audit.task_id) WHERE operation_id IS NULL")
            db.execSQL("UPDATE agent_audit SET operation_id = $uuidExpression WHERE operation_id IS NULL")
            db.execSQL("UPDATE agent_audit SET event_id = $uuidExpression WHERE event_id IS NULL")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_development_tasks_operation_id ON development_tasks(operation_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_agent_audit_operation_id ON agent_audit(operation_id)")
        }
    }

    internal val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE log_events ADD COLUMN parent_operation_id TEXT")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_log_events_parent_operation_id ON log_events(parent_operation_id)")
        }
    }

    /**
     * v6 adds only indexes for existing DAO access patterns. It performs no
     * table rebuilds, column changes, row updates, or deletes.
     */
    internal val MIGRATION_5_6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS index_models_provider_id ON models(provider_id)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_requests_conversation_id_created_at ON requests(conversation_id, created_at)")
            db.execSQL("CREATE INDEX IF NOT EXISTS index_chat_attachments_conversation_id_added_at ON chat_attachments(conversation_id, added_at)")
        }
    }

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "h-orchestra.db")
            .enableMultiInstanceInvalidation()
            .addMigrations(
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6
            )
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
    @Provides fun provideLogEventDao(db: AppDatabase): LogEventDao = db.logEventDao()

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

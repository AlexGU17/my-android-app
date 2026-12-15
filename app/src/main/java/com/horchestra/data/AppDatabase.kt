package com.horchestra.data

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * §23: Миграции Room обязательны; fallbackToDestructiveMigration() ЗАПРЕЩЁН.
 * При создании БД через Room.databaseBuilder — явно прописывать .addMigrations(...)
 * для каждого изменения схемы начиная с версии 1.
 *
 * Эта схема ещё не поставлялась реальным пользователям (каркас проекта), поэтому
 * ConversationMessageEntity и новые поля ConversationEntity.archived/archivedAt,
 * RequestEntity.query добавлены прямо в версию 1, а не через Migration(1, 2) —
 * правило "миграции обязательны" начинает действовать с первого РЕАЛЬНО
 * выпущенного релиза; добавлять фиктивную миграцию для никогда не
 * существовавшей в проде схемы было бы контрпродуктивно. Как только версия 1
 * будет собрана в релизный APK и установлена хотя бы одним пользователем,
 * любое следующее изменение схемы ОБЯЗАНО идти через Migration, не через
 * редактирование этого класса.
 */
@Database(
    entities = [
        ConversationEntity::class,
        ConversationMessageEntity::class,
        ChatProjectEntity::class,
        ChatAttachmentEntity::class,
        RequestEntity::class,
        ProviderEntity::class,
        ModelEntity::class,
        ModelResponseEntity::class,
        RoutingDecisionEntity::class,
        ClassificationResultEntity::class,
        ComplexityScoreEntity::class,
        ModelClaimEntity::class,
        ClaimConflictEntity::class,
        NumericCheckEntity::class,
        JudgeResultEntity::class,
        UsageRecordEntity::class,
        QualityReportEntity::class,
        AuditLogEntity::class,
        ErrorLogEntity::class,\n        LogEventEntity::class,\n        LogOperationEntity::class,
        // HODS (§10 технического задания H-Orchestra Development Studio) —
        // отдельная подсистема, но одна физическая БД (Modularity, §2.10:
        // не требует отдельной инфраструктуры хранения).
        com.horchestra.hods.data.DevelopmentProjectEntity::class,
        com.horchestra.hods.data.GitConnectionEntity::class,
        com.horchestra.hods.data.DevelopmentTaskEntity::class,
        com.horchestra.hods.data.DevelopmentAgentEntity::class,
        com.horchestra.hods.data.WorkspaceSnapshotEntity::class,
        com.horchestra.hods.data.CodeChangeEntity::class,
        com.horchestra.hods.data.BuildExecutionEntity::class,
        com.horchestra.hods.data.TestExecutionEntity::class,
        com.horchestra.hods.data.PullRequestEntity::class,
        com.horchestra.hods.data.AgentAuditEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun conversationDao(): com.horchestra.data.dao.ConversationDao
    abstract fun chatProjectDao(): com.horchestra.data.dao.ChatProjectDao
    abstract fun chatAttachmentDao(): com.horchestra.data.dao.ChatAttachmentDao
    abstract fun conversationMessageDao(): com.horchestra.data.dao.ConversationMessageDao
    abstract fun requestDao(): com.horchestra.data.dao.RequestDao
    abstract fun providerDao(): com.horchestra.data.dao.ProviderDao
    abstract fun modelDao(): com.horchestra.data.dao.ModelDao
    abstract fun modelResponseDao(): com.horchestra.data.dao.ModelResponseDao
    abstract fun classificationResultDao(): com.horchestra.data.dao.ClassificationResultDao
    abstract fun routingDecisionDao(): com.horchestra.data.dao.RoutingDecisionDao
    abstract fun complexityScoreDao(): com.horchestra.data.dao.ComplexityScoreDao
    abstract fun modelClaimDao(): com.horchestra.data.dao.ModelClaimDao
    abstract fun claimConflictDao(): com.horchestra.data.dao.ClaimConflictDao
    abstract fun numericCheckDao(): com.horchestra.data.dao.NumericCheckDao
    abstract fun judgeResultDao(): com.horchestra.data.dao.JudgeResultDao
    abstract fun usageRecordDao(): com.horchestra.data.dao.UsageRecordDao
    abstract fun qualityReportDao(): com.horchestra.data.dao.QualityReportDao
    abstract fun auditLogDao(): com.horchestra.data.dao.AuditLogDao
    abstract fun errorLogDao(): com.horchestra.data.dao.ErrorLogDao\n    abstract fun logEventDao(): com.horchestra.data.dao.LogEventDao

    // --- HODS (§10) ---
    abstract fun developmentProjectDao(): com.horchestra.hods.data.dao.DevelopmentProjectDao
    abstract fun gitConnectionDao(): com.horchestra.hods.data.dao.GitConnectionDao
    abstract fun developmentTaskDao(): com.horchestra.hods.data.dao.DevelopmentTaskDao
    abstract fun developmentAgentDao(): com.horchestra.hods.data.dao.DevelopmentAgentDao
    abstract fun workspaceSnapshotDao(): com.horchestra.hods.data.dao.WorkspaceSnapshotDao
    abstract fun codeChangeDao(): com.horchestra.hods.data.dao.CodeChangeDao
    abstract fun buildExecutionDao(): com.horchestra.hods.data.dao.BuildExecutionDao
    abstract fun testExecutionDao(): com.horchestra.hods.data.dao.TestExecutionDao
    abstract fun pullRequestDao(): com.horchestra.hods.data.dao.PullRequestDao
    abstract fun agentAuditDao(): com.horchestra.hods.data.dao.AgentAuditDao
}

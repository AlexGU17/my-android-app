package com.horchestra.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.horchestra.di.DatabaseModule
import com.horchestra.hods.data.AgentAuditEntity
import com.horchestra.hods.data.DevelopmentTaskEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Synthetic legacy migration-chain regression test. The repository archive does not
 * contain an exported historical Room v1 schema or a v1 database fixture, so this
 * test deliberately does NOT claim to represent a production v1 database. It
 * starts from a Room v5 database and rewinds the migration-managed tables to the
 * v1 shapes declared by the current migration contract. Replace this fixture with
 * the original released v1 schema/database as soon as that artifact is available.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LoggingRoomMigrationTest {
    private lateinit var context: Context
    private val databaseName = "logging-migration-test.db"
    private lateinit var database: AppDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(databaseName)

        val original = openDatabase()
        runBlocking {
            // Provider metadata and model rows must remain intact through every
            // schema migration; credentials intentionally live outside Room.
            original.providerDao().upsert(
                ProviderEntity(
                    providerId = "deepseek",
                    displayName = "DeepSeek",
                    endpoint = "https://api.deepseek.com",
                    authType = "API_KEY",
                    connectionState = "CONNECTED",
                    metadataJson = """{"type":"DEEPSEEK"}"""
                )
            )
            original.modelDao().upsertAll(
                listOf(ModelEntity("deepseek:deepseek-chat", "deepseek", "deepseek-chat", "DeepSeek Chat"))
            )
            original.conversationDao().insert(
                ConversationEntity(
                    id = "legacy-chat",
                    createdAt = 10L,
                    title = "Legacy conversation",
                    archived = false,
                    archivedAt = null,
                    isPinned = true,
                    projectId = "legacy-project"
                )
            )
            original.errorLogDao().insert(
                ErrorLogEntity(
                    id = "legacy-error",
                    timestamp = 20L,
                    level = "ERROR",
                    errorCode = "UNKNOWN_ERROR",
                    component = "MigrationTest",
                    providerId = null,
                    modelId = null,
                    requestId = null,
                    message = "legacy error row",
                    exceptionClass = null,
                    exceptionMessage = null,
                    stackSummary = null,
                    appVersion = "1.0",
                    relatedToUserOperation = true
                )
            )
            original.developmentTaskDao().upsert(
                DevelopmentTaskEntity(
                    id = "legacy-task",
                    projectId = "legacy-project",
                    parentTaskId = null,
                    title = "Legacy task",
                    description = "Must survive migration",
                    status = "PENDING",
                    priority = 1,
                    assignedAgentId = null,
                    executionMode = "SEQUENTIAL",
                    createdAt = 30L,
                    updatedAt = 30L,
                    operationId = null
                )
            )
            original.agentAuditDao().insert(
                AgentAuditEntity(
                    id = "legacy-audit",
                    taskId = "legacy-task",
                    agentId = null,
                    operation = "legacy.authorization",
                    parametersSummary = null,
                    authorizationDecision = "ALLOWED",
                    executionResult = "legacy decision",
                    timestamp = 40L
                )
            )
        }
        original.close()

        rewindToVersionOneSchema()
        database = Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .addMigrations(
                DatabaseModule.MIGRATION_1_2,
                DatabaseModule.MIGRATION_2_3,
                DatabaseModule.MIGRATION_3_4,
                DatabaseModule.MIGRATION_4_5,
                DatabaseModule.MIGRATION_5_6
            )
            .allowMainThreadQueries()
            .build()
        // Force opening now: Room executes the migration chain and validates the v5 schema.
        database.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        if (::database.isInitialized && database.isOpen) database.close()
        context.deleteDatabase(databaseName)
    }

    private fun openDatabase(): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, databaseName)
            .allowMainThreadQueries()
            .build()

    /**
     * Reconstructs the v1 forms of the tables changed by the migration chain.
     * All unrelated v1 tables are retained from the genuine Room-created schema.
     */
    private fun rewindToVersionOneSchema() {
        val file: File = context.getDatabasePath(databaseName)
        val sqlite = SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE
        )
        try {
            sqlite.beginTransaction()
            try {
                sqlite.execSQL("DROP TABLE IF EXISTS log_events")
                sqlite.execSQL("DROP TABLE IF EXISTS log_operations")
                sqlite.execSQL("DROP TABLE IF EXISTS chat_projects")
                sqlite.execSQL("DROP TABLE IF EXISTS chat_attachments")

                sqlite.execSQL(
                    """CREATE TABLE conversations_v1 (
                        id TEXT NOT NULL PRIMARY KEY,
                        created_at INTEGER NOT NULL,
                        title TEXT,
                        archived INTEGER NOT NULL DEFAULT 0,
                        archived_at INTEGER
                    )"""
                )
                sqlite.execSQL(
                    """INSERT INTO conversations_v1
                        (id, created_at, title, archived, archived_at)
                        SELECT id, created_at, title, archived, archived_at FROM conversations"""
                )
                sqlite.execSQL("DROP TABLE conversations")
                sqlite.execSQL("ALTER TABLE conversations_v1 RENAME TO conversations")

                sqlite.execSQL(
                    """CREATE TABLE development_tasks_v1 (
                        id TEXT NOT NULL PRIMARY KEY,
                        project_id TEXT NOT NULL,
                        parent_task_id TEXT,
                        title TEXT NOT NULL,
                        description TEXT NOT NULL,
                        status TEXT NOT NULL,
                        priority INTEGER NOT NULL,
                        assigned_agent_id TEXT,
                        execution_mode TEXT NOT NULL,
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )"""
                )
                sqlite.execSQL(
                    """INSERT INTO development_tasks_v1
                        (id, project_id, parent_task_id, title, description, status, priority,
                         assigned_agent_id, execution_mode, created_at, updated_at)
                        SELECT id, project_id, parent_task_id, title, description, status, priority,
                               assigned_agent_id, execution_mode, created_at, updated_at
                        FROM development_tasks"""
                )
                sqlite.execSQL("DROP TABLE development_tasks")
                sqlite.execSQL("ALTER TABLE development_tasks_v1 RENAME TO development_tasks")
                sqlite.execSQL("CREATE INDEX index_development_tasks_project_id ON development_tasks(project_id)")
                sqlite.execSQL("CREATE INDEX index_development_tasks_parent_task_id ON development_tasks(parent_task_id)")

                sqlite.execSQL(
                    """CREATE TABLE agent_audit_v1 (
                        id TEXT NOT NULL PRIMARY KEY,
                        task_id TEXT,
                        agent_id TEXT,
                        operation TEXT NOT NULL,
                        parameters_summary TEXT,
                        authorization_decision TEXT NOT NULL,
                        execution_result TEXT,
                        timestamp INTEGER NOT NULL
                    )"""
                )
                sqlite.execSQL(
                    """INSERT INTO agent_audit_v1
                        (id, task_id, agent_id, operation, parameters_summary,
                         authorization_decision, execution_result, timestamp)
                        SELECT id, task_id, agent_id, operation, parameters_summary,
                               authorization_decision, execution_result, timestamp
                        FROM agent_audit"""
                )
                sqlite.execSQL("DROP TABLE agent_audit")
                sqlite.execSQL("ALTER TABLE agent_audit_v1 RENAME TO agent_audit")
                sqlite.execSQL("CREATE INDEX index_agent_audit_task_id ON agent_audit(task_id)")
                sqlite.execSQL("CREATE INDEX index_agent_audit_timestamp ON agent_audit(timestamp)")

                sqlite.execSQL("PRAGMA user_version = 1")
                sqlite.setTransactionSuccessful()
            } finally {
                sqlite.endTransaction()
            }
        } finally {
            sqlite.close()
        }
    }

    @Test
    fun syntheticVersionOneToSixMigrationPreservesRowsAndValidatesRoomSchema() = runBlocking {
        assertEquals(6, database.openHelper.writableDatabase.version)

        assertEquals("Legacy conversation", database.conversationDao().getById("legacy-chat")?.title)
        assertEquals("DeepSeek", database.providerDao().getById("deepseek")?.displayName)
        assertEquals(
            listOf("deepseek-chat"),
            database.modelDao().getForProvider("deepseek").map { it.modelId }
        )
        assertEquals(1, database.errorLogDao().countTotal())
        assertEquals("legacy error row", database.errorLogDao()
            .getFiltered(0L, Long.MAX_VALUE, listOf("ERROR"), null, null).single().message)

        val task = database.developmentTaskDao().getById("legacy-task")
        assertNotNull(task)
        assertEquals("Must survive migration", task?.description)
        assertNotNull(task?.operationId)

        val audit = database.agentAuditDao().getForTask("legacy-task").single()
        assertEquals("ALLOWED", audit.authorizationDecision)
        assertNotNull(audit.operationId)
        assertEquals(task?.operationId, audit.operationId)
        assertNotNull(audit.eventId)

        val sqlite = database.openHelper.writableDatabase
        assertTrue(tableExists(sqlite, "log_events"))
        assertTrue(tableExists(sqlite, "log_operations"))
        assertTrue(tableExists(sqlite, "chat_projects"))
        assertTrue(tableExists(sqlite, "chat_attachments"))
        assertTrue(columnExists(sqlite, "log_events", "parent_operation_id"))
        assertTrue(columnExists(sqlite, "development_tasks", "operation_id"))
        assertTrue(columnExists(sqlite, "agent_audit", "event_id"))
        assertTrue(tableExists(sqlite, "development_projects"))
        assertTrue(tableExists(sqlite, "git_connections"))
        assertTrue(tableExists(sqlite, "development_agents"))
        assertTrue(tableExists(sqlite, "workspace_snapshots"))
        assertTrue(tableExists(sqlite, "code_changes"))
        assertTrue(tableExists(sqlite, "build_executions"))
        assertTrue(tableExists(sqlite, "test_executions"))
        assertTrue(tableExists(sqlite, "pull_requests"))
        sqlite.query("PRAGMA integrity_check").use { cursor ->
            assertTrue("SQLite integrity_check must return a row", cursor.moveToFirst())
            assertEquals("ok", cursor.getString(0))
        }
    }

    private fun tableExists(db: androidx.sqlite.db.SupportSQLiteDatabase, name: String): Boolean =
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name))
            .use { it.moveToFirst() }

    private fun columnExists(
        db: androidx.sqlite.db.SupportSQLiteDatabase,
        table: String,
        column: String
    ): Boolean = db.query("PRAGMA table_info($table)").use { cursor ->
        val index = cursor.getColumnIndex("name")
        while (cursor.moveToNext()) if (cursor.getString(index) == column) return@use true
        false
    }
}

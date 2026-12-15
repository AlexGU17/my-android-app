package com.horchestra.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.horchestra.di.DatabaseModule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LoggingRoomMigrationTest {
    private lateinit var helper: SupportSQLiteOpenHelper
    private lateinit var database: SupportSQLiteDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("logging-migration-test.db")
        val factory = FrameworkSQLiteOpenHelperFactory()
        val legacyConfiguration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("logging-migration-test.db")
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("""CREATE TABLE development_tasks (
                        id TEXT NOT NULL PRIMARY KEY, project_id TEXT NOT NULL, parent_task_id TEXT,
                        title TEXT NOT NULL, description TEXT NOT NULL, status TEXT NOT NULL,
                        priority INTEGER NOT NULL, assigned_agent_id TEXT, execution_mode TEXT NOT NULL,
                        created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
                    )""")
                    db.execSQL("""CREATE TABLE agent_audit (
                        id TEXT NOT NULL PRIMARY KEY, task_id TEXT, agent_id TEXT, operation TEXT NOT NULL,
                        parameters_summary TEXT, authorization_decision TEXT NOT NULL,
                        execution_result TEXT, timestamp INTEGER NOT NULL
                    )""")
                    db.execSQL("CREATE TABLE error_logs (id TEXT NOT NULL PRIMARY KEY, message TEXT NOT NULL)")
                    db.execSQL("INSERT INTO error_logs VALUES ('legacy-error-1','legacy error')")
                    db.execSQL("INSERT INTO development_tasks VALUES ('task-1','project-1',NULL,'t','d','PENDING',1,NULL,'SEQUENTIAL',10,10)")
                    db.execSQL("INSERT INTO agent_audit VALUES ('audit-1','task-1',NULL,'authorize',NULL,'ALLOWED',NULL,10)")
                }

            }).build()
        val legacyHelper = factory.create(legacyConfiguration)
        legacyHelper.writableDatabase
        legacyHelper.close()

        val upgradedConfiguration = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name("logging-migration-test.db")
            .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                override fun onCreate(db: SupportSQLiteDatabase) = Unit
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    if (oldVersion < 3) DatabaseModule.MIGRATION_2_3.migrate(db)
                    if (oldVersion < 4) DatabaseModule.MIGRATION_3_4.migrate(db)
                    if (oldVersion < 5) DatabaseModule.MIGRATION_4_5.migrate(db)
                }
            }).build()
        helper = factory.create(upgradedConfiguration)
        database = helper.writableDatabase
    }

    @After
    fun tearDown() {
        helper.close()
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase("logging-migration-test.db")
    }

    @Test
    fun migrationAddsCanonicalTablesAndPreservesLegacyAuditRows() {
        assertTrue(tableExists("log_events"))
        assertTrue(tableExists("log_operations"))
        assertTrue(tableExists("error_logs"))
        assertEquals(1L, scalar("SELECT COUNT(*) FROM error_logs"))
        assertEquals(1L, scalar("SELECT COUNT(*) FROM development_tasks"))
        assertEquals(1L, scalar("SELECT COUNT(*) FROM agent_audit"))
        assertEquals("legacy error", stringValue("SELECT message FROM error_logs"))
        assertEquals("ALLOWED", stringValue("SELECT authorization_decision FROM agent_audit"))
        assertTrue(columnExists("development_tasks", "operation_id"))
        assertTrue(columnExists("agent_audit", "operation_id"))
        assertTrue(columnExists("agent_audit", "event_id"))
        assertTrue(columnExists("log_events", "parent_operation_id"))
    }

    private fun tableExists(name: String): Boolean =
        database.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }

    private fun columnExists(table: String, column: String): Boolean =
        database.query("PRAGMA table_info($table)").use { cursor ->
            val index = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) if (cursor.getString(index) == column) return@use true
            false
        }

    private fun scalar(sql: String): Long =
        database.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L }

    private fun stringValue(sql: String): String? =
        database.query(sql).use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
}

package com.horchestra.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.horchestra.di.DatabaseModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Starts from the checked-in, compiler-generated Room v5 schema snapshot.
 * This is a real v5 schema fixture, not a reconstructed or synthetic v1 schema.
 */
@RunWith(AndroidJUnit4::class)
class RoomV5ToV6MigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val helper = MigrationTestHelper(
        instrumentation,
        AppDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    @Test
    fun migrationFromGeneratedV5SchemaPreservesRowsAndCreatesIndexes() {
        val name = "room-v5-to-v6-migration.db"
        context.deleteDatabase(name)

        val v5 = helper.createDatabase(name, 5)
        val expectedTableCounts = seedOneRowPerTable(v5)
        v5.apply {
            execSQL(
                """INSERT INTO providers
                    (provider_id, display_name, endpoint, auth_type, connection_state, metadata_json)
                    VALUES ('deepseek', 'DeepSeek', 'https://api.deepseek.com', 'API_KEY', 'CONNECTED', '{"tier":"saved"}')"""
            )
            execSQL(
                """INSERT INTO models (model_key, provider_id, model_id, display_name)
                    VALUES ('deepseek:deepseek-chat', 'deepseek', 'deepseek-chat', 'DeepSeek Chat')"""
            )
            execSQL(
                """INSERT INTO conversations
                    (id, created_at, title, archived, archived_at, is_pinned, project_id)
                    VALUES ('chat-1', 100, 'Persisted chat', 0, NULL, 1, 'project-1')"""
            )
            execSQL(
                """INSERT INTO requests (id, conversation_id, created_at, query)
                    VALUES ('request-1', 'chat-1', 110, 'preserve this request')"""
            )
            execSQL(
                """INSERT INTO chat_attachments
                    (id, conversation_id, display_name, mime_type, stored_path, size_bytes, extracted_text, added_at)
                    VALUES ('attachment-1', 'chat-1', 'notes.txt', 'text/plain', 'attachments/notes.txt', 12, 'preserve extracted text', 120)"""
            )
            close()
        }
        val expectedCountsAfterSeed = expectedTableCounts.mapValues { (table, count) ->
            count + if (table in setOf("providers", "models", "conversations", "requests", "chat_attachments")) 1L else 0L
        }

        val migrated = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(DatabaseModule.MIGRATION_5_6)
            .allowMainThreadQueries()
            .build()

        try {
            val db = migrated.openHelper.writableDatabase
            assertEquals(6, db.version)

            assertEquals("DeepSeek", scalarString(db, "SELECT display_name FROM providers WHERE provider_id = 'deepseek'"))
            assertEquals("deepseek-chat", scalarString(db, "SELECT model_id FROM models WHERE model_key = 'deepseek:deepseek-chat'"))
            assertEquals("Persisted chat", scalarString(db, "SELECT title FROM conversations WHERE id = 'chat-1'"))
            assertEquals("preserve this request", scalarString(db, "SELECT query FROM requests WHERE id = 'request-1'"))
            assertEquals("preserve extracted text", scalarString(db, "SELECT extracted_text FROM chat_attachments WHERE id = 'attachment-1'"))

            assertEquals(expectedCountsAfterSeed, tableRowCounts(db))
            assertTrue(indexExists(db, "models", "index_models_provider_id"))
            assertTrue(indexExists(db, "requests", "index_requests_conversation_id_created_at"))
            assertTrue(indexExists(db, "chat_attachments", "index_chat_attachments_conversation_id_added_at"))
            assertIntegrityOk(db)
        } finally {
            migrated.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun freshDatabaseIsCreatedDirectlyAtVersionSixWithExpectedIndexes() {
        val name = "room-v6-fresh.db"
        context.deleteDatabase(name)
        val fresh = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .allowMainThreadQueries()
            .build()

        try {
            val db = fresh.openHelper.writableDatabase
            assertEquals(6, db.version)
            assertTrue(indexExists(db, "models", "index_models_provider_id"))
            assertTrue(indexExists(db, "requests", "index_requests_conversation_id_created_at"))
            assertTrue(indexExists(db, "chat_attachments", "index_chat_attachments_conversation_id_added_at"))
            assertIntegrityOk(db)
        } finally {
            fresh.close()
            context.deleteDatabase(name)
        }
    }

    /**
     * Seed one valid-shape row in every table present in the generated v5 schema.
     * This makes the migration preservation assertion cover all 31 application
     * tables, not just the provider/chat tables with explicit value assertions.
     */
    private fun seedOneRowPerTable(db: SupportSQLiteDatabase): Map<String, Long> {
        val tables = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table', 'android_metadata')"
        ).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }

        for (table in tables) {
            val values = ContentValues()
            db.query("PRAGMA table_info(`$table`)").use { columns ->
                val nameIndex = columns.getColumnIndexOrThrow("name")
                val typeIndex = columns.getColumnIndexOrThrow("type")
                val notNullIndex = columns.getColumnIndexOrThrow("notnull")
                val defaultIndex = columns.getColumnIndexOrThrow("dflt_value")
                val primaryKeyIndex = columns.getColumnIndexOrThrow("pk")
                while (columns.moveToNext()) {
                    val column = columns.getString(nameIndex)
                    val type = columns.getString(typeIndex).uppercase()
                    val required = columns.getInt(notNullIndex) == 1
                    val hasDefault = !columns.isNull(defaultIndex)
                    val isPrimaryKey = columns.getInt(primaryKeyIndex) > 0
                    if (!required && !isPrimaryKey) continue
                    if (hasDefault && !isPrimaryKey) continue

                    val value = if (isPrimaryKey) "migration-row-$table-$column" else "migration-$table-$column"
                    when {
                        type.contains("INT") -> values.put(column, 1L)
                        type.contains("REAL") || type.contains("FLOA") || type.contains("DOUB") ->
                            values.put(column, 1.25)
                        type.contains("BLOB") -> values.put(column, byteArrayOf(1))
                        else -> values.put(column, value)
                    }
                }
            }
            val rowId = db.insert(table, SQLiteDatabase.CONFLICT_REPLACE, values)
            assertTrue("Could not seed preservation row for $table", rowId != -1L)
        }
        return tableRowCounts(db)
    }

    private fun tableRowCounts(db: SupportSQLiteDatabase): Map<String, Long> {
        val tables = mutableListOf<String>()
        db.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' " +
                "AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table', 'android_metadata')"
        ).use { cursor ->
            while (cursor.moveToNext()) tables += cursor.getString(0)
        }
        return tables.associateWith { table ->
            db.query("SELECT COUNT(*) FROM `$table`").use { cursor ->
                assertTrue("COUNT query returned no row for $table", cursor.moveToFirst())
                cursor.getLong(0)
            }
        }
    }

    private fun scalarString(db: SupportSQLiteDatabase, sql: String): String =
        db.query(sql).use { cursor ->
            assertTrue("Expected a row for query: $sql", cursor.moveToFirst())
            cursor.getString(0)
        }

    private fun indexExists(db: SupportSQLiteDatabase, table: String, expected: String): Boolean =
        db.query("PRAGMA index_list('$table')").use { cursor ->
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameColumn) == expected) return@use true
            }
            false
        }

    private fun assertIntegrityOk(db: SupportSQLiteDatabase) {
        db.query("PRAGMA integrity_check").use { cursor ->
            assertTrue("integrity_check must return a row", cursor.moveToFirst())
            assertEquals("ok", cursor.getString(0))
        }
    }
}

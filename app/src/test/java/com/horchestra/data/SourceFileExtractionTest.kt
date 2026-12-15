package com.horchestra.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class SourceFileExtractionTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun extractsAllSupportedSourceAndConfigurationExtensions() {
        val extensions = listOf(
            "html", "htm", "css", "js", "jsx", "ts", "tsx",
            "c", "cpp", "h", "cs", "java", "py", "rb", "go", "rs", "swift", "kt",
            "sh", "bash", "bat", "ps1", "sql", "pgsql",
            "json", "xml", "yaml", "yml", "ini", "conf", "toml", "properties",
            "md", "tex", "diff", "patch", "vhd", "v"
        )
        val expected = "  // keep indentation\n\tval answer = 42\n"

        extensions.forEach { extension ->
            val file = File.createTempFile("source-file-", ".$extension")
            try {
                file.writeText(expected, Charsets.UTF_8)
                assertEquals("Failed for .$extension", expected,
                    DocumentTextExtractor.extract(context, file, null))
            } finally {
                file.delete()
            }
        }
    }

    @Test
    fun stripsUtf8BomButPreservesSourceFormatting() {
        val file = File.createTempFile("source-bom-", ".kt")
        try {
            file.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                "fun main() {\n    println(\"ok\")\n}".toByteArray(Charsets.UTF_8))
            assertEquals("fun main() {\n    println(\"ok\")\n}",
                DocumentTextExtractor.extract(context, file, "text/plain"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun extractsSqliteSchemaAndRowsReadOnly() {
        val file = File.createTempFile("database-", ".sqlite")
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { database ->
                database.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY, body TEXT)")
                database.execSQL("INSERT INTO notes(body) VALUES ('hello database')")
            }
            val extracted = DocumentTextExtractor.extract(context, file, "application/vnd.sqlite3")
            org.junit.Assert.assertTrue(extracted.orEmpty().contains("CREATE TABLE notes"))
            org.junit.Assert.assertTrue(extracted.orEmpty().contains("hello database"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun doesNotTreatSqliteDatabaseAsPlainTextEvenWithTextMimeType() {
        val file = File.createTempFile("database-", ".sqlite")
        try {
            file.writeBytes(byteArrayOf(0, 1, 2, 3, 4))
            assertNull(DocumentTextExtractor.extract(context, file, "text/plain"))
        } finally {
            file.delete()
        }
    }
}

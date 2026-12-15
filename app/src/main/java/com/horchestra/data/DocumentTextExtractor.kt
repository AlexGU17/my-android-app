package com.horchestra.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.BitmapFactory
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/**
 * Local document extraction. Text layers are preferred; scanned PDFs and raster
 * images fall back to on-device Russian Tesseract OCR. No document bytes are
 * uploaded to an OCR service.
 */
object DocumentTextExtractor {
    private const val MAX_TEXT_CHARS = 200_000
    private const val MAX_OCR_PDF_PAGES = 50

    // Source code, scripts, database query files and text-based configuration formats.
    // SQLite databases are handled separately through a read-only schema and row extractor.
    private val SOURCE_TEXT_EXTENSIONS = setOf(
        "html", "htm", "css", "js", "jsx", "ts", "tsx",
        "c", "cpp", "h", "cs", "java", "py", "rb", "go", "rs", "swift", "kt",
        "sh", "bash", "bat", "ps1", "sql", "pgsql",
        "json", "xml", "yaml", "yml", "ini", "conf", "toml", "properties",
        "md", "tex", "diff", "patch", "vhd", "v"
    )

    fun extract(context: Context, file: File, mimeType: String?): String? {
        val ext = file.extension.lowercase()
        return when {
            ext == "pdf" || mimeType == "application/pdf" -> extractPdf(context, file)
            ext in setOf("jpg", "jpeg", "png", "bmp") || mimeType?.startsWith("image/") == true ->
                extractImage(context, file)
            ext == "docx" -> extractDocx(file)
            ext == "xlsx" -> extractXlsx(file)
            ext == "sqlite" -> extractSqlite(file)
            ext == "db" -> null
            ext in setOf("txt", "csv", "log") || ext in SOURCE_TEXT_EXTENSIONS ||
                mimeType?.startsWith("text/") == true -> readTextFile(file)
            else -> null
        }
    }

    /** Read a SQLite database in read-only mode and expose bounded schema/data context. */
    private fun extractSqlite(file: File): String? {
        return try {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { database ->
            val tables = database.rawQuery(
                "SELECT name, sql FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
                null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
                }
            }
            if (tables.isEmpty()) return@use null
            buildString {
                tables.forEach { (tableName, createSql) ->
                    if (length >= MAX_TEXT_CHARS) return@forEach
                    append("Таблица: ").append(tableName).append('\n')
                    if (!createSql.isNullOrBlank()) append(createSql).append('\n')
                    val safeName = tableName.replace("\"", "\"\"")
                    database.rawQuery("SELECT * FROM \"$safeName\" LIMIT 100", null).use { cursor ->
                        val columns = cursor.columnNames
                        append(columns.joinToString(" | ")).append('\n')
                        var rowCount = 0
                        while (cursor.moveToNext() && rowCount < 100 && length < MAX_TEXT_CHARS) {
                            append(columns.indices.joinToString(" | ") { index ->
                                if (cursor.isNull(index)) "NULL" else cursor.getString(index).orEmpty().take(2000)
                            }).append('\n')
                            rowCount++
                        }
                    }
                    append('\n')
                }
            }.take(MAX_TEXT_CHARS).trim().takeIf(String::isNotBlank)
            }
        } catch (_: SQLiteException) {
            // A .sqlite extension does not guarantee a valid SQLite database.
            // Reject corrupt or unrelated files without failing attachment parsing.
            null
        }
    }

    /** Read source/configuration files as text without normalizing indentation or line endings. */
    private fun readTextFile(file: File): String =
        file.readText(Charsets.UTF_8).removePrefix("\uFEFF").take(MAX_TEXT_CHARS)

    private fun extractPdf(context: Context, file: File): String? {
        PDFBoxResourceLoader.init(context)
        PDDocument.load(file).use { document ->
            val textLayer = PDFTextStripper().getText(document).trim()
            if (textLayer.isNotBlank()) return textLayer.take(MAX_TEXT_CHARS)

            if (document.numberOfPages == 0) return null
            val renderer = PDFRenderer(document)
            return LocalOcrEngine.withRussianEngine(context) { api ->
                buildString {
                    val pages = minOf(document.numberOfPages, MAX_OCR_PDF_PAGES)
                    for (page in 0 until pages) {
                        val bitmap = renderer.renderImageWithDPI(page, 200f)
                        try {
                            api.setImage(bitmap)
                            val pageText = api.getUTF8Text()?.trim().orEmpty()
                            if (pageText.isNotBlank()) {
                                if (isNotEmpty()) append("\n\n")
                                append("[Страница ${page + 1}]\n")
                                append(pageText)
                            }
                        } finally {
                            bitmap.recycle()
                        }
                        if (length >= MAX_TEXT_CHARS) break
                    }
                }.take(MAX_TEXT_CHARS).trim().takeIf(String::isNotBlank)
            }
        }
    }

    private fun extractImage(context: Context, file: File): String? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        val maxDimension = maxOf(options.outWidth, options.outHeight)
        val sample = when {
            maxDimension > 7000 -> 4
            maxDimension > 3500 -> 2
            else -> 1
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }) ?: return null
        return try {
            LocalOcrEngine.recognize(context, bitmap)?.take(MAX_TEXT_CHARS)
        } finally {
            bitmap.recycle()
        }
    }

    private fun extractDocx(file: File): String? {
        val xml = unzipEntry(file, "word/document.xml") ?: return null
        val parser = Xml.newPullParser()
        parser.setInput(xml.reader())
        val out = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "t") out.append(parser.nextText())
            else if (event == XmlPullParser.END_TAG && parser.name == "p") out.append('\n')
            event = parser.next()
        }
        return out.toString().trim().takeIf(String::isNotBlank)
    }

    private fun extractXlsx(file: File): String? {
        val sharedXml = unzipEntry(file, "xl/sharedStrings.xml")
        val shared = mutableListOf<String>()
        if (sharedXml != null) {
            val p = Xml.newPullParser()
            p.setInput(sharedXml.reader())
            val value = StringBuilder()
            var event = p.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && p.name == "si") value.clear()
                if (event == XmlPullParser.START_TAG && p.name == "t") value.append(p.nextText())
                if (event == XmlPullParser.END_TAG && p.name == "si") shared += value.toString()
                event = p.next()
            }
        }
        val sheet = unzipEntry(file, "xl/worksheets/sheet1.xml") ?: return null
        val p = Xml.newPullParser()
        p.setInput(sheet.reader())
        val out = StringBuilder()
        var cellType = ""
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && p.name == "c") cellType = p.getAttributeValue(null, "t") ?: ""
            if (event == XmlPullParser.START_TAG && p.name == "v") {
                val v = p.nextText()
                out.append(if (cellType == "s") shared.getOrNull(v.toIntOrNull() ?: -1) ?: v else v).append('\t')
            }
            if (event == XmlPullParser.END_TAG && p.name == "row") out.append('\n')
            event = p.next()
        }
        return out.toString().trim().takeIf(String::isNotBlank)
    }

    private fun unzipEntry(file: File, name: String): String? {
        ZipInputStream(FileInputStream(file)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == name) return zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return null
    }
}

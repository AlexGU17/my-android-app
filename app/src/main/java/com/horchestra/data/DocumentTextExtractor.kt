package com.horchestra.data

import android.content.Context
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/** Local text extraction for PDF text layers, DOCX, XLSX and plain text.
 * Image/scanned-document OCR is intentionally reported as unavailable until
 * a Russian-capable OCR model is bundled and verified. */
object DocumentTextExtractor {
    fun extract(context: Context, file: File, mimeType: String?): String? {
        val ext = file.extension.lowercase()
        return when {
            ext == "pdf" || mimeType == "application/pdf" -> {
                PDFBoxResourceLoader.init(context)
                PDDocument.load(file).use { PDFTextStripper().getText(it) }.trim().takeIf(String::isNotBlank)
            }
            ext == "docx" -> extractDocx(file)
            ext == "xlsx" -> extractXlsx(file)
            ext in setOf("txt", "md", "csv", "log", "json", "xml") ||
                mimeType?.startsWith("text/") == true -> file.readText(Charsets.UTF_8).take(200_000)
            else -> null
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

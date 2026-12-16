package com.horchestra.export

import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.horchestra.data.ConversationEntity
import com.horchestra.data.ConversationMessageEntity
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Офлайн-экспорт чатов в TXT/DOCX/XLSX/PDF, а также общий ZIP-архив нескольких
 * чатов — функциональность добавлена по явному запросу пользователя (не из
 * исходных 39 разделов ТЗ H-Orchestra 2.0, которые описывают только JSON/TXT
 * экспорт журнала ошибок, §39.6). Всё работает полностью офлайн и без внешних
 * библиотек: DOCX/XLSX собираются вручную как минимальный валидный OOXML через
 * ZipOutputStream, PDF — через нативный android.graphics.pdf.PdfDocument. Ни
 * сетевых вызовов, ни чтения внешних ресурсов. UI сохраняет возвращённые байты
 * через Android Storage Access Framework (SAF) — сам сервис файлов не пишет.
 * Отбор чатов/сообщений применяется ДО вызова сюда — выбранные пользователем
 * сообщения не теряются, а неотмеченные просто не попадают в аргументы.
 */
object ChatExportService {
    enum class Format(val extension: String, val mimeType: String) {
        TXT("txt", "text/plain"),
        DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
        PDF("pdf", "application/pdf")
    }
    data class ChatData(val chat: ConversationEntity, val messages: List<ConversationMessageEntity>)
    private val date get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private fun stamp(value: Long) = date.format(Date(value))
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
    private fun safeName(value: String) = value.replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").trim('_').ifBlank { "chat" }.take(70)
    private fun title(chat: ConversationEntity) = chat.title?.takeIf { it.isNotBlank() } ?: "Диалог"

    fun txt(chat: ConversationEntity, messages: List<ConversationMessageEntity>): ByteArray =
        txtReport(listOf(ChatData(chat, messages)))

    fun txtReport(chats: List<ChatData>): ByteArray = buildString {
        appendLine("H-Orchestra — экспорт переписки")
        appendLine("Дата экспорта: ${stamp(System.currentTimeMillis())}")
        appendLine("Чатов: ${chats.size}")
        appendLine("Всего сообщений: ${chats.sumOf { it.messages.size }}")
        appendLine("=".repeat(78))
        chats.forEachIndexed { index, item ->
            appendLine()
            appendLine("ЧАТ ${index + 1}: ${title(item.chat)}")
            appendLine("Создан: ${stamp(item.chat.createdAt)} · Сообщений: ${item.messages.size}")
            appendLine("-".repeat(78))
            item.messages.forEach { appendLine("[${stamp(it.createdAt)}] ${it.role.uppercase(Locale.ROOT)}"); appendLine(it.content); appendLine() }
        }
    }.toByteArray(StandardCharsets.UTF_8)

    fun zip(chats: List<Pair<ConversationEntity, List<ConversationMessageEntity>>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, StandardCharsets.UTF_8).use { zip ->
            val manifest = buildString {
                appendLine("H-Orchestra chat archive")
                appendLine("Exported: ${stamp(System.currentTimeMillis())}")
                appendLine("Chats: ${chats.size}")
                chats.forEachIndexed { index, (chat, messages) ->
                    val name = "${index + 1}_${safeName(title(chat))}_${chat.id.take(8)}.txt"
                    appendLine("$name | created=${stamp(chat.createdAt)} | messages=${messages.size}")
                    zip.putNextEntry(ZipEntry(name)); zip.write(txt(chat, messages)); zip.closeEntry()
                }
            }
            zip.putNextEntry(ZipEntry("MANIFEST.txt")); zip.write(manifest.toByteArray(StandardCharsets.UTF_8)); zip.closeEntry()
        }
        return out.toByteArray()
    }

    /** DOCX report template: cover heading, metadata table, per-chat section headings and styled role labels. */
    fun docx(chat: ConversationEntity, messages: List<ConversationMessageEntity>): ByteArray =
        docxReport(listOf(ChatData(chat, messages)))

    fun docxReport(chats: List<ChatData>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, StandardCharsets.UTF_8).use { z ->
            fun entry(name: String, value: String) { z.putNextEntry(ZipEntry(name)); z.write(value.toByteArray(StandardCharsets.UTF_8)); z.closeEntry() }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""")
            entry("word/_rels/document.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
            entry("word/styles.xml", """<?xml version="1.0" encoding="UTF-8"?><w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="Aptos" w:hAnsi="Aptos" w:eastAsia="Aptos" w:cs="Aptos"/><w:sz w:val="22"/></w:rPr></w:rPrDefault><w:pPrDefault><w:pPr><w:spacing w:after="120" w:line="300"/></w:pPr></w:pPrDefault></w:docDefaults><w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:rPr><w:b/><w:sz w:val="36"/><w:color w:val="17365D"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="28"/><w:color w:val="1F4E79"/></w:rPr></w:style><w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="22"/><w:color w:val="4472C4"/></w:rPr></w:style></w:styles>""")
            val body = buildString {
                fun p(text: String, style: String? = null, bold: Boolean = false) {
                    append("<w:p>")
                    if (style != null) append("<w:pPr><w:pStyle w:val=\"$style\"/></w:pPr>")
                    append("<w:r>")
                    if (bold) append("<w:rPr><w:b/></w:rPr>")
                    append("<w:t xml:space=\"preserve\">${esc(text)}</w:t></w:r></w:p>")
                }
                p("H-Orchestra", "Title")
                p("Экспорт переписки и результатов")
                p("Дата формирования: ${stamp(System.currentTimeMillis())}")
                p("Количество чатов: ${chats.size} · Сообщений: ${chats.sumOf { it.messages.size }}")
                chats.forEachIndexed { index, item ->
                    p("${index + 1}. ${title(item.chat)}", "Heading1")
                    p("Создан: ${stamp(item.chat.createdAt)} · Сообщений: ${item.messages.size}")
                    item.messages.forEach { m ->
                        p("${m.role.uppercase(Locale.ROOT)} · ${stamp(m.createdAt)}", "Heading2")
                        m.content.split('\n').forEach { p(it) }
                    }
                }
                append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\"/></w:sectPr>")
            }
            entry("word/document.xml", """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body</w:body></w:document>""")
        }
        return out.toByteArray()
    }

    /** Structured XLSX: Summary + normalized Messages sheets with filterable columns and readable styles. */
    fun xlsx(chat: ConversationEntity, messages: List<ConversationMessageEntity>): ByteArray =
        xlsxReport(listOf(ChatData(chat, messages)))

    fun xlsxReport(chats: List<ChatData>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, StandardCharsets.UTF_8).use { z ->
            fun entry(name: String, value: String) { z.putNextEntry(ZipEntry(name)); z.write(value.toByteArray(StandardCharsets.UTF_8)); z.closeEntry() }
            entry("[Content_Types].xml", """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""")
            entry("_rels/.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
            entry("xl/workbook.xml", """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Summary" sheetId="1" r:id="rId1"/><sheet name="Messages" sheetId="2" r:id="rId2"/></sheets></workbook>""")
            entry("xl/_rels/workbook.xml.rels", """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/><Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""")
            entry("xl/styles.xml", """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Aptos"/></font><font><b/><color rgb="FFFFFFFF"/><sz val="11"/><name val="Aptos"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FF1F4E78"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="2"><xf xfId="0" fontId="0" fillId="0" borderId="0"/><xf xfId="0" fontId="1" fillId="2" borderId="0" applyFont="1" applyFill="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>""")
            fun colName(n: Int): String { var x=n; var s=""; while(x>0){ val r=(x-1)%26; s=('A'.code+r).toChar()+s; x=(x-1)/26 }; return s }
            fun cell(ref: String, value: String, header: Boolean = false): String {
                val safe = esc(value).replace("\u0000", "")
                return "<c r=\"$ref\" t=\"inlineStr\"${if(header) " s=\"1\"" else ""}><is><t xml:space=\"preserve\">$safe</t></is></c>"
            }
            val summaryRows = buildString {
                append("<row r=\"1\">${cell("A1","Чат",true)}${cell("B1","Дата создания",true)}${cell("C1","Сообщений",true)}${cell("D1","ID чата",true)}</row>")
                chats.forEachIndexed { i, item ->
                    val r=i+2
                    append("<row r=\"$r\">${cell("A$r",title(item.chat))}${cell("B$r",stamp(item.chat.createdAt))}${cell("C$r",item.messages.size.toString())}${cell("D$r",item.chat.id)}</row>")
                }
                val r=chats.size+3
                append("<row r=\"$r\">${cell("A$r","ИТОГО",true)}${cell("B$r","")}${cell("C$r",chats.sumOf{it.messages.size}.toString(),true)}${cell("D$r","Чатов: ${chats.size}",true)}</row>")
            }
            val flat = chats.flatMap { item -> item.messages.map { item.chat to it } }
            val messageRows = buildString {
                append("<row r=\"1\">${cell("A1","№",true)}${cell("B1","Чат",true)}${cell("C1","Дата и время",true)}${cell("D1","Роль",true)}${cell("E1","Сообщение",true)}${cell("F1","ID сообщения",true)}</row>")
                flat.forEachIndexed { i, pair ->
                    val r=i+2; val (chat,msg)=pair
                    append("<row r=\"$r\">${cell("A$r",(i+1).toString())}${cell("B$r",title(chat))}${cell("C$r",stamp(msg.createdAt))}${cell("D$r",msg.role)}${cell("E$r",msg.content)}${cell("F$r",msg.id)}</row>")
                }
            }
            entry("xl/worksheets/sheet1.xml", """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols><col min="1" max="1" width="32" customWidth="1"/><col min="2" max="2" width="24" customWidth="1"/><col min="3" max="3" width="22" customWidth="1"/><col min="4" max="4" width="38" customWidth="1"/></cols><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><sheetData>$summaryRows</sheetData><autoFilter ref="A1:D${chats.size+1}"/></worksheet>""")
            entry("xl/worksheets/sheet2.xml", """<?xml version="1.0" encoding="UTF-8"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols><col min="1" max="1" width="8" customWidth="1"/><col min="2" max="2" width="28" customWidth="1"/><col min="3" max="3" width="22" customWidth="1"/><col min="4" max="4" width="16" customWidth="1"/><col min="5" max="5" width="90" customWidth="1"/><col min="6" max="6" width="38" customWidth="1"/></cols><sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><sheetData>$messageRows</sheetData><autoFilter ref="A1:F${flat.size+1}"/></worksheet>""")
        }
        return out.toByteArray()
    }

    /** PDF template with title, metadata, word-aware wrapping, page numbering and repeated page header. */
    fun pdf(chat: ConversationEntity, messages: List<ConversationMessageEntity>): ByteArray =
        pdfReport(listOf(ChatData(chat, messages)))

    fun pdfReport(chats: List<ChatData>): ByteArray {
        val doc = PdfDocument()
        val pageWidth = 595; val pageHeight = 842; val left = 42f; val right = 553f
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 9.5f; color = android.graphics.Color.rgb(35,42,52) }
        val heading = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 19f; typeface = Typeface.create("sans-serif", Typeface.BOLD); color = android.graphics.Color.rgb(31,78,121) }
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f; color = android.graphics.Color.DKGRAY }
        val role = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10f; typeface = Typeface.create("sans-serif", Typeface.BOLD); color = android.graphics.Color.rgb(68,114,196) }
        var pageNumber=0; var page: PdfDocument.Page?=null; var y=58f
        fun newPage() {
            page?.let { it.canvas.drawText("H-Orchestra · Экспорт переписки", left, 28f, sub); it.canvas.drawText("Стр. $pageNumber", right-45f, 818f, sub); doc.finishPage(it) }
            pageNumber++
            page=doc.startPage(PdfDocument.PageInfo.Builder(pageWidth,pageHeight,pageNumber).create()); y=58f
        }
        fun ensure(height: Float=14f) { if(page==null || y+height>790f) newPage() }
        fun drawWrapped(text: String, paint: Paint, indent: Float=0f) {
            val maxWidth=right-left-indent
            val words=text.split(Regex("\\s+"))
            var line=""
            val lines=mutableListOf<String>()
            for(word in words) {
                val candidate=if(line.isEmpty()) word else "$line $word"
                if(line.isNotEmpty() && paint.measureText(candidate)>maxWidth) { lines.add(line); line=word } else line=candidate
            }
            if(line.isNotEmpty() || lines.isEmpty()) lines.add(line)
            lines.forEach { ensure(14f); page!!.canvas.drawText(it, left+indent, y, paint); y+=14f }
        }
        ensure(28f); page!!.canvas.drawText("H-Orchestra",left,y,heading); y+=28f
        drawWrapped("Экспорт переписки и результатов",sub); drawWrapped("Сформировано: ${stamp(System.currentTimeMillis())}",sub)
        drawWrapped("Чатов: ${chats.size} · Сообщений: ${chats.sumOf{it.messages.size}}",sub); y+=12f
        chats.forEachIndexed { index,item ->
            ensure(26f); drawWrapped("${index+1}. ${title(item.chat)}",heading); y+=4f
            drawWrapped("Создан: ${stamp(item.chat.createdAt)} · Сообщений: ${item.messages.size}",sub); y+=5f
            item.messages.forEach { m ->
                ensure(18f); drawWrapped("${m.role.uppercase(Locale.ROOT)} · ${stamp(m.createdAt)}",role)
                m.content.split('\n').forEach { drawWrapped(it,body,8f) }
                y+=6f
            }
        }
        page?.let { it.canvas.drawText("H-Orchestra · Экспорт переписки",left,28f,sub); it.canvas.drawText("Стр. $pageNumber",right-45f,818f,sub); doc.finishPage(it) }
        val out=ByteArrayOutputStream(); doc.writeTo(out); doc.close(); return out.toByteArray()
    }

    /** Единая точка вызова для use-case слоя (см. ConversationExportUseCase) — один чат. */
    fun export(format: Format, chat: ConversationEntity, messages: List<ConversationMessageEntity>): ByteArray =
        when (format) {
            Format.TXT -> txt(chat, messages)
            Format.DOCX -> docx(chat, messages)
            Format.XLSX -> xlsx(chat, messages)
            Format.PDF -> pdf(chat, messages)
        }

    /** То же самое для нескольких чатов сразу (сводный отчёт в одном файле). */
    fun exportReport(format: Format, chats: List<ChatData>): ByteArray =
        when (format) {
            Format.TXT -> txtReport(chats)
            Format.DOCX -> docxReport(chats)
            Format.XLSX -> xlsxReport(chats)
            Format.PDF -> pdfReport(chats)
        }

    /** Имя файла для сохранения через SAF: имя приложения + заголовок чата (или "N чатов") + дата + расширение. */
    fun suggestedFileName(format: Format, chats: List<ChatData>): String {
        val datePart = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(System.currentTimeMillis()))
        val subject = if (chats.size == 1) safeName(title(chats.first().chat)) else "${chats.size}_chats"
        return "h-orchestra_${subject}_$datePart.${format.extension}"
    }
}


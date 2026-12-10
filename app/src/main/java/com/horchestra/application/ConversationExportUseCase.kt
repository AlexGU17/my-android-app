package com.horchestra.application

import com.horchestra.data.repository.ConversationRepository
import com.horchestra.export.ChatExportService

/**
 * Связывает [ConversationRepository] (данные) и [ChatExportService] (рендеринг
 * файлов) — отдельный слой, чтобы UI не обращался к Room напрямую и чтобы формат
 * файла оставался деталью экспорта, а не данных. Экспорт — ручное действие
 * пользователя (аналог §39.6 для журнала ошибок, но для переписки).
 */
class ConversationExportUseCase(
    private val conversationRepository: ConversationRepository
) {
    data class ExportedFile(val fileName: String, val mimeType: String, val content: ByteArray)

    /** Экспорт одного чата в выбранном формате. */
    suspend fun exportConversation(conversationId: String, format: ChatExportService.Format): ExportedFile? {
        val chat = conversationRepository.getConversation(conversationId) ?: return null
        val messages = conversationRepository.getMessages(conversationId)
        val chatData = ChatExportService.ChatData(chat, messages)
        val content = ChatExportService.export(format, chat, messages)
        return ExportedFile(
            fileName = ChatExportService.suggestedFileName(format, listOf(chatData)),
            mimeType = format.mimeType,
            content = content
        )
    }

    /** Сводный отчёт по нескольким выбранным чатам в одном файле (TXT/DOCX/XLSX/PDF). */
    suspend fun exportSelectedConversations(conversationIds: List<String>, format: ChatExportService.Format): ExportedFile? {
        if (conversationIds.isEmpty()) return null
        val chats = conversationRepository.getConversations(conversationIds)
        if (chats.isEmpty()) return null
        val chatData = chats.map { ChatExportService.ChatData(it, conversationRepository.getMessages(it.id)) }
        val content = ChatExportService.exportReport(format, chatData)
        return ExportedFile(
            fileName = ChatExportService.suggestedFileName(format, chatData),
            mimeType = format.mimeType,
            content = content
        )
    }

    /**
     * Полная архивация: ZIP с одним TXT-файлом на чат + MANIFEST.txt — для
     * "выгрузить и заархивировать всё разом", отдельно от обычного экспорта
     * в один файл выбранного формата.
     */
    suspend fun exportArchiveZip(conversationIds: List<String>): ExportedFile? {
        if (conversationIds.isEmpty()) return null
        val chats = conversationRepository.getConversations(conversationIds)
        if (chats.isEmpty()) return null
        val pairs = chats.map { it to conversationRepository.getMessages(it.id) }
        val content = ChatExportService.zip(pairs)
        val datePart = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
            .format(java.util.Date(System.currentTimeMillis()))
        return ExportedFile(
            fileName = "h-orchestra_archive_${chats.size}_chats_$datePart.zip",
            mimeType = "application/zip",
            content = content
        )
    }
}

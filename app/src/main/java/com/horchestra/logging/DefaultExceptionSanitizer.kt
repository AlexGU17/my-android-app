package com.horchestra.logging

/**
 * Санитизация сообщений исключений (§39.3): удаляются параметры URL, значения
 * заголовков и любые строки, совпадающие с сохранёнными секретами. Если
 * стектрейс нельзя гарантированно санитизировать — возвращается null, и
 * вызывающий код сохраняет только имя класса исключения.
 *
 * Не было реализации вообще (только интерфейс [ExceptionSanitizer]) — все
 * провайдеры/Orchestrator/ParallelExecutor уже ожидали эту зависимость,
 * но инстанцировать её было нечем.
 */
class DefaultExceptionSanitizer : ExceptionSanitizer {

    /** ?key=value или ?key=value&key2=value2 после пути URL. */
    private val urlQueryRegex = Regex("""([?&][\w.\-]+=)[^\s&"']+""")

    /** "Authorization: Bearer xxx", "Api-Key: xxx" и т.п. в тексте сообщения. */
    private val headerLikeRegex = Regex(
        """(?i)(authorization|api-key|x-api-key|bearer|rquid|cookie)\s*[:=]\s*\S+"""
    )

    override fun sanitizeMessage(raw: String, knownSecrets: Set<String>): String {
        var result = raw
        result = urlQueryRegex.replace(result) { m -> "${m.groupValues[1]}***" }
        result = headerLikeRegex.replace(result) { m -> "${m.value.substringBefore(":").substringBefore("=")}: ***" }
        for (secret in knownSecrets) {
            if (secret.isNotBlank() && result.contains(secret)) {
                result = result.replace(secret, "***")
            }
        }
        return result
    }

    /**
     * §39.3: "если стектрейс не может быть гарантированно санитизирован,
     * сохраняются только имя класса исключения и безопасное обобщённое
     * сообщение". Консервативная политика: стек-трейс (множество строк с путями
     * классов/файлов) в принципе не публикуется как есть — возвращаем только
     * первые несколько строк без путей к файлам/номеров строк, либо null, если
     * после очистки ничего содержательного не осталось.
     */
    override fun sanitizeStackSummary(raw: String): String? {
        val firstLines = raw.lineSequence().take(3).toList()
        if (firstLines.isEmpty()) return null
        val cleaned = firstLines.joinToString(" | ") { line ->
            line.replace(Regex("""\(.*?\.kt:\d+\)"""), "(...)") // убираем файл:строку
                .trim()
        }
        return cleaned.ifBlank { null }
    }
}

package app.horchestra.security

/** Вырезает похожие на ключи/токены строки из текстов ошибок, логов и ответов. */
object Redactor {
    private val patterns = listOf(
        Regex("sk-[A-Za-z0-9]{16,}"),
        Regex("AQVN[A-Za-z0-9_\\-]{10,}"),
        Regex("t1\\.[A-Za-z0-9._\\-]{20,}"),
        // Bearer/Basic/Api-Key + длинная строка, содержащая хотя бы одну цифру
        // (чтобы не срезать обычные слова вроде «Basic authentication»)
        Regex("(?i)(Bearer|Basic|Api-Key)\\s+(?=[A-Za-z0-9._\\-=+/]*\\d)[A-Za-z0-9._\\-=+/]{16,}"),
    )

    fun redact(text: String): String = patterns.fold(text) { acc, r -> r.replace(acc, "[REDACTED]") }

    fun containsSecret(text: String): Boolean = patterns.any { it.containsMatchIn(text) }
}

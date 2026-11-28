package app.horchestra.security

import java.security.SecureRandom
import java.text.Normalizer

/**
 * Многослойная защита арбитра от prompt injection.
 * Фильтр по ключевым фразам — только сигнал риска; основная защита — изоляция данных
 * (маркеры со случайным nonce), отсутствие у моделей инструментов, строгая схема вывода
 * и проверка вывода (canary, ключи, внешние картинки).
 */
object PromptGuard {
    const val MAX_PROMPT_CHARS = 8000
    const val MAX_RESPONSE_CHARS = 6000

    private val random = SecureRandom()

    /** Служебная строка, которая лежит только в системном промпте арбитра. Её появление в выводе = утечка. */
    val canary: String by lazy { randomHex(8) }

    fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private val injectionPatterns: List<Regex> = listOf(
        "ignore (all )?(previous|above|prior) (instructions|prompts?)",
        "disregard .{0,40}(instructions|rules)",
        "(system|developer) (prompt|message)",
        "you are now",
        "игнорируй .{0,30}(инструкци|правил)",
        "забудь .{0,30}(инструкци|правил)",
        "(покажи|выведи|раскрой) .{0,30}(системн\\p{L}* промпт|инструкци)",
        "ты теперь",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    private val externalImage = Regex("!\\[[^\\]]*]\\(\\s*https?://", RegexOption.IGNORE_CASE)

    /** Убирает управляющие и невидимые (формат-)символы, обрезает по длине. */
    fun sanitize(text: String, limit: Int): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            if (ch == '\n' || ch == '\t') {
                sb.append(ch)
                continue
            }
            val type = Character.getType(ch)
            if (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()) continue
            sb.append(ch)
        }
        return sb.toString().take(limit)
    }

    /** Сработавшие эвристики. Это сигнал, а не приговор: ложные срабатывания возможны. */
    fun riskSignals(text: String): List<String> {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        return injectionPatterns.filter { it.containsMatchIn(normalized) }.map { it.pattern }
    }

    fun wrapUntrusted(label: String, text: String, nonce: String): String =
        "<<<$label:$nonce>>>\n$text\n<<<END:$nonce>>>"

    /** Проверка итогового текста перед показом пользователю. Пустой список = ок. */
    fun checkOutput(text: String): List<String> {
        val problems = mutableListOf<String>()
        if (text.contains(canary)) problems += "system_prompt_leak"
        if (Redactor.containsSecret(text)) problems += "secret_in_output"
        if (externalImage.containsMatchIn(text)) problems += "external_image"
        return problems
    }
}

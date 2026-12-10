package com.horchestra.logging

/** Conservative redaction for URL credentials, auth headers and common secret fields. */
class DefaultExceptionSanitizer : ExceptionSanitizer {
    private val urlQueryRegex = Regex("""([?&][\\w.\\-]+=)[^\\s&"'"]+""")
    private val credentialRegex = Regex(
        """(?i)(authorization|api[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|password|passwd|bearer|cookie|rquid)\\s*["']?\\s*[:=]\\s*["']?[^,\\s}"']+"""
    )

    override fun sanitizeMessage(raw: String, knownSecrets: Set<String>): String {
        var result = urlQueryRegex.replace(raw) { "${it.groupValues[1]}***" }
        result = credentialRegex.replace(result) { match ->
            val key = match.value.substringBefore(':').substringBefore('=').trim().trim('"', '\\'')
            "$key=***"
        }
        knownSecrets.filter { it.isNotBlank() }.forEach { secret -> result = result.replace(secret, "***") }
        return result
    }

    // Stack traces are not exported by default; when explicitly requested, keep only
    // a short, path-free summary. Callers must never pass raw request/response bodies.
    override fun sanitizeStackSummary(raw: String): String? {
        val safe = raw.lineSequence().take(3).map { line ->
            line.replace(Regex("""\\([^)]*\\.kt:\\d+\\)"""), "(...)")
                .replace(Regex("""[A-Za-z]:\\\\[^\\s]+"""), "<path>")
                .replace(Regex("""/[^\\s:]+/[^\\s:]+"""), "<path>")
                .take(240)
        }.joinToString(" | ").trim()
        return safe.takeIf { it.isNotBlank() }
    }
}

package com.horchestra.logging

/** Conservative redaction for URL credentials, auth headers and common secret fields. */
class DefaultExceptionSanitizer : ExceptionSanitizer {
    private val urlQueryRegex = Regex("""([?&][\w.\-]+=)[^\s&"']+""")
    private val credentialRegex = Regex(
        """(?i)(authorization|api[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|token|secret|password|passwd|cookie|rquid)\s*["']?\s*[:=]\s*["']?[^,\s}"']+"""
    )
    private val bearerTokenRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/-]+=*""")
    private val opaqueTokenRegex = Regex("""(?<![A-Za-z0-9])[A-Za-z0-9_-]{28,}(?![A-Za-z0-9])""")

    override fun sanitizeMessage(raw: String, knownSecrets: Set<String>): String {
        var result = urlQueryRegex.replace(raw) { it.groupValues[1] + "***" }
        result = credentialRegex.replace(result) { match ->
            val key = match.value.substringBefore(':').substringBefore('=').trim().trim('"')
            "$key=***"
        }
        result = bearerTokenRegex.replace(result, "Bearer ***")
        knownSecrets.filter { it.isNotBlank() }.forEach { secret -> result = result.replace(secret, "***") }
        result = opaqueTokenRegex.replace(result, "***")
        return result
    }

    override fun sanitizeStackSummary(raw: String): String? {
        val safe = raw.lineSequence().take(3).map { line ->
            line.replace(Regex("""\([^)]*\.kt:\d+\)"""), "(...)")
                .replace(Regex("""[A-Za-z]:\\[^\s]+"""), "<path>")
                .replace(Regex("""/[^\s:]+/[^\s:]+"""), "<path>")
                .take(240)
        }.joinToString(" | ").trim()
        return safe.takeIf { it.isNotBlank() }
    }
}
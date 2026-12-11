package com.horchestra.logging

import com.horchestra.domain.ErrorCode
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

/** Deterministic conservative diagnosis; inferred causes carry an explicit confidence. */
object DiagnosticClassifier {
    fun classify(cause: Throwable?, status: Int?, code: ErrorCode): String = when {
        status == 429 || code == ErrorCode.RATE_LIMITED -> "rate_limited"
        status != null && status in 500..599 -> "server_error"
        cause is SSLHandshakeException || cause is SSLException -> "tls_error"
        cause is SocketTimeoutException || code == ErrorCode.TIMEOUT -> "timeout"
        cause is SocketException && cause.message.orEmpty().contains("reset", true) -> "connection_reset"
        cause is UnknownHostException -> "dns_error"
        cause is ConnectException -> "connection_failed"
        cause is IOException || code == ErrorCode.NETWORK_ERROR -> "network_error"
        status != null && status in 400..499 && code == ErrorCode.AUTH_ERROR -> "invalid_credentials_or_scope"
        code == ErrorCode.AUTH_ERROR -> "authentication_error"
        else -> "unknown"
    }

    fun confidence(cause: Throwable?, status: Int?, code: ErrorCode): String = when {
        status == 429 || (status != null && status in 500..599) -> "HIGH"
        cause is SSLHandshakeException || cause is SocketTimeoutException ||
            cause is UnknownHostException || cause is ConnectException -> "HIGH"
        cause is SocketException && cause.message.orEmpty().contains("reset", true) -> "HIGH"
        status != null && status in 400..499 && code == ErrorCode.AUTH_ERROR -> "MEDIUM"
        code == ErrorCode.TIMEOUT -> "MEDIUM"
        else -> "LOW"
    }

    fun recommendation(cause: Throwable?, status: Int?, code: ErrorCode): String = when {
        status == 429 -> "Снизить частоту запросов; проверить Retry-After."
        status != null && status in 500..599 -> "Повторить позже и проверить доступность сервиса провайдера."
        cause is SSLHandshakeException || cause is SSLException ->
            "Проверить время устройства, цепочку сертификатов и доверенный CA; не отключать TLS-проверку."
        cause is SocketTimeoutException || code == ErrorCode.TIMEOUT ->
            "Проверить сеть и доступность сервера; оценить корректность тайм-аута."
        cause is SocketException && cause.message.orEmpty().contains("reset", true) ->
            "Проверить стабильность сети, VPN/прокси и доступность сервера."
        cause is UnknownHostException -> "Проверить DNS и сетевое подключение."
        status != null && status in 400..499 && code == ErrorCode.AUTH_ERROR ->
            "Проверить Authorization Key и Scope в настройках провайдера."
        code == ErrorCode.AUTH_ERROR -> "Проверить учётные данные и права доступа провайдера."
        else -> "Повторить проверку подключения; при повторении приложить экспорт журнала."
    }
}

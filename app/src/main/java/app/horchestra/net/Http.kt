package app.horchestra.net

import app.horchestra.core.AppJson
import app.horchestra.core.ErrorKind
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ProviderException(val kind: ErrorKind, message: String) : Exception(message)

val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
}

fun Throwable.toProviderException(): ProviderException = when (this) {
    is ProviderException -> this
    is SSLException -> ProviderException(ErrorKind.TLS, "Ошибка TLS: ${message ?: javaClass.simpleName}")
    is SocketTimeoutException -> ProviderException(ErrorKind.NETWORK, "Таймаут соединения")
    is IOException -> ProviderException(ErrorKind.NETWORK, "Сетевая ошибка: ${message ?: javaClass.simpleName}")
    else -> ProviderException(ErrorKind.NETWORK, message ?: javaClass.simpleName)
}

/** Выполняет запрос и возвращает (HTTP-код, тело). IOException преобразуется в ProviderException. */
suspend fun OkHttpClient.executeText(request: Request): Pair<Int, String> =
    try {
        newCall(request).await().use { it.code to it.body?.string().orEmpty() }
    } catch (e: IOException) {
        throw e.toProviderException()
    }

fun statusToKind(code: Int): ErrorKind = when {
    code == 401 || code == 403 -> ErrorKind.AUTH
    code == 429 -> ErrorKind.RATE_LIMIT
    code in 400..499 -> ErrorKind.CLIENT
    code >= 500 -> ErrorKind.SERVER
    else -> ErrorKind.NETWORK
}

/** Разбор ответа OpenAI-совместимого /chat/completions: (текст, total_tokens). */
fun parseChatCompletion(code: Int, body: String): Pair<String, Int?> {
    if (code !in 200..299) {
        throw ProviderException(statusToKind(code), "HTTP $code: ${body.take(300)}")
    }
    try {
        val root = AppJson.parseToJsonElement(body).jsonObject
        val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
        val tokens = root["usage"]?.jsonObject?.get("total_tokens")?.jsonPrimitive?.intOrNull
        if (content.isNullOrBlank()) throw ProviderException(ErrorKind.PARSE, "Пустой ответ модели")
        return content to tokens
    } catch (e: ProviderException) {
        throw e
    } catch (e: Exception) {
        throw ProviderException(ErrorKind.PARSE, "Неожиданный формат ответа")
    }
}

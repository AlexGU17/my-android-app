package app.horchestra.data

import android.content.Context
import android.net.Uri
import okhttp3.OkHttpClient
import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Корневой сертификат НУЦ Минцифры нужен для GigaChat. Проверка TLS не отключается:
 * пользователь импортирует PEM/DER-файл, он добавляется к системным CA и применяется
 * ТОЛЬКО к HTTP-клиенту GigaChat.
 */
class CertStore(context: Context) {
    private val appContext = context.applicationContext
    private val file get() = File(appContext.filesDir, "gigachat_ca.pem")

    @Volatile
    private var cached: Pair<Long, OkHttpClient>? = null

    val installed: Boolean get() = file.exists()

    /** Возвращает количество найденных сертификатов. */
    fun import(uri: Uri): Int {
        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Не удалось прочитать файл")
        require(bytes.size in 1..MAX_BYTES) { "Файл пустой или слишком большой" }
        val certs = CertificateFactory.getInstance("X.509").generateCertificates(ByteArrayInputStream(bytes))
        require(certs.isNotEmpty()) { "В файле нет сертификатов" }
        file.writeBytes(bytes)
        cached = null
        return certs.size
    }

    fun remove() {
        file.delete()
        cached = null
    }

    /** Клиент с доверием к системным CA + импортированным сертификатам. Без импорта — базовый клиент. */
    fun clientFor(base: OkHttpClient): OkHttpClient {
        if (!file.exists()) return base
        val stamp = file.lastModified()
        cached?.let { if (it.first == stamp) return it.second }
        val client = build(base)
        cached = stamp to client
        return client
    }

    private fun build(base: OkHttpClient): OkHttpClient {
        val alg = TrustManagerFactory.getDefaultAlgorithm()
        val system = TrustManagerFactory.getInstance(alg).apply { init(null as KeyStore?) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()

        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        system.acceptedIssuers.forEachIndexed { i, c -> store.setCertificateEntry("sys$i", c) }
        CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(file.readBytes()))
            .filterIsInstance<X509Certificate>()
            .forEachIndexed { i, c -> store.setCertificateEntry("user$i", c) }

        val tm = TrustManagerFactory.getInstance(alg).apply { init(store) }
            .trustManagers.filterIsInstance<X509TrustManager>().first()
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        return base.newBuilder().sslSocketFactory(ctx.socketFactory, tm).build()
    }

    private companion object {
        const val MAX_BYTES = 512 * 1024
    }
}

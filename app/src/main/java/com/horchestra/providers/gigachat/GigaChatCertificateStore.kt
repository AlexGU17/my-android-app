package com.horchestra.providers.gigachat

import android.content.Context
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton

/** Stores a user-imported official GigaChat CA certificate in app-private storage. */
@Singleton
class GigaChatCertificateStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val certificateFile: File
        get() = File(context.filesDir, "gigachat-root-ca.cer")

    fun isInstalled(): Boolean = certificateFile.isFile && certificateFile.length() > 0L

    @Synchronized
    fun install(bytes: ByteArray) {
        require(bytes.isNotEmpty()) { "Файл сертификата пуст." }
        require(bytes.size <= MAX_CERTIFICATE_BYTES) { "Размер сертификата превышает 1 МБ." }
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
            ?: throw IllegalArgumentException("Файл не является сертификатом X.509.")
        certificate.checkValidity()
        val target = certificateFile
        val temporary = File(context.filesDir, "gigachat-root-ca.tmp")
        try {
            temporary.writeBytes(bytes)
            if (target.exists() && !target.delete()) {
                throw IllegalStateException("Не удалось заменить сохранённый сертификат.")
            }
            if (!temporary.renameTo(target)) {
                throw IllegalStateException("Не удалось сохранить сертификат в хранилище приложения.")
            }
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    @Synchronized
    fun openInputStream(): InputStream? =
        certificateFile.takeIf { it.isFile && it.length() > 0L }?.let(::FileInputStream)

    @Synchronized
    fun remove() {
        if (certificateFile.exists()) certificateFile.delete()
    }

    companion object {
        private const val MAX_CERTIFICATE_BYTES = 1024 * 1024
    }
}

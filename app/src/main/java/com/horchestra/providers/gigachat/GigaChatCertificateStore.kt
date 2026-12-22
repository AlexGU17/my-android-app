package com.horchestra.providers.gigachat

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton

/** Stores validated user-imported GigaChat CA certificates in app-private storage. */
@Singleton
class GigaChatCertificateStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val certificateFile: File
        get() = File(context.filesDir, CERTIFICATE_FILE_NAME)

    @Synchronized
    fun isInstalled(): Boolean = certificateFile.isFile && certificateFile.length() > 0L

    /**
     * Accepts DER, PEM, or a PEM bundle. Validate the entire input before touching
     * the existing file, then replace it atomically so a failed import cannot
     * destroy a previously working trust configuration.
     */
    @Synchronized
    fun install(bytes: ByteArray) {
        require(bytes.isNotEmpty()) { "Файл сертификата пуст." }
        require(bytes.size <= MAX_CERTIFICATE_BYTES) { "Размер сертификата превышает 1 МБ." }

        val certificates = CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(bytes))
            .filterIsInstance<X509Certificate>()
        require(certificates.isNotEmpty()) { "Файл не содержит сертификатов X.509." }
        certificates.forEach(X509Certificate::checkValidity)

        val target = certificateFile
        val temporary = File(context.filesDir, "$CERTIFICATE_FILE_NAME.tmp")
        try {
            Files.write(temporary.toPath(), bytes)
            try {
                Files.move(
                    temporary.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary.toPath())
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
        private const val CERTIFICATE_FILE_NAME = "gigachat-root-ca.cer"
        private const val MAX_CERTIFICATE_BYTES = 1024 * 1024
    }
}

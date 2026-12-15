package com.horchestra.presentation.diagnostics

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Builds a deterministic, content-only diagnostic archive. */
object DiagnosticArchiveBuilder {
    fun build(errorLogJson: ByteArray, environmentJson: ByteArray, eventsJson: ByteArray? = null, operationsJson: ByteArray? = null, manifestJson: ByteArray? = null): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("error-log.json"))
            zip.write(errorLogJson)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("environment.json"))
            zip.write(environmentJson)
            zip.closeEntry()
            eventsJson?.let {
                zip.putNextEntry(ZipEntry("unified-events.json"))
                zip.write(it)
                zip.closeEntry()
            }
            operationsJson?.let {
                zip.putNextEntry(ZipEntry("operations.json"))
                zip.write(it)
                zip.closeEntry()
            }
            manifestJson?.let {
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(it)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write("H-Orchestra diagnostic package. Contains sanitised error log, unified Core/HODS events, operation metadata and non-secret environment metadata only.".toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return output.toByteArray()
    }
}

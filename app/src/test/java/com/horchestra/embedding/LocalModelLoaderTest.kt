package com.horchestra.embedding

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.horchestra.BoundedTest
import com.horchestra.embedding.local.DefaultLocalModelLoader
import com.horchestra.embedding.local.LocalModelValidationResult
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LocalModelLoaderTestApplication::class)
class LocalModelLoaderTest : BoundedTest() {
    private fun packageDir(
        includeVocab: Boolean = true,
        validHash: Boolean = true,
        validVocabHash: Boolean = true,
        includeContract: Boolean = true
    ): File {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val dir = File(context.cacheDir, "embedding-package-${System.nanoTime()}").apply { mkdirs() }
        val model = File(dir, "model.onnx").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        if (includeVocab) File(dir, "vocab.txt").writeText("[PAD]\n[UNK]\n[CLS]\n[SEP]\nhello\n")
        val digest = MessageDigest.getInstance("SHA-256").digest(model.readBytes()).joinToString("") { "%02x".format(it) }
        val sha = if (validHash) digest else "0".repeat(64)
        File(dir, "manifest.json").writeText(
            """{"embeddingModelId":"test-embed","modelVersion":"1","dimensions":4,"maxInputTokens":32,"sha256":"$sha","minApiLevel":35,"license":"MIT"}"""
        )
        return dir
    }

    @Test fun `valid package passes checksum and tokenizer validation`() {
        val result = kotlinx.coroutines.runBlocking { DefaultLocalModelLoader().validate(packageDir()) }
        assertTrue(result is LocalModelValidationResult.Valid)
    }

    @Test fun `missing vocabulary is rejected`() {
        val result = kotlinx.coroutines.runBlocking { DefaultLocalModelLoader().validate(packageDir(includeVocab = false)) }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }

    @Test fun `model checksum mismatch is rejected`() {
        val result = kotlinx.coroutines.runBlocking { DefaultLocalModelLoader().validate(packageDir(validHash = false)) }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }

    @Test fun `vocabulary checksum mismatch is rejected`() {
        val result = kotlinx.coroutines.runBlocking {
            DefaultLocalModelLoader().validate(packageDir(validVocabHash = false))
        }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }

    @Test fun `missing ONNX contract fields are rejected`() {
        val result = kotlinx.coroutines.runBlocking {
            DefaultLocalModelLoader().validate(packageDir(includeContract = false))
        }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }
}

/** Avoids production startup side effects (notably WorkManager) in file-validation tests. */
class LocalModelLoaderTestApplication : Application()

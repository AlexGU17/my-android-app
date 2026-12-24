package com.horchestra.embedding

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.horchestra.BoundedTest
import com.horchestra.embedding.local.DefaultLocalModelLoader
import com.horchestra.embedding.local.LocalModelValidationResult
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = LocalModelLoaderTestApplication::class)
class LocalModelLoaderTest : BoundedTest() {
    private fun hash(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun packageDir(
        includeVocab: Boolean = true,
        validModelHash: Boolean = true,
        validVocabHash: Boolean = true,
        includeContract: Boolean = true
    ): File {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val dir = File(context.cacheDir, "embedding-package-${System.nanoTime()}").apply { mkdirs() }
        val model = File(dir, "model.onnx").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val vocab = if (includeVocab) File(dir, "vocab.txt").apply {
            writeText("[PAD]\\n[UNK]\\n[CLS]\\n[SEP]\\nhello\\n")
        } else null
        val modelSha = if (validModelHash) hash(model.readBytes()) else "0".repeat(64)
        val vocabSha = if (validVocabHash && vocab != null) hash(vocab.readBytes()) else "0".repeat(64)
        val contract = if (includeContract) {
            ""","vocabSha256":"$vocabSha","outputName":"sentence_embedding","pooling":"CLS","tokenizer":"WordPiece""""
        } else ""
        File(dir, "manifest.json").writeText(
            """{"embeddingModelId":"test-embed","modelVersion":"1","dimensions":4,"maxInputTokens":32,"sha256":"$modelSha","minApiLevel":35,"license":"MIT"$contract}"""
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
        val result = kotlinx.coroutines.runBlocking { DefaultLocalModelLoader().validate(packageDir(validModelHash = false)) }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }

    @Test fun `vocabulary checksum mismatch is rejected`() {
        val result = kotlinx.coroutines.runBlocking { DefaultLocalModelLoader().validate(packageDir(validVocabHash = false)) }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }

    @Test fun `missing ONNX contract fields are rejected`() {
        val result = kotlinx.coroutines.runBlocking { DefaultLocalModelLoader().validate(packageDir(includeContract = false)) }
        assertTrue(result is LocalModelValidationResult.Invalid)
    }
}

class LocalModelLoaderTestApplication : Application()

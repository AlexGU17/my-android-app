package com.horchestra.embedding.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * ONNX Runtime Mobile implementation for encoder models with WordPiece vocab.txt
 * and int64 input_ids/attention_mask (optional token_type_ids). Supports
 * [1, sequence, hidden] mean pooling or [1, hidden] sentence-vector output.
 * The package contract is intentionally explicit; unsupported model signatures fail closed.
 */
class OnnxEmbeddingRuntime(
    private val packageDir: File,
    private val manifest: LocalModelManifest,
    private val modelFileName: String = "model.onnx",
    private val vocabFileName: String = "vocab.txt",
    private val maxSequenceLength: Int = 256,
    private val intraOpThreads: Int = 2
) : EmbeddingRuntime {
    private val closed = AtomicBoolean(false)
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val vocabulary: Map<String, Int>
    private val runLock = kotlinx.coroutines.sync.Mutex()
    private val inputIdsName: String
    private val attentionMaskName: String?
    private val tokenTypeIdsName: String?
    private val outputName: String

    init {
        require(manifest.dimensions > 0 && manifest.maxInputTokens > 0)
        val modelFile = File(packageDir, modelFileName)
        require(modelFile.isFile && modelFile.canonicalFile.parentFile == packageDir.canonicalFile) { "ONNX model file missing or outside package" }
        val vocabFile = File(packageDir, vocabFileName)
        require(vocabFile.isFile && vocabFile.canonicalFile.parentFile == packageDir.canonicalFile) { "vocab.txt missing or outside package" }
        vocabulary = vocabFile.readLines().mapIndexedNotNull { index, token -> token.takeIf { it.isNotEmpty() }?.let { it to index } }.toMap()
        require(vocabulary.containsKey("[UNK]") && vocabulary.containsKey("[CLS]") && vocabulary.containsKey("[SEP]") && vocabulary.containsKey("[PAD]")) { "WordPiece vocabulary lacks required special tokens" }
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(intraOpThreads.coerceIn(1, 4))
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        session = try { env.createSession(modelFile.absolutePath, options) } finally { options.close() }
        val inputs = session.inputNames
        inputIdsName = inputs.singleOrNull { it == "input_ids" }
            ?: error("ONNX contract requires exactly one input_ids input: $inputs")
        attentionMaskName = inputs.singleOrNull { it == "attention_mask" }
            ?: error("ONNX contract requires exactly one attention_mask input: $inputs")
        tokenTypeIdsName = inputs.singleOrNull { it == "token_type_ids" }
        require(inputs.size == if (tokenTypeIdsName == null) 2 else 3) {
            "Unsupported ONNX input signature: $inputs"
        }
        require(manifest.outputName in session.outputNames) {
            "Manifest outputName '${manifest.outputName}' is absent from ONNX outputs: ${session.outputNames}"
        }
        outputName = manifest.outputName
    }

    override suspend fun embed(text: String): FloatArray = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        check(!closed.get()) { "ONNX runtime has been released" }
        runLock.lock()
        try {
            coroutineContext.ensureActive()
            val ids = tokenize(text)
            val mask = LongArray(ids.size) { 1L }
            val inputs = linkedMapOf<String, OnnxTensor>()
            try {
                inputs[inputIdsName] = OnnxTensor.createTensor(env, arrayOf(ids))
                attentionMaskName?.let { inputs[it] = OnnxTensor.createTensor(env, arrayOf(mask)) }
                tokenTypeIdsName?.let { inputs[it] = OnnxTensor.createTensor(env, arrayOf(LongArray(ids.size))) }
                session.run(inputs, setOf(outputName)).use { result ->
                    val tensor = result.get(outputName).orElseThrow { IllegalStateException("ONNX output missing") } as? OnnxTensor
                        ?: throw IllegalStateException("ONNX output must be a tensor")
                    val shape = tensor.info.shape
                    val values = tensor.floatBuffer
                    val raw = FloatArray(values.remaining()) { values.get() }
                    val vector = when (manifest.pooling) {
                        "CLS" -> {
                            require(shape.size == 2 && shape[0] == 1L) {
                                "CLS pooling requires [1, dimensions] output, got ${shape.contentToString()}"
                            }
                            raw
                        }
                        "MEAN" -> {
                            require(shape.size == 3 && shape[0] == 1L && shape[1] == ids.size.toLong()) {
                                "MEAN pooling requires [1, sequence, dimensions] output, got ${shape.contentToString()}"
                            }
                            meanPool(raw, ids.size, shape[2].toInt(), mask)
                        }
                        else -> throw IllegalStateException("Unsupported pooling contract: ${manifest.pooling}")
                    }
                    require(vector.size == manifest.dimensions) { "Output dimension ${vector.size} differs from manifest ${manifest.dimensions}" }
                    require(vector.all { it.isFinite() }) { "ONNX output contains NaN/Infinity" }
                    vector
                }
            } finally {
                inputs.values.forEach { it.close() }
            }
        } finally {
            runLock.unlock()
        }
    }

    private fun tokenize(text: String): LongArray {
        val pieces = mutableListOf<Int>()
        pieces += vocabulary.getValue("[CLS]")
        val basicTokens = Regex("[\\p{L}\\p{N}]+|[^\\s\\p{L}\\p{N}]").findAll(text).map { it.value }
        for (token in basicTokens) {
            if (pieces.size >= minOf(maxSequenceLength, manifest.maxInputTokens) - 1) break
            val ids = wordPiece(token)
            ids.forEach { id -> if (pieces.size < minOf(maxSequenceLength, manifest.maxInputTokens) - 1) pieces += id }
        }
        pieces += vocabulary.getValue("[SEP]")
        return LongArray(pieces.size) { pieces[it].toLong() }
    }

    private fun wordPiece(token: String): List<Int> {
        vocabulary[token]?.let { return listOf(it) }
        if (token.length > 100) return listOf(vocabulary.getValue("[UNK]"))
        val result = mutableListOf<Int>()
        var start = 0
        while (start < token.length) {
            var end = token.length
            var found: Int? = null
            while (end > start) {
                val part = (if (start == 0) "" else "##") + token.substring(start, end)
                val id = vocabulary[part]
                if (id != null) { found = id; break }
                end--
            }
            if (found == null) return listOf(vocabulary.getValue("[UNK]"))
            result += found
            start = end
        }
        return result
    }

    private fun meanPool(values: FloatArray, sequence: Int, dimensions: Int, mask: LongArray): FloatArray {
        require(values.size == sequence * dimensions)
        val pooled = FloatArray(dimensions)
        var count = 0
        for (token in 0 until sequence) {
            if (mask[token] == 0L) continue
            count++
            for (dimension in 0 until dimensions) pooled[dimension] += values[token * dimensions + dimension]
        }
        require(count > 0)
        for (i in pooled.indices) pooled[i] /= count
        return pooled
    }

    override fun dimensions() = manifest.dimensions
    override fun modelId() = manifest.embeddingModelId
    override fun modelVersion() = manifest.modelVersion
    override fun maxInputTokens() = minOf(manifest.maxInputTokens, maxSequenceLength)
    override suspend fun warmUp() { embed("warm up") }
    override fun cancel() { /* ORT Java inference is synchronous; coroutine cancellation is checked before and after each native run. */ }
    override fun release() { if (closed.compareAndSet(false, true)) session.close() }
}

class OnnxRuntimeFactory : RuntimeFactory {
    override suspend fun create(packageDir: File, manifest: LocalModelManifest): EmbeddingRuntime =
        OnnxEmbeddingRuntime(packageDir, manifest)
}
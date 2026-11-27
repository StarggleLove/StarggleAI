package com.ai.stargglechat.embedding

import android.content.Context
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer
import org.tensorflow.lite.DataType
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * EmbeddingService
 *
 * 使用 EmbeddingGemma-300M (TFLite) + 纯 Kotlin SentencePiece 分词器生成文本向量。
 *
 * 依赖（build.gradle.kts）：
 * -------------------------------------------------
 * // LiteRT 推理引擎（替代旧 TFLite，支持 EMBEDDING_LOOKUP v4）
 * implementation("com.google.ai.edge.litert:litert:1.4.0")
 * implementation("com.google.ai.edge.litert:litert-support:1.4.0")
 * -------------------------------------------------
 *
 * Assets 文件（app/src/main/assets/）：
 *   - embeddinggemma-300M_seq256_mixed-precision.tflite
 *   - sentencepiece.model
 */
class EmbeddingService(private val context: Context) {

    companion object {
        private const val TAG = "EmbeddingService"

        private const val MODEL_FILE = "embeddinggemma-300M_seq256_mixed-precision.tflite"
        private const val SPM_FILE   = "sentencepiece.model"

        private const val MAX_SEQ_LEN   = 256
        const val EMBEDDING_DIM = 768

        /**
         * Gemma 特殊 Token ID：
         *   <pad> = 0  <eos> = 1  <bos> = 2  <unk> = 3
         */
        private const val PAD_TOKEN_ID = 0
        private const val BOS_TOKEN_ID = 2

        /**
         * EmbeddingGemma 任务提示词。
         * 参考：https://huggingface.co/google/embeddinggemma-300m
         */
        const val PROMPT_QUERY    = "task: search result | query: "
        const val PROMPT_DOCUMENT = "task: search result | document: "
        const val PROMPT_CLASSIFY = "task: classification | text: "
        const val PROMPT_CLUSTER  = "task: clustering | text: "
    }

    // ── Lazy 初始化 ────────────────────────────────────────────────────────────

    private val interpreter: Interpreter by lazy {
        Interpreter(loadModelBuffer(), Interpreter.Options().apply {
            setNumThreads(Runtime.getRuntime().availableProcessors())
        })
    }

    /**
     * 纯 Kotlin SentencePiece 分词器，无需 JNI 原生库。
     * 先将 assets 中的 sentencepiece.model 复制到 cacheDir，再加载。
     */
    private val tokenizer: SentencePieceTokenizer by lazy { loadTokenizer() }

    // ── 对外公开接口 ────────────────────────────────────────────────────────────

    /** 生成"查询"向量（自动拼接 PROMPT_QUERY 前缀）*/
    fun embedQuery(text: String): FloatArray = embed(text, PROMPT_QUERY)

    /** 生成"文档"向量（自动拼接 PROMPT_DOCUMENT 前缀）*/
    fun embedDocument(text: String): FloatArray = embed(text, PROMPT_DOCUMENT)

    /**
     * 通用向量生成接口。
     *
     * @param text   输入文本
     * @param prompt 任务提示前缀，默认使用 PROMPT_QUERY
     * @return L2 归一化后的 768 维向量（FloatArray）
     */
    fun embed(text: String, prompt: String = PROMPT_QUERY): FloatArray {
        val inputIds: IntArray = encodeText(text, prompt)

        // 模型输入：int[1][MAX_SEQ_LEN]
        val inputArray: Array<IntArray> = arrayOf(inputIds)

        // 模型输出：float[1][EMBEDDING_DIM]
        val outputBuffer = TensorBuffer.createFixedSize(
            intArrayOf(1, EMBEDDING_DIM),
            DataType.FLOAT32
        )

        try {
            interpreter.run(inputArray, outputBuffer.buffer.rewind())
        } catch (e: Exception) {
            Log.e(TAG, "TFLite 推理失败", e)
            return FloatArray(EMBEDDING_DIM)
        }

        val rawVector  = outputBuffer.floatArray
        val normalized = l2Normalize(rawVector)

        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "文本: \"$text\"")
            Log.d(TAG, "向量维度: ${normalized.size}")
            Log.d(TAG, "向量前10个值: ${normalized.take(10)}")
            Log.d(TAG, "向量均值: ${"%.6f".format(normalized.average())}")
            val norm = kotlin.math.sqrt(normalized.map { it * it }.sum().toDouble())
            Log.d(TAG, "L2范数（归一化后应≈1.0）: ${"%.6f".format(norm)}")
        }

        return normalized
    }

    /**
     * 计算两个向量的余弦相似度。
     * @return [-1.0, 1.0]，越接近 1.0 越相似
     */
    fun cosineSimilarity(vectorA: FloatArray, vectorB: FloatArray): Float {
        require(vectorA.size == vectorB.size) { "向量维度不匹配：${vectorA.size} vs ${vectorB.size}" }
        var dotProduct = 0.0; var normA = 0.0; var normB = 0.0
        for (i in vectorA.indices) {
            dotProduct += vectorA[i] * vectorB[i]
            normA       += vectorA[i] * vectorA[i]
            normB       += vectorB[i] * vectorB[i]
        }
        val magA = kotlin.math.sqrt(normA); val magB = kotlin.math.sqrt(normB)
        if (magA == 0.0 || magB == 0.0) return 0f
        return (dotProduct / (magA * magB)).toFloat()
    }

    fun close() {
        runCatching { interpreter.close() }
        runCatching { tokenizer.close() }
    }

    // ── 私有实现 ────────────────────────────────────────────────────────────────

    /**
     * 将文本编码为 Token ID 序列。
     *
     * 编码流程：
     *   1. 拼接任务提示词：prompt + text
     *   2. SentencePieceTokenizer 分词 → token ID 列表
     *   3. 构建 input_ids：[BOS=2] [id_1] [id_2] ... [PAD=0 ...]
     *   4. 截断/填充至 MAX_SEQ_LEN=256
     */
    private fun encodeText(text: String, prompt: String): IntArray {
        val fullText = prompt + text

        val tokenIds: IntArray = try {
            tokenizer.encode(fullText)
        } catch (e: Exception) {
            Log.e(TAG, "SentencePiece 编码失败，返回全填充序列", e)
            return IntArray(MAX_SEQ_LEN) { PAD_TOKEN_ID }
        }

        // 构建 input_ids: [BOS, id_1, id_2, ..., PAD, PAD, ...]
        val inputIds = IntArray(MAX_SEQ_LEN) { PAD_TOKEN_ID }
        inputIds[0] = BOS_TOKEN_ID

        val copyLen = minOf(tokenIds.size, MAX_SEQ_LEN - 1)  // 首位留给 BOS
        for (i in 0 until copyLen) {
            inputIds[i + 1] = tokenIds[i]
        }

        Log.d(TAG, "\"$fullText\" → $copyLen 个 token（含BOS），截断上限 $MAX_SEQ_LEN")
        Log.d(TAG, "InputIds 前15位: ${inputIds.take(15)}")

        return inputIds
    }

    /** L2 归一化，使向量模长为 1 */
    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0f
        for (v in vec) sumSq += v * v
        val norm = kotlin.math.sqrt(sumSq.toDouble()).toFloat()
        if (norm < 1e-8f) return FloatArray(vec.size)
        return FloatArray(vec.size) { vec[it] / norm }
    }

    /** 通过内存映射加载 TFLite 模型（避免大文件复制到 Java 堆）*/
    private fun loadModelBuffer(): ByteBuffer {
        val fd = context.assets.openFd(MODEL_FILE)
        return FileInputStream(fd.fileDescriptor).channel.map(
            FileChannel.MapMode.READ_ONLY,
            fd.startOffset,
            fd.declaredLength
        ).also { fd.close() }
    }

    /**
     * 加载 SentencePiece 分词器。
     *
     * SentencePieceTokenizer 需要文件系统路径，故将 assets 中的模型复制到 cacheDir。
     * 文件仅在首次运行时复制，后续直接使用缓存。
     */
    private fun loadTokenizer(): SentencePieceTokenizer {
        val destFile = File(context.cacheDir, SPM_FILE)
        if (!destFile.exists()) {
            Log.d(TAG, "从 assets 复制 sentencepiece.model 到 ${destFile.absolutePath}")
            context.assets.open(SPM_FILE).use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
        return SentencePieceTokenizer(destFile.toPath())
    }
}
package com.ai.stargglechat.embedding

import android.app.ActivityManager
import android.content.Context
import android.os.Looper
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

/**
 * EmbeddingService
 *
 * 使用 EmbeddingGemma-2-Text-270M（.litertlm）经 LiteRT-LM EmbeddingEngine 生成文本向量。
 * 模型自带 tokenizer，无需外置 sentencepiece 模型与手工 BOS/截断逻辑。
 *
 * 依赖（gradle/libs.versions.toml）：
 *   litertlm = "com.google.ai.edge.litertlm:litertlm-android:0.20.0"
 *
 * Assets 文件（app/src/main/assets/）：
 *   - embeddinggemma-2-text-270m.litertlm（不入 git，见 app/.gitignore；来源与 SHA256 见 docs/EMBEDDING_MODEL.md）
 *
 * 进程级单例（getInstance）：引擎常驻内存 ~334MB，禁止多实例。
 * 失败语义：
 *   - 引擎未就绪 / 初始化失败 → 抛 EmbeddingUnavailableException（调用方降级为无 RAG）
 *   - 单次推理失败 → 返回全零向量（余弦恒为 0，自然不命中，沿用旧契约）
 */
class EmbeddingService private constructor(private val appContext: Context) : TextEmbedder {

    companion object {
        private const val TAG = "EmbeddingService"

        const val EMBEDDING_DIM = 768

        /**
         * EmbeddingGemma-2 非对称任务前缀（官方要求调用方手工拼接，输入需先 trim）。
         * 参考：https://developers.google.com/edge/litert-lm/embedding_models
         */
        const val PROMPT_QUERY    = "task: search query | text: "
        const val PROMPT_DOCUMENT = "task: search result | text: "
        const val PROMPT_CLASSIFY = "task: classification | text: "
        const val PROMPT_CLUSTER  = "task: clustering | text: "

        private const val MODEL_ASSET = "embeddinggemma-2-text-270m.litertlm"
        private const val MODEL_DIR = "models"
        private const val MODEL_EXPECTED_BYTES = 164_626_432L
        private const val COPY_BUFFER_BYTES = 1 shl 20
        private const val MIN_FREE_SPACE_MARGIN = 64L * 1024 * 1024

        /** memoryClass 低于该阈值的低端设备跳过加载（native 常驻 ~334MB，防崩循环）*/
        private const val MIN_MEMORY_CLASS = 128

        @Volatile
        private var instance: EmbeddingService? = null

        /** 进程级单例：双实例意味着双倍 native 内存与互相争抢 CPU（旧版两个 ViewModel 各 new 的缺陷已废弃）。 */
        fun getInstance(context: Context): EmbeddingService =
            instance ?: synchronized(this) {
                instance ?: EmbeddingService(context.applicationContext).also { instance = it }
            }
    }

    private enum class State { IDLE, INITIALIZING, READY, FAILED }

    private val lock = Any()
    private var state = State.IDLE
    private var engine: EmbeddingEngine? = null
    private var initError: Throwable? = null

    private val initScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // ── 对外公开接口 ────────────────────────────────────────────────────────────

    /** 后台预热引擎（assets 拷贝 + 模型加载可达 10s+，应在 App 启动时调用，避免首轮对话卡顿）*/
    fun warmUp() {
        initScope.launch {
            try {
                ensureReadyForEmbed()
            } catch (t: Throwable) {
                Log.e(TAG, "向量引擎预热失败（RAG 将降级为不可用）", t)
            }
        }
    }

    /** 引擎是否已就绪（仅供状态查询/等待循环使用；embed 调用无需先查询）*/
    fun isAvailable(): Boolean = synchronized(lock) { state == State.READY }

    /** 生成"查询"向量（自动拼接 PROMPT_QUERY 前缀）*/
    override fun embedQuery(text: String): FloatArray = embed(text, PROMPT_QUERY)

    /** 生成"文档"向量（自动拼接 PROMPT_DOCUMENT 前缀）*/
    override fun embedDocument(text: String): FloatArray = embed(text, PROMPT_DOCUMENT)

    /**
     * 通用向量生成接口。
     *
     * @param text   输入文本（内部自动 trim，官方要求）
     * @param prompt 任务提示前缀，默认使用 PROMPT_QUERY
     * @return L2 归一化后的 768 维向量；引擎未就绪抛 EmbeddingUnavailableException；
     *         单次推理失败返回全零向量
     */
    fun embed(text: String, prompt: String = PROMPT_QUERY): FloatArray {
        val currentEngine = ensureReadyForEmbed()

        val rawVector: FloatArray = try {
            synchronized(lock) {
                currentEngine.computeEmbedding(
                    listOf(InputData.Text(prompt + text.trim())),
                    EmbeddingOptions(normalize = true, outputSize = EMBEDDING_DIM)
                ).embedding
            }
        } catch (e: Exception) {
            Log.e(TAG, "向量推理失败，返回零向量", e)
            return FloatArray(EMBEDDING_DIM)
        }

        if (rawVector.size != EMBEDDING_DIM) {
            // MRL 输出维度意外：立即熔断置 FAILED，防止错误维度向量入库污染余弦比较
            val error = IllegalStateException("模型输出维度异常: ${rawVector.size} != $EMBEDDING_DIM")
            synchronized(lock) {
                state = State.FAILED
                initError = error
                runCatching { engine?.close() }
                engine = null
            }
            Log.e(TAG, error.message, error)
            throw EmbeddingUnavailableException(error.message ?: "模型输出维度异常", error)
        }

        return l2Normalize(rawVector)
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
        synchronized(lock) {
            runCatching { engine?.close() }
            engine = null
            initError = null
            state = State.IDLE
        }
    }

    // ── 私有实现 ────────────────────────────────────────────────────────────

    /**
     * 获取就绪引擎；未就绪则同步初始化（拷贝模型 + 加载，可达 10s+）。
     *
     * - 全程持 [lock]，保证并发调用只初始化一次；后续调用直接命中 READY/FAILED
     * - 主线程永不等待：未就绪时直接抛 EmbeddingUnavailableException（防 ANR）
     */
    private fun ensureReadyForEmbed(): EmbeddingEngine {
        synchronized(lock) {
            when (state) {
                State.READY -> return engine!!
                State.FAILED -> throw EmbeddingUnavailableException("向量引擎初始化失败", initError)
                State.IDLE, State.INITIALIZING -> {}
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                throw EmbeddingUnavailableException("向量引擎尚未就绪（主线程不等待初始化）")
            }
            try {
                state = State.INITIALIZING
                val memoryManager = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                if (memoryManager.memoryClass < MIN_MEMORY_CLASS) {
                    throw IOException("设备内存等级过低（memoryClass=${memoryManager.memoryClass}），跳过向量引擎加载")
                }
                val modelFile = ensureModelFile()
                val newEngine = EmbeddingEngine(
                    EmbeddingEngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = Backend.CPU(),
                        cacheDir = appContext.cacheDir.absolutePath,
                    )
                )
                newEngine.initialize()
                engine = newEngine
                state = State.READY
                Log.i(TAG, "向量引擎就绪（模型 ${modelFile.length()} 字节）")
                return newEngine
            } catch (t: Throwable) {
                state = State.FAILED
                initError = t
                runCatching { engine?.close() }
                engine = null
                throw EmbeddingUnavailableException("向量引擎初始化失败", t)
            }
        }
    }

    /**
     * 确保 .litertlm 模型已存在于 filesDir（litertlm 引擎要求文件系统路径）。
     *
     * - 目标：filesDir/models/embeddinggemma-2-text-270m.litertlm（filesDir 不被系统回收，cacheDir 会被清理）
     * - 校验：期望字节数（常量）+ .ok sidecar 标记；不符则重拷
     * - 原子性：先写 .tmp 再 renameTo，中断不会留下半截"合法"文件
     */
    private fun ensureModelFile(): File {
        val dir = File(appContext.filesDir, MODEL_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("无法创建模型目录: $dir")
        }
        val dest = File(dir, MODEL_ASSET)
        val marker = File(dir, "$MODEL_ASSET.ok")

        if (dest.length() == MODEL_EXPECTED_BYTES && marker.length() > 0) {
            return dest
        }
        if (dest.exists()) dest.delete()
        if (marker.exists()) marker.delete()

        val usableSpace = appContext.filesDir.usableSpace
        if (usableSpace < MODEL_EXPECTED_BYTES + MIN_FREE_SPACE_MARGIN) {
            throw IOException("磁盘空间不足：可用 $usableSpace 字节，模型需要 $MODEL_EXPECTED_BYTES 字节")
        }

        val tmp = File(dir, "$MODEL_ASSET.tmp")
        try {
            appContext.assets.open(MODEL_ASSET).use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output, COPY_BUFFER_BYTES)
                }
            }
            if (tmp.length() != MODEL_EXPECTED_BYTES) {
                throw IOException("模型拷贝不完整: ${tmp.length()} != $MODEL_EXPECTED_BYTES")
            }
            if (!tmp.renameTo(dest)) {
                throw IOException("模型文件重命名失败")
            }
            marker.writeText(MODEL_EXPECTED_BYTES.toString())
            Log.i(TAG, "模型已从 assets 复制到 ${dest.absolutePath}（$MODEL_EXPECTED_BYTES 字节）")
            return dest
        } finally {
            tmp.delete()
        }
    }

    /** L2 归一化，使向量模长为 1（引擎侧已 normalize，此处幂等兜底）*/
    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0f
        for (v in vec) sumSq += v * v
        val norm = kotlin.math.sqrt(sumSq.toDouble()).toFloat()
        if (norm < 1e-8f) return FloatArray(vec.size)
        return FloatArray(vec.size) { vec[it] / norm }
    }
}

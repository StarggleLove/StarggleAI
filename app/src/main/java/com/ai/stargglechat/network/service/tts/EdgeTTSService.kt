import com.ai.stargglechat.network.service.tts.BaseTTSService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class EdgeTTSService : BaseTTSService() {

    // SSML 模板：name 为语音角色，如 zh-CN-XiaoxiaoNeural
    private val ssmlTemplate = """
        <speak version="1.0" xmlns="http://www.w3.org/2001/10/synthesis"
               xmlns:mstts="http://www.w3.org/2001/mstts" xml:lang="zh-CN">
            <voice name="%s">
                <prosody rate="%s" pitch="%s">
                    %s
                </prosody>
            </voice>
        </speak>
    """.trimIndent()

    private val client = OkHttpClient()

    override suspend fun synthesize(
        text: String,
        voiceId: String,
        config: Map<String, Any>
    ): Pair<ByteArray?, String> {
        return withContext(Dispatchers.IO) {
            try {
                // 映射语音角色（voiceId -> 微软神经语音名称）
                val voiceName = mapVoice(voiceId)
                // 从 config 提取语速、音调、格式等
                val speed = config["speed"] as? Double ?: 1.0
                val pitch = config["pitch"] as? String ?: "+0Hz"
                val format = config["format"] as? String ?: "mp3"

                // 构建 SSML
                // 处理文本中的特殊字符，避免 SSML 解析错误
                val escapedText = text
                    .replace("&", "&amp;")
                    .replace("<", "&lt;")
                    .replace(">", "&gt;")
                    .replace("\"", "&quot;")
                    .replace("'", "&apos;")

                val ssml = String.format(
                    ssmlTemplate,
                    voiceName,
                    formatRate(speed),
                    pitch,
                    escapedText
                )

                // 构建请求体
                val jsonBody = JSONObject().apply {
                    put("ssml", ssml)
                    put("outputFormat", format)
                }

                val requestBody = jsonBody.toString()
                    .toRequestBody("application/json".toMediaType())

                // Edge TTS 公开端点（无需 Key）
                val request = Request.Builder()
                    .url("https://api.lovemytool.net/tts")  // 使用一个免费的 Edge TTS 代理 API
                    // 也可直接使用微软端点，但可能需要绕过一些限制，代理 API 更稳定
                    .post(requestBody)
                    .addHeader("Content-Type", "application/json")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val errorBody = response.body?.string() ?: "Unknown error"
                        return@withContext Pair(ByteArray(0), "Edge TTS HTTP ${response.code}: $errorBody")
                    }

                    val contentType = response.header("Content-Type") ?: ""
                    if (contentType.startsWith("audio/")) {
                        val audioBytes = response.body?.bytes()
                        if (audioBytes != null && audioBytes.isNotEmpty()) {
                            Pair(audioBytes, "")
                        } else {
                            Pair(ByteArray(0), "Edge TTS returned empty audio")
                        }
                    } else {
                        val bodyString = response.body?.string() ?: "Empty response"
                        // 有些代理可能在失败时返回 JSON，尝试解析错误信息
                        try {
                            val errorJson = JSONObject(bodyString)
                            val errorMsg = errorJson.optString("error", bodyString)
                            Pair(ByteArray(0), "Edge TTS error: $errorMsg")
                        } catch (_: Exception) {
                            Pair(ByteArray(0), "Edge TTS unexpected response: $bodyString")
                        }
                    }
                }
            } catch (e: Exception) {
                Pair(ByteArray(0), "Edge TTS exception: ${e.message}")
            }
        }
    }

    // 将我们自定义的 voiceId 映射为微软神经语音名称
    private fun mapVoice(voiceId: String): String {
        return when (voiceId) {
            "female-warm" -> "zh-CN-XiaoxiaoNeural"
            "female-clear" -> "zh-CN-YunjianNeural"
            "male-deep" -> "zh-CN-YunxiNeural"
            "male-bright" -> "zh-CN-YunyangNeural"
            "child" -> "zh-CN-XiaoyiNeural"
            "elderly" -> "zh-CN-YunyeNeural"
            "english" -> "en-US-JennyNeural"
            else -> {
                // 如果 voiceId 已经是微软的完整名称（如 zh-CN-XiaoxiaoNeural），直接使用
                if (voiceId.contains("Neural")) voiceId else "zh-CN-XiaoxiaoNeural"
            }
        }
    }

    // 将速度值（0.5-2.0）转换为 SSML 的 rate 属性
    private fun formatRate(speed: Double): String {
        val percentage = ((speed - 1.0) * 100).toInt()
        return when {
            percentage == 0 -> "default"
            percentage > 0 -> "+${percentage}%"
            else -> "${percentage}%" // 负数自带 -
        }
    }
}
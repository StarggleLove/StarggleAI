import android.util.Base64
import android.util.Log
import com.ai.stargglechat.network.service.tts.BaseTTSService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.TimeUnit

class AliyunTTSService(private val apiKey: String) : BaseTTSService() {

    companion object {
        const val BASE_URL = "https://dashscope.aliyuncs.com/api/v1/services/aigc/multimodal-generation/generation"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun synthesize(
        text: String,
        voiceId: String,
        config: Map<String, Any>
    ): Pair<ByteArray?, String> {
        val actualVoice = mapVoice(voiceId)
        val model = config["model"] as? String
            ?: throw IllegalArgumentException("Model is required for Aliyun TTS")
        val languageType = config["language_type"] as? String ?: "Chinese"

        // 注意：官方示例没有 parameters，我们先不带 parameters
        val payload = JSONObject().apply {
            put("model", model)
            put("input", JSONObject().apply {
                put("text", text)
                put("voice", actualVoice)
                put("language_type", languageType)
            })
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(BASE_URL)
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .addHeader("Authorization", "Bearer $apiKey")
                    .addHeader("Content-Type", "application/json")
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val error = response.body?.string() ?: "Unknown error"
                        Pair(ByteArray(0), "Aliyun TTS error ${response.code}: $error")
                    } else {
                        val responseBodyString = response.body?.string() ?: ""
                        Log.d("AliyunTTS", "Response body: $responseBodyString")

                        try {
                            val data = JSONObject(responseBodyString)
                            val output = data.optJSONObject("output")
                            if (output == null) {
                                return@withContext Pair(ByteArray(0), "Invalid response: missing output")
                            }
                            val audioObj = output.optJSONObject("audio")
                            if (audioObj == null) {
                                return@withContext Pair(ByteArray(0), "Invalid response: missing audio object")
                            }

                            // 优先从 url 下载
                            val audioUrl = audioObj.optString("url", null)
                            if (!audioUrl.isNullOrEmpty()) {
                                downloadAudio(audioUrl)
                            } else {
                                // 否则尝试从 data 字段解码 base64
                                val audioB64 = audioObj.optString("data", null)
                                if (!audioB64.isNullOrEmpty()) {
                                    val cleanBase64 = if (audioB64.startsWith("data:audio/")) {
                                        audioB64.substringAfter("base64,")
                                    } else {
                                        audioB64
                                    }
                                    val audioBytes = Base64.decode(cleanBase64, Base64.DEFAULT)
                                    Pair(audioBytes, "")
                                } else {
                                    Pair(ByteArray(0), "No audio data in response")
                                }
                            }
                        } catch (e: Exception) {
                            Pair(ByteArray(0), "Failed to parse audio: ${e.message}")
                        }
                    }
                }
            } catch (e: SocketTimeoutException) {
                Pair(ByteArray(0), "Synthesize request timeout: ${e.message}")
            } catch (e: Exception) {
                Pair(ByteArray(0), e.message ?: "Network error")
            }
        }
    }

    private suspend fun downloadAudio(audioUrl: String): Pair<ByteArray?, String> {
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(audioUrl).build()
                client.newCall(request).execute().use { resp ->
                    if (resp.isSuccessful) Pair(resp.body?.bytes(), "")
                    else Pair(ByteArray(0), "Download failed: ${resp.code}")
                }
            } catch (e: SocketTimeoutException) {
                Pair(ByteArray(0), "Audio download timeout: ${e.message}")
            } catch (e: Exception) {
                Pair(ByteArray(0), e.message ?: "Download error")
            }
        }
    }

    private fun mapVoice(voiceId: String): String {
        val official = setOf("Cherry", "Pony", "Harry", "Emily", "Ethan", "Serena", "Ava", "Oliver", "Emma", "Liam")
        if (voiceId in official) return voiceId
        val map = mapOf(
            "female-warm" to "Cherry",
            "female-clear" to "Serena",
            "male-deep" to "Harry",
            "male-bright" to "Oliver",
            "child" to "Pony",
            "elderly" to "Emily",
            "english" to "Ava"
        )
        return map[voiceId] ?: "Cherry"
    }
}
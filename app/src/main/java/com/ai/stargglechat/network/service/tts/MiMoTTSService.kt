// services/tts/MiMoTTSService.kt
import android.util.Base64
import com.ai.stargglechat.network.service.tts.BaseTTSService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

class MiMoTTSService(private val apiKey: String) : BaseTTSService() {

    companion object {
        const val BASE_URL = "https://api.xiaomimimo.com/v1"
    }

    private val client = OkHttpClient()

    override suspend fun synthesize(text: String, voiceId: String, config: Map<String, Any>): Pair<ByteArray?, String> {
        val headers = mapOf(
            "Authorization" to "Bearer $apiKey",
            "Content-Type" to "application/json"
        )

        val actualVoice = mapVoice(voiceId)
        val styledText = buildStyledText(text, config)

        val messages = org.json.JSONArray()
        val userHint = config["user_hint"] as? String
        if (!userHint.isNullOrEmpty()) {
            messages.put(JSONObject().apply {
                put("role", "user")
                put("content", userHint)
            })
        }
        messages.put(JSONObject().apply {
            put("role", "assistant")
            put("content", styledText)
        })

        val requestedFormat = config["format"] as? String ?: "mp3"
        val apiFormat = if (requestedFormat in listOf("wav", "pcm16")) requestedFormat else "wav"

        val payload = JSONObject().apply {
            put("model", config["model"] ?: "mimo-v2-tts")
            put("messages", messages)
            put("audio", JSONObject().apply {
                put("format", apiFormat)
                put("voice", actualVoice)
            })
        }

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url("$BASE_URL/chat/completions")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .apply { headers.forEach { (k, v) -> addHeader(k, v) } }
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val error = response.body?.string() ?: "Unknown error"
                        Pair(ByteArray(0), "MiMo TTS error ${response.code}: $error")
                    } else {
                        val data = JSONObject(response.body?.string() ?: "")
                        val choices = data.optJSONArray("choices")
                        if (choices == null || choices.length() == 0) {
                            Pair(ByteArray(0), "No choices in response")
                        } else {
                            val message = choices.getJSONObject(0).optJSONObject("message")
                            val audioObj = message?.optJSONObject("audio")
                            val audioB64 = audioObj?.optString("data", "")
                            if (audioB64.isNullOrEmpty()) {
                                Pair(ByteArray(0), "No audio data in response")
                            } else {
                                val audioBytes = Base64.decode(audioB64, Base64.DEFAULT)
                                Pair(audioBytes, "")
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Pair(ByteArray(0), e.message ?: "Network error")
            }
        }
    }

    private fun mapVoice(voiceId: String): String {
        val official = setOf("mimo_default", "default_zh", "default_en")
        if (voiceId in official) return voiceId
        val map = mapOf(
            "female-warm" to "default_zh",
            "female-clear" to "default_zh",
            "male-deep" to "default_zh",
            "male-bright" to "default_zh",
            "child" to "default_zh",
            "elderly" to "default_zh",
            "english" to "default_en"
        )
        return map[voiceId] ?: "mimo_default"
    }

    private fun buildStyledText(text: String, config: Map<String, Any>): String {
        val parts = mutableListOf<String>()
        val speed = config["speed"] as? Double ?: 1.0
        if (speed > 1.2) parts.add("变快")
        else if (speed < 0.9) parts.add("变慢")
        val style = config["style"] as? String
        if (!style.isNullOrEmpty()) parts.add(style)
        return if (parts.isNotEmpty()) {
            "<style>${parts.joinToString(" ")}</style>$text"
        } else text
    }
}
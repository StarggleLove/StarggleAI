package com.ai.stargglechat.network.service.tts

// services/tts/BaseTTSService.kt
abstract class BaseTTSService {
    abstract suspend fun synthesize(text: String, voiceId: String, config: Map<String, Any>): Pair<ByteArray?, String>
    // 返回 (音频字节数组, 错误信息)，成功时错误信息为空字符串
}
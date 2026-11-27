// data/service/ChatTTSService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.services.tts.TTSManager

/**
 * TTS 聊天服务（对应原 ai_tts_controller.py 逻辑）
 * 封装 TTS 合成调用，供 ViewModel 使用
 */
class ChatTTSService(
    private val ttsManager: TTSManager
) {

    companion object {
        private const val TAG = "ChatTTSService"
    }

    /**
     * 合成语音
     * @param text           待合成文本
     * @param userIdEnc      加密的用户 ID
     * @param roleId         角色 ID
     * @param messageId      消息 ID（可选）
     * @param voiceId        指定音色 ID（可选）
     * @param provider       指定提供商（可选）
     * @param speed          语速，默认 1.0
     * @param audioFormat    音频格式，默认 "mp3"
     * @return Triple<ByteArray?, String, String>  (音频字节数组, 任务ID, 错误信息)
     */
    suspend fun synthesize(
        text: String,
        userIdEnc: String,
        roleId: String,
        messageId: String? = null,
        voiceId: String? = null,
        provider: String? = null,
        speed: Double = 1.0,
        audioFormat: String = "mp3"
    ): Triple<ByteArray?, String, String> {
        AppLogger.d(TAG, "开始合成语音: text length=${text.length}, roleId=$roleId")
        val result = ttsManager.synthesize(
            text = text,
            userId = userIdEnc,
            roleId = roleId,
            messageId = messageId,
            voiceIdInput = voiceId,
            providerInput = provider,
            speed = speed,
            audioFormat = audioFormat
        )
        val (audioBytes, taskId, errorMessage) = result
        if (errorMessage.isNotEmpty()) {
            AppLogger.e(TAG, "语音合成失败: taskId=$taskId, error=$errorMessage")
        } else {
            AppLogger.d(TAG, "语音合成成功: taskId=$taskId, audio size=${audioBytes?.size ?: 0}")
        }
        return result
    }
}
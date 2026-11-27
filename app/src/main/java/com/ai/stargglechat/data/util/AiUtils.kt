package com.ai.stargglechat.data.util

import android.util.Log
import com.ai.stargglechat.data.model.CommonDialogueDTO
import com.ai.stargglechat.data.model.Dialogue
import kotlin.text.iterator

object AiUtils {
    private const val TAG = "AiUtils"

    /**
     * 从对话记录构建历史消息
     * 对应 Python: build_history_from_dialogues(dialogues: List[Dict], max_pairs=5)
     *
     * @param dialogues 对话记录列表（每条包含 user_dialogue / system_dialogue）
     * @param maxPairs 最多取最近几对对话
     * @return 历史消息列表（CommonDialogueDTO）
     */
    fun buildHistoryFromDialogues(
        dialogues: List<Dialogue>,
        maxPairs: Int = 5
    ): List<CommonDialogueDTO> {
        return dialogues
            .takeLast(maxPairs)                  // 只取最近几对
            .filter { it.userDialogue != null || it.systemDialogue != null } // 至少有一方有内容
            .map { dialogue ->
                CommonDialogueDTO(
                    userDialogue = dialogue.userDialogue,
                    systemDialogue = dialogue.systemDialogue
                )
            }
    }

    /**
     * 估算文本的 token 数量
     * 规则：1个中文汉字≈1.3 token，1个英文单词≈1.3 token
     * 对应 Python: estimate_tokens(text: str) -> int
     */
    fun estimateTokens(text: String?): Int {
        if (text.isNullOrBlank()) return 0

        var chineseChars = 0
        var englishWords = 0
        var inWord = false

        for (char in text) {
            if (char in '\u4e00'..'\u9fff') {
                chineseChars++
                inWord = false
            } else if (char.isLetter()) {
                if (!inWord) {
                    englishWords++
                    inWord = true
                }
            } else {
                inWord = false
            }
        }

        return (chineseChars * 1.3 + englishWords * 1.3).toInt()
    }

    /**
     * 根据 token 数量截断文本
     * 对应 Python: truncate_text_by_tokens(text: str, max_tokens: int) -> str
     */
    fun truncateTextByTokens(text: String?, maxTokens: Int): String? {
        if (text.isNullOrBlank()) return text
        if (estimateTokens(text) <= maxTokens) return text

        val truncateLength = (text.length * 0.9).toInt()
        val truncated = if (truncateLength < text.length) {
            text.substring(0, truncateLength) + "...[已截断]"
        } else {
            text
        }

        Log.d(TAG, "文本已截断，原长度：${text.length}，新长度：${truncated.length}")
        return truncated
    }

    /**
     * 构建系统提示词（System Prompt）
     * 对应 Python: build_system_prompt(...) -> str
     */
    fun buildSystemPrompt(
        userName: String,
        roleName: String,
        userBasicInfo: String? = null,
        roleBasicInfo: String? = null,
        sceneContext: String? = null
    ): String {
        val sb = StringBuilder()
        sb.appendLine("角色设定：")
        sb.appendLine("用户：$userName")

        if (!userBasicInfo.isNullOrBlank()) {
            sb.appendLine("用户信息：$userBasicInfo")
        }

        sb.appendLine("角色：$roleName")

        if (!roleBasicInfo.isNullOrBlank()) {
            sb.appendLine("角色信息：$roleBasicInfo")
        }

        if (!sceneContext.isNullOrBlank()) {
            sb.appendLine("场景：$sceneContext")
        }

        sb.appendLine()
        sb.append("请根据以上设定进行自然的对话。")
        return sb.toString()
    }
}
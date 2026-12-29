// data/util/MemorySourceHash.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import java.security.MessageDigest

/**
 * 记忆总结源消息版本戳（并行总结的晚到结果校验用）。
 *
 * 只哈希「这一轮的内容身份」：用户文本、角色回复文本、活跃变体下标。
 * 故意排除 isRefinedSummary / refiningDialogue / dialogueTime / isRefined 等精炼相关字段——
 * 总结任务自身会修改它们，纳入会导致任务自我失效；
 * 编辑、撤回、重回、切换变体都会改变三个字段之一，从而让晚到结果被丢弃。
 */
object MemorySourceHash {

    fun of(history: UserDialogueHistoryEntity): String {
        val payload = buildString {
            appendField(history.userDialogue)
            appendField(history.systemDialogue)
            append(history.systemDialogueVariantIndex?.toString() ?: "null")
        }
        return sha256Hex(payload)
    }

    /** 显式区分 null 与空串，字段间用不可能出现在自然文本里的分隔符 */
    private fun StringBuilder.appendField(value: String?) {
        if (value == null) {
            append("N;")
        } else {
            append("S").append(value.length).append(':').append(value).append(';')
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}

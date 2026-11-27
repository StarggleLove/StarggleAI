// data/util/MessageVariants.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import org.json.JSONArray

/**
 * 回复候选变体的纯函数工具（「换一个」多候选、左右切换）。
 *
 * 约定：
 *  - 变体以 JSON 字符串数组存于 [UserDialogueHistoryEntity.systemDialogueVariants]，
 *    活跃下标存于 [UserDialogueHistoryEntity.systemDialogueVariantIndex]；
 *  - [UserDialogueHistoryEntity.systemDialogue] 永远是活跃候选：切换变体即把它写回，
 *    prompt 历史、总结、向量、导出等既有读路径零改动自动跟随；
 *  - 变体数组只追加不删改单条（撤回/删除走既有行级删除）。
 */
object MessageVariants {

    /** 解析变体数组；空/畸形 JSON 容错返回 emptyList。 */
    fun decode(entity: UserDialogueHistoryEntity): List<String> = decodeJson(entity.systemDialogueVariants)

    /** 从 JSON 字符串解析变体列表（Map 传输路径用）；空/畸形容错。 */
    fun decodeJson(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
    }

    /** Map 传输路径读取活跃下标：缺失/越界一律归 0（UI 显示口径与 DB 一致）。 */
    fun normalizeIndex(index: Int?, count: Int): Int = when {
        count <= 0 -> 0
        index == null || index < 0 || index >= count -> 0
        else -> index
    }

    fun encode(variants: List<String>): String = JSONArray(variants).toString()

    /**
     * 「重回」前快照：把当前回复收进变体数组，保证换一个之后旧回复仍可切回。
     * 仅当本次回复已成功（isSuccess=1）且非空且变体数组尚未建立时初始化；
     * 已有变体数组（后续换一个）或失败/空回复（错误文案不进候选）则原样返回。
     */
    fun snapshotBeforeRegenerate(entity: UserDialogueHistoryEntity): UserDialogueHistoryEntity {
        val canSnapshot = entity.isSuccess == "1" &&
            !entity.systemDialogue.isNullOrBlank() &&
            decode(entity).isEmpty()
        if (!canSnapshot) return entity
        return entity.copy(
            systemDialogueVariants = encode(listOf(entity.systemDialogue ?: "")),
            systemDialogueVariantIndex = 0
        )
    }

    /**
     * 生成成功后追加新候选（重回路径）。返回的实体已带新的 variants 与 index；
     * systemDialogue/outmsg 由调用方一并写。
     */
    fun appendedWith(entity: UserDialogueHistoryEntity, newContent: String): UserDialogueHistoryEntity {
        val variants = decode(entity) + newContent
        return entity.copy(
            systemDialogueVariants = encode(variants),
            systemDialogueVariantIndex = variants.lastIndex
        )
    }

    /**
     * 切换活跃变体：越界返回 null（调用方按无操作处理）；
     * 命中则把选中内容写回 systemDialogue 并更新 index。
     */
    fun switchedTo(entity: UserDialogueHistoryEntity, newIndex: Int): UserDialogueHistoryEntity? {
        val variants = decode(entity)
        if (newIndex !in variants.indices) return null
        return entity.copy(
            systemDialogue = variants[newIndex],
            systemDialogueVariantIndex = newIndex
        )
    }

    /**
     * 编辑同步：把编辑内容同时写回 systemDialogue 与活跃变体位，
     * 保证「切走再切回」编辑仍在。无变体数组或 index 越界时返回 null
     * （调用方维持原 copy(systemDialogue=...) 行为）。
     */
    fun editedActive(entity: UserDialogueHistoryEntity, newContent: String): UserDialogueHistoryEntity? {
        val variants = decode(entity).toMutableList()
        val index = entity.systemDialogueVariantIndex
        if (index == null || index !in variants.indices) return null
        variants[index] = newContent
        return entity.copy(
            systemDialogue = newContent,
            systemDialogueVariants = encode(variants)
        )
    }
}

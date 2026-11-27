package com.ai.stargglechat.data.backup.work

/**
 * 为"没有任何聊天记录的导入场景"合成一条最小历史行。
 *
 * 必须显式写入 scene_id：该列在实体中可空，不会进入 NOT NULL 必填过滤，
 * 但 CleanupService 依赖它判断场景是否孤儿，缺失会导致导入场景在下次启动被删除。
 */
object OpeningHistoryFactory {
    data class Column(
        val name: String,
        val type: String,
        val notNull: Boolean,
        val hasDefault: Boolean,
        val pk: Boolean
    )

    fun build(
        columns: List<Column>,
        roomId: String,
        userId: String,
        sceneId: String,
        now: Long
    ): Map<String, Any?> {
        val values = linkedMapOf<String, Any?>()
        columns.filter { it.notNull && !it.hasDefault && !it.pk }.forEach { column ->
            values[column.name] = when (column.name) {
                "room_id" -> roomId
                "user_id" -> userId
                "role_name" -> "旁白"
                "role_head_img" -> ""
                "chat_no" -> "0"
                "dialogue_time" -> now
                else -> if (column.type.contains("INT", ignoreCase = true)) 0L else ""
            }
        }
        // 无论是否 NOT NULL，只要表里有 scene_id 就必须带上
        if (columns.any { it.name == "scene_id" }) {
            values["scene_id"] = sceneId
        }
        return values
    }
}

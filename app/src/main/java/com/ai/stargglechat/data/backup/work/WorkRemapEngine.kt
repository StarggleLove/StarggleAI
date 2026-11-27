package com.ai.stargglechat.data.backup.work

/**
 * 单作品导入的纯 ID 重映射规则（不依赖 Android/Room，便于单测）。
 *
 * 规则来源：
 * - 作品级 id：room_id / scene_id / room_history_id 全部换新；
 * - 单列主键表：整表 id 换新（避免重复导入覆盖）；
 * - NPC role_id（room_map_role_info）单独一套映射，供记忆/任务/recent_npc_ids 引用；
 * - 文本列中的历史 id（TEXT/INT）一并映射；
 * - 快照 JSON 中的 id 通过全局字符串替换重写。
 */
data class WorkRemap(
    val newRoomId: String,
    val activeUserId: String,
    val sourceRoomId: String,
    val sourceUserId: String,
    val sceneIds: Map<String, String>,
    val historyIds: Map<Int, Int>,
    /** key = "table.column"，value = oldId -> newId */
    val idMaps: Map<String, Map<String, String>>,
    /** NPC 角色 id 映射（room_map_role_info.role_id） */
    val npcRoleIds: Map<String, String>
)

object WorkRemapEngine {
    const val NARRATOR_ID = "999"

    val ROOM_TABLES = listOf(
        "room_card",
        "room_card_scene",
        "room_members",
        "room_dialogue_history",
        "room_dialogue_history_summary",
        "room_dialogue_events",
        "room_adventure_snapshot",
        "room_map",
        "room_map_role_info",
        "room_map_role_memory",
        "room_rag_index",
        "entity_event_memory",
        "adventure_foreshadowing",
        "room_role_task",
        "adventure_dungeon",
        "adventure_actor_scheme",
        "adventure_golden_finger",
        "adventure_world_outline",
        "room_map_power",
        "room_map_monster",
        "room_map_item",
        "room_map_equip",
        "room_monster_scene_state"
    )

    /** 引用列 -> 被引用表的 idMap key */
    private val REFERENCE_KEYS = mapOf(
        "room_map.parent_map_id" to "room_map.map_id",
        "room_map_role_info.now_map_id" to "room_map.map_id",
        "room_map_power.map_id" to "room_map.map_id",
        "room_map_monster.map_id" to "room_map.map_id",
        "room_map_item.map_id" to "room_map.map_id",
        "room_map_equip.map_id" to "room_map.map_id",
        "room_role_task.parent_task_id" to "room_role_task.task_id",
        "adventure_dungeon.bound_foreshadow_id" to "adventure_foreshadowing.foreshadow_id",
        "adventure_foreshadowing.parent_foreshadow_id" to "adventure_foreshadowing.foreshadow_id",
        "adventure_foreshadowing.escalated_to_id" to "adventure_foreshadowing.foreshadow_id",
        "adventure_foreshadowing.dungeon_id" to "adventure_dungeon.dungeon_id",
        "room_monster_scene_state.monster_id" to "room_map_monster.monster_id"
    )

    /** 引用 NPC role_id 的表 */
    private val NPC_ROLE_TABLES = setOf(
        "room_map_role_info",
        "room_map_role_memory",
        "room_role_task"
    )

    /** 历史 id 引用列（TEXT 或 INT） */
    private val HISTORY_REF_COLUMNS = mapOf(
        "room_dialogue_history_summary" to setOf("room_history_id"),
        "room_dialogue_events" to setOf("source_history_id"),
        "room_map_role_memory" to setOf("history_id"),
        "room_rag_index" to setOf("room_history_id"),
        "entity_event_memory" to setOf("room_history_id"),
        "adventure_foreshadowing" to setOf("room_history_id"),
        "adventure_actor_scheme" to setOf("updated_round_id")
    )

    private val SNAPSHOT_JSON_COLUMNS = setOf(
        "adventure_snapshot",
        "assets_snapshot",
        "tasks_snapshot",
        "actor_schemes_snapshot",
        "dungeon_snapshot",
        "golden_finger_snapshot",
        "outline_snapshot"
    )

    /** 场景/历史行内的状态 JSON（可能内嵌 room/scene/NPC 长 id） */
    private val EXTRA_JSON_TABLES = mapOf(
        "room_card_scene" to setOf("character_snapshot", "plot_preview_state"),
        "room_dialogue_history" to setOf(
            "player_snapshot",
            "character_snapshot",
            "plot_preview_state",
            "player_plan",
            "chapter_preview_intents"
        )
    )

    fun remapRow(
        table: String,
        columns: List<String>,
        row: List<Any?>,
        remap: WorkRemap
    ): List<Any?> = columns.mapIndexed { index, column ->
        remapValue(table, column, row.getOrNull(index), remap)
    }

    fun remapValue(table: String, column: String, value: Any?, remap: WorkRemap): Any? {
        if (value == null) return null
        val text = value.toString()

        if (table == "room_card" && column == "room_name") {
            return if (text.endsWith("（导入）")) text else text + "（导入）"
        }
        if ((table == "room_card" || table == "room_card_scene") && column == "scene_type") {
            return "private"
        }
        if (table == "room_dialogue_history" && column == "recent_npc_ids") {
            return text.split(",")
                .joinToString(",") { item ->
                    val key = item.trim()
                    when {
                        key.isBlank() -> key
                        key == NARRATOR_ID -> key
                        else -> remap.npcRoleIds[key] ?: key
                    }
                }
        }
        if (table == "room_dialogue_history" && column == "role_id") {
            return value
        }
        if (table == "room_dialogue_history" && column == "room_history_id") {
            return remapHistoryId(value, remap) ?: value
        }

        return when (column) {
            "room_id" -> remap.newRoomId
            "user_id" -> remap.activeUserId
            "scene_id" -> remap.sceneIds[text] ?: value
            else -> remapColumn(table, column, value, remap)
        }
    }

    private fun remapColumn(table: String, column: String, value: Any?, remap: WorkRemap): Any? {
        val text = value.toString()

        // 主线任务/事件日志以「玩家 userId」作为 role_id 写入；跨账号导入时必须换成新用户
        if (table == "room_role_task" && column == "role_id" && text == remap.sourceUserId) {
            return remap.activeUserId
        }
        if (table in NPC_ROLE_TABLES && column == "role_id") {
            return remap.npcRoleIds[text] ?: value
        }
        if (HISTORY_REF_COLUMNS[table]?.contains(column) == true) {
            return remapHistoryId(value, remap) ?: value
        }
        val referenceKey = REFERENCE_KEYS["$table.$column"]
        if (referenceKey != null) {
            return remap.idMaps[referenceKey]?.get(text) ?: value
        }
        val ownKey = "$table.$column"
        remap.idMaps[ownKey]?.let { map ->
            return map[text] ?: value
        }
        if (table == "room_adventure_snapshot" && column in SNAPSHOT_JSON_COLUMNS) {
            return rewriteIdsInJson(text, buildGlobalStringMap(remap), remap.historyIds)
        }
        if (table in EXTRA_JSON_TABLES && column in EXTRA_JSON_TABLES.getValue(table)) {
            return rewriteIdsInJson(text, buildGlobalStringMap(remap), remap.historyIds)
        }
        return value
    }

    private fun remapHistoryId(value: Any?, remap: WorkRemap): Int? {
        val old = when (value) {
            is Int -> value
            is Long -> value.toInt()
            is Number -> value.toInt()
            is String -> value.toIntOrNull()
            else -> null
        } ?: return null
        return remap.historyIds[old]
    }

    /**
     * 快照 JSON 的字符串 id 替换表。
     * 只收雪碧 id/场景 id 等"长且唯一"的值，history 的 Int 由 [rewriteIdsInJson] 按键名处理，
     * 避免把 turn_sequence、属性数字等普通数值误替换。
     */
    fun buildGlobalStringMap(remap: WorkRemap): Map<String, String> {
        val map = linkedMapOf<String, String>()
        map[remap.sourceRoomId] = remap.newRoomId
        map[remap.sourceUserId] = remap.activeUserId
        remap.sceneIds.forEach { (old, new) -> map[old] = new }
        remap.idMaps.values.forEach { idMap -> map.putAll(idMap) }
        map.putAll(remap.npcRoleIds)
        return map.entries
            .filter { it.key.isNotBlank() }
            .sortedByDescending { it.key.length }
            .associate { it.key to it.value }
    }

    fun rewriteIdsInJson(
        json: String,
        mapping: Map<String, String>,
        historyIds: Map<Int, Int>
    ): String {
        var result = json
        mapping.forEach { (old, new) ->
            if (old == new || old.isBlank()) return@forEach
            result = result.replace(old, new)
        }
        if (historyIds.isNotEmpty()) {
            result = HISTORY_KEY_PATTERN.replace(result) { match ->
                val old = match.groupValues[2].toIntOrNull()
                val new = old?.let { historyIds[it] }
                if (new == null) match.value else match.groupValues[1] + new + match.groupValues[3]
            }
        }
        return result
    }

    private val HISTORY_KEY_PATTERN = Regex(
        "(\"(?:updatedRoundId|historyId|roomHistoryId|sourceHistoryId)\"\\s*:\\s*\"?)(\\d+)(\"?)"
    )
}

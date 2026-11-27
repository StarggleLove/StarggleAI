package com.ai.stargglechat.data.backup.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkRemapEngineTest {

    private fun remap() = WorkRemap(
        newRoomId = "900000000000000001",
        activeUserId = "local_user",
        sourceRoomId = "room_old",
        sourceUserId = "old_user",
        sceneIds = mapOf("scene_old" to "900000000000000002"),
        historyIds = mapOf(1 to 1001, 2 to 1002),
        idMaps = mapOf(
            "room_map.map_id" to mapOf("map_old" to "900000000000000010"),
            "room_role_task.task_id" to mapOf("task_old" to "900000000000000020"),
            "adventure_foreshadowing.foreshadow_id" to mapOf("fs_old" to "900000000000000030"),
            "adventure_dungeon.dungeon_id" to mapOf("dg_old" to "900000000000000040")
        ),
        npcRoleIds = mapOf("npc_old" to "900000000000000050")
    )

    @Test
    fun `history row remaps room scene ids and narrator is preserved`() {
        val columns = listOf(
            "room_history_id", "room_id", "user_id", "scene_id",
            "role_id", "role_name", "recent_npc_ids"
        )
        val row = listOf<Any?>(
            2, "room_old", "old_user", "scene_old",
            "999", "旁白", "npc_old,999"
        )

        val result = WorkRemapEngine.remapRow("room_dialogue_history", columns, row, remap())

        assertEquals(1002, result[0])
        assertEquals("900000000000000001", result[1])
        assertEquals("local_user", result[2])
        assertEquals("900000000000000002", result[3])
        assertEquals("999", result[4])
        assertEquals("900000000000000050,999", result[6])
    }

    @Test
    fun `text history reference is remapped`() {
        val columns = listOf("dialogue_summary_id", "room_history_id", "room_id")
        val row = listOf<Any?>("sum_1", "1", "room_old")

        val result = WorkRemapEngine.remapRow(
            "room_dialogue_history_summary", columns, row, remap()
        )

        assertEquals(1001, result[1])
        assertEquals("900000000000000001", result[2])
    }

    @Test
    fun `map and task references follow their parent ids`() {
        val mapRow = WorkRemapEngine.remapRow(
            "room_map",
            listOf("map_id", "parent_map_id", "room_id"),
            listOf<Any?>("map_old", null, "room_old"),
            remap()
        )
        assertEquals("900000000000000010", mapRow[0])

        val taskRow = WorkRemapEngine.remapRow(
            "room_role_task",
            listOf("task_id", "parent_task_id", "role_id", "room_id"),
            listOf<Any?>("task_old", "task_old", "npc_old", "room_old"),
            remap()
        )
        assertEquals("900000000000000020", taskRow[0])
        assertEquals("900000000000000020", taskRow[1])
        assertEquals("900000000000000050", taskRow[2])
    }

    @Test
    fun `foreshadow and dungeon cross references are remapped`() {
        val row = WorkRemapEngine.remapRow(
            "adventure_foreshadowing",
            listOf("foreshadow_id", "parent_foreshadow_id", "dungeon_id", "room_history_id", "room_id"),
            listOf<Any?>("fs_old", "fs_old", "dg_old", 2, "room_old"),
            remap()
        )
        assertEquals("900000000000000030", row[0])
        assertEquals("900000000000000030", row[1])
        assertEquals("900000000000000040", row[2])
        assertEquals(1002, row[3])
    }

    @Test
    fun `snapshot json rewrites ids but not ordinary numbers`() {
        val json = """{"roomId":"room_old","sceneId":"scene_old","userId":"old_user",""" +
            """"updatedRoundId":2,"turnSequence":3,"hp":30,"note":"keep 2 hits"}"""

        val result = WorkRemapEngine.remapRow(
            "room_adventure_snapshot",
            listOf("snapshot_id", "adventure_snapshot", "room_id"),
            listOf<Any?>("snap_old", json, "room_old"),
            remap()
        )[1] as String

        assertTrue(result.contains("900000000000000001"))
        assertTrue(result.contains("900000000000000002"))
        assertTrue(result.contains("local_user"))
        assertTrue(result.contains("\"updatedRoundId\":1002"))
        assertTrue(result.contains("\"turnSequence\":3"))
        assertTrue(result.contains("\"hp\":30"))
        assertTrue(result.contains("keep 2 hits"))
        assertFalse(result.contains("room_old"))
    }

    @Test
    fun `imported work is forced private and renamed`() {
        val card = WorkRemapEngine.remapRow(
            "room_card",
            listOf("room_id", "user_id", "room_name", "scene_type"),
            listOf<Any?>("room_old", "old_user", "测试作品", "public"),
            remap()
        )
        assertEquals("测试作品（导入）", card[2])
        assertEquals("private", card[3])
    }

    @Test
    fun `player owned task role id follows the importing user`() {
        val row = WorkRemapEngine.remapRow(
            "room_role_task",
            listOf("task_id", "role_id", "room_id"),
            listOf<Any?>("task_old", "old_user", "room_old"),
            remap()
        )
        assertEquals("local_user", row[1])
    }

    @Test
    fun `import suffix is not duplicated`() {
        val card = WorkRemapEngine.remapRow(
            "room_card",
            listOf("room_id", "room_name"),
            listOf<Any?>("room_old", "测试（导入）"),
            remap()
        )
        assertEquals("测试（导入）", card[1])
    }

    @Test
    fun `blank scene stays blank`() {
        val row = WorkRemapEngine.remapRow(
            "room_map",
            listOf("map_id", "scene_id"),
            listOf<Any?>("map_old", ""),
            remap()
        )
        assertEquals("", row[1])
    }
}

package com.ai.stargglechat.data.backup.work

import org.junit.Assert.assertEquals
import org.junit.Test

class OpeningHistoryFactoryTest {

    private val schema = listOf(
        OpeningHistoryFactory.Column("room_history_id", "INTEGER", true, false, true),
        OpeningHistoryFactory.Column("room_id", "TEXT", true, false, false),
        OpeningHistoryFactory.Column("user_id", "TEXT", true, false, false),
        // scene_id 在实体中可空：必须靠显式写入，而不是 NOT NULL 过滤
        OpeningHistoryFactory.Column("scene_id", "TEXT", false, false, false),
        OpeningHistoryFactory.Column("role_name", "TEXT", true, false, false),
        OpeningHistoryFactory.Column("role_head_img", "TEXT", true, false, false),
        OpeningHistoryFactory.Column("chat_no", "TEXT", true, false, false),
        OpeningHistoryFactory.Column("is_success", "TEXT", false, true, false),
        OpeningHistoryFactory.Column("dialogue_time", "INTEGER", false, true, false)
    )

    @Test
    fun `nullable scene id is always written for cleanup safety`() {
        val values = OpeningHistoryFactory.build(
            schema, roomId = "room_new", userId = "user_new", sceneId = "scene_new", now = 42L
        )

        assertEquals("scene_new", values["scene_id"])
    }

    @Test
    fun `required columns are filled and pk is omitted`() {
        val values = OpeningHistoryFactory.build(
            schema, roomId = "room_new", userId = "user_new", sceneId = "scene_new", now = 42L
        )

        assertEquals("room_new", values["room_id"])
        assertEquals("user_new", values["user_id"])
        assertEquals("旁白", values["role_name"])
        assertEquals("0", values["chat_no"])
        assertEquals(false, values.containsKey("room_history_id"))
    }

    @Test
    fun `unknown required integer column defaults to zero`() {
        val extended = schema + OpeningHistoryFactory.Column(
            "unknown_counter", "INTEGER", true, false, false
        )
        val values = OpeningHistoryFactory.build(
            extended, roomId = "r", userId = "u", sceneId = "s", now = 1L
        )

        assertEquals(0L, values["unknown_counter"])
    }
}

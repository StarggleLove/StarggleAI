package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Test

class UserDataMigrationPlannerTest {

    @Test
    fun `only tables with user_id are migrated`() {
        val schema = mapOf(
            "room_card" to listOf("room_id", "user_id", "room_name"),
            "role_card" to listOf("role_id", "user_id"),
            "ai_switch" to listOf("switch_id", "value"),
            "emotion_vector_info" to listOf("emotion_id", "vector"),
            "room_master_table" to listOf("id", "identity_hash"),
            "sqlite_sequence" to listOf("name", "seq"),
            "android_metadata" to listOf("locale")
        )

        assertEquals(
            listOf("role_card", "room_card"),
            UserDataMigrationPlanner.userScopedTables(schema)
        )
    }

    @Test
    fun `empty schema returns empty list`() {
        assertEquals(emptyList<String>(), UserDataMigrationPlanner.userScopedTables(emptyMap()))
    }

    @Test
    fun `column match is case insensitive`() {
        val schema = mapOf(
            "custom_table" to listOf("USER_ID", "payload")
        )

        assertEquals(listOf("custom_table"), UserDataMigrationPlanner.userScopedTables(schema))
    }
}

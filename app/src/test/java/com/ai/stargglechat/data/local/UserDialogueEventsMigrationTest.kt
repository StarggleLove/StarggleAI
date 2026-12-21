package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7 → v8 迁移：新增 user_dialogue_events 表（1v1 聊天事件时间线，Tier 1）。
 * 防线：CREATE TABLE 列 NOT NULL/可空按实体声明、无 DEFAULT 子句（TableInfo 校验红线），
 * 索引名与 Room 自动生成名严格一致，且不触碰任何既有表——任一失守即整库清库。
 */
class UserDialogueEventsMigrationTest {

    private fun runMigration(): List<String> {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val executed = mutableListOf<String>()
        every { db.execSQL(any<String>()) } answers { executed.add(firstArg()) }
        MIGRATION_7_8_USER_EVENTS.migrate(db)
        return executed
    }

    @Test
    fun `migration creates user_dialogue_events with nullable scene and source columns`() {
        val sqls = runMigration()
        val create = sqls.filter { it.contains("CREATE TABLE", ignoreCase = true) }
        assertEquals(1, create.size)
        val sql = create.single()
        assertTrue(sql.contains("user_dialogue_events"))
        assertTrue(sql.contains("event_id TEXT NOT NULL"))
        assertTrue(sql.contains("role_id TEXT NOT NULL"))
        assertTrue(sql.contains("user_id TEXT NOT NULL"))
        assertTrue(sql.contains("scene_id TEXT") && !sql.contains("scene_id TEXT NOT NULL"))
        assertTrue(sql.contains("event_text TEXT NOT NULL"))
        assertTrue(sql.contains("source_history_id TEXT") && !sql.contains("source_history_id TEXT NOT NULL"))
        assertTrue(sql.contains("created_at INTEGER NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(event_id)"))
    }

    @Test
    fun `migration creates composite and scene indices`() {
        val sqls = runMigration()
        val indices = sqls.filter { it.contains("CREATE INDEX", ignoreCase = true) }
        assertEquals(2, indices.size)
        assertTrue(indices.any { it.contains("index_user_dialogue_events_role_id_user_id") && it.contains("(role_id, user_id)") })
        assertTrue(indices.any { it.contains("index_user_dialogue_events_scene_id") && it.contains("(scene_id)") })
    }

    @Test
    fun `migration uses no default clause to avoid schema mismatch wipe`() {
        val sqls = runMigration()
        sqls.forEach { sql ->
            assertTrue("迁移 SQL 不得包含 DEFAULT：$sql", !sql.contains("DEFAULT", ignoreCase = true))
        }
    }

    @Test
    fun `migration touches no existing table`() {
        val sqls = runMigration()
        // 三条语句全部是 CREATE（建表 + 两个索引），无 ALTER / DELETE / UPDATE
        assertEquals(3, sqls.size)
        sqls.forEach { sql ->
            assertTrue(sql.trimStart().startsWith("CREATE", ignoreCase = true))
        }
    }
}

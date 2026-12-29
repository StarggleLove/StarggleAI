package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v8 → v9 迁移：单聊记忆一致性改造。
 * - 新建 memory_change_log（append-only 旧值日志）
 * - chat_summary_info 加 source_hash（异步总结版本戳，可空）
 * - user_dialogue_events 加 status（NOT NULL DEFAULT 'ACTIVE'，实体声明 defaultValue）
 *   与 variant_index（可空）
 *
 * 防线：列可空性/DEFAULT 与实体声明逐字一致、索引名与 Room 自动生成名一致、
 * 只做 CREATE/ALTER，不 UPDATE/DELETE 既有数据——任一失守即整库清库。
 */
class MemoryConsistencyMigrationTest {

    private fun runMigration(): List<String> {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val executed = mutableListOf<String>()
        every { db.execSQL(any<String>()) } answers { executed.add(firstArg()) }
        MIGRATION_8_9_MEMORY_CONSISTENCY.migrate(db)
        return executed
    }

    @Test
    fun `migration creates memory_change_log with nullable old and new values`() {
        val sqls = runMigration()
        val create = sqls.filter { it.contains("CREATE TABLE", ignoreCase = true) }
        assertEquals(1, create.size)
        val sql = create.single()
        assertTrue(sql.contains("memory_change_log"))
        assertTrue(sql.contains("log_id TEXT NOT NULL"))
        assertTrue(sql.contains("role_id TEXT NOT NULL"))
        assertTrue(sql.contains("user_id TEXT NOT NULL"))
        assertTrue(sql.contains("scene_id TEXT") && !sql.contains("scene_id TEXT NOT NULL"))
        assertTrue(sql.contains("table_name TEXT NOT NULL"))
        assertTrue(sql.contains("target_id TEXT NOT NULL"))
        assertTrue(sql.contains("op TEXT NOT NULL"))
        assertTrue(sql.contains("old_value TEXT") && !sql.contains("old_value TEXT NOT NULL"))
        assertTrue(sql.contains("new_value TEXT") && !sql.contains("new_value TEXT NOT NULL"))
        assertTrue(sql.contains("source_history_id TEXT") && !sql.contains("source_history_id TEXT NOT NULL"))
        assertTrue(sql.contains("batch_id TEXT") && !sql.contains("batch_id TEXT NOT NULL"))
        assertTrue(sql.contains("created_at INTEGER NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(log_id)"))
    }

    @Test
    fun `migration creates indices matching room generated names`() {
        val sqls = runMigration()
        val indices = sqls.filter { it.contains("CREATE INDEX", ignoreCase = true) }
        assertEquals(2, indices.size)
        assertTrue(indices.any {
            it.contains("index_memory_change_log_role_id_user_id_scene_id") && it.contains("(role_id, user_id, scene_id)")
        })
        assertTrue(indices.any {
            it.contains("index_memory_change_log_source_history_id") && it.contains("(source_history_id)")
        })
    }

    @Test
    fun `migration adds source hash status and variant index columns`() {
        val sqls = runMigration()
        val alters = sqls.filter { it.contains("ALTER TABLE", ignoreCase = true) }
        assertEquals(3, alters.size)
        assertTrue(alters.any {
            it.contains("ALTER TABLE chat_summary_info ADD COLUMN source_hash TEXT") &&
                !it.contains("source_hash TEXT NOT NULL")
        })
        assertTrue(alters.any {
            it.contains("ALTER TABLE user_dialogue_events ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'")
        })
        assertTrue(alters.any {
            it.contains("ALTER TABLE user_dialogue_events ADD COLUMN variant_index INTEGER") &&
                !it.contains("variant_index INTEGER NOT NULL")
        })
    }

    @Test
    fun `migration only adds default on declared status column`() {
        val sqls = runMigration()
        val withDefault = sqls.filter { it.contains("DEFAULT", ignoreCase = true) }
        // 实体 @ColumnInfo(defaultValue = "'ACTIVE'") 与之对应；其余列不得带 DEFAULT
        assertEquals(1, withDefault.size)
        assertTrue(withDefault.single().contains("status"))
    }

    @Test
    fun `migration touches no existing rows`() {
        val sqls = runMigration()
        assertEquals(6, sqls.size)
        sqls.forEach { sql ->
            val trimmed = sql.trimStart()
            assertTrue(
                "迁移只允许 CREATE/ALTER：$sql",
                trimmed.startsWith("CREATE", ignoreCase = true) || trimmed.startsWith("ALTER", ignoreCase = true)
            )
            assertFalse(trimmed.startsWith("UPDATE", ignoreCase = true))
            assertFalse(trimmed.startsWith("DELETE", ignoreCase = true))
        }
    }
}

package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9 → v10 迁移：新增 role_live_state 表（单聊角色实时状态，强状态单行当前态）。
 * 防线：列可空性与实体声明逐字一致、无 DEFAULT 子句、索引名与 Room 自动生成名一致、
 * 只 CREATE 不触碰既有行——任一失守即整库清库。
 */
class RoleLiveStateMigrationTest {

    private fun runMigration(): List<String> {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val executed = mutableListOf<String>()
        every { db.execSQL(any<String>()) } answers { executed.add(firstArg()) }
        MIGRATION_9_10_ROLE_LIVE_STATE.migrate(db)
        return executed
    }

    @Test
    fun `migration creates role_live_state with nullable trace columns`() {
        val sqls = runMigration()
        val create = sqls.filter { it.contains("CREATE TABLE", ignoreCase = true) }
        assertEquals(1, create.size)
        val sql = create.single()
        assertTrue(sql.contains("role_live_state"))
        assertTrue(sql.contains("state_id TEXT NOT NULL"))
        assertTrue(sql.contains("role_id TEXT NOT NULL"))
        assertTrue(sql.contains("user_id TEXT NOT NULL"))
        assertTrue(sql.contains("scene_id TEXT NOT NULL"))
        assertTrue(sql.contains("fields_json TEXT NOT NULL"))
        assertTrue(sql.contains("batch_id TEXT") && !sql.contains("batch_id TEXT NOT NULL"))
        assertTrue(sql.contains("source_history_id TEXT") && !sql.contains("source_history_id TEXT NOT NULL"))
        assertTrue(sql.contains("created_at INTEGER NOT NULL"))
        assertTrue(sql.contains("updated_at INTEGER NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(state_id)"))
    }

    @Test
    fun `migration creates scope index matching room generated name`() {
        val sqls = runMigration()
        val indices = sqls.filter { it.contains("CREATE INDEX", ignoreCase = true) }
        assertEquals(1, indices.size)
        val idx = indices.single()
        assertTrue(idx.contains("index_role_live_state_role_id_user_id_scene_id"))
        assertTrue(idx.contains("(role_id, user_id, scene_id)"))
    }

    @Test
    fun `migration uses no default clause`() {
        val sqls = runMigration()
        sqls.forEach { sql ->
            assertTrue("迁移 SQL 不得包含 DEFAULT：$sql", !sql.contains("DEFAULT", ignoreCase = true))
        }
    }

    @Test
    fun `migration only creates and touches no existing table`() {
        val sqls = runMigration()
        assertEquals(2, sqls.size)
        sqls.forEach { sql ->
            assertTrue(sql.trimStart().startsWith("CREATE", ignoreCase = true))
        }
    }
}

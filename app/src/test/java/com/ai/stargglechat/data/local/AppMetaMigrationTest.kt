package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6 → v7 迁移：新增 app_meta 键值表（embedding 模型版本标记）。
 * 防线：CREATE TABLE 列 NOT NULL、无 DEFAULT 子句（TableInfo 校验红线），
 * 且不触碰任何既有表。
 */
class AppMetaMigrationTest {

    private fun runMigration(): List<String> {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val executed = mutableListOf<String>()
        every { db.execSQL(any<String>()) } answers { executed.add(firstArg()) }
        MIGRATION_6_7_APP_META.migrate(db)
        return executed
    }

    @Test
    fun `migration creates app_meta table with not null key and value`() {
        val sqls = runMigration()
        val create = sqls.filter { it.contains("CREATE TABLE", ignoreCase = true) }
        assertEquals(1, create.size)
        val sql = create.single()
        assertTrue(sql.contains("app_meta"))
        assertTrue(sql.contains("meta_key TEXT NOT NULL"))
        assertTrue(sql.contains("meta_value TEXT NOT NULL"))
        assertTrue(sql.contains("PRIMARY KEY(meta_key)"))
    }

    @Test
    fun `migration touches no existing table`() {
        val sqls = runMigration()
        // 仅 CREATE app_meta 一条语句，不含任何 ALTER / DELETE / UPDATE
        assertEquals(1, sqls.size)
        assertTrue(sqls.single().contains("CREATE TABLE IF NOT EXISTS app_meta"))
    }

    @Test
    fun `migration uses no default clause to avoid schema mismatch wipe`() {
        val sqls = runMigration()
        sqls.forEach { sql ->
            assertTrue("迁移 SQL 不得包含 DEFAULT：$sql", !sql.contains("DEFAULT", ignoreCase = true))
        }
    }
}

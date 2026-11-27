package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4 → v5 迁移：补全 V2/V3 角色卡字段 + 新建世界书两表。
 * 额外防线：SQL 全程不得出现 DEFAULT 子句——实体侧未声明
 * @ColumnInfo(defaultValue)，SQL 侧带 DEFAULT 会导致 Room TableInfo
 * 校验失败并触发 fallbackToDestructiveMigration 整库清库。
 */
class LorebookMigrationTest {

    private fun runMigration(): List<String> {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val executed = mutableListOf<String>()
        every { db.execSQL(any<String>()) } answers { executed.add(firstArg()) }
        MIGRATION_4_5_LOREBOOK_CARD_V2.migrate(db)
        return executed
    }

    @Test
    fun `migration adds role card v2 text columns`() {
        val sqls = runMigration()
        assertTrue(sqls.any { it.contains("ALTER TABLE role_card ADD COLUMN personality TEXT") })
        assertTrue(sqls.any { it.contains("ALTER TABLE role_card ADD COLUMN mes_example TEXT") })
        assertTrue(sqls.any { it.contains("ALTER TABLE role_card ADD COLUMN post_history_instructions TEXT") })
    }

    @Test
    fun `migration adds alternate greetings column to role card scene`() {
        val sqls = runMigration()
        assertTrue(sqls.any { it.contains("ALTER TABLE role_card_scene ADD COLUMN alternate_greetings TEXT") })
    }

    @Test
    fun `migration creates lorebook and entry tables with primary keys`() {
        val sqls = runMigration()
        val all = sqls.joinToString("\n")
        assertTrue(all.contains("CREATE TABLE IF NOT EXISTS lorebook"))
        assertTrue(all.contains("CREATE TABLE IF NOT EXISTS lorebook_entry"))
        assertTrue(all.contains("PRIMARY KEY(lorebook_id)"))
        assertTrue(all.contains("PRIMARY KEY(entry_id)"))
    }

    @Test
    fun `migration creates indexes matching room naming convention`() {
        val sqls = runMigration()
        val all = sqls.joinToString("\n")
        assertTrue(all.contains("CREATE INDEX IF NOT EXISTS index_lorebook_user_id"))
        assertTrue(all.contains("CREATE INDEX IF NOT EXISTS index_lorebook_role_id"))
        assertTrue(all.contains("CREATE INDEX IF NOT EXISTS index_lorebook_entry_lorebook_id"))
        assertTrue(all.contains("CREATE INDEX IF NOT EXISTS index_lorebook_entry_user_id"))
    }

    @Test
    fun `migration uses no default clause to avoid schema mismatch wipe`() {
        val sqls = runMigration()
        sqls.forEach { sql ->
            assertTrue("迁移 SQL 不得包含 DEFAULT：$sql", !sql.contains("DEFAULT", ignoreCase = true))
        }
    }
}

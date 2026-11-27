package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v5 → v6 迁移：user_dialogue_history 增加回复候选变体两列。
 * 防线与 v4→v5 相同：SQL 全程不得出现 DEFAULT 子句——实体侧未声明
 * @ColumnInfo(defaultValue)，SQL 侧带 DEFAULT 会导致 Room TableInfo
 * 校验失败并触发 fallbackToDestructiveMigration 整库清库。
 */
class DialogueVariantsMigrationTest {

    private fun runMigration(): List<String> {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val executed = mutableListOf<String>()
        every { db.execSQL(any<String>()) } answers { executed.add(firstArg()) }
        MIGRATION_5_6_DIALOGUE_VARIANTS.migrate(db)
        return executed
    }

    @Test
    fun `migration adds variants columns to user dialogue history`() {
        val sqls = runMigration()
        assertTrue(sqls.any { it.contains("ALTER TABLE user_dialogue_history ADD COLUMN system_dialogue_variants TEXT") })
        assertTrue(sqls.any { it.contains("ALTER TABLE user_dialogue_history ADD COLUMN system_dialogue_variant_index INTEGER") })
    }

    @Test
    fun `migration touches only user dialogue history`() {
        val sqls = runMigration()
        assertTrue(sqls.all { it.contains("ALTER TABLE user_dialogue_history") })
        assertTrue(sqls.none { it.contains("CREATE TABLE", ignoreCase = true) })
    }

    @Test
    fun `migration uses no default clause to avoid schema mismatch wipe`() {
        val sqls = runMigration()
        sqls.forEach { sql ->
            assertTrue("迁移 SQL 不得包含 DEFAULT：$sql", !sql.contains("DEFAULT", ignoreCase = true))
        }
    }
}

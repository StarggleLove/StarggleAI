package com.ai.stargglechat.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3 → v4 迁移必须只建表、不触碰既有业务表，
 * 且 SQL 必须包含复合主键（否则同一用户同一 purpose 会出现重复绑定）。
 */
class PurposeModelMigrationTest {

    @Test
    fun `migration creates purpose model table with composite primary key`() {
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        val sql = slot<String>()

        MIGRATION_3_4_PURPOSE_MODEL.migrate(db)

        verify(exactly = 1) { db.execSQL(capture(sql)) }
        assertTrue(sql.captured.contains("CREATE TABLE IF NOT EXISTS ai_purpose_model"))
        assertTrue(sql.captured.contains("PRIMARY KEY(user_id, purpose)"))
    }
}

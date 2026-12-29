// app/src/test/java/com/ai/stargglechat/data/repository/MemoryChangeLogRepositoryTest.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.MemoryChangeLogDao
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 记忆变更日志仓库契约（append-only）：
 * - perception 变更记录 old/new、batch_id、source_history_id
 * - 事件 ADD/DEL 日志方向正确（ADD: old=null；DEL: old=事件文本）
 * - 回溯查询透传 DAO（排除 DEL 的 SQL 在 DAO 注释约束）
 */
class MemoryChangeLogRepositoryTest {

    private val dao = mockk<MemoryChangeLogDao>(relaxed = true)
    private val repository = MemoryChangeLogRepository(dao)

    @Test
    fun `appendPerceptionChange builds row with old new and batch anchors`() = runTest {
        val captured = slot<MemoryChangeLogEntity>()
        coEvery { dao.insert(capture(captured)) } returns Unit

        val log = repository.appendPerceptionChange(
            roleId = "r1", userId = "u1", sceneId = "s1", targetId = "s1",
            op = MemoryChangeLogEntity.OP_MOD,
            oldValue = "旧认知", newValue = "新认知",
            sourceHistoryId = "h1", batchId = "cs1"
        )

        assertTrue(log.logId.isNotBlank())
        val row = captured.captured
        assertEquals(MemoryChangeLogEntity.TABLE_PERCEPTION, row.tableName)
        assertEquals(MemoryChangeLogEntity.OP_MOD, row.op)
        assertEquals("旧认知", row.oldValue)
        assertEquals("新认知", row.newValue)
        assertEquals("h1", row.sourceHistoryId)
        assertEquals("cs1", row.batchId)
    }

    @Test
    fun `appendEventChanges writes ADD log with old null and new event text`() = runTest {
        val captured = slot<List<MemoryChangeLogEntity>>()
        coEvery { dao.insertAll(capture(captured)) } returns Unit
        val events = listOf(event("登上山顶"), event("拾得长剑"))

        repository.appendEventChanges(events, MemoryChangeLogEntity.OP_ADD, batchId = "cs1", sourceHistoryId = "h1")

        val logs = captured.captured
        assertEquals(2, logs.size)
        logs.forEach { log ->
            assertEquals(MemoryChangeLogEntity.TABLE_EVENT, log.tableName)
            assertEquals(MemoryChangeLogEntity.OP_ADD, log.op)
            assertNull(log.oldValue)
            assertNotNull(log.newValue)
            assertEquals("cs1", log.batchId)
            assertEquals("h1", log.sourceHistoryId)
        }
        assertEquals("登上山顶", logs[0].newValue)
        assertEquals("r1", logs[0].roleId)
        assertEquals("u1", logs[0].userId)
        assertEquals("s1", logs[0].sceneId)
    }

    @Test
    fun `appendEventChanges writes DEL log with old event text`() = runTest {
        val captured = slot<List<MemoryChangeLogEntity>>()
        coEvery { dao.insertAll(capture(captured)) } returns Unit
        val events = listOf(event("登上山顶"))

        repository.appendEventChanges(events, MemoryChangeLogEntity.OP_DEL, batchId = null, sourceHistoryId = "h1")

        val log = captured.captured.single()
        assertEquals(MemoryChangeLogEntity.OP_DEL, log.op)
        assertEquals("登上山顶", log.oldValue)
        assertNull(log.newValue)
        assertEquals("h1", log.sourceHistoryId)
    }

    @Test
    fun `appendEventChanges no-op on empty list`() = runTest {
        repository.appendEventChanges(emptyList(), MemoryChangeLogEntity.OP_ADD)

        coVerify(exactly = 0) { dao.insertAll(any()) }
    }

    @Test
    fun `getLatestPerceptionStateBefore delegates scope and cutoff`() = runTest {
        val expected = MemoryChangeLogEntity(
            logId = "l1", roleId = "r1", userId = "u1", sceneId = "s1",
            tableName = MemoryChangeLogEntity.TABLE_PERCEPTION, targetId = "s1",
            op = MemoryChangeLogEntity.OP_MOD, oldValue = "旧认知", newValue = "新认知"
        )
        coEvery { dao.getLatestPerceptionStateBefore("r1", "u1", "s1", 123L) } returns expected

        assertEquals(expected, repository.getLatestPerceptionStateBefore("r1", "u1", "s1", 123L))
    }

    @Test
    fun `getLatestStateBefore delegates table scope and cutoff`() = runTest {
        val expected = MemoryChangeLogEntity(
            logId = "l2", roleId = "r1", userId = "u1", sceneId = "s1",
            tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE, targetId = "st1",
            op = MemoryChangeLogEntity.OP_MOD, oldValue = "{\"a\":1}", newValue = "{\"a\":2}"
        )
        coEvery {
            dao.getLatestStateBefore(MemoryChangeLogEntity.TABLE_LIVE_STATE, "r1", "u1", "s1", 99L)
        } returns expected

        assertEquals(
            expected,
            repository.getLatestStateBefore(MemoryChangeLogEntity.TABLE_LIVE_STATE, "r1", "u1", "s1", 99L)
        )
    }

    @Test
    fun `appendChange writes generic table log with old and new values`() = runTest {
        val captured = slot<MemoryChangeLogEntity>()
        coEvery { dao.insert(capture(captured)) } returns Unit

        val log = repository.appendChange(
            tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
            roleId = "r1", userId = "u1", sceneId = "s1", targetId = "st1",
            op = MemoryChangeLogEntity.OP_MOD,
            oldValue = "旧JSON", newValue = "新JSON",
            sourceHistoryId = "h1", batchId = "b1"
        )

        assertTrue(log.logId.isNotBlank())
        assertEquals(MemoryChangeLogEntity.TABLE_LIVE_STATE, captured.captured.tableName)
        assertEquals("旧JSON", captured.captured.oldValue)
        assertEquals("新JSON", captured.captured.newValue)
        assertEquals("b1", captured.captured.batchId)
    }

    private fun event(text: String) = UserDialogueEventEntity(
        eventId = "e-${text.hashCode()}",
        roleId = "r1",
        userId = "u1",
        sceneId = "s1",
        eventText = text,
        sourceHistoryId = "h1"
    )
}

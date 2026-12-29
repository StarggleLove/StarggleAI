// app/src/test/java/com/ai/stargglechat/data/repository/UserDialogueEventRepositoryTest.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.UserDialogueEventDao
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 单聊事件时间线仓库契约：
 * - appendEvents：空列表 no-op；插入后按总数 FIFO 裁剪（裁剪责任在 Repository）
 * - getEventsForSummary：换行拼接事件文本；无事件返回空串（prompt 侧据此省略整段）
 * - 删除路径透传 Dao，按返回行数转 Boolean
 */
class UserDialogueEventRepositoryTest {

    private val dao = mockk<UserDialogueEventDao>(relaxed = true)
    private val repository = UserDialogueEventRepository(dao)

    private fun event(text: String) = UserDialogueEventEntity(
        eventId = "e-${text.hashCode()}",
        roleId = "r1",
        userId = "u1",
        sceneId = "s1",
        eventText = text,
        sourceHistoryId = "h1"
    )

    @Test
    fun `appendEvents inserts all events`() = runTest {
        coEvery { dao.countByRoleAndUser("r1", "u1") } returns 2
        val events = listOf(event("到达山顶"), event("拾得长剑"))

        repository.appendEvents(events, "r1", "u1")

        coVerify { dao.insertAll(events) }
        coVerify(exactly = 0) { dao.deleteOldest(any(), any(), any()) }
    }

    @Test
    fun `appendEvents trims oldest beyond MAX_EVENTS`() = runTest {
        // 总数 22 = 上限 20 + 新插 2 → 应删最旧 2 条
        coEvery { dao.countByRoleAndUser("r1", "u1") } returns 22

        repository.appendEvents(listOf(event("新事件")), "r1", "u1")

        coVerify { dao.deleteOldest("r1", "u1", 2) }
    }

    @Test
    fun `appendEvents no trim when count within limit`() = runTest {
        coEvery { dao.countByRoleAndUser("r1", "u1") } returns 20

        repository.appendEvents(listOf(event("新事件")), "r1", "u1")

        coVerify(exactly = 0) { dao.deleteOldest(any(), any(), any()) }
    }

    @Test
    fun `appendEvents no-op on empty list`() = runTest {
        repository.appendEvents(emptyList(), "r1", "u1")

        coVerify(exactly = 0) { dao.insertAll(any()) }
        coVerify(exactly = 0) { dao.countByRoleAndUser(any(), any()) }
    }

    @Test
    fun `getEventsForSummary joins event texts with newline`() = runTest {
        coEvery { dao.getByRoleAndUser("r1", "u1", 20) } returns listOf(event("到达山顶"), event("拾得长剑"))

        assertEquals("到达山顶\n拾得长剑", repository.getEventsForSummary("r1", "u1"))
    }

    @Test
    fun `getEventsForSummary returns empty string when no events`() = runTest {
        coEvery { dao.getByRoleAndUser("r1", "u1", 20) } returns emptyList()

        assertEquals("", repository.getEventsForSummary("r1", "u1"))
    }

    @Test
    fun `delete delegates map row counts to boolean`() = runTest {
        coEvery { dao.deleteByRoleAndUser("r1", "u1") } returns 1
        coEvery { dao.deleteByRoleUserScene("r1", "u1", "s1") } returns 1
        coEvery { dao.deleteBySourceHistoryId("h1") } returns 0

        assertTrue(repository.deleteByRoleAndUser("r1", "u1"))
        assertTrue(repository.deleteByRoleUserScene("r1", "u1", "s1"))
        assertFalse(repository.deleteBySourceHistoryId("h1"))
    }

    @Test
    fun `supersedeBySourceHistoryId delegates and maps row count to boolean`() = runTest {
        coEvery { dao.supersedeBySourceHistoryId("h1") } returns 2

        assertTrue(repository.supersedeBySourceHistoryId("h1"))
        coVerify { dao.supersedeBySourceHistoryId("h1") }
    }

    @Test
    fun `syncActiveVariant delegates with new index`() = runTest {
        coEvery { dao.syncActiveVariant("h1", 1) } returns 3

        assertTrue(repository.syncActiveVariant("h1", 1))
        coVerify { dao.syncActiveVariant("h1", 1) }
    }

    @Test
    fun `getBySourceHistoryId returns all rows including tombstones`() = runTest {
        val rows = listOf(
            event("登上山顶"),
            event("旧事件").copy(status = UserDialogueEventEntity.STATUS_SUPERSEDED)
        )
        coEvery { dao.getBySourceHistoryId("h1") } returns rows

        assertEquals(rows, repository.getBySourceHistoryId("h1"))
    }

    @Test
    fun `nextId generates non blank id`() {
        assertTrue(repository.nextId().isNotBlank())
    }
}

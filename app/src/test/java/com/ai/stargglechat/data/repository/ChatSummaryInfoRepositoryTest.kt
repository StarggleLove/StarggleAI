// app/src/test/java/com/ai/stargglechat/data/repository/ChatSummaryInfoRepositoryTest.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.ChatSummaryInfoDao
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 精炼结果定向更新契约：
 * - updateRefineResult 走 Dao 定向 UPDATE（refined_flag + refining_dialogue 三列），
 *   不做 get→copy→update 整实体写回
 * - 无命中行（记录被撤回级联删除）返回 false，等价于旧 @Update 的 0 行行为
 */
class ChatSummaryInfoRepositoryTest {

    private val dao = mockk<ChatSummaryInfoDao>(relaxed = true)
    private val repository = ChatSummaryInfoRepository(dao)

    @Test
    fun `updateRefineResult passes flag and dialogue to dao`() = runTest {
        coEvery { dao.updateRefineResult(any(), any(), any(), any()) } returns 1

        val result = repository.updateRefineResult("cs1", "1", "总结内容")

        assertTrue(result)
        coVerify { dao.updateRefineResult("cs1", "1", "总结内容", any()) }
    }

    @Test
    fun `updateRefineResult returns false when no row matched`() = runTest {
        coEvery { dao.updateRefineResult(any(), any(), any(), any()) } returns 0

        assertFalse(repository.updateRefineResult("cs1", "0", null))
    }
}

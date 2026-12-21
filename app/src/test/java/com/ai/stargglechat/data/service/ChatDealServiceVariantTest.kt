package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserDialogueHistorySummaryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.MessageVariants
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 变体相关的消息处理：编辑同步活跃变体位、switchVariant 切换与权限校验。
 */
class ChatDealServiceVariantTest {

    private val historyRepo = mockk<UserDialogueHistoryRepository>()
    private val roleCardRepo = mockk<RoleCardRepository>(relaxed = true)
    private val roleCardSceneRepo = mockk<RoleCardSceneRepository>(relaxed = true)
    private val userInfoRepo = mockk<UserInfoRepository>(relaxed = true)
    private val chatSummaryInfoRepo = mockk<ChatSummaryInfoRepository>(relaxed = true)
    private val historySummaryRepo = mockk<UserDialogueHistorySummaryRepository>(relaxed = true)
    private val dialogueEventRepo = mockk<com.ai.stargglechat.data.repository.UserDialogueEventRepository>(relaxed = true)

    private val service = ChatDealService(
        historyRepo, roleCardRepo, roleCardSceneRepo, userInfoRepo, chatSummaryInfoRepo, historySummaryRepo,
        userDialogueEventRepository = dialogueEventRepo
    )

    private fun entity(
        variants: String? = null,
        index: Int? = null,
        systemDialogue: String? = "乙",
        userDialogue: String = "你好"
    ) = UserDialogueHistoryEntity(
        historyId = "h1",
        roleId = "r1",
        userId = "u1",
        sceneId = "s1",
        userDialogue = userDialogue,
        systemDialogue = systemDialogue,
        systemDialogueVariants = variants,
        systemDialogueVariantIndex = index
    )

    @Test
    fun `edit syncs content into active variant slot`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(variants = "[\"甲\",\"乙\"]", index = 1)
        val captured = slot<UserDialogueHistoryEntity>()
        coEvery { historyRepo.update(capture(captured)) } just runs

        val result = service.updateMessage(
            userId = "u1", roleId = "r1", sceneId = "s1",
            newContent = "乙-改", historyId = "h1", type = "system"
        )

        assertTrue(result.isSuccess)
        assertEquals("乙-改", captured.captured.systemDialogue)
        assertEquals(listOf("甲", "乙-改"), MessageVariants.decode(captured.captured))
    }

    @Test
    fun `edit without variants keeps plain system dialogue copy`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity()
        val captured = slot<UserDialogueHistoryEntity>()
        coEvery { historyRepo.update(capture(captured)) } just runs

        val result = service.updateMessage(
            userId = "u1", roleId = "r1", sceneId = "s1",
            newContent = "新内容", historyId = "h1", type = "system"
        )

        assertTrue(result.isSuccess)
        assertEquals("新内容", captured.captured.systemDialogue)
        assertNull(captured.captured.systemDialogueVariants)
    }

    @Test
    fun `edit user branch does not touch variants`() = runTest {
        val original = entity(variants = "[\"甲\",\"乙\"]", index = 1)
        coEvery { historyRepo.getById("h1") } returns original
        val captured = slot<UserDialogueHistoryEntity>()
        coEvery { historyRepo.update(capture(captured)) } just runs

        val result = service.updateMessage(
            userId = "u1", roleId = "r1", sceneId = "s1",
            newContent = "改写用户消息", historyId = "h1", type = "user"
        )

        assertTrue(result.isSuccess)
        assertEquals("改写用户消息", captured.captured.userDialogue)
        assertEquals(original.systemDialogueVariants, captured.captured.systemDialogueVariants)
        assertEquals(original.systemDialogueVariantIndex, captured.captured.systemDialogueVariantIndex)
    }

    @Test
    fun `switchVariant writes selected candidate back to system dialogue`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(variants = "[\"甲\",\"乙\",\"丙\"]", index = 2)
        val captured = slot<UserDialogueHistoryEntity>()
        coEvery { historyRepo.update(capture(captured)) } just runs

        val result = service.switchVariant(userId = "u1", roleId = "r1", historyId = "h1", newIndex = 0)

        assertTrue(result.isSuccess)
        assertEquals("甲", captured.captured.systemDialogue)
        assertEquals(0, captured.captured.systemDialogueVariantIndex)
    }

    @Test
    fun `switchVariant fails on out of range index without writing`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(variants = "[\"甲\"]", index = 0)

        val result = service.switchVariant(userId = "u1", roleId = "r1", historyId = "h1", newIndex = 5)

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { historyRepo.update(any()) }
    }

    @Test
    fun `switchVariant rejects record owned by another user`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity().copy(userId = "someone-else")

        val result = service.switchVariant(userId = "u1", roleId = "r1", historyId = "h1", newIndex = 0)

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { historyRepo.update(any()) }
    }

    @Test
    fun `recall system message clears variants alongside dialogue`() = runTest {
        // 回归：撤回 AI 消息若残留变体，switchVariant 可把已撤回内容复活写回（回流上下文）
        coEvery { historyRepo.getById("h1") } returnsMany listOf(
            entity(variants = "[\"甲\",\"乙\"]", index = 1),
            entity(systemDialogue = "") // 撤回写库后的第二次读（userDialogue 非空 → partial 分支）
        )
        val captured = slot<UserDialogueHistoryEntity>()
        coEvery { historyRepo.update(capture(captured)) } just runs

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "system"
        )

        assertTrue(result.isSuccess)
        assertEquals("", captured.captured.systemDialogue)
        assertNull(captured.captured.systemDialogueVariants)
        assertNull(captured.captured.systemDialogueVariantIndex)
    }

    @Test
    fun `recall full delete removes events by source history id`() = runTest {
        // 整条删除必须级联清理事件时间线，防孤儿事件残留被总结召回
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "") // userDialogue 已空 → 直接整条删除分支
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns emptyList()
        coEvery { historyRepo.deleteById("h1") } returns true

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        assertEquals("delete", result.getOrNull()?.get("action"))
        coVerify(exactly = 1) { dialogueEventRepo.deleteBySourceHistoryId("h1") }
        coVerify(exactly = 1) { historyRepo.deleteById("h1") }
    }
}

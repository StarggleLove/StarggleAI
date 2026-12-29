package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.local.entity.RoleLiveStateEntity
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.MemoryChangeLogRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.RoleLiveStateRepository
import com.ai.stargglechat.data.repository.UserDialogueEventRepository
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
 * 变体与撤回相关的消息处理：
 * - 编辑同步活跃变体位、switchVariant 切换与权限校验、切换后同步事件变体归属
 * - 撤回：事件软失效 + DEL 日志（部分撤回与整条删除都要）；整条删除按旧值日志回滚场景认知，
 *   无日志的存量数据保持现状，且不再误清 role_card.user_perception
 */
class ChatDealServiceVariantTest {

    private val historyRepo = mockk<UserDialogueHistoryRepository>()
    private val roleCardRepo = mockk<RoleCardRepository>(relaxed = true)
    private val roleCardSceneRepo = mockk<RoleCardSceneRepository>(relaxed = true)
    private val userInfoRepo = mockk<UserInfoRepository>(relaxed = true)
    private val chatSummaryInfoRepo = mockk<ChatSummaryInfoRepository>(relaxed = true)
    private val historySummaryRepo = mockk<UserDialogueHistorySummaryRepository>(relaxed = true)
    private val dialogueEventRepo = mockk<UserDialogueEventRepository>(relaxed = true)
    private val changeLogRepo = mockk<MemoryChangeLogRepository>(relaxed = true)
    private val liveStateRepo = mockk<RoleLiveStateRepository>(relaxed = true)

    private val service = ChatDealService(
        historyRepo, roleCardRepo, roleCardSceneRepo, userInfoRepo, chatSummaryInfoRepo, historySummaryRepo,
        memoryChangeLogRepository = changeLogRepo,
        roleLiveStateRepository = liveStateRepo,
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

    private fun event(text: String) = UserDialogueEventEntity(
        eventId = "e-${text.hashCode()}",
        roleId = "r1",
        userId = "u1",
        sceneId = "s1",
        eventText = text,
        sourceHistoryId = "h1"
    )

    private fun perceptionLog(op: String, oldValue: String?, newValue: String?) = MemoryChangeLogEntity(
        logId = "l1",
        roleId = "r1",
        userId = "u1",
        sceneId = "s1",
        tableName = MemoryChangeLogEntity.TABLE_PERCEPTION,
        targetId = "s1",
        op = op,
        oldValue = oldValue,
        newValue = newValue,
        sourceHistoryId = "h0",
        batchId = "cs0"
    )

    private fun scene(perception: String?) = RoleCardSceneEntity(
        sceneId = "s1", userId = "u1", roleId = "r1",
        dialogueScene = "武侠世界", userPerception = perception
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
        // 切换变体同步事件归属：新活跃变体的事件恢复 ACTIVE，其余置 SUPERSEDED
        coVerify(exactly = 1) { dialogueEventRepo.syncActiveVariant("h1", 0) }
    }

    @Test
    fun `switchVariant fails on out of range index without writing`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(variants = "[\"甲\"]", index = 0)

        val result = service.switchVariant(userId = "u1", roleId = "r1", historyId = "h1", newIndex = 5)

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { historyRepo.update(any()) }
        coVerify(exactly = 0) { dialogueEventRepo.syncActiveVariant(any(), any()) }
    }

    @Test
    fun `switchVariant rejects record owned by another user`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity().copy(userId = "someone-else")

        val result = service.switchVariant(userId = "u1", roleId = "r1", historyId = "h1", newIndex = 0)

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { historyRepo.update(any()) }
        coVerify(exactly = 0) { dialogueEventRepo.syncActiveVariant(any(), any()) }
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
    fun `partial recall soft supersedes active events with DEL log`() = runTest {
        // 部分撤回同样要软失效该轮事件：内容已变，旧事件不应再注入后续总结
        coEvery { historyRepo.getById("h1") } returnsMany listOf(
            entity(systemDialogue = "乙"),
            entity(systemDialogue = "")
        )
        coEvery { historyRepo.update(any()) } just runs
        coEvery { dialogueEventRepo.getBySourceHistoryId("h1") } returns listOf(
            event("登上山顶"),
            event("旧墓碑").copy(status = UserDialogueEventEntity.STATUS_SUPERSEDED)
        )

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "system"
        )

        assertTrue(result.isSuccess)
        assertEquals("partial", result.getOrNull()?.get("action"))
        val captured = slot<List<UserDialogueEventEntity>>()
        coVerify {
            changeLogRepo.appendEventChanges(capture(captured), MemoryChangeLogEntity.OP_DEL, null, "h1")
        }
        assertEquals(listOf("登上山顶"), captured.captured.map { it.eventText })
        coVerify(exactly = 1) { dialogueEventRepo.supersedeBySourceHistoryId("h1") }
        coVerify(exactly = 0) { dialogueEventRepo.deleteBySourceHistoryId(any()) }
    }

    @Test
    fun `recall full delete soft supersedes events instead of physical delete`() = runTest {
        // 整条删除改为软失效 + DEL 日志（保留墓碑），不再物理删除事件
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "") // userDialogue 已空 → 直接整条删除分支
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns emptyList()
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { dialogueEventRepo.getBySourceHistoryId("h1") } returns listOf(event("登上山顶"))

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        assertEquals("delete", result.getOrNull()?.get("action"))
        coVerify { dialogueEventRepo.supersedeBySourceHistoryId("h1") }
        coVerify { changeLogRepo.appendEventChanges(any(), MemoryChangeLogEntity.OP_DEL, null, "h1") }
        coVerify(exactly = 0) { dialogueEventRepo.deleteBySourceHistoryId(any()) }
        coVerify(exactly = 1) { historyRepo.deleteById("h1") }
    }

    @Test
    fun `full recall rolls back scene perception from change log old value`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "")
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns listOf(entity(userDialogue = "")) // 命中最近5条已精炼 → needClearRefs
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { historyRepo.updateRecentFiveRefinedToNot(any(), any(), any()) } returns 0
        coEvery { changeLogRepo.getLatestPerceptionStateBefore(any(), any(), any(), any()) } returns
            perceptionLog(MemoryChangeLogEntity.OP_MOD, oldValue = "旧认知", newValue = "新认知")
        coEvery { roleCardSceneRepo.getSceneById("s1") } returns scene("新认知")

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        coVerify { roleCardSceneRepo.updateUserPerception("s1", "旧认知") }
        coVerify {
            changeLogRepo.appendPerceptionChange(
                roleId = "r1", userId = "u1", sceneId = "s1", targetId = "s1",
                op = MemoryChangeLogEntity.OP_DEL,
                oldValue = "新认知", newValue = "旧认知",
                sourceHistoryId = "h1", batchId = null
            )
        }
        // 不再误清角色卡上的 user_perception
        coVerify(exactly = 0) { roleCardRepo.updateRole(any()) }
    }

    @Test
    fun `full recall clears scene perception when rolling back first summary`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "")
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns listOf(entity(userDialogue = ""))
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { historyRepo.updateRecentFiveRefinedToNot(any(), any(), any()) } returns 0
        // 首次总结是 ADD，old_value=null → 回滚即清空（恢复为 NULL，不遮蔽角色卡回退）
        coEvery { changeLogRepo.getLatestPerceptionStateBefore(any(), any(), any(), any()) } returns
            perceptionLog(MemoryChangeLogEntity.OP_ADD, oldValue = null, newValue = "新认知")
        coEvery { roleCardSceneRepo.getSceneById("s1") } returns scene("新认知")

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        coVerify { roleCardSceneRepo.clearUserPerception("s1") }
        coVerify(exactly = 0) { roleCardSceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { roleCardRepo.updateRole(any()) }
    }

    @Test
    fun `full recall keeps scene perception when no change log exists`() = runTest {
        // 存量数据（日志功能上线前）无旧值可回滚：宁可不回滚也不清空
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "")
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns listOf(entity(userDialogue = ""))
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { historyRepo.updateRecentFiveRefinedToNot(any(), any(), any()) } returns 0
        coEvery { changeLogRepo.getLatestPerceptionStateBefore(any(), any(), any(), any()) } returns null

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { roleCardSceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { roleCardSceneRepo.clearUserPerception(any()) }
        coVerify(exactly = 0) { changeLogRepo.appendPerceptionChange(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { roleCardRepo.updateRole(any()) }
    }

    @Test
    fun `full recall rolls back live state from change log old value`() = runTest {
        val oldJson = """{"roleName":"侠客","locationAction":"旧位置"}"""
        val newJson = """{"roleName":"侠客","locationAction":"新位置"}"""
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "")
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns listOf(entity(userDialogue = ""))
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { historyRepo.updateRecentFiveRefinedToNot(any(), any(), any()) } returns 0
        coEvery { liveStateRepo.getByScope("r1", "u1", "s1") } returns RoleLiveStateEntity(
            stateId = "st1", roleId = "r1", userId = "u1", sceneId = "s1",
            fieldsJson = newJson, sourceHistoryId = "h1"
        )
        coEvery {
            changeLogRepo.getLatestStateBefore(MemoryChangeLogEntity.TABLE_LIVE_STATE, "r1", "u1", "s1", any())
        } returns MemoryChangeLogEntity(
            logId = "l2", roleId = "r1", userId = "u1", sceneId = "s1",
            tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE, targetId = "st1",
            op = MemoryChangeLogEntity.OP_MOD, oldValue = oldJson, newValue = newJson,
            sourceHistoryId = "h1", batchId = "b1"
        )

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        coVerify { liveStateRepo.updateFields("st1", oldJson, any(), "h1") }
        coVerify {
            changeLogRepo.appendChange(
                tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                roleId = "r1", userId = "u1", sceneId = "s1",
                targetId = "st1",
                op = MemoryChangeLogEntity.OP_DEL,
                oldValue = newJson, newValue = oldJson,
                sourceHistoryId = "h1", batchId = null
            )
        }
        coVerify(exactly = 0) { liveStateRepo.deleteByScope(any(), any(), any()) }
    }

    @Test
    fun `full recall deletes live state when rolling back first state`() = runTest {
        val newJson = """{"roleName":"侠客","locationAction":"新位置"}"""
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "")
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns listOf(entity(userDialogue = ""))
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { historyRepo.updateRecentFiveRefinedToNot(any(), any(), any()) } returns 0
        coEvery { liveStateRepo.getByScope("r1", "u1", "s1") } returns RoleLiveStateEntity(
            stateId = "st1", roleId = "r1", userId = "u1", sceneId = "s1",
            fieldsJson = newJson, sourceHistoryId = "h1"
        )
        coEvery {
            changeLogRepo.getLatestStateBefore(MemoryChangeLogEntity.TABLE_LIVE_STATE, "r1", "u1", "s1", any())
        } returns MemoryChangeLogEntity(
            logId = "l1", roleId = "r1", userId = "u1", sceneId = "s1",
            tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE, targetId = "st1",
            op = MemoryChangeLogEntity.OP_ADD, oldValue = null, newValue = newJson,
            sourceHistoryId = "h1", batchId = "b1"
        )

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        coVerify { liveStateRepo.deleteByScope("r1", "u1", "s1") }
        coVerify {
            changeLogRepo.appendChange(
                tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                roleId = "r1", userId = "u1", sceneId = "s1",
                targetId = "st1",
                op = MemoryChangeLogEntity.OP_DEL,
                oldValue = newJson, newValue = null,
                sourceHistoryId = "h1", batchId = null
            )
        }
    }

    @Test
    fun `full recall keeps live state when no state change log exists`() = runTest {
        coEvery { historyRepo.getById("h1") } returns entity(userDialogue = "")
        coEvery {
            historyRepo.getRecentDialogues(any(), any(), any(), any(), any(), any())
        } returns listOf(entity(userDialogue = ""))
        coEvery { historyRepo.deleteById("h1") } returns true
        coEvery { historyRepo.updateRecentFiveRefinedToNot(any(), any(), any()) } returns 0
        coEvery { changeLogRepo.getLatestStateBefore(any(), any(), any(), any(), any()) } returns null

        val result = service.recallMessage(
            userId = "u1", roleId = "r1", sceneId = "s1", historyId = "h1", recallType = "user"
        )

        assertTrue(result.isSuccess)
        coVerify(exactly = 0) { liveStateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { liveStateRepo.insert(any()) }
        coVerify(exactly = 0) { liveStateRepo.deleteByScope(any(), any(), any()) }
    }
}

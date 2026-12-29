// app/src/test/java/com/ai/stargglechat/network/service/RoleContentSummaryServiceMemoryTest.kt
package com.ai.stargglechat.network.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.ChatSummaryInfoEntity
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleCardSceneEntity
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.MemoryChangeLogRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.UserDialogueEventRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.util.MemorySourceHash
import com.ai.stargglechat.services.RoleContentSummaryService
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.llm.LlmEndpoint
import com.ai.stargglechat.network.service.DeepSeekService.ModelResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkObject
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * mode1 三层记忆总结契约：
 * - 三层 prompt 组装后调 LLM，响应按 [EVENTS]/[SUMMARY] 拆解
 * - 事件入 user_dialogue_events（source_history_id 溯源触发记录），FIFO 裁剪在仓库内
 * - 角色认知（user_perception）用 [SUMMARY] 覆盖且 ≤600 字；摘要为空时保留旧认知
 * - 版本戳：任务启动时给源消息快照算哈希，写回前校验；源消息被编辑/重回/切变体/删除
 *   的晚到结果直接丢弃（summary 置 "3"、不写任何记忆、不推进 is_refined）
 * - 精炼结果走条件定向 UPDATE；LLM 失败/异常回退 "0" 且不写认知/事件
 * - 变更写入均带旧值日志（memory_change_log）与批次锚点
 * - 精炼中（refinedFlag="2"）直接拒绝，防止并发重总结
 */
class RoleContentSummaryServiceMemoryTest {

    private val chatSummaryInfoRepo = mockk<ChatSummaryInfoRepository>(relaxed = true)
    private val historyRepo = mockk<UserDialogueHistoryRepository>(relaxed = true)
    private val roleCardRepo = mockk<RoleCardRepository>(relaxed = true)
    private val deepSeekService = mockk<DeepSeekService>()
    private val sceneRepo = mockk<RoleCardSceneRepository>(relaxed = true)
    private val llmConfigResolver = mockk<LlmConfigResolver>(relaxed = true)
    private val eventRepo = mockk<UserDialogueEventRepository>(relaxed = true)
    private val changeLogRepo = mockk<MemoryChangeLogRepository>(relaxed = true)

    private val service = RoleContentSummaryService(
        chatSummaryInfoRepo, historyRepo, roleCardRepo,
        deepSeekService, sceneRepo, llmConfigResolver, eventRepo,
        changeLogRepo
    )

    private val roleCard = RoleCardEntity(
        roleId = "r1", userId = "u1", roleName = "侠客",
        roleSex = "男", roleAge = "25", roleHeadImg = "",
        dialogueScene = "武侠世界", userPerception = "旧认知"
    )
    private val history = UserDialogueHistoryEntity(
        historyId = "h1", roleId = "r1", userId = "u1", sceneId = "s1",
        userDialogue = "我们去山顶吧", systemDialogue = "好，我随你上山。"
    )

    @Before
    fun setUp() {
        mockkObject(AppLogger)
        every { AppLogger.d(any(), any()) } just runs
        every { AppLogger.w(any(), any<String>()) } just runs
        every { AppLogger.w(any(), any(), any()) } just runs
        every { AppLogger.e(any(), any<String>(), any()) } just runs

        // processSummary 会重新拉取角色与历史记录
        coEvery { roleCardRepo.getByRoleId("r1") } returns roleCard
        coEvery { historyRepo.getById("h1") } returns history
        coEvery { chatSummaryInfoRepo.getChatSummaryFlag("r1", "u1", "s1") } returns null
        // 条件状态更新默认命中（成功写回路径）
        coEvery { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), any(), any(), any()) } returns true
        coEvery { sceneRepo.getSceneById("s1") } returns null
        coEvery { eventRepo.getEventsForSummary("r1", "u1") } returns "此前事件：在山脚安营"
        coEvery { llmConfigResolver.resolveText(any()) } returns mockk<LlmEndpoint>()
    }

    @After
    fun tearDown() {
        unmockkObject(AppLogger)
    }

    private fun stubModelResponse(content: String?) {
        coEvery {
            deepSeekService.getModelResponse(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
            )
        } returns ModelResponse(success = !content.isNullOrEmpty(), content = content)
    }

    private fun runMode(mode: String, newDialogues: String, hislist: List<UserDialogueHistoryEntity> = listOf(history)) = runTest {
        service.processSummary(
            roleCard = roleCard,
            hislist = hislist,
            sysContent = "你是一个专业的对话记忆精炼助手。",
            userPerContent = newDialogues,
            mode = mode,
            paramMap = mutableMapOf("scene_id" to "s1")
        )
    }

    private fun runMode1(newDialogues: String) = runMode("1", newDialogues)

    @Test
    fun `mode1 appends parsed events with source history id`() = runTest {
        stubModelResponse("[EVENTS]\n- 登上山顶\n- 拾得长剑\n[SUMMARY]\n我登上了山顶并拾得长剑。")

        runMode1("u1：我们去山顶吧\n侠客：好，我随你上山。")

        val captured = slot<List<UserDialogueEventEntity>>()
        coVerify { eventRepo.appendEvents(capture(captured), "r1", "u1") }
        val events = captured.captured
        assertEquals(listOf("登上山顶", "拾得长剑"), events.map { it.eventText })
        assertEquals("h1", events[0].sourceHistoryId)
        assertEquals("s1", events[0].sceneId)
        // 事件默认 ACTIVE；无变体时 variantIndex 为 null
        assertEquals(UserDialogueEventEntity.STATUS_ACTIVE, events[0].status)
        assertEquals(null, events[0].variantIndex)
    }

    @Test
    fun `mode1 overwrites user perception with summary capped at 600 chars`() = runTest {
        val longSummary = "长".repeat(700)
        stubModelResponse("[EVENTS]\n- 无新事件\n[SUMMARY]\n$longSummary")

        runMode1("u1：聊了新内容")

        val captured = slot<String>()
        coVerify { sceneRepo.updateUserPerception(eq("s1"), capture(captured)) }
        assertEquals(600, captured.captured.length)
    }

    @Test
    fun `mode1 writes refine result via conditional targeted update`() = runTest {
        stubModelResponse("[EVENTS]\n- 无新事件\n[SUMMARY]\n新认知。")

        runMode1("u1：聊了新内容")

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), "2", "1", any()) }
        coVerify { historyRepo.updateSummaryState("h1", "0", any()) }
        coVerify(exactly = 0) { chatSummaryInfoRepo.updateSummary(any()) }
    }

    @Test
    fun `mode1 keeps old perception when summary is blank but events parsed`() = runTest {
        stubModelResponse("[EVENTS]\n- 拾得长剑\n[SUMMARY]\n")

        runMode1("u1：聊了新内容")

        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify { eventRepo.appendEvents(any(), "r1", "u1") } // 事件已入时间线，下轮可重建认知
    }

    @Test
    fun `mode1 marks summary failed when llm returns empty`() = runTest {
        coEvery {
            deepSeekService.getModelResponse(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
            )
        } returns ModelResponse(success = false, errorMessage = "超时")

        runMode1("u1：聊了新内容")

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), "2", "0", null) }
        coVerify { historyRepo.resetSummaryStateIfInProgress("h1") }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { eventRepo.appendEvents(any(), any(), any()) }
    }

    @Test
    fun `mode1 skips when in progress flag is 2`() = runTest {
        coEvery { chatSummaryInfoRepo.getChatSummaryFlag("r1", "u1", "s1") } returns ChatSummaryInfoEntity(
            chatSummaryId = "cs1", systemSetting = "sys", refiningData = "data", refinedFlag = "2"
        )
        stubModelResponse("[SUMMARY]\n不应被消费")

        runMode1("u1：聊了新内容")

        coVerify(exactly = 0) { chatSummaryInfoRepo.updateRefineResult(any(), any(), any()) }
        coVerify(exactly = 0) { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), any(), any(), any()) }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { eventRepo.appendEvents(any(), any(), any()) }
    }

    @Test
    fun `mode1 injects event timeline and world foundation into prompt`() = runTest {
        val userContentSlot = slot<String>()
        coEvery {
            deepSeekService.getModelResponse(
                any(), capture(userContentSlot), any(), any(), any(), any(), any(), any(), any(), any(), any()
            )
        } returns ModelResponse(success = true, content = "[SUMMARY]\n新认知。")

        runMode1("u1：聊了新内容")

        val prompt = userContentSlot.captured
        assertTrue(prompt.contains("<event_timeline>"))
        assertTrue(prompt.contains("此前事件：在山脚安营"))
        assertTrue(prompt.contains("<world_foundation>"))
        assertTrue(prompt.contains("武侠世界"))
        assertTrue(prompt.contains("<new_dialogues>"))
        assertTrue(prompt.contains("u1：聊了新内容"))
        // 场景卡缺失时旧认知回落到角色卡
        assertTrue(prompt.contains("<current_memory>"))
        assertTrue(prompt.contains("旧认知"))
    }

    @Test
    fun `mode1 logs perception old and new value with batch anchor`() = runTest {
        coEvery { sceneRepo.getSceneById("s1") } returns RoleCardSceneEntity(
            sceneId = "s1", userId = "u1", roleId = "r1",
            dialogueScene = "武侠世界", userPerception = "旧认知"
        )
        stubModelResponse("[EVENTS]\n- 无新事件\n[SUMMARY]\n新认知。")

        runMode1("u1：聊了新内容")

        coVerify {
            changeLogRepo.appendPerceptionChange(
                roleId = "r1", userId = "u1", sceneId = "s1", targetId = "s1",
                op = MemoryChangeLogEntity.OP_MOD,
                oldValue = "旧认知", newValue = "新认知。",
                sourceHistoryId = "h1", batchId = any()
            )
        }
    }

    @Test
    fun `mode1 logs event ADD changes with batch id`() = runTest {
        stubModelResponse("[EVENTS]\n- 拾得长剑\n[SUMMARY]\n新认知。")

        runMode1("u1：聊了新内容")

        coVerify {
            changeLogRepo.appendEventChanges(
                events = match { it.map { e -> e.eventText } == listOf("拾得长剑") },
                op = MemoryChangeLogEntity.OP_ADD,
                batchId = any(),
                sourceHistoryId = "h1"
            )
        }
    }

    @Test
    fun `mode1 discards late result when source edited during summary`() = runTest {
        // 首次 getById（processSummary 重读定版本戳）返回原文，写回前校验读到编辑后的内容
        val edited = history.copy(systemDialogue = "好，我改主意了。")
        coEvery { historyRepo.getById("h1") } returnsMany listOf(history, edited)
        stubModelResponse("[EVENTS]\n- 登上山顶\n[SUMMARY]\n晚到的认知。")

        runMode1("u1：聊了新内容")

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), "2", "3", any()) }
        coVerify { historyRepo.resetSummaryStateIfInProgress("h1") }
        coVerify(exactly = 0) { eventRepo.appendEvents(any(), any(), any()) }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { historyRepo.updateAllIsRefined(any(), any(), any(), any()) }
        // 只允许任务开始时的「总结中」占位写，不得写回总结文本
        coVerify(exactly = 0) { historyRepo.updateSummaryState(any(), "0", any()) }
    }

    @Test
    fun `mode1 discards late result when source deleted during summary`() = runTest {
        coEvery { historyRepo.getById("h1") } returnsMany listOf(history, null)
        stubModelResponse("[EVENTS]\n- 登上山顶\n[SUMMARY]\n晚到的认知。")

        runMode1("u1：聊了新内容")

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), "2", "3", any()) }
        // 源行已删，不再复位历史行占位
        coVerify(exactly = 0) { historyRepo.resetSummaryStateIfInProgress(any()) }
        coVerify(exactly = 0) { eventRepo.appendEvents(any(), any(), any()) }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { historyRepo.updateAllIsRefined(any(), any(), any(), any()) }
    }

    @Test
    fun `mode1 discards late result when active variant switched during summary`() = runTest {
        val switched = history.copy(
            systemDialogue = "候选一",
            systemDialogueVariants = "[\"好，我随你上山。\",\"候选一\"]",
            systemDialogueVariantIndex = 1
        )
        coEvery { historyRepo.getById("h1") } returnsMany listOf(history, switched)
        stubModelResponse("[EVENTS]\n- 登上山顶\n[SUMMARY]\n晚到的认知。")

        runMode1("u1：聊了新内容")

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), "2", "3", any()) }
        coVerify(exactly = 0) { eventRepo.appendEvents(any(), any(), any()) }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
    }

    @Test
    fun `mode1 resets summary flag when writeback throws`() = runTest {
        stubModelResponse("[EVENTS]\n- 拾得长剑\n[SUMMARY]\n新认知。")
        coEvery { eventRepo.appendEvents(any(), any(), any()) } throws RuntimeException("db down")

        runMode1("u1：聊了新内容")

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent(any(), "2", "0", null) }
        coVerify { historyRepo.resetSummaryStateIfInProgress("h1") }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { historyRepo.updateAllIsRefined(any(), any(), any(), any()) }
    }

    @Test
    fun `mode3 retry parses markers and writes only summary to perception`() = runTest {
        // 回归：mode1 失败后的重试（mode3）跑的是同一个三层 prompt，输出带 [EVENTS]/[SUMMARY] 标记，
        // 必须拆解后再写认知——标记原文写进 user_perception 会回流后续所有 prompt
        val retryDummy = UserDialogueHistoryEntity(
            historyId = "h1", roleId = "r1", userId = "u1", sceneId = "s1",
            userDialogue = "", systemDialogue = "cs1", isSuccess = "1"
        )
        coEvery { historyRepo.getById("h1") } returns retryDummy
        coEvery { chatSummaryInfoRepo.getById("cs1") } returns ChatSummaryInfoEntity(
            chatSummaryId = "cs1", historyId = "h1", systemSetting = "sys",
            refiningData = "三层prompt", refinedFlag = "0",
            sourceHash = MemorySourceHash.of(retryDummy)
        )
        stubModelResponse("[EVENTS]\n- 拾得长剑\n[SUMMARY]\n我在山顶拾得长剑。")

        runMode("3", "三层prompt", hislist = listOf(retryDummy))

        val captured = slot<String>()
        coVerify { sceneRepo.updateUserPerception("s1", capture(captured)) }
        assertEquals("我在山顶拾得长剑。", captured.captured)
        assertTrue(!captured.captured.contains("[EVENTS]"))
        coVerify { eventRepo.appendEvents(any(), "r1", "u1") }
        coVerify { historyRepo.updateSummaryState("h1", "0", "我在山顶拾得长剑。") }
        // 重试同样走「0→2」占用与「2→1」成功推进
        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent("cs1", "0", "2", any()) }
        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent("cs1", "2", "1", any()) }
    }

    @Test
    fun `mode3 retry discards result when stored source hash is missing`() = runTest {
        // 存量老的未完成记录没有 sourceHash：不可验证 → 晚到丢弃
        val retryDummy = UserDialogueHistoryEntity(
            historyId = "h1", roleId = "r1", userId = "u1", sceneId = "s1",
            userDialogue = "", systemDialogue = "cs1", isSuccess = "1"
        )
        coEvery { historyRepo.getById("h1") } returns retryDummy
        coEvery { chatSummaryInfoRepo.getById("cs1") } returns ChatSummaryInfoEntity(
            chatSummaryId = "cs1", historyId = "h1", systemSetting = "sys",
            refiningData = "三层prompt", refinedFlag = "0", sourceHash = null
        )
        stubModelResponse("[EVENTS]\n- 拾得长剑\n[SUMMARY]\n不应写入的认知。")

        runMode("3", "三层prompt", hislist = listOf(retryDummy))

        coVerify { chatSummaryInfoRepo.updateRefineResultIfCurrent("cs1", "2", "3", any()) }
        coVerify(exactly = 0) { sceneRepo.updateUserPerception(any(), any()) }
        coVerify(exactly = 0) { eventRepo.appendEvents(any(), any(), any()) }
    }
}

// app/src/test/java/com/ai/stargglechat/data/service/RoleStateUpdateServiceTest.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoleLiveStateEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.MemoryChangeLogRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleLiveStateRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.llm.LlmEndpoint
import com.ai.stargglechat.network.service.DeepSeekService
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
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 角色实时状态更新任务契约：
 * - 首轮无状态行：由角色卡初值 + patch 合并插入，写 ADD 日志（old=null）
 * - 后续：MOD 日志（old=旧 JSON，new=新 JSON）
 * - 空 patch / 无实际变化：不写不记日志
 * - 版本戳：源消息被编辑/删除/切变体 → 晚到结果丢弃
 * - 乱序保护：已有更新来源（source_history_id >= 本次）→ 跳过
 * - LLM 失败/异常静默，不抛错不落库
 */
class RoleStateUpdateServiceTest {

    private val stateRepo = mockk<RoleLiveStateRepository>(relaxed = true)
    private val roleCardRepo = mockk<RoleCardRepository>(relaxed = true)
    private val historyRepo = mockk<UserDialogueHistoryRepository>(relaxed = true)
    private val changeLogRepo = mockk<MemoryChangeLogRepository>(relaxed = true)
    private val deepSeekService = mockk<DeepSeekService>()
    private val llmConfigResolver = mockk<LlmConfigResolver>(relaxed = true)

    private val service = RoleStateUpdateService(
        stateRepo, roleCardRepo, historyRepo, changeLogRepo, deepSeekService, llmConfigResolver
    )

    private val roleCard = RoleCardEntity(
        roleId = "r1", userId = "u1", roleName = "侠客",
        roleSex = "男", roleAge = "25", roleHeadImg = "",
        customContent = "江湖剑客", personality = "沉稳"
    )
    private val history = UserDialogueHistoryEntity(
        historyId = "h1", roleId = "r1", userId = "u1", sceneId = "s1",
        userDialogue = "我们出发吧", systemDialogue = "好，我拔剑带路。"
    )

    @Before
    fun setUp() {
        mockkObject(AppLogger)
        every { AppLogger.d(any(), any()) } just runs
        every { AppLogger.w(any(), any<String>()) } just runs
        every { AppLogger.w(any(), any(), any()) } just runs
        every { AppLogger.e(any(), any<String>(), any()) } just runs

        coEvery { roleCardRepo.getByRoleId("r1") } returns roleCard
        coEvery { historyRepo.getById("h1") } returns history
        coEvery { stateRepo.getByScope("r1", "u1", "s1") } returns null
        every { stateRepo.nextId() } returns "gen-id-1"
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

    @Test
    fun `first update inserts state from role card plus patch and logs ADD`() = runTest {
        stubModelResponse("""{"patch":{"locationAction":"在崖边持剑而立","inventory":"长剑"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        val captured = slot<RoleLiveStateEntity>()
        coVerify { stateRepo.insert(capture(captured)) }
        val entity = captured.captured
        val json = JSONObject(entity.fieldsJson)
        assertEquals("侠客", json.getString("roleName"))
        assertEquals("江湖剑客", json.getString("coreProfile"))
        assertEquals("沉稳", json.getString("temperament"))
        assertEquals("在崖边持剑而立", json.getString("locationAction"))
        assertEquals("长剑", json.getString("inventory"))
        assertEquals("h1", entity.sourceHistoryId)
        assertTrue(entity.stateId.isNotBlank())

        coVerify {
            changeLogRepo.appendChange(
                tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                roleId = "r1", userId = "u1", sceneId = "s1",
                targetId = entity.stateId,
                op = MemoryChangeLogEntity.OP_ADD,
                oldValue = null, newValue = any(),
                sourceHistoryId = "h1", batchId = any()
            )
        }
        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
    }

    @Test
    fun `subsequent update merges patch and logs MOD with old and new values`() = runTest {
        val oldJson = """{"roleName":"侠客","coreProfile":"江湖剑客","temperament":"沉稳","locationAction":"在客栈"}"""
        coEvery { stateRepo.getByScope("r1", "u1", "s1") } returns RoleLiveStateEntity(
            stateId = "st1", roleId = "r1", userId = "u1", sceneId = "s1",
            fieldsJson = oldJson, batchId = "b0", sourceHistoryId = "h0"
        )
        stubModelResponse("""{"patch":{"physicalState":"左肩轻伤"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        val capturedJson = slot<String>()
        coVerify { stateRepo.updateFields("st1", capture(capturedJson), any(), "h1") }
        val newJson = capturedJson.captured
        val json = JSONObject(newJson)
        assertEquals("在客栈", json.getString("locationAction"))
        assertEquals("左肩轻伤", json.getString("physicalState"))

        coVerify {
            changeLogRepo.appendChange(
                tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                roleId = "r1", userId = "u1", sceneId = "s1",
                targetId = "st1",
                op = MemoryChangeLogEntity.OP_MOD,
                oldValue = oldJson, newValue = newJson,
                sourceHistoryId = "h1", batchId = any()
            )
        }
        coVerify(exactly = 0) { stateRepo.insert(any()) }
    }

    @Test
    fun `empty patch writes nothing`() = runTest {
        stubModelResponse("{}")

        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) { stateRepo.insert(any()) }
        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { changeLogRepo.appendChange(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `patch clearing a field removes it from merged json`() = runTest {
        val oldJson = """{"roleName":"侠客","inventory":"长剑","locationAction":"在客栈"}"""
        coEvery { stateRepo.getByScope("r1", "u1", "s1") } returns RoleLiveStateEntity(
            stateId = "st1", roleId = "r1", userId = "u1", sceneId = "s1",
            fieldsJson = oldJson, sourceHistoryId = "h0"
        )
        stubModelResponse("""{"patch":{"inventory":""}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        val capturedJson = slot<String>()
        coVerify { stateRepo.updateFields("st1", capture(capturedJson), any(), "h1") }
        assertFalse(JSONObject(capturedJson.captured).has("inventory"))
        assertEquals("在客栈", JSONObject(capturedJson.captured).getString("locationAction"))
    }

    @Test
    fun `late result discarded when source edited during update`() = runTest {
        val edited = history.copy(systemDialogue = "好，我改主意了。")
        coEvery { historyRepo.getById("h1") } returnsMany listOf(history, edited)
        stubModelResponse("""{"patch":{"locationAction":"在崖边"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) { stateRepo.insert(any()) }
        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { changeLogRepo.appendChange(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `late result discarded when source deleted during update`() = runTest {
        coEvery { historyRepo.getById("h1") } returnsMany listOf(history, null)
        stubModelResponse("""{"patch":{"locationAction":"在崖边"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) { stateRepo.insert(any()) }
        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { changeLogRepo.appendChange(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `late result discarded when active variant switched during update`() = runTest {
        val switched = history.copy(systemDialogue = "候选一", systemDialogueVariantIndex = 1)
        coEvery { historyRepo.getById("h1") } returnsMany listOf(history, switched)
        stubModelResponse("""{"patch":{"locationAction":"在崖边"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { stateRepo.insert(any()) }
    }

    @Test
    fun `out of order update skipped when newer source already applied`() = runTest {
        coEvery { stateRepo.getByScope("r1", "u1", "s1") } returns RoleLiveStateEntity(
            stateId = "st1", roleId = "r1", userId = "u1", sceneId = "s1",
            fieldsJson = """{"roleName":"侠客"}""", sourceHistoryId = "h9"
        )
        stubModelResponse("""{"patch":{"locationAction":"在崖边"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { stateRepo.insert(any()) }
        coVerify(exactly = 0) { changeLogRepo.appendChange(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `llm failure or exception silently skips without writes`() = runTest {
        stubModelResponse(null)
        service.processUpdate("r1", "u1", "s1", "h1")

        coEvery {
            deepSeekService.getModelResponse(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
            )
        } throws RuntimeException("network down")
        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) { stateRepo.insert(any()) }
        coVerify(exactly = 0) { stateRepo.updateFields(any(), any(), any(), any()) }
        coVerify(exactly = 0) { changeLogRepo.appendChange(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `missing reply text skips update entirely`() = runTest {
        coEvery { historyRepo.getById("h1") } returns history.copy(systemDialogue = "")
        stubModelResponse("""{"patch":{"locationAction":"在崖边"}}""")

        service.processUpdate("r1", "u1", "s1", "h1")

        coVerify(exactly = 0) {
            deepSeekService.getModelResponse(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()
            )
        }
        coVerify(exactly = 0) { stateRepo.insert(any()) }
    }
}

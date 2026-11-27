package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 完整副本解析与 B 报告 dungeon_progress 字段契约测试（2026-09-01 副本系统落地）。
 *
 * 覆盖：
 * - parseDungeonResponse：正常解析 / 必填三元组缺失拒绝 / 坏 JSON 拒绝 / stages 解析 / round_budget 越界钳制 /
 *   顶层无 "dungeon" 包裹兼容
 * - B 报告模板与字段定义含 dungeon_progress 契约（三值枚举，代码侧推进副本阶段/完成判定）
 */
class DungeonParseTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    private fun validDungeonJson(): String = """
        {"dungeon":{
            "title":"筑基之路",
            "final_goal":"成长到筑基期",
            "completion_criteria":"当众突破至筑基并得到宗门长老见证",
            "power_guarantee":"主角练气九层+师兄筑基初期 > 血衣楼主筑基中期",
            "entry_hook":"坊市偶遇师兄带来宗门大比消息",
            "stages":["练气圆满:拿下大比资格","筑基前夕:夺筑基丹","筑基:大比夺魁突破"],
            "round_budget":18,
            "brief":"【背景与矛盾源】宗门大比在即……"
        }}
    """.trimIndent()

    @Test
    fun `parses valid dungeon json with all fields`() {
        val result = service.parseDungeonResponse(validDungeonJson())

        assertNotNull("有效副本 JSON 必须解析成功", result)
        result!!
        assertEquals("筑基之路", result.title)
        assertEquals("成长到筑基期", result.finalGoal)
        assertEquals("当众突破至筑基并得到宗门长老见证", result.completionCriteria)
        assertEquals(3, result.stages.size)
        assertEquals("练气圆满:拿下大比资格", result.stages[0])
        assertEquals(18, result.roundBudget)
        assertTrue("brief 必须保留原文", result.brief.startsWith("【背景与矛盾源】"))
    }

    @Test
    fun `rejects when required title missing`() {
        val json = """{"dungeon":{"final_goal":"成长到筑基期","completion_criteria":"x","brief":"内容"}}"""
        assertNull("title 缺失必须拒绝（宁缺勿滥，下一轮幂等重试）", service.parseDungeonResponse(json))
    }

    @Test
    fun `rejects when required final_goal missing`() {
        val json = """{"dungeon":{"title":"副本","completion_criteria":"x","brief":"内容"}}"""
        assertNull("final_goal 缺失必须拒绝", service.parseDungeonResponse(json))
    }

    @Test
    fun `rejects when required brief missing`() {
        val json = """{"dungeon":{"title":"副本","final_goal":"目标","completion_criteria":"x"}}"""
        assertNull("brief 缺失必须拒绝", service.parseDungeonResponse(json))
    }

    @Test
    fun `rejects malformed json`() {
        assertNull("坏 JSON 必须返回 null 而非抛出", service.parseDungeonResponse("not a json {"))
    }

    @Test
    fun `accepts json without dungeon wrapper`() {
        // 兼容模型漏掉外层包裹：顶层即字段对象
        val json = """{"title":"副本","final_goal":"目标","completion_criteria":"x","brief":"内容"}"""
        assertNotNull("无 dungeon 包裹须兼容", service.parseDungeonResponse(json))
    }

    @Test
    fun `clamps round_budget into sane range`() {
        val low = service.parseDungeonResponse(
            validDungeonJson().replace("\"round_budget\":18", "\"round_budget\":2")
        )
        assertEquals("低于下限钳到 6", 6, low!!.roundBudget)

        val high = service.parseDungeonResponse(
            validDungeonJson().replace("\"round_budget\":18", "\"round_budget\":99")
        )
        assertEquals("高于上限钳到 40", 40, high!!.roundBudget)
    }

    @Test
    fun `blank stages become empty list not crash`() {
        val json = validDungeonJson().replace(
            Regex("\"stages\":\\[[^]]*]"), "\"stages\":[]"
        )
        val result = service.parseDungeonResponse(json)
        assertNotNull(result)
        assertEquals(0, result!!.stages.size)
    }

    @Test
    fun `preview json template declares dungeon_progress contract`() {
        // B 的 JSON 输出模板必须声明 dungeon_progress（三值枚举），否则 B 永远不输出、副本进度推进失效
        val template = service.buildDirectorPreviewJsonTemplate()
        assertTrue("JSON 模板必须包含 dungeon_progress 字段", template.contains("dungeon_progress"))
        assertTrue(
            "dungeon_progress 三值枚举口径必须声明",
            template.contains("ontrack") && template.contains("stage_cleared") && template.contains("final_cleared")
        )
    }

    @Test
    fun `field definitions require fact-based progress judgement`() {
        // 字段定义必须写明「以正文已发生事实判定、拿不准填 ontrack」——防 B 提前宣告副本完成
        val definitions = service.buildDirectorFieldDefinitions()
        assertTrue("字段定义必须包含 dungeon_progress", definitions.contains("dungeon_progress"))
        assertTrue("必须写明以正文事实判定", definitions.contains("正文已发生的事实"))
        assertTrue("必须写明拿不准填 ontrack", definitions.contains("ontrack"))
    }
}

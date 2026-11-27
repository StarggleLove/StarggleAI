package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全书大纲解析与副本 region_action 联动契约测试（2026-09-09 大纲系统落地）。
 *
 * 覆盖：
 * - parseWorldOutlineResponse：正常解析（地区/势力/配角名册）/ 必填三元组缺失拒绝 / 坏 JSON 拒绝 /
 *   顶层无 "outline" 包裹兼容 / main_lines 超 3 条截断 / 空名势力与地区跳过
 * - parseWorldOutlineExtensionResponse（滚动延伸）：extension/outline/裸根三级包裹兼容 /
 *   regions 空拒绝（延伸唯一硬产物）/ 空主线剔除不截断（合并上限在实体层）
 * - parseDungeonResponse.region_action：缺省 stay / advance 保留 / 非法值归 stay
 *   （地区指针推进的唯一入口，解析错会错推进大纲）
 */
class WorldOutlineParseTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    private fun validOutlineJson(): String = """
        {"outline":{
            "title":"魔渊之路",
            "global_endpoint":"突破元婴，执掌青云宗",
            "protagonist_anchor":"救下神秘老者获得残缺玉佩，与金手指来历相关",
            "main_lines":["血案线:青云城→黑石城→魔渊"],
            "regions":[{
                "name":"青云城",
                "tier":"练气档",
                "factions":[{
                    "name":"血刀门",
                    "stance":"敌",
                    "core_cast":["赵虎:血刀门外门弟子","孙长老:血刀门执法长老"],
                    "secret_plan":"在城内秘密采生炼功",
                    "conflict_with_player":"主角撞破采生现场",
                    "involvement":"客栈冲突引来追杀"
                }],
                "core_event":"揭开血刀门采生案",
                "end_condition":"血刀门采生案当众揭穿",
                "exit":"血刀门背后是魔宗分坛，前往黑石城"
            }]
        }}
    """.trimIndent()

    // ==================== 大纲解析 ====================

    @Test
    fun `parses valid outline json with all fields`() {
        val result = service.parseWorldOutlineResponse(validOutlineJson())

        assertNotNull("有效大纲 JSON 必须解析成功", result)
        result!!
        assertEquals("魔渊之路", result.title)
        assertEquals("突破元婴，执掌青云宗", result.globalEndpoint)
        assertEquals("救下神秘老者获得残缺玉佩，与金手指来历相关", result.protagonistAnchor)
        assertEquals(1, result.mainLines.size)
        assertEquals("血案线:青云城→黑石城→魔渊", result.mainLines[0])
        assertEquals(1, result.regions.size)
        val region = result.regions[0]
        assertEquals("青云城", region.name)
        assertEquals("练气档", region.tier)
        assertEquals("揭开血刀门采生案", region.coreEvent)
        assertEquals("血刀门采生案当众揭穿", region.endCondition)
        assertEquals("血刀门背后是魔宗分坛，前往黑石城", region.exit)
        assertEquals(1, region.factions.size)
        val faction = region.factions[0]
        assertEquals("血刀门", faction.name)
        assertEquals("敌", faction.stance)
        assertEquals(2, faction.coreCast.size)
        assertEquals("赵虎:血刀门外门弟子", faction.coreCast[0])
        assertEquals("在城内秘密采生炼功", faction.secretPlan)
        assertEquals("主角撞破采生现场", faction.conflictWithPlayer)
        assertEquals("客栈冲突引来追杀", faction.involvement)
    }

    @Test
    fun `rejects when required title missing`() {
        val json = validOutlineJson().replace("\"title\":\"魔渊之路\",", "")
        assertNull("title 缺失必须拒绝（宁缺勿滥，下一轮幂等重试）", service.parseWorldOutlineResponse(json))
    }

    @Test
    fun `rejects when required global_endpoint missing`() {
        val json = validOutlineJson().replace("\"global_endpoint\":\"突破元婴，执掌青云宗\",", "")
        assertNull("global_endpoint 缺失必须拒绝（全局终点是治长线漂移的锚）", service.parseWorldOutlineResponse(json))
    }

    @Test
    fun `rejects when regions missing or empty`() {
        val empty = """{"outline":{"title":"魔渊之路","global_endpoint":"突破元婴","regions":[]}}"""
        assertNull("空地区必须拒绝（无地区链即无大纲）", service.parseWorldOutlineResponse(empty))

        val missing = """{"outline":{"title":"魔渊之路","global_endpoint":"突破元婴"}}"""
        assertNull("无 regions 字段必须拒绝", service.parseWorldOutlineResponse(missing))
    }

    @Test
    fun `rejects malformed json`() {
        assertNull("坏 JSON 必须返回 null 而非抛出", service.parseWorldOutlineResponse("not a json {"))
    }

    @Test
    fun `accepts json without outline wrapper`() {
        // 兼容模型漏掉外层包裹：顶层即字段对象
        val json = """{"title":"魔渊之路","global_endpoint":"突破元婴","protagonist_anchor":"卷入","main_lines":[],"regions":[{"name":"青云城","tier":"练气档","factions":[],"core_event":"事件","end_condition":"条件","exit":"出口"}]}"""
        assertNotNull("无 outline 包裹须兼容", service.parseWorldOutlineResponse(json))
    }

    @Test
    fun `truncates main_lines to three`() {
        val json = validOutlineJson().replace(
            "\"main_lines\":[\"血案线:青云城→黑石城→魔渊\"]",
            "\"main_lines\":[\"线1\",\"线2\",\"线3\",\"线4\",\"线5\"]"
        )
        val result = service.parseWorldOutlineResponse(json)
        assertNotNull(result)
        assertEquals("跨区主线硬上限 3 条（超出截断，防稀释焦点）", 3, result!!.mainLines.size)
    }

    @Test
    fun `skips blank-name factions and regions`() {
        val json = validOutlineJson()
            .replace("\"name\":\"血刀门\"", "\"name\":\"\"") // 势力空名 → 跳过该势力
        val result = service.parseWorldOutlineResponse(json)
        assertNotNull("势力全空不否定整份大纲", result)
        assertEquals(0, result!!.regions[0].factions.size)

        val noRegionName = validOutlineJson().replace("\"name\":\"青云城\"", "\"name\":\"\"")
        assertNull("地区空名 → 该地区无效 → regions 空 → 整份拒绝", service.parseWorldOutlineResponse(noRegionName))
    }

    // ==================== 滚动延伸解析 ====================

    @Test
    fun `parses valid extension json with extension wrapper`() {
        val json = validOutlineJson().replace("\"outline\"", "\"extension\"")
        val result = service.parseWorldOutlineExtensionResponse(json)

        assertNotNull("延伸响应必须解析成功", result)
        result!!
        assertEquals("新增地区链解析", 1, result.regions.size)
        assertEquals("青云城", result.regions[0].name)
        assertEquals("主线清单解析（完整清单，旧+新，合并口径在实体层）", 1, result.mainLines.size)
        assertEquals("血案线:青云城→黑石城→魔渊", result.mainLines[0])
    }

    @Test
    fun `extension parse tolerates outline wrapper and bare root`() {
        val bare = """{"regions":[{"name":"青云城","tier":"练气档","factions":[],"core_event":"事件","end_condition":"条件","exit":"出口"}],"main_lines":["线1"]}"""
        assertNotNull("无包裹（顶层即字段对象）须兼容", service.parseWorldOutlineExtensionResponse(bare))
        assertNotNull("outline 包裹漏改也兼容", service.parseWorldOutlineExtensionResponse(validOutlineJson()))
    }

    @Test
    fun `extension parse rejects empty regions and malformed json`() {
        assertNull("空 regions（无新增地区）必须拒绝（延伸唯一硬产物）", service.parseWorldOutlineExtensionResponse("""{"extension":{"regions":[],"main_lines":["线"]}}"""))
        assertNull("缺 regions 字段必须拒绝", service.parseWorldOutlineExtensionResponse("""{"extension":{"main_lines":["线"]}}"""))
        assertNull("坏 JSON 必须返回 null 而非抛出", service.parseWorldOutlineExtensionResponse("not a json {"))
    }

    @Test
    fun `extension parse filters blank main lines uncapped`() {
        val json = validOutlineJson().replace("\"outline\"", "\"extension\"")
            .replace("\"main_lines\":[\"血案线:青云城→黑石城→魔渊\"]", "\"main_lines\":[\"\",\"线1\",\"线2\",\"线3\",\"线4\"]")
        val result = service.parseWorldOutlineExtensionResponse(json)
        assertNotNull(result)
        assertEquals("空段剔除；不在此截断（旧优先合并的总量上限在实体层 mergeMainLines）", 4, result!!.mainLines.size)
    }

    // ==================== 副本 region_action 联动契约 ====================

    private fun dungeonJsonWithAction(action: String?): String {
        val actionPart = action?.let { ",\"region_action\":\"$it\"" } ?: ""
        return """{"dungeon":{"title":"副本","final_goal":"目标","completion_criteria":"条件","brief":"总纲"$actionPart}}"""
    }

    @Test
    fun `region_action defaults to stay when absent`() {
        val result = service.parseDungeonResponse(dungeonJsonWithAction(null))
        assertNotNull(result)
        assertEquals("无大纲/未判定时缺省 stay（自由生成口径不变）", "stay", result!!.regionAction)
    }

    @Test
    fun `region_action advance is preserved`() {
        val result = service.parseDungeonResponse(dungeonJsonWithAction("advance"))
        assertEquals("advance 须保留（地区指针推进依据）", "advance", result!!.regionAction)
    }

    @Test
    fun `region_action invalid value falls back to stay`() {
        val result = service.parseDungeonResponse(dungeonJsonWithAction("jump"))
        assertEquals("非法值归 stay（宁不推进不误推进）", "stay", result!!.regionAction)
    }

    @Test
    fun `dungeon system prompt declares region_action contract`() {
        val prompt = com.ai.stargglechat.data.util.DungeonPromptBuilder.buildSystemPrompt(
            com.ai.stargglechat.data.util.DungeonPromptBuilder.DungeonDesignInput(genreGoalTemplate = "模板")
        )
        assertTrue("副本生成契约必须声明 region_action（大纲地区推进入口）", prompt.contains("region_action"))
        assertTrue("判定口径必须引用地区结束条件", prompt.contains("地区结束条件"))
        assertTrue("advance 必须声明按下一地区设计开局副本", prompt.contains("下一地区"))
    }
}

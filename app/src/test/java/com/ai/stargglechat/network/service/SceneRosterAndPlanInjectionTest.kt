package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证「选角/布景前移 + 目标轴心接线」（2026-09-08）：
 * 1. A 侧 [RoomAdventureCallService.buildDirectorSceneRosterRule]：本章舞台清单输出规则——
 *    名单非调度（禁事件编排/台词/动作）、新增守「新要素限制」配额、无把握空串（fail-open）
 * 2. [RoomAdventureCallService.parseDirectorOutlineResponse]：scene_roster 解析与缺失兜底
 * 3. B 侧 [RoomAdventureCallService.buildDirectorStageRosterSection]：名单=选角默认边界而非走位表，
 *    缺失/空不注入（fail-open，B 自主选角）
 * 4. B 侧 [RoomAdventureCallService.buildDirectorPlayerPlanSection]：上一轮复盘（C）产物 player_plan
 *    作目标轴心注入（此前全链路只有 A 与主 LLM 消费计划，B 盲选助力/高光）
 */
class SceneRosterAndPlanInjectionTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== A 侧：舞台清单规则 ====================

    @Test
    fun `roster rule covers scene characters forces props`() {
        val rule = service.buildDirectorSceneRosterRule()

        assertTrue("must name the field", rule.contains("scene_roster"))
        assertTrue("must cover scene", rule.contains("场景"))
        assertTrue("must cover cast", rule.contains("登场角色"))
        assertTrue("must cover forces", rule.contains("势力到场"))
        assertTrue("must cover key props", rule.contains("关键物"))
    }

    @Test
    fun `roster rule is roster not choreography`() {
        // 名单非调度：只写谁/什么到场与姿态，禁事件编排/台词/动作设计（血肉归正文与 B 指导）
        val rule = service.buildDirectorSceneRosterRule()

        assertTrue("must declare roster-only discipline", rule.contains("名单纪律"))
        assertTrue("must ban event choreography", rule.contains("禁止事件编排"))
        assertTrue("must ban dialogue", rule.contains("台词"))
        assertTrue("must ban action design", rule.contains("动作设计"))
    }

    @Test
    fun `roster rule keeps quota and anchoring discipline`() {
        val rule = service.buildDirectorSceneRosterRule()

        assertTrue("new entities must count against quota", rule.contains("新要素限制"))
        assertTrue("new entities must anchor existing material", rule.contains("锚定已有素材"))
        assertTrue("new cast must justify appearance", rule.contains("到场理由"))
    }

    @Test
    fun `roster rule fail-open on uncertainty`() {
        // 无把握输出空串 → B 自主选角，禁止硬凑
        val rule = service.buildDirectorSceneRosterRule()

        assertTrue("must allow empty string fallback", rule.contains("空字符串"))
        assertTrue("must ban forced fill", rule.contains("禁止硬凑"))
    }

    // ==================== A 侧：scene_roster 解析 ====================

    @Test
    fun `parse outline extracts scene_roster`() {
        val response = outlineResponse(sceneRoster = "场景：黑风寨外山道；登场角色：陈让、二当家；势力到场：黑风寨（明面围杀）")

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals(
            "scene_roster must be carried",
            "场景：黑风寨外山道；登场角色：陈让、二当家；势力到场：黑风寨（明面围杀）",
            result.sceneRoster
        )
    }

    @Test
    fun `parse outline fail-open when scene_roster absent`() {
        // 缺失 scene_roster → 空串 = B 自主选角，不抛错不硬凑
        val response = outlineResponse(sceneRoster = null)

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("absent scene_roster must fall back to empty", "", result.sceneRoster)
        assertTrue("other fields unaffected", result.firstNode.isNotBlank())
    }

    // ==================== B 侧：舞台清单注入 ====================

    @Test
    fun `stage roster section declares default boundary not walk table`() {
        val section = service.buildDirectorStageRosterSection("场景：黑风寨外山道；登场角色：陈让、二当家")

        assertTrue("must frame as default boundary", section.contains("默认边界"))
        assertTrue("must bind character_motivation coverage", section.contains("character_motivation"))
        assertTrue("must allow trimming", section.contains("可裁掉"))
        assertTrue("must keep B free in choreography", section.contains("名单不是走位表"))
        assertTrue("must bind world_brief scene", section.contains("world_brief"))
        assertTrue("reinforcement only from scene npcs", section.contains("当前场景 NPC"))
    }

    @Test
    fun `stage roster section fail-open when blank`() {
        // 缺失/空 → 不注入（B 照旧自主选角，仿 mechanism_flags fail-open 哲学）
        assertEquals("", service.buildDirectorStageRosterSection(null))
        assertEquals("", service.buildDirectorStageRosterSection(""))
        assertEquals("", service.buildDirectorStageRosterSection("   "))
    }

    // ==================== B 侧：主角行动计划注入 ====================

    @Test
    fun `player plan section anchors chapter goal and assist to plan`() {
        val plan = playerPlanJson().toString()
        val section = service.buildDirectorPlayerPlanSection(plan)

        assertTrue("must frame as goal axis", section.contains("目标轴心"))
        assertTrue("must be read-only", section.contains("只读"))
        assertTrue("must not let B rewrite plan", section.contains("禁止本章指导擅自改写目标"))
        assertTrue("must bind chapter_goal", section.contains("chapter_goal"))
        assertTrue("must bind plot_assist", section.contains("plot_assist"))
        assertTrue("must bind highlight_moment", section.contains("highlight_moment"))
        assertTrue("must carry the plan payload", section.contains("寻妻"))
    }

    @Test
    fun `player plan section fail-open when blank`() {
        // 首轮/复盘未产出 → 不注入防噪音
        assertEquals("", service.buildDirectorPlayerPlanSection(null))
        assertEquals("", service.buildDirectorPlayerPlanSection(""))
    }

    // ==================== 注入纪律：无 emoji ====================

    @Test
    fun `no emoji in injected sections`() {
        listOf(
            service.buildDirectorSceneRosterRule(),
            service.buildDirectorStageRosterSection("场景：试炼场"),
            service.buildDirectorPlayerPlanSection(playerPlanJson().toString())
        ).forEach { section ->
            val hasEmoji = section.any { it.code > 0x2600 && !it.isLetterOrDigit() && it !in ' '..'~' && it !in '　'..'～' }
            assertTrue("injected prompts must not contain emoji (外部系统报错)", !hasEmoji)
        }
    }

    // ==================== 测试脚手架 ====================

    /** A 响应壳：choices[0].message.content 为 JSON 字符串（同 [DirectorReviewParseTest] 惯例） */
    private fun outlineResponse(sceneRoster: String?): JSONObject {
        val content = JSONObject().apply {
            put("chapter_title", "公开摊牌")
            put("user_preference", "证明自己")
            put("plot_direction", "当前矛盾→推进路径→高潮锚点")
            put("node_intents", JSONArray().apply { put("查清遗物下落") })
            put("first_node", "陈让踏入黑风寨山门")
            if (sceneRoster != null) put("scene_roster", sceneRoster)
        }
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", content.toString()) })
                })
            })
        }
    }

    /** 合法的 player_plan 样例（1 主线 + 1 次线） */
    private fun playerPlanJson(): JSONObject = JSONObject().apply {
        put("primary", JSONObject().apply {
            put("goal", "寻妻")
            put("motive", "执念")
            put("progress", "已查到线索")
            put("next_step", "前往黑风寨打探")
            put("needs", "寨内眼线")
            put("status", "ACTIVE")
        })
        put("secondary", JSONArray().apply {
            put(JSONObject().apply {
                put("goal", "筹措盘缠")
                put("motive", "生计")
                put("progress", "")
                put("next_step", "变卖遗物")
                put("needs", "买家")
                put("status", "ACTIVE")
            })
        })
    }
}

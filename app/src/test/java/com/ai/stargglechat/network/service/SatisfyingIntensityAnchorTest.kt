package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证爽点烈度锚（2026-08-30「危险免费，收获有价」改造）：
 * - 导演A 弧线方向规则 [RoomAdventureCallService.buildArcDirectionRules]：
 *   张力来源危机型前置 + 爽点规划收获与代价对账；
 * - 题材轴心落地门禁 [RoomAdventureCallService.ASYNC_DIRECTOR_ADVENTURE_INTENSITY_RULE]：
 *   超凡危险场 + 世界威胁活性（仅超凡流派注入，现代言情不注入——分流在 A prompt 组装处）；
 * - 爽点驱动力 [RoomAdventureCallService.GENERIC_SATISFYING_HINT]：烈度向实质碰撞倾斜。
 *
 * 背景：日志分析确认剧情单调成因之一是「爽点正激励真空」——密度配额拆除后仅剩
 * 「爽点自然生发」一句，导演在负向门禁密集环境系统性滑向低冲突口水仗。本锚点
 * 给烈度下限（不恢复数量配额），并强制超凡世界把主角带进危险场。
 */
class SatisfyingIntensityAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `arc direction tension source prioritizes crisis types`() {
        val rules = service.buildArcDirectionRules("4-6")

        assertTrue("tension source must list crisis types first", rules.contains("生存危机/环境危险/武力冲突/时限压力排前"))
        assertTrue("at least 2 rounds must carry crisis-type tension", rules.contains("至少2轮的张力来源须为危机型"))
        assertTrue("tension must be forced into concrete plots", rules.contains("强制引发张力剧情"))
    }

    @Test
    fun `arc direction satisfying rule carries harvest-cost accounting`() {
        val rules = service.buildArcDirectionRules("4-6")

        assertTrue("harvest must state what protagonist paid", rules.contains("收获与代价对账"))
        assertTrue("high risk high reward is default pricing", rules.contains("高风险高回报是弧线的默认定价"))
        assertTrue("harvest must land closed-loop (not dangling)", rules.contains("禁止爽点悬空不兑现"))
        assertTrue("non-collision satisfying types capped at 1 round", rules.contains("只允许持续1轮"))
    }

    @Test
    fun `adventure intensity rule carries danger-zone gate and world threat pulse`() {
        val rule = RoomAdventureCallService.ASYNC_DIRECTOR_ADVENTURE_INTENSITY_RULE

        assertTrue("must carry P0 gate header", rule.contains("题材轴心落地门禁"))
        assertTrue("must gate protagonist into supernatural danger zone", rule.contains("超凡危险场"))
        assertTrue("livelihood line must not dominate 2 consecutive rounds", rule.contains("不得连续2轮成为剧情主体"))
        assertTrue("world threat must approach protagonist's life circle", rule.contains("世界威胁活性"))
        assertTrue("threat approaches in tangible forms", rule.contains("袭击/封锁/宵禁/疏散/戒严/物价异常"))
        assertTrue("danger is narrative resource to deploy proactively", rule.contains("危险是叙事资源"))
    }

    @Test
    fun `world threat pulse is round-bound scheduled like foreshadowing`() {
        // 2026-08-30 二修（日志实锤）：模糊的「弧线覆盖期内至少一次」被 flash 模型无视——
        // 伏笔排期因有明确格式+代码追踪被认真执行，世界威胁活性改排期制复刻同一模式
        val rule = RoomAdventureCallService.ASYNC_DIRECTOR_ADVENTURE_INTENSITY_RULE

        assertTrue("must mark scheduled regime", rule.contains("排期制"))
        assertTrue("schedule must land within 3 rounds from now", rule.contains("从本轮起不超过3轮内落地一次"))
        assertTrue("schedule must name round and form", rule.contains("第N轮+形态"))
        assertTrue("missing schedule counts as unmet", rule.contains("未写排期视为未满足本条"))
        assertTrue("schedule rides in plot_direction like foreshadowing schedule", rule.contains("与伏笔排期同格式"))
        assertTrue("scheduled danger may reuse brainstorm resistance catalyst", rule.contains("可与脑洞池阻力型催化剂为同一事件"))
    }

    @Test
    fun `base rules must not carry the modern-gated intensity rule`() {
        // 分流门禁只在 A prompt 组装处按 isModern 注入，P0 总纲（A/B 共享）不应携带——
        // 现代言情房间经 buildDirectorBaseRules 组装的总纲不应出现超凡危险场文本
        val rules = service.buildDirectorBaseRules()
        assertFalse("base rules must not carry the supernatural-only gate", rules.contains("超凡危险场"))
    }

    @Test
    fun `generic satisfying hint tilts intensity toward real collisions`() {
        val hint = RoomAdventureCallService.GENERIC_SATISFYING_HINT

        assertTrue("satisfying hint header kept", hint.contains("爽点驱动力"))
        assertTrue("natural-generation base kept", hint.contains("爽点由剧情自然生发"))
        assertTrue("intensity tilted toward collisions not pure emotion", hint.contains("烈度向实质碰撞倾斜"))
        assertTrue("chase/robbery/ambush/public-reversal are usable ammo", hint.contains("追杀、劫夺、设局、当众反杀都是可随时取用的爽点弹药"))
        assertFalse("hint must not restore density quota", hint.contains("不低于 3 处"))
        assertFalse("hint must not restore density hard rule", hint.contains("爽点密度硬规则"))
    }

    @Test
    fun `b-side guidance mandatory rules carry substantive collision floor`() {
        val rules = service.buildGuidanceMandatoryRules()

        assertTrue("tension threshold prioritizes crisis types", rules.contains("优先危机型：生存危机/环境危险/武力冲突/时限压力"))
        assertTrue("substantive collision floor present", rules.contains("实质碰撞保底"))
        assertTrue("every chapter needs at least one collision", rules.contains("本章至少安排一次实质碰撞"))
        assertTrue("pure-dialogue must not run consecutive with last round", rules.contains("纯对话谈判/心理拉扯不得与上轮连续"))
    }

    @Test
    fun `b-side collision floor enforces intensity rotation`() {
        // 2026-08-30 二修：B 侧与 P0 #12 同步换轨制——上轮低烈度本章必须高烈度
        val rules = service.buildGuidanceMandatoryRules()

        assertTrue("must mark rotation regime", rules.contains("换轨制"))
        assertTrue("low-intensity institutional collisions named", rules.contains("低烈度（意外事件/重大利益变动/流程/审查/谈判/上报等制度型碰撞）"))
        assertTrue("low-intensity must not run two consecutive rounds", rules.contains("低烈度不得连续两轮"))
        assertTrue("last-round-low forces high-intensity this round", rules.contains("本章必须落地一次高烈度碰撞"))
    }
}

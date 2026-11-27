package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演A阶段细纲特别要求 [RoomAdventureCallService.buildDirectorPhaseOutlineHint]：
 * 高潮期（step=4）注入「3-8轮门禁」——N<3 禁收束、3≤N≤8 可收束、N>8 应收束；
 * 铺垫/收获期（step=1）注入五段循环①⑤段要求（1轮/至多连续2轮，超限强制进冲突）；
 * 危机期（step=3）注入五段循环②③段要求——冲突段第2轮加剧或了断、危机段结局优先级
 * （胜>惨胜>完胜>负，负强制埋反杀/涅槃伏笔）、超5轮硬上限强制了断；
 * 探索期（step=2）注入「执行推力」——上轮爽点为非冲突/碰撞/打斗型（悬疑/调查/试探等）
 *   或探索停滞 ≥3 轮时，强制细纲打破探索/调查循环：超凡优先修炼突破（修炼优先·资源最大化），
 *   否则升级为冲突/碰撞/战斗；现代流派（isModern）不含修炼指令，直接升级为冲突/对抗；
 * 其余 step 不注入。
 *
 * 背景：细纲末尾章节此前被规则引导提前收束高潮（「若高潮结束开始引入下一轮剧情和计划」、
 * 「末尾节点连回既有剧情线」），导致主 LLM 两三轮跑完高潮。本函数在高潮期强制细纲
 * 末尾章停留在高潮关键事件特写，只有高潮已明确持续 3-8 轮才允许收束。
 * 2026-08-31 五段循环状态机（用户产品定位：快节奏冒险游戏）落地后，step1/step3
 * 补齐阶段特别要求，原线性推演（step3→强制step4）废除。
 */
class DirectorPhaseOutlineHintTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== 高潮期（step=4） ====================

    @Test
    fun `climax block renders when prevStep is 4 and forbids ending before 3 rounds`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 4, prevDuration = 1)

        assertTrue("must start with newline to separate from prev prompt section", hint.startsWith("\n"))
        assertTrue("must render 高潮期 header", hint.contains("高潮期弧线方向特别要求"))
        assertTrue("must reference climax round count", hint.contains("已持续 1 轮"))
        assertTrue("must forbid ending/close-up in tail rounds", hint.contains("严禁末尾轮引导高潮结束/收束/结局"))
        assertTrue("must forbid tying tail back to new plot line", hint.contains("严禁末尾里程碑连回新剧情线"))
        assertTrue("must require close-up on key events", hint.contains("逐场特写"))
    }

    @Test
    fun `climax block forbids ending when prevDuration is 0 treated as round 1`() {
        // legacy/缺失 duration → 调用方归 1（未满3轮），此处验证函数对 0 也安全落入禁收束分支
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 4, prevDuration = 0)

        assertTrue("must treat 0 as not yet 3 rounds", hint.contains("高潮未满3轮"))
        assertTrue("must forbid tail ending", hint.contains("严禁末尾轮引导高潮结束/收束/结局"))
    }

    @Test
    fun `climax block allows ending within 3 to 8 rounds window`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 4, prevDuration = 5)

        assertTrue("must render 3-8 window tier", hint.contains("3 ≤ N ≤ 8"))
        assertTrue("must allow natural wind-down", hint.contains("可安排高潮的自然收束"))
        // 2026-09-07 收束后下一章=收获轮四面结算（A 侧须预埋善后素材）
        assertTrue("wind-down must preview harvest round settlement", hint.contains("下一章即收获轮"))
    }

    @Test
    fun `climax block requires ending beyond 8 rounds upper bound`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 4, prevDuration = 9)

        assertTrue("must render over-limit tier", hint.contains("N > 8"))
        assertTrue("must require ending the climax", hint.contains("必须收束当前高潮"))
        assertTrue("must guard against infinite climax", hint.contains("防止高潮无限拖延"))
        assertTrue("over-limit tier must direct next chapter to harvest settlement", hint.contains("下一章即收获轮"))
    }

    // ==================== 铺垫/收获期（step=1） ====================

    @Test
    fun `serenity block renders when prevStep is 1`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 1, prevDuration = 0)

        assertTrue("must start with newline to separate from prev prompt section", hint.startsWith("\n"))
        assertTrue("must render 铺垫/收获期 header", hint.contains("铺垫/收获期弧线方向特别要求"))
        assertTrue("must carry both setup and harvest round definitions", hint.contains("铺垫轮") && hint.contains("收获轮"))
        // 2026-09-07 收获轮四面结算（与 B 状态机⑤同口径）
        assertTrue("harvest round must carry four-way settlement", hint.contains("四面结算"))
        assertTrue("settlement must convert gains and settle aftermath", hint.contains("资源变现") && hint.contains("善后填平"))
        assertTrue("must forbid 纯铺垫 nodes", hint.contains("禁止\"听到传闻\"式纯铺垫轮次"))
    }

    @Test
    fun `setup block forces conflict after two consecutive rounds`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 1, prevDuration = 2)

        assertTrue("must carry hard cap note", hint.contains("硬上限2轮"))
        assertTrue("must force conflict entry", hint.contains("必须引入冲突（step=2/3）"))
    }

    @Test
    fun `setup block carries no cap note within limit`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 1, prevDuration = 1)
        assertFalse("must not force conflict before cap reached", hint.contains("必须引入冲突"))
    }

    // ==================== 危机期（step=3） ====================

    @Test
    fun `conflict tier forces escalation or settlement by round 2`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 3, prevDuration = 2)

        assertTrue("must render 危机期 header", hint.contains("危机期弧线方向特别要求"))
        assertTrue("must carry conflict tier", hint.contains("冲突段（第2轮）"))
        assertTrue("must force escalate or settle", hint.contains("加剧升级（进入危机段）或当场了断"))
        assertTrue("must carry outcome branches", hint.contains("胜=新增敌人信息伏笔"))
    }

    @Test
    fun `crisis tier carries outcome priority and comeback foreshadow`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 3, prevDuration = 4)

        assertTrue("must carry crisis tier", hint.contains("危机段（第2轮，危机最多3轮）"))
        assertTrue("must carry outcome priority", hint.contains("胜（收获大于付出）> 惨胜"))
        assertTrue("must guard against fake crisis crush", hint.contains("碾压说明危机是假的"))
        assertTrue("must plant comeback foreshadow on defeat", hint.contains("反杀/涅槃伏笔助力"))
    }

    @Test
    fun `crisis overrun forces resolution beyond five rounds`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 3, prevDuration = 6)

        assertTrue("must carry overrun verdict", hint.contains("已超硬上限（5轮）"))
        assertTrue("must force climax or wrap-up", hint.contains("进入高潮（step=4）或当场收场"))
    }

    // ==================== 探索期（step=2）执行推力 ====================

    @Test
    fun `exploration block injects escalation when prev satisfyingType is non-conflict`() {
        val hint = service.buildDirectorPhaseOutlineHint(
            prevStep = 2, prevDuration = 1,
            prevSatisfyingType = "真相逼近的悬疑感"
        )

        assertTrue("must start with newline to separate from prev prompt section", hint.startsWith("\n"))
        assertTrue("must render 探索期执行推力 header", hint.contains("探索期执行推力"))
        assertTrue("must name the non-conflict satisfying type", hint.contains("真相逼近的悬疑感"))
        assertTrue("must demand break out of exploration loop", hint.contains("强制升级，打破探索/调查循环"))
        assertTrue("must prioritize cultivation when resource allows", hint.contains("优先升级落点 = 修炼突破"))
        assertTrue("must fall back to conflict/combat", hint.contains("否则升级为冲突/碰撞/战斗等实质爽点"))
        assertTrue("must forbid endless investigation", hint.contains("禁止连续"))
    }

    @Test
    fun `exploration block injects escalation when duration reaches 3 rounds`() {
        val hint = service.buildDirectorPhaseOutlineHint(prevStep = 2, prevDuration = 3)

        assertTrue("must render 探索期执行推力 header", hint.contains("探索期执行推力"))
        assertTrue("must reference stalled duration", hint.contains("已持续3轮"))
        assertTrue("must prioritize cultivation when resource allows", hint.contains("优先升级落点 = 修炼突破"))
        assertTrue("must fall back to conflict/combat", hint.contains("否则升级为冲突/碰撞/战斗等实质爽点"))
    }

    @Test
    fun `exploration block stays empty for short conflict-style exploration`() {
        // 上轮爽点为冲突/战斗型（非润滑剂），且探索未满3轮 → 不注入执行推力
        val hint = service.buildDirectorPhaseOutlineHint(
            prevStep = 2, prevDuration = 1,
            prevSatisfyingType = "生死对决"
        )
        assertEquals("step=2 + conflict satisfyingType + short duration → empty hint", "", hint)
    }

    @Test
    fun `exploration block combines non-conflict and stalled reasons`() {
        val hint = service.buildDirectorPhaseOutlineHint(
            prevStep = 2, prevDuration = 5,
            prevSatisfyingType = "真相逼近的悬疑感"
        )

        assertTrue("must reference both non-conflict type and stalled duration", hint.contains("真相逼近的悬疑感"))
        assertTrue("must mention 已持续5轮", hint.contains("已持续5轮"))
        assertTrue("must render 探索期执行推力 header", hint.contains("探索期执行推力"))
    }

    @Test
    fun `exploration block omits cultivation for modern genre`() {
        val hint = service.buildDirectorPhaseOutlineHint(
            prevStep = 2, prevDuration = 3,
            isModern = true
        )

        assertTrue("must render 探索期执行推力 header", hint.contains("探索期执行推力"))
        assertFalse("must NOT inject cultivation for modern genre", hint.contains("修炼"))
        assertFalse("must NOT inject 境界/闭关 for modern genre", hint.contains("境界"))
        assertTrue("must still demand conflict escalation", hint.contains("冲突/对抗"))
    }

    @Test
    fun `exploration block must not leak code identifier into prompt`() {
        val hint = service.buildDirectorPhaseOutlineHint(
            prevStep = 2, prevDuration = 1,
            prevSatisfyingType = "真相逼近的悬疑感"
        )
        assertFalse("must not contain Java/Kotlin class name GenrePromptConfig", hint.contains("GenrePromptConfig"))
    }

    // ==================== 其他 step ====================

    @Test
    fun `no hint for non-phase steps`() {
        listOf(0).forEach { step ->
            val hint = service.buildDirectorPhaseOutlineHint(prevStep = step, prevDuration = 3)
            assertEquals("step=$step → empty hint", "", hint)
        }
    }
}

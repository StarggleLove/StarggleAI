package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证五段循环「节奏位置锚」（[RoomAdventureCallService.buildPhaseRoundHint]）：
 * 代码算轮次，B 免推算——把「本章延续同 step 即为第几轮 + 触顶/终局窗口」显式注入。
 *
 * 背景缺口：step=3 双语义（冲突硬/危机），危机段精确起点仅 B 自身可知，
 * 终局窗口统一按 step3 总连续轮数口径（总连续第 5 轮=危机末轮），与 A 侧分级同口径。
 */
class PhaseRoundHintTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `invalid input returns empty`() {
        assertTrue("step 0 (first round, no prev state) must be blank", service.buildPhaseRoundHint(0, 1).isEmpty())
        assertTrue("duration 0 must be blank", service.buildPhaseRoundHint(3, 0).isEmpty())
        assertTrue("step out of range must be blank", service.buildPhaseRoundHint(5, 2).isEmpty())
    }

    @Test
    fun `every non-blank hint carries next round arithmetic anchor`() {
        for (step in 1..4) {
            for (duration in 1..9) {
                val hint = service.buildPhaseRoundHint(step, duration)
                assertTrue(
                    "step=$step duration=$duration must carry 总连续第 ${duration + 1} 轮 anchor",
                    hint.contains("总连续第 ${duration + 1} 轮"),
                )
            }
        }
    }

    @Test
    fun `step1 at cap 2 forces conflict entry`() {
        val hint = service.buildPhaseRoundHint(1, 2)
        assertTrue("cap reached must be reported", hint.contains("硬上限 2 轮已到顶"))
        assertTrue("must force conflict entry", hint.contains("引入冲突"))
        assertTrue("next round must be 3", hint.contains("总连续第 3 轮"))
    }

    @Test
    fun `step1 below cap reports position without cap warning`() {
        val hint = service.buildPhaseRoundHint(1, 1)
        assertFalse("below cap must not claim cap reached", hint.contains("已到顶"))
        assertTrue(hint.contains("上轮为铺垫/收获段第 1 轮"))
    }

    @Test
    fun `step2 at cap forces escalation or settlement`() {
        val hint = service.buildPhaseRoundHint(2, 2)
        assertTrue("cap consumed must be reported", hint.contains("配额 2 轮已用尽"))
        assertTrue("must offer escalate/settle branches", hint.contains("加剧升级") && hint.contains("当场了断"))
    }

    @Test
    fun `step3 early rounds defer crisis start to B knowledge`() {
        val hint = service.buildPhaseRoundHint(3, 1)
        assertTrue("early rounds must not fabricate crisis round number", hint.contains("危机段第 1 轮"))
        hint2Assertions(service.buildPhaseRoundHint(3, 2))
    }

    private fun hint2Assertions(hint: String) {
        // 2026-09-13 两拍节奏：duration==2 从双分支拆出为出路信号窗（原双分支文本归 duration==1）
        assertTrue("duration 2 must carry exit-signal window", hint.contains("出路信号"))
        assertTrue("exit signal must offer three forms", hint.contains("三选一"))
        assertTrue("solution-grade force must not drop in same round", hint.contains("解决级外力不得本章空降直接了断"))
    }

    @Test
    fun `step3 duration4 is crisis final round with defeat window open`() {
        val hint = service.buildPhaseRoundHint(3, 4)
        assertTrue("total round 5 = crisis final round", hint.contains("总连续第 5 轮=危机末轮"))
        assertTrue("defeat window open this round only", hint.contains("负（逃命）结局仅本轮允许"))
        assertTrue("must anchor comeback foreshadow", hint.contains("反杀/涅槃伏笔助力副本"))
    }

    @Test
    fun `step3 duration3 is mid crisis with window preview`() {
        val hint = service.buildPhaseRoundHint(3, 3)
        assertTrue("must preview window position", hint.contains("终局窗口=总连续第 5 轮"))
        assertFalse("window not open yet at round 4", hint.contains("仅本轮允许"))
        // 2026-09-13 兑现窗开放：总连续第 4 轮=上轮助力苗头可指名兑现
        assertTrue("cash-in window must be open at round 4", hint.contains("兑现窗口开放"))
        assertTrue("cash-in must offer three anchors", hint.contains("锚定苗头/已有资产/世界自洽乱入附一句来路"))
    }

    @Test
    fun `step3 duration5 exceeds cap and closes defeat window`() {
        val hint = service.buildPhaseRoundHint(3, 5)
        assertTrue("cap exceeded must be reported", hint.contains("超 5 轮硬上限"))
        assertTrue("defeat window must be closed", hint.contains("负结局窗口已关闭"))
        assertTrue("must force settlement", hint.contains("必须了断收束"))
    }

    @Test
    fun `step4 below 3 rounds forbids early wrap`() {
        val hint = service.buildPhaseRoundHint(4, 2)
        assertTrue("min stay rule must be anchored", hint.contains("未满 3 轮禁收束"))
    }

    @Test
    fun `step4 at 7 allows natural wrap`() {
        val hint = service.buildPhaseRoundHint(4, 7)
        assertTrue("natural wrap allowed at cap edge", hint.contains("可安排高潮自然收束"))
    }

    @Test
    fun `step4 at 8 forces wrap`() {
        val hint = service.buildPhaseRoundHint(4, 8)
        assertTrue("cap exceeded must force wrap", hint.contains("必须收束当前高潮"))
    }

    @Test
    fun `prev compact injects phase anchor line`() {
        val state = org.json.JSONObject().apply {
            put("step", 3)
            put("duration", 4)
            put("chapterStatement", "主角被逼入绝境")
        }.toString()

        val compact = service.buildPrevDirectorCompact(state)

        assertTrue("must carry 上轮节奏 line", compact.contains("上轮节奏: step=3"))
        assertTrue("must inject 节奏位置锚 line", compact.contains("节奏位置锚: "))
        assertTrue("anchor must report crisis final round", compact.contains("危机末轮"))
    }

    @Test
    fun `prev compact skips anchor for blank state`() {
        assertTrue(service.buildPrevDirectorCompact(null).isEmpty())
        assertTrue(service.buildPrevDirectorCompact("").isEmpty())
    }
}

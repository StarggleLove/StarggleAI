package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证助力苗头跨轮兑现锚（2026-09-13，1轮视野，照 goal_anchor 三件套寄生 plotPreviewState 无迁移）：
 * - [RoomAdventureCallService.buildDirectorFieldDefinitions]：assist_seed 供给契约 + plot_assist 兑现锚定三豁免；
 * - [RoomAdventureCallService.buildDirectorPreviewJsonTemplate]：assist_seed 模板槽位；
 * - [RoomAdventureCallService.buildDirectorFinalChecklist]：终检第 23 条助力兑现合规；
 * - [RoomAdventureCallService.buildDirectorChapterRhythmRule]：危机段两拍节奏（强制给信号不强制给救兵）；
 * - [RoomAdventureCallService.buildPhaseRoundHint]：总连续第3轮=出路信号窗、第4轮=兑现窗开放；
 * - [RoomAdventureCallService.buildPrevDirectorCompact]：上轮苗头回显（B 据此指名兑现）。
 *
 * 背景：实测 B 助力太虚（不锚主角根因困境、几乎都是本章一次性便利）。用户定案：
 * 意外感保留——世界自洽乱入合法但须附一句来路；危机轮不乱入解决级助力（乱节奏），
 * 苗头下一章兑现，形成「阻力→苗头→兑现→收获」的良好循环反转机制。
 */
class AssistSeedAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `field definitions carry assist seed supply contract`() {
        val fields = service.buildDirectorFieldDefinitions()

        assertTrue("assist_seed field defined", fields.contains("`assist_seed` 助力苗头"))
        assertTrue("seed bounded and conditional", fields.contains("≤30字，条件输出"))
        assertTrue("seed must be named and concrete", fields.contains("有名有姓的具体迹象"))
        assertTrue("seed shows sign only", fields.contains("只出苗头不兑现"))
        assertTrue("seed cleared after cash-in or abandonment", fields.contains("兑现后或放弃时不再输出"))
        assertTrue("crisis round 2+ without exit signal forces seed", fields.contains("危机段自第2轮起本章无任何出路信号"))
        assertTrue("exit signal must offer three forms", fields.contains("助力苗头/意外变数/自力翻盘迹象"))
    }

    @Test
    fun `field definitions pin assist cash-in rule with three exemptions`() {
        val fields = service.buildDirectorFieldDefinitions()

        assertTrue("cash-in anchored to last-round seed", fields.contains("本轮助力优先指名兑现该苗头"))
        assertTrue("exemption: existing asset cash-in", fields.contains("已有资产变现（伏笔/反制资本/已建立关系）"))
        assertTrue("exemption: world-consistent intrusion", fields.contains("世界自洽乱入"))
        assertTrue("intrusion must carry one-line provenance", fields.contains("须附一句来路"))
        assertTrue("rootless deus ex machina forbidden", fields.contains("禁止完全无根的天降"))
        assertTrue("crisis gate: solution-grade force may not drop in same round", fields.contains("危机段内解决级外力不得空降直接了断"))
        assertTrue("sprout-level mentions allowed in crisis", fields.contains("苗头级允许"))
        assertTrue("cash-in scheduled next chapter", fields.contains("兑现安排在苗头后的下一章"))
    }

    @Test
    fun `json template carries assist_seed slot`() {
        val template = service.buildDirectorPreviewJsonTemplate()

        assertTrue("template must carry assist_seed", template.contains("\"assist_seed\":"))
        assertTrue("template marks sign-only discipline", template.contains("本章只出苗头下章兑现"))
        assertTrue("optional-field note includes assist_seed", template.contains("unexpected_reversal、assist_seed 无则不填"))
    }

    @Test
    fun `final checklist carries assist cash-in compliance`() {
        val checklist = service.buildDirectorFinalChecklist()

        assertTrue("checklist item 23 must exist", checklist.contains("23. **助力兑现合规**"))
        assertTrue("chain links must be complete", checklist.contains("因为/所以/助力/影响与收获/代价"))
        assertTrue("substantive assist must anchor root predicament", checklist.contains("实质助力须锚定主角当前根因困境/核心目标"))
        assertTrue("seed cash-in anchored in checklist", checklist.contains("上一轮存在助力苗头（assist_seed）时优先指名兑现"))
        assertTrue("crisis gate anchored in checklist", checklist.contains("危机段内解决级外力不得空降直接了断"))
        assertTrue("harvest follow-up anchored in checklist", checklist.contains("禁止收获即终了"))
    }

    @Test
    fun `rhythm rule carries two-beat crisis cadence`() {
        val rhythm = service.buildDirectorChapterRhythmRule()

        assertTrue("two-beat header must exist", rhythm.contains("两拍节奏（强制给信号，不强制给救兵）"))
        assertTrue("exit signal from crisis round 2", rhythm.contains("危机段自第2轮起，本章须让读者看见出路信号"))
        assertTrue("three signal forms", rhythm.contains("助力苗头（写入 assist_seed）/意外变数/自力翻盘迹象三选一"))
        assertTrue("signal forms must not be enumerated as a checklist", rhythm.contains("形式不设清单"))
        assertTrue("crisis round must not drop solution-grade force", rhythm.contains("危机轮内解决级外力不得空降直接了断"))
        assertTrue("cash-in anchored to seed/assets/intrusion", rhythm.contains("兑现须锚定上轮 assist_seed 指名兑现"))
        // 既有两拍雏形保留（细节临时钩子下一轮兑现）
        assertTrue("existing in-detail hook must stay", rhythm.contains("下一轮兑现"))
    }

    @Test
    fun `phase hint duration2 opens exit-signal window and duration3 opens cash-in window`() {
        val signalHint = service.buildPhaseRoundHint(3, 2)
        assertTrue("round 3 must be exit-signal window", signalHint.contains("出路信号"))
        assertTrue("signal window must name seed field", signalHint.contains("assist_seed"))
        assertTrue("signal window must forbid same-round solution force", signalHint.contains("解决级外力不得本章空降直接了断"))

        val cashHint = service.buildPhaseRoundHint(3, 3)
        assertTrue("round 4 must open cash-in window", cashHint.contains("兑现窗口开放"))
        assertTrue("cash-in must offer three anchors", cashHint.contains("锚定苗头/已有资产/世界自洽乱入附一句来路"))

        // 硬窗口不被稀释：危机末轮负结局窗与超限收束原样保留
        val finalHint = service.buildPhaseRoundHint(3, 4)
        assertTrue("crisis final round unchanged", finalHint.contains("总连续第 5 轮=危机末轮"))
        val overHint = service.buildPhaseRoundHint(3, 5)
        assertTrue("over-cap settlement unchanged", overHint.contains("超 5 轮硬上限"))
    }

    @Test
    fun `prev compact echoes unfulfilled assist seed for cash-in`() {
        val state = JSONObject().apply {
            put("step", 3)
            put("duration", 2)
            put("assistSeed", "师尊的传讯玉符亮起")
        }.toString()

        val compact = service.buildPrevDirectorCompact(state)

        assertTrue("compact must echo seed", compact.contains("上轮助力苗头(未兑现): 师尊的传讯玉符亮起"))
        assertTrue("echo must point to named cash-in", compact.contains("优先指名兑现此苗头"))
    }

    @Test
    fun `prev compact omits seed line when absent (legacy rooms fail-open)`() {
        val state = JSONObject().apply {
            put("step", 3)
            put("duration", 2)
        }.toString()

        val compact = service.buildPrevDirectorCompact(state)

        // 精确断言回显行缺席——「助力苗头」子串会命中节奏位置锚的出路信号文案（assist_seed 窗口提示），不能做宽匹配
        assertFalse("no seed echo line when absent", compact.contains("上轮助力苗头(未兑现)"))
    }
}

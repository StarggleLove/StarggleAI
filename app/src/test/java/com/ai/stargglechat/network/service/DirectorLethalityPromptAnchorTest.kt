package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生死对立·击杀授权锚点测试（2026-09-04 口水仗治理）。
 *
 * 实测几十轮冲突全为口水仗的根因：规则层只有「威胁/碰撞/危机」烈度要求，无一处理授权
 * 「角色会真下杀手」，flash 面对高烈度要求与软出口（搁置/非必死/点到为止）时永远挑软的。
 *
 * 契约链三处同源：
 * - [RoomAdventureCallService.buildDirectorLethalityRule]：导演A/B 层授权（仅非现代题材注入）；
 * - [RoomAdventureCallService.buildDirectorThreatResponseRule]：威胁处理「非必死」口径修正
 *   （烈度天花板→烈度上限=击杀，出路=主角脱困不靠对手留情）；
 * - [RoomAdventureCallService.buildDirectorFinalChecklist] 第 18 条烈度合规（条件适用）。
 * 正文层授权在服务端 propmt.py 根基准则 + AgentPromptBuilder.buildPlotPreviewSection 渲染锚。
 *
 * 现代现实题材不注入：法律/世俗后果有效的世界按其世界规则运转，击杀授权不适用。
 */
class DirectorLethalityPromptAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `lethality rule carries kill authorization for life-death opposition`() {
        val rule = service.buildDirectorLethalityRule(isModern = false)

        assertTrue("must carry rule header", rule.contains("生死对立·击杀授权"))
        // 用户原文为核：架空世界不受世俗道德束缚 + 生死对立双方以击杀为目标
        assertTrue("must carry no-worldly-morality clause", rule.contains("不受现实世俗道德束缚"))
        assertTrue("must authorize killing both ways", rule.contains("均可毫不犹豫以击杀对方为目标"))
        assertTrue("must cover NPC-to-protagonist direction", rule.contains("NPC 对主角如此"))
        assertTrue("must cover protagonist-to-enemy direction", rule.contains("主角对敌亦如此"))
    }

    @Test
    fun `lethality rule carries three explicit bans with exemption framing`() {
        val rule = service.buildDirectorLethalityRule(isModern = false)

        // 默认+豁免口径：留活口须有当场理由，「心软/身份重要/气氛到了」不算理由（防万能豁免后门）
        assertTrue("must ban mercy without reason", rule.contains("禁止无理由手下留情"))
        assertTrue("mercy requires on-scene reason", rule.contains("留活口须有当场理由"))
        assertTrue("soft excuses rejected", rule.contains("「心软/对方身份重要/气氛到了」不算理由"))
        assertTrue("must ban forced de-escalation", rule.contains("禁止强行降冲突烈度"))
        assertTrue("must ban dodging death duels", rule.contains("禁止为了安全回避合理的生死决死博弈"))
        assertTrue("must ban duel-to-contest rewrite", rule.contains("禁止把死斗改写成比试/赌约/讲道理"))
    }

    @Test
    fun `lethality rule links threat response and preserves protagonist defeat gate`() {
        val rule = service.buildDirectorLethalityRule(isModern = false)

        // 与威胁处理联动：杀心已起烈度就是「杀」，主角活命靠真实反制资本不靠对手留情
        assertTrue("must link to safety_core real severity", rule.contains("杀心已起的威胁烈度就是「杀」"))
        assertTrue("survival via real capital not mercy", rule.contains("不靠对手留情"))
        // 边界：主角死亡仍受负结局门禁（游戏不能断）；NPC 之间生死相杀不受轮数限制
        assertTrue("protagonist death still gated by defeat window", rule.contains("负结局门禁"))
        assertTrue("npc-vs-npc killing not round-gated", rule.contains("不受轮数门禁限制"))
    }

    @Test
    fun `lethality rule suppressed for modern realistic settings`() {
        // 现代题材有法律/世俗后果，击杀授权不适用——不注入（空串）
        assertEquals("", service.buildDirectorLethalityRule(isModern = true))
    }

    @Test
    fun `threat response re-anchors non-lethal wording to escape-route semantics`() {
        val threat = service.buildDirectorThreatResponseRule()

        // 「威胁是麻烦非必死」原是烈度天花板——改为按真实烈度落地，上限=击杀
        assertTrue("severity cap raised to kill", threat.contains("烈度上限=击杀"))
        assertTrue("lethality rule cross-referenced", threat.contains("见「生死对立·击杀授权」"))
        // 「非必死」重新锚定：出路=主角侧脱困/反杀/逃离，不是威胁消失或对手留情
        assertTrue("escape route re-anchored to protagonist side", threat.contains("出路=主角脱困/反杀/逃离"))
        assertTrue("threat must not vanish or rely on mercy", threat.contains("不是威胁自行消失或对手手下留情"))
    }

    @Test
    fun `final checklist carries conditional intensity compliance as item 18`() {
        val checklist = service.buildDirectorFinalChecklist()

        assertTrue("item 18 exists", checklist.contains("18. **烈度合规**"))
        // 条件适用口径（同副本/金手指合规先例）：未注入授权时不适用的题材不被误伤
        assertTrue("conditional on lethality injection", checklist.contains("仅注入「生死对立·击杀授权」时适用"))
        assertTrue("must validate kill-goal reasoning", checklist.contains("双方以击杀为目标"))
        assertTrue("must catch de-escalation patterns", checklist.contains("见血局退化为对峙/点到为止/恰好被打断"))
        assertTrue("must catch duel-to-negotiation rewrite", checklist.contains("把死斗改写成比试/讲道理"))
    }

    @Test
    fun `tension rhythm field removed with reader-emotion forecast retired`() {
        val fields = service.buildDirectorFieldDefinitions()
        val template = service.buildDirectorPreviewJsonTemplate()

        // 2026-09-12 节拍化治理：tension_rhythm 三要素+读者情绪预测实测被主LLM逐拍执行致正文节拍化，字段整体删除
        // （2026-09-04 引入的可选第4段随字段一并退役）
        assertFalse("three-element spec removed", fields.contains("开场状态 / 本轮最低烈度冲突事件"))
        assertFalse("reader emotion forecast removed", fields.contains("读者情绪走向"))
        assertFalse("json template slot removed", template.contains("读者情绪走向"))
    }
}

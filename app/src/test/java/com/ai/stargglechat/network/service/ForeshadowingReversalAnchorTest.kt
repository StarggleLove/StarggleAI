package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演 B 伏笔埋设/回收的两条软性戏剧指令锚点：
 * - [RoomAdventureCallService.buildDirectorForeshadowingSetRule]：长线 full_text 至少一层「表里落差」
 *   （真相与表面印象/旧认知错位，回收反转的是认知而非凭空新剧情），且不设反转层数硬门禁；
 * - [RoomAdventureCallService.buildDirectorRecycleGuidance]：回收呈现须含一层「认知反转」，
 *   呼应埋设时的表里落差，禁止只补一条新信息。
 *
 * 背景：foreshadowing_set full_text 原仅要求「逐层揭晓源」，无任何反转/落差要求，回收易平铺直叙
 * （"原来X就是Y"一笔带过）。按「软性单层表里落差」而非「≥2层反转硬门禁」落地——避免导演为凑数
 * 发明无锚定新伏笔，也不给 flash 主 LLM 增加多反转兑现负担（多反转易漏/提前揭底）。
 */
class ForeshadowingReversalAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `plant rule keeps layered reveal and adds soft table-luo gap for long-line`() {
        val rule = service.buildDirectorForeshadowingSetRule()

        assertTrue("must be the foreshadowing_set bullet", rule.startsWith("- **foreshadowing_set（本轮埋设"))
        assertTrue("must keep layered reveal source for long-line", rule.contains("写逐层揭晓源"))
        assertTrue("must require at least one surface-vs-truth gap", rule.contains("表里落差"))
        assertTrue("must say reversal is cognitive not fabricated", rule.contains("回收反转的是认知而非凭空新剧情"))
        // 软性：单层落差即可，不设反转层数硬门禁（硬门禁会诱导为凑数发明无锚定新伏笔）
        assertFalse("must NOT impose a hard reversal-count gate", rule.contains("两层") || rule.contains("≥2"))
    }

    @Test
    fun `plant rule keeps ordinary and climax type writing and anchored-source restriction`() {
        val rule = service.buildDirectorForeshadowingSetRule()

        assertTrue("must keep ordinary-type task-level inner info", rule.contains("写任务级内情"))
        assertTrue("must keep climax emotional design", rule.contains("写情感设计"))
        assertTrue("must keep anchored-source restriction", rule.contains("禁止凭空发明无锚定新伏笔"))
    }

    @Test
    fun `recycle guidance requires one cognitive reversal in reveal`() {
        val guidance = service.buildDirectorRecycleGuidance()

        assertTrue("must carry recycle-period header", guidance.contains("回收期指导"))
        assertTrue("must keep ban on info-dump reveal", guidance.contains("禁止信息性揭晓"))
        assertTrue("must require one cognitive reversal", guidance.contains("认知反转"))
        assertTrue("must link reversal to planted table-luo gap", guidance.contains("表里落差"))
        assertTrue("must forbid merely adding one new fact", guidance.contains("而非只补一条新信息"))
    }

    @Test
    fun `plant rule allows recycle-residue derivation as source five`() {
        val rule = service.buildDirectorForeshadowingSetRule()

        assertTrue("must list residue derivation as anchored source", rule.contains("⑤回收残响派生"))
        assertTrue("must define derive trigger as newly exposed unknown", rule.contains("兑现引出的新异象/新牵涉者/真相的未解层"))
        // 派生仍是受限来源之一，锚定禁令不变
        assertTrue("must keep anchored-source restriction", rule.contains("禁止凭空发明无锚定新伏笔"))
    }

    @Test
    fun `recycle guidance points to residue derivation channel`() {
        val guidance = service.buildDirectorRecycleGuidance()

        assertTrue("must point set-channel residue derivation at recycle time", guidance.contains("按来源⑤登记残响派生"))
        assertTrue("must keep derivation optional", guidance.contains("无则不填"))
    }

    // ==================== 助力类伏笔（A-ALLY 盟约长线 / A-BOON 临时机缘） ====================

    @Test
    fun `plant rule registers ally types and helper source`() {
        val rule = service.buildDirectorForeshadowingSetRule()

        assertTrue("must register A-ALLY in type enum", rule.contains("A-ALLY"))
        assertTrue("must register A-BOON in type enum", rule.contains("A-BOON"))
        assertTrue("must carry ally full_text writing guide", rule.contains("写盟约经营线"))
        assertTrue("must carry boon full_text writing guide", rule.contains("写临时便利内情"))
        assertTrue("must list helper clues as anchored source six", rule.contains("⑥助力线索"))
        assertTrue("source six must be anchored to existing material and value pivot", rule.contains("须锚定既有素材与价值支点"))
    }

    @Test
    fun `plant rule enforces default-with-exemption ally planting timing`() {
        // 用户痛点：实测伏笔全是威胁类，主角到宗门全是刁难无温情——助力埋设须有「默认+豁免」强制口径
        // （沿用弱肉强食已验证措辞），且禁止拿「环境危险」当万能豁免
        val rule = service.buildDirectorForeshadowingSetRule()

        assertTrue("must carry planting timing gate", rule.contains("埋设时机口径"))
        assertTrue("must default to planting one ally foreshadow in new faction", rule.contains("默认须安排埋设1条助力长线"))
        assertTrue("exemption limited to no-social-window scenes", rule.contains("豁免仅限高压逃亡/被囚禁/通缉追杀等无社交窗口的连续场景"))
        assertTrue("must forbid environment-danger as blanket exemption", rule.contains("禁止用「环境危险」单独充当豁免理由"))
        // 软性锁点不破坏：仍无反转层数硬门禁
        assertFalse("must NOT impose a hard reversal-count gate", rule.contains("两层") || rule.contains("≥2"))
    }

    @Test
    fun `recycle guidance defines ally and boon redemption presentation`() {
        val guidance = service.buildDirectorRecycleGuidance()

        assertTrue("ally redemption = timely aid at plight or harvest node", guidance.contains("关键时刻施援"))
        assertTrue("ally redemption must follow planted value pivot", guidance.contains("禁止无支点天降救兵"))
        assertTrue("boon redemption must attach posterior cost or hook", guidance.contains("须附后置代价或钓钩"))
    }
}

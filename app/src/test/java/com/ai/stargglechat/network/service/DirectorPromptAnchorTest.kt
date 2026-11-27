package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演轮共享基础规则 [RoomAdventureCallService.buildDirectorBaseRules]（A/B 复用，
 * 置于 system prompt 最前作首因锚点）承载：
 * - 第10条「弱肉强食（代价结算制）」——主角以弱携宝进入强者地盘/黑市/副本时，敌/中NPC默认劫杀抢夺
 *   且威胁默认真实落地；豁免须在剧情中现场挣得；禁止「可疑但风平浪静」的假威胁；
 * - 第11条「助力价值导向（默认+现场构建）」——配角相助须有价值支点（清单保留），
 *   支点允许在剧情进行中现场构建（主角当场供给/承诺/交换），禁止全程无支点的凭空献殷勤；
 * - 第12条「实质碰撞烈度锚」——每轮至少一次实质碰撞，纯对话不得连续两轮，高烈度威胁是常规弹药。
 *
 * 背景：2026-08-30 门禁弱化——从「禁止+豁免检查」改为「默认真实威胁+代价结算」，
 * 让导演敢写追杀/劫夺/意外（危险免费），同时保持收获须付代价（收获有价）。
 */
class DirectorPromptAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `director base rules anchor item 10 weak meat robbery`() {
        val rules = service.buildDirectorBaseRules()

        assertTrue("must carry item 10 弱肉强食 anchor", rules.contains("10 弱肉强食"))
        assertTrue("must mark cost-settlement regime", rules.contains("代价结算制"))
        assertTrue("must default robbery at power gap for weak protagonist", rules.contains("按实力差距默认劫杀抢夺"))
        assertTrue("threat must land as real action by default", rules.contains("威胁默认真实落地"))
        assertTrue("must forbid mortal ordering high-realm cultivator", rules.contains("凭空差遣高阶修士"))
        assertTrue("exemption must be earned in-plot", rules.contains("现场经营有构建过程"))
        assertTrue("must forbid fake threats (suspicious but calm)", rules.contains("可疑但风平浪静"))
    }

    @Test
    fun `threat response rule anchors default real threat for director B`() {
        val rule = service.buildDirectorThreatResponseRule()

        assertTrue("must carry P0 marker", rule.contains("[P0]"))
        assertTrue("must mark cost-settlement regime", rule.contains("代价结算制"))
        assertTrue("threat must land as real action (strike/trap/tail/deadline/extort)", rule.contains("威胁默认落地为真实动作"))
        assertTrue("exemption must be earned in-plot", rule.contains("豁免须有现场经营的构建过程"))
        assertTrue("must forbid fake threats (suspicious but calm)", rule.contains("禁止写「可疑但风平浪静」的假威胁"))
        assertTrue("disguise contrasted with probe ability", rule.contains("伪装与探查对照"))
    }

    @Test
    fun `director base rules anchor item 11 helping value orientation`() {
        val rules = service.buildDirectorBaseRules()

        assertTrue("must carry item 11 助力价值导向 anchor", rules.contains("11 助力价值导向"))
        assertTrue("must require supporting character value anchor", rules.contains("价值支点"))
        assertTrue("must let protagonist supply supporting character's desire needs", rules.contains("供给其欲望所需"))
        assertTrue("must allow investment betting on protagonist future returns", rules.contains("押注未来回报"))
        // 2026-08-30 弱化：支点允许现场构建（主角当场供给/承诺/交换），不再「无支点即撤除」
        assertTrue("value anchor may be built in-plot", rules.contains("现场构建"))
        assertTrue("must forbid全程 unsolicited tool-person help", rules.contains("凭空献殷勤"))
    }

    @Test
    fun `director base rules anchor item 12 satisfying intensity floor`() {
        val rules = service.buildDirectorBaseRules()

        assertTrue("must carry item 12 实质碰撞烈度锚 anchor", rules.contains("12 实质碰撞烈度锚"))
        assertTrue("every round needs at least one substantive collision", rules.contains("每轮至少一次实质碰撞"))
        assertTrue("pure-dialogue rounds must not run two in a row", rules.contains("纯对话谈判/心理拉扯不得连续两轮"))
        assertTrue("high-intensity threats are routine ammo", rules.contains("高烈度威胁是弧线常规弹药"))
    }

    @Test
    fun `director base rules item 12 enforces collision intensity rotation`() {
        // 2026-08-30 二修（日志实锤）：碰撞分类学太宽——「意外事件/重大利益变动」让图纸不符/通道切换
        // 永远合规，制度型碰撞连轮出现永不触发禁令。换轨制：低烈度不得连续两轮
        val rules = service.buildDirectorBaseRules()

        assertTrue("must carry 换轨制 marker", rules.contains("换轨制"))
        assertTrue("must split collisions into two intensity tiers", rules.contains("高烈度（武力冲突/生存危机/真实损失/环境危险/当众对抗）"))
        assertTrue("institutional collisions must count as low tier", rules.contains("低烈度（意外事件/重大利益变动/流程/审查/谈判/上报等制度型碰撞）"))
        assertTrue("low-intensity collisions must not run two in a row", rules.contains("低烈度碰撞不得连续两轮"))
        assertTrue("after two low rounds next round must land high-intensity collision", rules.contains("连续两轮低烈度后本轮必须落地一次高烈度碰撞"))
    }
}

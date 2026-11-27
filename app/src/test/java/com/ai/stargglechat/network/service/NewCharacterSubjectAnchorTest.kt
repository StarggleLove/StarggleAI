package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 新角色主体性锚点测试（2026-09-10 脑洞木桩子治理）。
 *
 * 实测：脑洞催化剂引入的新 NPC 是"木桩子"——赠药老者/递消息的引路人/说完指点的贵人，
 * 发完即走、下轮再无线索。根因是脑洞这条引入通道只问功能不问角色：
 * - A 的催化剂语法是「谁×如何影响主角」（源头就把人写成影响主角的手段）；
 * - B 的激活规则只要求织入 event_analysis，不提角色主体；
 * - character_motivation 的「每名有名字的角色」要求与「引入新角色须流畅衔接」都只覆盖
 *   到场的合理性（衔接性），不管其自身欲望与代价（主体性）——新角色从这条缝漏过，
 *   也进不了 [RoomAdventureCallService.nextPendingNpcStakes] 的赌注链（该链只从
 *   characterMotivation 提取 name+stakes 非空条目）。
 *
 * 契约链三处同源：
 * - [RoomAdventureCallService.buildNewCharacterSubjectRule]：A/B 共享的单一权威
 *   （A 的脑洞池与 B 的脑洞激活各自注入同一份，禁止两边各自改写）；
 * - [RoomAdventureCallService.buildDirectorFieldDefinitions]：brainstorm_activated 字段行
 *   钉住「具名新角色须入 character_motivation」；
 * - [RoomAdventureCallService.buildDirectorFinalChecklist] 第 21 条新角色主体合规。
 *
 * 适用边界：只约束**具名**新角色，无名路人/背景人群豁免——否则「切场景需要个跑腿的」
 * 也会被拖进动机链，逼 B 给一个本就没有人格主体的群众演员硬编赌注（实为脑补）。
 * 与「助力价值导向」正交：那条管助力者**为何帮主角**（价值支点），本条管角色**自己是谁**。
 */
class NewCharacterSubjectAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `shared rule requires named new characters to carry their own motive and cost`() {
        val rule = service.buildNewCharacterSubjectRule()

        assertTrue("must carry rule header", rule.contains("新角色主体性"))
        assertTrue("must frame as agent not function", rule.contains("自己也有事要办的人"))
        // 写法契约：写「他要什么」而不是「他给主角什么」
        assertTrue("must demand own wants over handed-out benefit", rule.contains("要什么×为什么×如何与主角交换或碰撞"))
        assertTrue("must ban benefit-dispenser framing", rule.contains("把人降格成催化剂载体不合格"))
        // 落点契约：并入 character_motivation（赌注链的真源）
        assertTrue("must land in character_motivation", rule.contains("该角色须写入 character_motivation"))
        assertTrue("must require full motivation triple", rule.contains("motivation/goal/stakes 齐备"))
        assertTrue("must require camp-specific stakes", rule.contains("赌注按阵营口径分写"))
        // 与助力价值导向衔接：好处须是自身计划的副产品
        assertTrue("benefit must be byproduct of own plan", rule.contains("其自身计划的副产品"))
        assertTrue("must cross-reference value-anchor rule", rule.contains("「助力价值导向」"))
    }

    @Test
    fun `shared rule names the walk-on pattern as a failure sample`() {
        val rule = service.buildNewCharacterSubjectRule()

        // 反面样例显式命名「发完即走」——flash 对抽象约束遵循度低，须给可识别的失败形状
        assertTrue("must give failure sample header", rule.contains("反面样例（不合格）"))
        assertTrue("must name the deliver-and-vanish pattern", rule.contains("发完即走"))
        assertTrue("must name the gift-giving elder", rule.contains("赠药老者"))
        assertTrue("must name the message runner", rule.contains("递消息的路人甲"))
        assertTrue("must name the one-line mentor", rule.contains("贵人一句指点后消失"))
    }

    @Test
    fun `shared rule exempts anonymous extras to avoid over-reach`() {
        val rule = service.buildNewCharacterSubjectRule()

        // 只认具名角色：无名群众不进动机链，防「杂役递个消息」被逼编赌注（脑补）
        assertTrue("must exempt anonymous extras", rule.contains("无名路人/背景人群不受本条约束"))
        assertTrue("must scope to named characters only", rule.contains("本条只认\"有名字\"的角色"))
        assertTrue("must keep walk-on channels usable", rule.contains("围观群众、通报的杂役照旧可用"))
        // 新角色仍受新要素配额约束，防本条变成「随便加人」的许可
        assertTrue("must still count against new-element quota", rule.contains("计入「新要素限制」配额"))
        assertTrue("must prefer existing npcs", rule.contains("新角色优先从既有 NPC 取材"))
    }

    @Test
    fun `final checklist carries new character subject compliance as item 21`() {
        val checklist = service.buildDirectorFinalChecklist()

        assertTrue("item 21 exists", checklist.contains("21. **新角色主体合规**"))
        assertTrue("must cover brainstorm-introduced characters", checklist.contains("脑洞催化剂/新剧情引入的**具名新角色**"))
        assertTrue("must require own desire and cost", checklist.contains("自带欲望与代价"))
        assertTrue("must ban existence-for-protagonist framing", checklist.contains("为帮主角而存在"))
        assertTrue("must re-anchor benefit to own plan", checklist.contains("其送出的好处须是其自身计划的副产品"))
        assertTrue("must bind to value-anchor rule", checklist.contains("受「助力价值导向」约束"))
        // 豁免口径必须与共享规则一致，否则门禁会把无名群众也判不合格
        assertTrue("item 21 carries same exemption", checklist.contains("无名路人/背景人群不受本条约束"))
    }

    @Test
    fun `brainstorm field definition pins named new characters into motivation array`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 字段行是 B 的可测锚（脑洞激活规则本体在 private 的 extractDirectorPreview 内）
        assertTrue("field pins named newcomers into character_motivation",
            fields.contains("催化剂引入的具名新角色须一并写入 character_motivation"))
        assertTrue("field requires full triple", fields.contains("自带 motivation/goal/stakes"))
        assertTrue("field bans deliver-and-vanish slot", fields.contains("禁\"发完即走\"的功能位"))
        assertTrue("field carries exemption", fields.contains("无名路人/背景人群豁免"))
    }
}

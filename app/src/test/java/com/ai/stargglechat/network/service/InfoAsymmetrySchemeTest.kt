package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证信息差·套路框架锚点（认知差→即时冲突 + 收益闭环）。
 *
 * 背景：伏笔=叙事时间差，套路=角色认知差。导演须主动用「当前场景 NPC·对用户印象」
 * （该NPC对主角的**主观认知**，可过时/误判/被误导）对照「用户状态」（主角真实实力/财富/
 * 身份/金手指/道具）设计冲突并闭环——Type A 主角藏强踩坑自爆、Type B 主角失算受创暗线。
 * flash 漏读中段时，A 设计块与 B 执行块双锚点兜底（与 [DirectorPromptAnchorTest] 同口径）。
 */
class InfoAsymmetrySchemeTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `director A scheme design anchors type A trap self-destruction with closure`() {
        val design = service.buildDirectorSchemeDesign()

        assertTrue("must carry Type A 主角藏强·踩坑自爆", design.contains("Type A 主角藏强"))
        assertTrue("must require 配角观众提供情绪价值", design.contains("配角观众提供情绪价值"))
        assertTrue("must require 反派掉落资源利益", design.contains("反派掉落资源利益"))
        assertTrue("must bind every info-asymmetry conflict to a closure", design.contains("每个信息差冲突必配收益闭环"))
    }

    @Test
    fun `director A scheme design anchors type B hidden backup line compensation`() {
        val design = service.buildDirectorSchemeDesign()

        assertTrue("must carry Type B 主角失算·受创暗线", design.contains("Type B 主角失算"))
        assertTrue("must require 候补暗线 compensation", design.contains("候补暗线"))
        assertTrue("must require 实力提升 as compensation", design.contains("实力提升"))
        assertTrue("must forbid unilateral crush to death", design.contains("禁止单向碾压至死"))
    }

    @Test
    fun `director A scheme design anchors pattern library and source realism`() {
        val design = service.buildDirectorSchemeDesign()

        assertTrue("must carry pattern 扮猪吃虎", design.contains("扮猪吃虎"))
        assertTrue("must carry pattern 将计就计", design.contains("将计就计"))
        assertTrue("must carry pattern 绝境翻盘", design.contains("绝境翻盘"))
        assertTrue("must require real source for cognition gap", design.contains("禁止凭空假设NPC不知道"))
    }

    @Test
    fun `director B scheme execution anchors cognition-not-truth and closure self-check`() {
        val execution = service.buildDirectorSchemeExecution()

        assertTrue("must carry 信息差执行", execution.contains("信息差执行"))
        assertTrue("must forbid treating npc impression as truth", execution.contains("不得把NPC认知当真理"))
        assertTrue("must carry closure self-check", execution.contains("信息差闭环自检"))
    }

    @Test
    fun `director A scheme design anchors NPC-side table-luo gap as second direction`() {
        val design = service.buildDirectorSchemeDesign()

        assertTrue("must carry NPC 侧表里落差 second direction", design.contains("NPC 侧表里落差"))
        assertTrue("must require surface persona vs real identity", design.contains("表层人设"))
        assertTrue("must include 道貌岸然的正道 example", design.contains("道貌岸然的正道"))
        assertTrue("must include 和蔼可亲的村长 example", design.contains("和蔼可亲的村长"))
        assertTrue("must include 侠肝义胆的邪修 example", design.contains("侠肝义胆的邪修"))
        assertTrue("must require planted source for npc truth", design.contains("禁止凭空给 NPC 安隐藏身份"))
    }

    @Test
    fun `director A scheme design anchors NPC hidden identity patterns`() {
        val design = service.buildDirectorSchemeDesign()

        assertTrue("must carry 表里错位 pattern", design.contains("表里错位"))
        assertTrue("must carry 隐藏身份曝光 pattern", design.contains("隐藏身份曝光"))
        assertTrue("must keep protagonist-side patterns intact", design.contains("扮猪吃虎"))
    }

    @Test
    fun `director B scheme execution anchors type C NPC table-luo closure`() {
        val execution = service.buildDirectorSchemeExecution()

        assertTrue("must carry Type C NPC 表里落差", execution.contains("Type C（NPC 表里落差）"))
        assertTrue("must require reversal closure for NPC exposure", execution.contains("只暴露无反转闭环"))
        assertTrue("must forbid ad-hoc identity grant", execution.contains("禁止临场硬给身份"))
    }
}

package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演A 情绪拉扯·内心冲突 [P1] 设计框架锚点。
 *
 * 背景：信息差管「认知差→即时冲突」（人知我不知），情绪拉扯管「内心冲突→拉扯张力」——
 * 道德两难/情感纠葛/欲望拉扯（勇气vs阻碍、欲望vs担忧、希望vs绝望、欲望vs理智；示例：杀人为救人、
 * 善意的谎言、因绝症分手）。原细纲规则无此机制，最接近的只有四向「内心阻力」/张力「情绪暗涌」，
 * 均未展开。flash 漏读中段时，独立 [P1] 段锚定兜底（与 InfoAsymmetrySchemeTest 同口径）。
 */
class EmotionTugDesignTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `emotion tug design anchors paired forces`() {
        val design = service.buildDirectorEmotionTugDesign()

        assertTrue("must carry section header", design.contains("情绪拉扯·内心冲突"))
        assertTrue("must anchor courage vs obstacle", design.contains("勇气与阻碍"))
        assertTrue("must anchor desire vs worry", design.contains("欲望与担忧"))
        assertTrue("must anchor hope vs despair", design.contains("希望与绝望"))
        assertTrue("must anchor desire vs reason", design.contains("欲望与理智"))
        assertTrue("must distinguish from info asymmetry", design.contains("不是认知差"))
    }

    @Test
    fun `emotion tug design anchors concrete examples and landing rule`() {
        val design = service.buildDirectorEmotionTugDesign()

        assertTrue("must include 杀人为救人", design.contains("杀人为救人"))
        assertTrue("must include 善意的谎言", design.contains("善意的谎言"))
        assertTrue("must include 因绝症分手", design.contains("因绝症分手"))
        assertTrue("must require concrete choice and cost", design.contains("具体选择与代价"))
        assertTrue("must require landing within 1-2 rounds", design.contains("1-2轮内兑现"))
        assertTrue("must forbid endless tug without landing", design.contains("禁止无限拉扯"))
    }

    @Test
    fun `emotion tug design must not collapse into vague hesitation`() {
        val design = service.buildDirectorEmotionTugDesign()

        assertTrue("must require concrete poles not empty angst", design.contains("两极了什么"))
        assertFalse("must not be a bare 纠结 placeholder", design.contains("只写纠结"))
    }
}

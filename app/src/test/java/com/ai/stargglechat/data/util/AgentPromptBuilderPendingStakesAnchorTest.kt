package com.ai.stargglechat.data.util

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证「因果承接锚」在主 LLM「本轮剧情建议」中的条件渲染（2026-09-07 主角 stakes 因果链）：
 * plotPreviewState.pendingStakes 非空（B 侧已安置遗留赌注）→ 正文须体现行为→后果的可见因果链；
 * 缺省/空白时不渲染（防无遗留时的规则噪音）。
 */
class AgentPromptBuilderPendingStakesAnchorTest {

    private fun buildSection(previewState: String): String =
        AgentPromptBuilder.buildPlotPreviewSection(previewState, isModern = false)

    @Test
    fun `renders causality anchor when pending stakes present`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("chapterGoal", "张三登门寻仇")
            put("pendingStakes", "可能被张三围堵寻仇")
        }.toString()

        val section = buildSection(preview)

        assertTrue("must render anchor header", section.contains("因果承接锚"))
        assertTrue("must carry stakes text", section.contains("可能被张三围堵寻仇"))
        assertTrue("must demand visible causal chain", section.contains("因果链"))
        assertTrue("must forbid consequence-free behavior", section.contains("禁止前章行为凭空无后果"))
    }

    @Test
    fun `omits anchor when pending stakes absent`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("chapterGoal", "张三登门寻仇")
        }.toString()

        assertFalse("must NOT render anchor when absent", buildSection(preview).contains("因果承接锚"))
    }

    @Test
    fun `omits anchor when pending stakes blank string`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("chapterGoal", "张三登门寻仇")
            put("pendingStakes", "")
        }.toString()

        assertFalse("must NOT render anchor when blank", buildSection(preview).contains("因果承接锚"))
    }
}

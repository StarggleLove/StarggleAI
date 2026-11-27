package com.ai.stargglechat.data.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 爽点密度硬规则移除守卫（2026-08-29）。
 *
 * 背景：该规则原为修复「单轮正文 2500-4000 字只有 1 处真实互动爽点」而生，但实测根因是
 * 旧版导演 B 只输出百余字剧情脊骨——正文没有节拍依据只能自编铺垫。B 重构为 17 字段分镜级
 * 报告后（chapter_statement 400-600 字 + tension_rhythm 逐拍 + 双数组走位），信息密度由
 * 结构保证，密度配额（每轮≥N处）沦为过期补丁：flash 从未真正计数执行，反而挤占注意力
 * 预算并诱导贴标签式凑数。经用户确认整体移除，本测试防止误加回。
 *
 * 爽点质量约束保留在定性层：A 细纲规则5（禁止单点/润滑剂仅1轮/收获闭环）、
 * B 的 satisfyingType 与 tension_rhythm 字段语义、GENERIC_SATISFYING_HINT 通用提示。
 */
class SatisfyingDensityRuleTest {

    @Test
    fun `density rule constant is removed`() {
        // 反射确认常量已删除，防止重构时以旧名复活
        val fields = AgentPromptBuilder::class.java.declaredFields.map { it.name }
        assertFalse("SATISFYING_DENSITY_RULE must stay removed", fields.contains("SATISFYING_DENSITY_RULE"))
    }

    @Test
    fun `plot preview section no longer injects density block`() {
        val preview = org.json.JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("chapterName", "夜径引燃")
        }.toString()
        val section = AgentPromptBuilder.buildPlotPreviewSection(preview, isModern = false)

        assertFalse("must not carry density block", section.contains("爽点密度硬规则"))
        assertFalse("must not carry per-round quota", section.contains("不低于 3 处"))
        assertTrue("still renders chapter name", section.contains("夜径引燃"))
        assertTrue("still renders anchor contract", section.contains("禁止照抄锚点原文"))
    }
}

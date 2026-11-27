package com.ai.stargglechat.data.util

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证剧情脑洞催化剂（brainstormActivated）在主 LLM「本轮剧情建议」中的渲染：
 * 经 [AgentPromptBuilder.buildTurnContext] 的 plotPreviewState 输入，导演 B 激活的催化剂须落成
 * 「本轮脑洞催化剂」节供正文执行；缺省 / catalyst 空白时不渲染。
 */
class AgentPromptBuilderBrainstormTest {

    private fun buildContext(previewState: String): String =
        AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            plotPreviewState = previewState,
            isModern = false
        )

    @Test
    fun `renders activated brainstorm catalyst into turn context`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("content", "指导正文")
            put("brainstormActivated", JSONObject().apply {
                put("catalyst", "路过的商队恰好携有解毒灵草")
                put("type", "助力")
            })
        }.toString()

        val ctx = buildContext(preview)

        assertTrue("must render 本轮脑洞催化剂 header", ctx.contains("本轮脑洞催化剂"))
        assertTrue("must render catalyst text", ctx.contains("路过的商队恰好携有解毒灵草"))
        assertTrue("must render type tag", ctx.contains("世界随机助力"))
        // 2026-09-12：催化剂条目只允许陈述说明（外部事件/变数本身），禁台词与主观情绪——血肉演绎归正文
        assertTrue("must carry declarative-only constraint", ctx.contains("只写外部事件/变数本身"))
        assertTrue("must forbid dialogue and subjective emotion in catalysts", ctx.contains("禁止角色台词与主观情绪"))
        assertTrue("must hand flesh dramatization to prose", ctx.contains("血肉与台词归你创作"))
    }

    @Test
    fun `omits brainstorm section when catalyst absent`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("content", "指导正文")
        }.toString()

        val ctx = buildContext(preview)

        assertFalse("must NOT render brainstorm header when absent", ctx.contains("本轮脑洞催化剂"))
    }

    @Test
    fun `renders pressure type and skips blank catalyst`() {
        // 空 catalyst → 不渲染
        val blankPreview = JSONObject().apply {
            put("step", 3)
            put("brainstormActivated", JSONObject().apply { put("type", "压力") })
        }.toString()
        assertFalse("blank catalyst → no section", buildContext(blankPreview).contains("本轮脑洞催化剂"))

        // 压力类型 → 渲染世界随机压力
        val pressPreview = JSONObject().apply {
            put("step", 3)
            put("brainstormActivated", JSONObject().apply {
                put("catalyst", "边境巡逻队反常换防")
                put("type", "压力")
            })
        }.toString()
        val pressCtx = buildContext(pressPreview)
        assertTrue("must render 世界随机压力", pressCtx.contains("世界随机压力"))
        assertTrue("must render catalyst", pressCtx.contains("边境巡逻队反常换防"))
    }

    @Test
    fun `renders 收获 type as 世界随机收获`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("content", "指导正文")
            put("brainstormActivated", JSONObject().apply {
                put("catalyst", "获得宗门收徒资格")
                put("type", "收获")
            })
        }.toString()

        val ctx = buildContext(preview)

        assertTrue("must render 世界随机收获", ctx.contains("世界随机收获"))
        assertTrue("must render catalyst", ctx.contains("获得宗门收徒资格"))
    }

    @Test
    fun `renders multiple activated catalysts as list`() {
        // 2026-09-07 起 B 每轮激活至多3条（数组），渲染为逐条列表
        val preview = JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("content", "指导正文")
            put("brainstormActivated", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("catalyst", "改革派长老当场抛出橄榄枝")
                    put("type", "助力")
                })
                put(JSONObject().apply {
                    put("catalyst", "妖族猎杀团逼近启灵台外围")
                    put("type", "阻力")
                })
                put(JSONObject().apply {
                    put("catalyst", "保守派暗中派人监视")
                    put("type", "压力")
                })
            })
        }.toString()

        val ctx = buildContext(preview)

        assertTrue("must render header", ctx.contains("本轮脑洞催化剂"))
        assertTrue("must render 助力 catalyst", ctx.contains("改革派长老当场抛出橄榄枝"))
        assertTrue("must render 阻力 tag normalized to 压力", ctx.contains("（世界随机压力）妖族猎杀团逼近启灵台外围"))
        assertTrue("must render 压力 catalyst", ctx.contains("保守派暗中派人监视"))
    }
}

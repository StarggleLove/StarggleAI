package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证金手指种子解析（[RoomAdventureCallService.parseGoldenFingerSeed]）：
 * - detected=true 且 name 非空 → 命中，字段截断到限长；
 * - detected=false（三源无迹象）→ null（禁止虚构）；
 * - 缺 golden_finger 键 / detected=true 但 name 空白 → null（双闸防虚构）；
 * - 全字段限长截断（name≤10/form≤20/function_brief≤60/uniqueness_hint≤40/source_quote≤80）。
 */
class GoldenFingerSeedParseTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    private fun goldenFingerJson(
        detected: Boolean? = true,
        name: String = "噬雷残剑",
        form: String = "佩剑",
        functionBrief: String = "引动雷电伤敌",
        uniquenessHint: String = "上古雷帝佩剑残片",
        sourceQuote: String = "剑身雷纹遇血微亮"
    ): JSONObject {
        val gf = JSONObject()
        if (detected != null) gf.put("detected", detected)
        if (name.isNotBlank()) gf.put("name", name)
        if (form.isNotBlank()) gf.put("form", form)
        if (functionBrief.isNotBlank()) gf.put("function_brief", functionBrief)
        if (uniquenessHint.isNotBlank()) gf.put("uniqueness_hint", uniquenessHint)
        if (sourceQuote.isNotBlank()) gf.put("source_quote", sourceQuote)
        return gf
    }

    @Test
    fun `parse seed when detected with name`() {
        val seed = service.parseGoldenFingerSeed(
            JSONObject().put("golden_finger", goldenFingerJson())
        )
        assertTrue(seed != null)
        assertEquals("噬雷残剑", seed!!.name)
        assertEquals("佩剑", seed.form)
        assertEquals("引动雷电伤敌", seed.functionBrief)
        assertEquals("上古雷帝佩剑残片", seed.uniquenessHint)
        assertEquals("剑身雷纹遇血微亮", seed.sourceQuote)
    }

    @Test
    fun `parse returns null when detected false - no fabrication`() {
        val seed = service.parseGoldenFingerSeed(
            JSONObject().put("golden_finger", goldenFingerJson(detected = false))
        )
        assertNull("三源无迹象必须返回 null（禁止虚构）", seed)
    }

    @Test
    fun `parse returns null when golden_finger key missing`() {
        assertNull(service.parseGoldenFingerSeed(JSONObject()))
    }

    @Test
    fun `parse returns null when detected true but name blank - double gate`() {
        val seed = service.parseGoldenFingerSeed(
            JSONObject().put("golden_finger", goldenFingerJson(name = ""))
        )
        assertNull("detected=true 但 name 空白 → null（虚构防护双闸）", seed)
    }

    @Test
    fun `parse returns null when detected flag missing`() {
        val seed = service.parseGoldenFingerSeed(
            JSONObject().put("golden_finger", goldenFingerJson(detected = null))
        )
        assertNull("缺 detected 标记默认 false", seed)
    }

    @Test
    fun `parse truncates overlong fields to caps`() {
        val seed = service.parseGoldenFingerSeed(
            JSONObject().put(
                "golden_finger",
                goldenFingerJson(
                    name = "一二三四五六七八九十甲乙丙",
                    form = "形态一二三四五六七八九十甲乙丙丁戊己庚辛壬癸子丑",
                    functionBrief = "功".repeat(80),
                    uniquenessHint = "唯".repeat(60),
                    sourceQuote = "引".repeat(120)
                )
            )
        )
        assertTrue(seed != null)
        assertEquals("name 截到 10 字", 10, seed!!.name.length)
        assertEquals("form 截到 20 字", 20, seed.form.length)
        assertEquals("functionBrief 截到 60 字", 60, seed.functionBrief.length)
        assertEquals("uniquenessHint 截到 40 字", 40, seed.uniquenessHint.length)
        assertEquals("sourceQuote 截到 80 字", 80, seed.sourceQuote.length)
    }

    @Test
    fun `parse trims whitespace around fields`() {
        val seed = service.parseGoldenFingerSeed(
            JSONObject().put("golden_finger", goldenFingerJson(name = "  噬雷残剑  "))
        )
        assertEquals("前后空白剔除", "噬雷残剑", seed!!.name)
    }
}

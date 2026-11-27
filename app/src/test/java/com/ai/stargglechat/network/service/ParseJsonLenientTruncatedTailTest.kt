package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 宽松解析第四级「截断修复」回归（2026-09-11 实测事故）。
 *
 * gemini-2.5-flash-lite（服务端强制 temp 0.9）产出导演B报告 {"plot_preview": {...} 外壳
 * **只开不关**——全部字段内容正确、结尾 brainstorm_activated 数组闭合后缺最外层 `}`，
 * finish_reason=stop（非 token 截断）。org.json 报 `Unterminated object at character 2986`
 * （位置恒等于输入总长：org.json 在输入末尾检测到对象未闭合即报，位置=结尾而非病灶处）
 * → parseJsonLenient 原三级（直解→剥围栏→提取{}）接不住：提取{}后依然不完整 → 整份合格报告
 * 被判空 → 「重跑导演B产出为空（本轮判定重跑失败）」终止本轮。
 *
 * 修复：repairTruncatedJson 扫描补齐未闭合的字符串/括号（只补尾不改原文）。
 * 夹具贴近真实事故形态（信封+嵌套数组对象+中文长文本），不用理想化样例。
 */
class ParseJsonLenientTruncatedTailTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    /** 与日志同构的事故形态：外壳只开不关（尾部 ]} 后缺最外层 }） */
    private fun truncatedEnvelope(): String {
        val inner = JSONObject().apply {
            put("step", 3)
            put("duration", 2)
            put("chapter_title", "欲望的试探与暗涌")
            put("satisfyingType", "欲望的初步正当化与情感试探")
            put("brainstorm_activated", JSONArray().apply {
                put(JSONObject().put("catalyst", "琴儿主动提出参与项目，并暗示有自己的考虑").put("type", "助力"))
                put(JSONObject().put("catalyst", "菲蓉可能在项目中设置一些「惊喜」或「意外」").put("type", "压力"))
            })
        }
        // 内层 toString 完整闭合；外层信封故意缺收尾 }
        return """{"plot_preview": $inner"""
    }

    @Test
    fun `envelope missing outer closing brace is repaired and parsed`() {
        val parsed = service.parseJsonLenient(truncatedEnvelope())
        val preview = parsed.getJSONObject("plot_preview")
        assertEquals(3, preview.getInt("step"))
        assertEquals("欲望的试探与暗涌", preview.getString("chapter_title"))
        assertEquals(2, preview.getJSONArray("brainstorm_activated").length())
    }

    @Test
    fun `string truncated mid-value is closed and parsed`() {
        // max_tokens 式截断：字符串值中断在句中、无收尾引号
        val parsed = service.parseJsonLenient("""{"chapter_goal": "在阿栋的试探性接触中升级张""")
        assertEquals("在阿栋的试探性接触中升级张", parsed.getString("chapter_goal"))
    }

    @Test
    fun `dangling escape at truncation point is healed`() {
        // 截断点恰在转义反斜杠后（被截转义序列的引号丢了）：补 \ 成合法 \\ 再关字符串
        val raw = "{\"hook\": \"项目真相是\\"
        val parsed = service.parseJsonLenient(raw)
        assertEquals("项目真相是\\", parsed.getString("hook"))
    }

    @Test
    fun `fenced and truncated response is repaired`() {
        val raw = "```json" + truncatedEnvelope()
        val parsed = service.parseJsonLenient(raw)
        assertEquals(3, parsed.getJSONObject("plot_preview").getInt("step"))
    }

    @Test
    fun `complete json passes through repair unchanged`() {
        val complete = """{"a": {"b": [1, 2]}, "c": "文本「引用」"}"""
        assertEquals(complete, service.repairTruncatedJson(complete))
    }

    @Test
    fun `structurally broken closer is not repaired and still throws`() {
        // 收尾符不配对（] 对 {）属于结构性错乱，超出补尾能力——必须维持抛出原始异常
        try {
            service.parseJsonLenient("""{"a": ]}""")
            throw AssertionError("expected JSONException")
        } catch (_: JSONException) {
            // 预期：不静默吞结构性错乱
        }
    }
}

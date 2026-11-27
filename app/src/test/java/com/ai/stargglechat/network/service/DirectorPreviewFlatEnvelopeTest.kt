package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导演B 输出「缺外壳」宽松解析回归（2026-09-11）。
 *
 * 实测（docs/app 云端日志 + App 端日志）：gemini-2.5-flash-lite 返回的报告把 plot_preview 的
 * **内层字段全部平铺在根对象上**——chapter_title/step/event_analysis/highlight_moment/
 * protagonist_action/character_motivation/safety_core/world_brief/brainstorm_activated 字段名
 * 与内容全部正确，只是少了一层 `plot_preview` 嵌套。原实现硬取 `json.optJSONObject("plot_preview")`
 * → 整份合格报告被判空 → 上游记「重跑导演B产出为空（本轮判定重跑失败）」；而重跑用的还是同一个
 * prompt，确定性失败必然重跑同样失败（实测连续 3 次全断，不是随机抖动）。
 *
 * 旁证（为什么只有 B 崩）：A（async5）的响应形态完全相同——同样根对象平铺——但 A 的 parser
 * [RoomAdventureCallService.parseDirectorOutlineResponse] 本就逐键读根，所以毫发无伤。
 * 同一模型、同一形态，只崩了要求外壳的那一侧，说明问题在解析层不在模型。
 *
 * 夹具直接取日志里的真实报文（截去与解析无关的字段），不用理想化样例——保证测的是实际发生过的形状。
 */
class DirectorPreviewFlatEnvelopeTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    /** 与日志一致的平铺报文：字段在根，无 plot_preview 外壳 */
    private fun flatReportResponse(): JSONObject = responseOf(
        JSONObject().apply {
            put("chapter_title", "试探边界")
            put("chapter_goal", "在阿栋的试探性接触中升级张力，初步满足主角的观察欲望")
            put("step", 3)
            put("duration", 1)
            put("event_analysis", "阿栋在确认陈让和琴儿意愿后，开始试探性接触，升级了客厅内的性张力")
            put("highlight_moment", "阿栋的手指勾住琴儿的真丝睡裙肩带，即将滑落时，琴儿闭眼低吟")
            put("protagonist_action", "在阿栋询问是否靠近时，陈让选择留在原地，以言语确立自己观察者的身份")
            put("character_motivation", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "陈让")
                    put("role", "主角")
                    put("motivation", "渴望现场观看未婚妻与陌生男性性交的场景")
                    put("goal", "在阿栋的试探中观察并满足窥视欲望")
                    put("stakes", "若退缩可能导致琴儿转向阿栋，关系破裂")
                })
                put(JSONObject().apply {
                    put("name", "阿栋")
                    put("role", "关键中立")
                    put("motivation", "受委托评估陈让和琴儿的约定的可行性")
                    put("goal", "通过试探性接触观察琴儿的反应和陈让的底线")
                    put("stakes", "若评估失误或暴露委托人信息，可能卷入不必要的麻烦")
                })
            })
            put("safety_core", JSONArray().apply {
                put("威胁烈度：阿栋（关键中立）对陈让（主角）为「疑」")
            })
            put("world_brief", "普通都市家庭客厅，灯光柔和，氛围紧张而暧昧")
            put("scene_barrier", "外部阻碍：阿栋的试探性接触带来的不确定性")
            put("chapter_harvest", "主角初步满足了通过观察琴儿与陌生人互动获得性刺激的欲望")
            put("plot_struggle", "陈让在旁观时，内心的嫉妒与性欲的满足之间产生剧烈拉扯")
            put("info_gap", "阿栋的真实目的（受周哥委托评估）| 知情者：阿栋 | 不知情者：陈让、琴儿")
            put("satisfyingType", "欲望满足（观察向）")
            put("conflict_follow_up", "阿栋的试探性动作升级，陈让内心的挣扎将是下一轮的核心冲突")
            put("collision_status", "landed")
            put("brainstorm_activated", JSONArray().apply {
                put(JSONObject().apply { put("catalyst", "阿栋的委托人信息被意外泄露"); put("type", "阻力") })
                put(JSONObject().apply { put("catalyst", "琴儿在阿栋的触碰下，身体产生强烈的生理反应"); put("type", "收获") })
            })
        }
    )

    private fun responseOf(report: JSONObject): JSONObject = JSONObject().apply {
        put("choices", JSONArray().apply {
            put(JSONObject().apply {
                put("message", JSONObject().apply { put("content", report.toString()) })
            })
        })
    }

    private fun wrappedResponse(report: JSONObject): JSONObject =
        responseOf(JSONObject().apply { put("plot_preview", report) })

    @Test
    fun `flat root fields are parsed as plot_preview when envelope is missing`() {
        val result = service.parseDirectorPreviewResponse(flatReportResponse())

        assertTrue("flat report must NOT be dropped", result.plotPreviewState.isNotBlank())
        val state = JSONObject(result.plotPreviewState)
        assertEquals("chapter_title carried", "试探边界", state.getString("chapterName"))
        assertEquals("step carried", 3, state.getInt("step"))
        assertEquals("duration carried", 1, state.getInt("duration"))
        assertEquals("chapter_goal carried",
            "在阿栋的试探性接触中升级张力，初步满足主角的观察欲望", state.getString("chapterGoal"))
        assertEquals("highlight_moment carried",
            "阿栋的手指勾住琴儿的真丝睡裙肩带，即将滑落时，琴儿闭眼低吟", state.getString("highlightMoment"))
        assertEquals("world_brief carried", "普通都市家庭客厅，灯光柔和，氛围紧张而暧昧", state.getString("worldBrief"))
        assertEquals("satisfyingType carried", "欲望满足（观察向）", state.getString("satisfyingType"))
        assertEquals("collision_status carried", "landed", state.getString("collisionStatus"))
    }

    @Test
    fun `flat report keeps character_motivation and safety_core arrays`() {
        val state = JSONObject(service.parseDirectorPreviewResponse(flatReportResponse()).plotPreviewState)

        val motivation = state.getJSONArray("characterMotivation")
        assertEquals("both characters kept", 2, motivation.length())
        assertEquals("name carried", "陈让", motivation.getJSONObject(0).getString("name"))
        assertEquals("role carried", "关键中立", motivation.getJSONObject(1).getString("role"))
        assertEquals("stakes carried", "若退缩可能导致琴儿转向阿栋，关系破裂",
            motivation.getJSONObject(0).getString("stakes"))
        assertEquals("safety_core kept", 1, state.getJSONArray("safetyCore").length())
    }

    @Test
    fun `flat report keeps brainstorm_activated array`() {
        val state = JSONObject(service.parseDirectorPreviewResponse(flatReportResponse()).plotPreviewState)

        val brainstorm = state.getJSONArray("brainstormActivated")
        assertEquals("both catalysts kept", 2, brainstorm.length())
        assertEquals("catalyst carried", "阿栋的委托人信息被意外泄露",
            brainstorm.getJSONObject(0).getString("catalyst"))
        assertEquals("type carried", "阻力", brainstorm.getJSONObject(0).getString("type"))
    }

    @Test
    fun `wrapped plot_preview still parses unchanged`() {
        // 回归保护：正常带壳路径不受兜底影响（兜底只在缺壳时生效）
        val inner = JSONObject().apply {
            put("step", 4)
            put("chapter_title", "夜径引燃")
            put("chapter_goal", "主角被迫二选一")
            put("character_motivation", JSONArray().apply {
                put(JSONObject().apply { put("name", "张三"); put("role", "主角"); put("stakes", "失去师妹") })
            })
        }
        val state = JSONObject(service.parseDirectorPreviewResponse(wrappedResponse(inner)).plotPreviewState)

        assertEquals("step carried", 4, state.getInt("step"))
        assertEquals("chapter_title carried", "夜径引燃", state.getString("chapterName"))
        assertEquals("character kept", 1, state.getJSONArray("characterMotivation").length())
    }

    @Test
    fun `outline-shaped response is not swallowed by the fallback`() {
        // 防误吞：A 的响应同样平铺，但没有 B 的特征键——必须仍然判空，不得被兜底当成指导报告
        val outlineShape = responseOf(JSONObject().apply {
            put("chapter_title", "欲望试探与界限初定")
            put("user_preference", "渴望现场观看")
            put("plot_direction", "本轮弧线将围绕陈让、琴儿与阿栋之间展开")
            put("node_intents", JSONArray().apply { put("琴儿做出主动回应") })
            put("first_node", "客厅，三人围绕是否继续约定展开试探")
            put("plot_brainstorm", JSONArray().apply {
                put(JSONObject().apply { put("catalyst", "委托人信息泄露"); put("type", "助力") })
            })
        })

        assertEquals("A-shaped response must stay empty",
            "", service.parseDirectorPreviewResponse(outlineShape).plotPreviewState)
    }

    @Test
    fun `ambiguous root without any B signature key stays empty`() {
        // 兜底条件须足够严：只有 A/B 共有键（chapter_title/step）不足以判定这是 B 的报告
        val ambiguous = responseOf(JSONObject().apply {
            put("chapter_title", "无题")
            put("step", 2)
        })

        assertEquals("ambiguous root must stay empty",
            "", service.parseDirectorPreviewResponse(ambiguous).plotPreviewState)
    }
}

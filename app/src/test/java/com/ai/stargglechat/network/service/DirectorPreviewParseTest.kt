package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorOutlineResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorReviewResult
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演 B 剧情指导的结果锚点报告解析链路：
 * - [RoomAdventureCallService.parseDirectorPreviewResponse]：字段全部提取到内部状态层 plot_preview（camelCase）
 * - chapter_title → chapterName（与 A 的 chapterTitle 高潮锚点并存，不互相覆盖）
 * - character_motivation 过滤空 name 条目；character_scene_detail/chapter_statement 已砍除（传入即忽略）
 * - legacy content 兼容读；空/非法 JSON 返回空
 */
class DirectorPreviewParseTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== 18 字段全量解析 ====================

    @Test
    fun `parse full report extracts all new fields into camelCase state`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 3)
                put("duration", 2)
                put("chapter_title", "夜径引燃")
                put("chapter_goal", "主角被迫在救人与保筑基机缘间二选一")
                put("event_analysis", "事件核心：血月楼截杀 | 事件层次：组织层 | 社会影响：北山势力平衡被打破")
                put("scene_barrier", "外部：血月楼影卫围杀；内部：主角对同门见死不救的两难")
                put("safety_core", JSONArray().apply {
                    put("北山坊市禁止斗法动手，违者遭执法队缉拿（来源：场景规则）")
                    put("主角的镇北侯世子身份尚未暴露，血月楼忌惮侯府报复（来源：特殊条件）")
                })
                put("plot_assist", "路过商队主动透露血月楼埋伏（助力支点：押注主角未来回报）")
                put("chapter_harvest", "脱困血月楼围杀（欲望推进），欠下商队人情（人脉筹码）")
                put("plot_struggle", "救师妹还是保筑基机缘，进退两难")
                put("info_gap", "主角早已识破埋伏 | 知情者：主角 | 不知情者：血月楼主 | 激活点：楼主踏入陷阱一刻")
                put("unexpected_reversal", "血月楼楼主竟与主角旧识")
                put("tension_rhythm", "起点绷紧→围杀爆发→喘息→二选一抉择→收束钩子")  // 2026-09-12 已删除：须被忽略
                put("satisfyingType", "突破反杀")
                put("conflict_follow_up", "血月楼全面报复，主角被通缉")
                put("chapter_statement", "本章剧情总述……".repeat(30))  // 2026-09-01 已砍除：须被忽略
            }
        )

        val result = service.parseDirectorPreviewResponse(response)

        val state = JSONObject(result.plotPreviewState)
        assertEquals("step carried", 3, state.getInt("step"))
        assertEquals("duration carried", 2, state.getInt("duration"))
        assertEquals("chapter_title → chapterName", "夜径引燃", state.getString("chapterName"))
        assertEquals("chapter_goal carried", "主角被迫在救人与保筑基机缘间二选一", state.getString("chapterGoal"))
        assertEquals("event_analysis carried", "事件核心：血月楼截杀 | 事件层次：组织层 | 社会影响：北山势力平衡被打破", state.getString("eventAnalysis"))
        assertEquals("scene_barrier carried", "外部：血月楼影卫围杀；内部：主角对同门见死不救的两难", state.getString("sceneBarrier"))
        val safetyCore = state.getJSONArray("safetyCore")
        assertEquals("safety_core carried as camelCase array", 2, safetyCore.length())
        assertEquals("safety_core item carried", "北山坊市禁止斗法动手，违者遭执法队缉拿（来源：场景规则）", safetyCore.getString(0))
        assertEquals("plot_assist carried", "路过商队主动透露血月楼埋伏（助力支点：押注主角未来回报）", state.getString("plotAssist"))
        assertEquals("chapter_harvest carried", "脱困血月楼围杀（欲望推进），欠下商队人情（人脉筹码）", state.getString("chapterHarvest"))
        assertEquals("plot_struggle carried", "救师妹还是保筑基机缘，进退两难", state.getString("plotStruggle"))
        assertEquals("info_gap carried", "主角早已识破埋伏 | 知情者：主角 | 不知情者：血月楼主 | 激活点：楼主踏入陷阱一刻", state.getString("infoGap"))
        assertEquals("unexpected_reversal carried", "血月楼楼主竟与主角旧识", state.getString("unexpectedReversal"))
        assertFalse("tension_rhythm dropped (2026-09-12 节拍化治理)", state.has("tensionRhythm"))
        assertEquals("satisfyingType carried", "突破反杀", state.getString("satisfyingType"))
        assertEquals("conflict_follow_up carried", "血月楼全面报复，主角被通缉", state.getString("conflictFollowUp"))
        assertFalse("chapter_statement dropped (2026-09-01 砍除)", state.has("chapterStatement"))
    }

    @Test
    fun `parse satisfies satisfying_type snake_case fallback`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 4)
                put("satisfying_type", "突破反杀")  // 模型写成 snake_case
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertEquals("satisfying_type normalized to satisfyingType", "突破反杀", state.getString("satisfyingType"))
    }

    @Test
    fun `parse character array keeps valid entries and drops blank-name`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 2)
                put("character_motivation", JSONArray().apply {
                    put(JSONObject().apply {
                        put("name", "叶尘"); put("role", "主角")
                        put("motivation", "守护宗门"); put("goal", "夺回玄铁令牌"); put("stakes", "师妹性命")
                    })
                    put(JSONObject().apply { put("role", "无名字的占位") })  // 空 name 丢弃
                })
                put("character_scene_detail", JSONArray().apply {  // 2026-09-01 已砍除：须被整体忽略
                    put(JSONObject().apply {
                        put("name", "叶尘"); put("location", "北山断崖"); put("action", "背对悬崖")
                        put("interaction", "对峙血月楼主"); put("intent", "拖住楼主等商队救援")
                        put("emotion", "冷厉"); put("mindset", "已识破埋伏")
                        put("key_line_intent", "激楼主先出手露破绽"); put("tension_base", "生死一线")
                    })
                })
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)
        val motivations = state.getJSONArray("characterMotivation")
        assertEquals("blank-name entry dropped → 1 kept", 1, motivations.length())
        assertEquals("motivation role carried", "主角", motivations.getJSONObject(0).getString("role"))
        assertEquals("motivation goal carried (攻防配对载体)", "夺回玄铁令牌", motivations.getJSONObject(0).getString("goal"))
        assertFalse("scene detail dropped (2026-09-01 砍除)", state.has("characterSceneDetail"))
    }

    @Test
    fun `parse omits character key when array all blank`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 2)
                put("conflict_follow_up", "下轮承接钩子")  // 保底字段：避免空态整份丢弃
                put("character_motivation", JSONArray().apply {
                    put(JSONObject().apply { put("name", "") })  // 空 name 条目
                })
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertFalse("blank-only motivation array → no key", state.has("characterMotivation"))
        assertFalse("scene detail never persisted", state.has("characterSceneDetail"))
    }

    // ==================== safety_core（主角安全垫） ====================

    @Test
    fun `parse safety_core keeps state when only safety_core present`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 3)
                put("safety_core", JSONArray().apply { put("坊市禁斗法（来源：场景规则）") })
            }
        )

        val result = service.parseDirectorPreviewResponse(response)

        assertTrue("safety_core alone keeps state", result.plotPreviewState.isNotBlank())
        val state = JSONObject(result.plotPreviewState)
        assertEquals("safety_core carried", "坊市禁斗法（来源：场景规则）", state.getJSONArray("safetyCore").getString(0))
    }

    @Test
    fun `parse safety_core drops blank and null-literal entries`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 3)
                put("safety_core", JSONArray().apply {
                    put(""); put("  "); put("null"); put("真实安全垫（来源：用户状态）")
                })
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        val safetyCore = state.getJSONArray("safetyCore")
        assertEquals("blank/null entries dropped → 1 kept", 1, safetyCore.length())
        assertEquals("valid entry kept", "真实安全垫（来源：用户状态）", safetyCore.getString(0))
    }

    // ==================== legacy / 边界 ====================

    @Test
    fun `parse legacy content still compatible`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 2)
                put("content", "旧版剧情指导正文")
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertEquals("legacy content stored", "旧版剧情指导正文", state.getString("content"))
    }

    @Test
    fun `parse keeps state when only one optional field present`() {
        val response = previewResponse(
            JSONObject().apply { put("step", 3); put("conflict_follow_up", "下轮承接钩子") }
        )

        val result = service.parseDirectorPreviewResponse(response)

        assertTrue("single optional field keeps state", result.plotPreviewState.isNotBlank())
        val state = JSONObject(result.plotPreviewState)
        assertEquals("conflictFollowUp carried", "下轮承接钩子", state.getString("conflictFollowUp"))
        assertFalse("no chapterStatement when absent", state.has("chapterStatement"))
    }

    @Test
    fun `parse blank plot_preview returns empty state`() {
        val response = previewResponse(JSONObject().apply { put("step", 1) })

        assertEquals("blank preview → empty", "", service.parseDirectorPreviewResponse(response).plotPreviewState)
    }

    // ==================== collision_status（冲突落地回判，避战升级判定源） ====================

    @Test
    fun `parse collision_status carried into state as camelCase`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 2)
                put("conflict_follow_up", "下轮承接钩子")
                put("collision_status", "avoided")
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertEquals("collision_status → collisionStatus", "avoided", state.getString("collisionStatus"))
    }

    @Test
    fun `parse collision_status defaults to na when absent`() {
        val response = previewResponse(
            JSONObject().apply { put("step", 2); put("conflict_follow_up", "下轮承接钩子") }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        // legacy 报告缺失 → 按 na（计数保持），不参与字段非空判定
        assertEquals("missing collision_status → na", "na", state.getString("collisionStatus"))
    }

    @Test
    fun `parse malformed returns empty`() {
        val malformed = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", "{not-json") })
                })
            })
        }

        assertEquals("malformed → empty", "", service.parseDirectorPreviewResponse(malformed).plotPreviewState)
    }

    // ==================== assist_seed（助力苗头，2026-09-13 跨轮兑现锚） ====================

    @Test
    fun `parse assist_seed carried into state as camelCase`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 3)
                put("conflict_follow_up", "下轮承接钩子")
                put("assist_seed", "师尊的传讯玉符亮起")
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertEquals("assist_seed → assistSeed", "师尊的传讯玉符亮起", state.getString("assistSeed"))
    }

    @Test
    fun `parse assistSeed camelCase tolerated like goal_anchor twin`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 3)
                put("conflict_follow_up", "下轮承接钩子")
                put("assistSeed", "追兵营地灯火骤灭")
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertEquals("camelCase assistSeed carried", "追兵营地灯火骤灭", state.getString("assistSeed"))
    }

    @Test
    fun `parse blank assist_seed omitted from state (fail-open for legacy rooms)`() {
        val response = previewResponse(
            JSONObject().apply {
                put("step", 3)
                put("conflict_follow_up", "下轮承接钩子")
                put("assist_seed", "")
            }
        )

        val state = JSONObject(service.parseDirectorPreviewResponse(response).plotPreviewState)

        assertFalse("blank seed → no key", state.has("assistSeed"))
    }

    @Test
    fun `merge carries assist seed through to merged state`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":3,"duration":2,"assistSeed":"师尊的传讯玉符亮起"}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("assistSeed survives merge", "师尊的传讯玉符亮起", state.getString("assistSeed"))
    }

    // ==================== merge：chapterTitle（A）与 chapterName（B）并存 ====================

    @Test
    fun `merge keeps B chapterName alongside A chapterTitle`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":2,"duration":1,"chapterName":"夜径引燃","chapterGoal":"主角被迫二选一"}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("A chapterTitle injected", "血洗北山", state.getString("chapterTitle"))
        assertEquals("B chapterName preserved", "夜径引燃", state.getString("chapterName"))
        assertTrue("chapterGoal preserved through merge", state.has("chapterGoal"))
    }

    // ==================== helpers ====================

    /** 导演 B 剧情指导 LLM 输出层响应（plot_preview 嵌套对象） */
    private fun previewResponse(plotPreview: JSONObject): JSONObject {
        val content = JSONObject().apply { put("plot_preview", plotPreview) }
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", content.toString()) })
                })
            })
        }
    }
}

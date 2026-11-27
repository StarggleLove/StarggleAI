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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演复盘调用 C 的解析链路：
 * 1. [RoomAdventureCallService.parseDirectorReviewResponse]：self_check + player_plan 从导演复盘输出解析
 * 2. [RoomAdventureCallService.parseDirectorOutlineResponse]（A：细纲）的 first_node / 章节名 / 偏好解析
 */
class DirectorReviewParseTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== parseDirectorReviewResponse ====================

    @Test
    fun `parse review extracts self_check and player_plan`() {
        val response = reviewResponse(
            selfCheck = JSONObject().apply {
                put("core_conflict", "选择类·阶段2/3：是否复仇")
                put("satisfying_point", "实力碾压")
                put("twist", "旧敌现身")
                put("retention_highlight", "神秘组织的真实身份猜测")
                put("meets_expectation", false)
            },
            playerPlan = playerPlanJson()
        )

        val result = service.parseDirectorReviewResponse(response)

        assertNotNull("selfCheck must be present", result.selfCheckJson)
        result.selfCheckJson?.let {
            assertTrue("core_conflict carried", it.has("core_conflict"))
            assertTrue("meets_expectation carried", it.has("meets_expectation"))
            assertEquals("meets_expectation value", false, it.getBoolean("meets_expectation"))
        }
        assertTrue("playerPlan must be non-blank", result.playerPlan.isNotBlank())
        val plan = JSONObject(result.playerPlan)
        assertEquals("primary goal carried", "寻妻", plan.getJSONObject("primary").getString("goal"))
    }

    @Test
    fun `parse review drops self_check when all blank and meets expectation`() {
        val response = reviewResponse(
            selfCheck = JSONObject().apply { put("meets_expectation", true) },
            playerPlan = JSONObject()  // empty plan
        )

        val result = service.parseDirectorReviewResponse(response)

        assertNull("All-blank selfCheck must be dropped", result.selfCheckJson)
        assertTrue("Empty plan parses to blank", result.playerPlan.isBlank())
    }

    @Test
    fun `parse review returns empty on malformed input`() {
        val malformed = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", "{not-json") })
                })
            })
        }

        val result = service.parseDirectorReviewResponse(malformed)

        assertNull(result.selfCheckJson)
        assertEquals("", result.playerPlan)
    }

    @Test
    fun `parse review extracts realized_intents`() {
        val response = reviewResponse(
            selfCheck = null,
            playerPlan = JSONObject(),
            realizedIntents = listOf(0, 2)
        )

        val result = service.parseDirectorReviewResponse(response)

        assertEquals("realized_intents parsed in order", listOf(0, 2), result.consumedIntentIndexes)
    }

    @Test
    fun `parse review realized_intents defaults empty when absent`() {
        val response = reviewResponse(selfCheck = null, playerPlan = JSONObject())

        val result = service.parseDirectorReviewResponse(response)

        assertEquals("absent realized_intents → empty", emptyList<Int>(), result.consumedIntentIndexes)
    }

    @Test
    fun `parse review ignores negative realized index`() {
        val response = reviewResponse(
            selfCheck = null,
            playerPlan = JSONObject(),
            realizedIntents = listOf(-1, 1)
        )

        val result = service.parseDirectorReviewResponse(response)

        assertEquals("negative index filtered", listOf(1), result.consumedIntentIndexes)
    }

    // ==================== mergeDirectorResults ====================

    @Test
    fun `merge injects selfCheck and chapter fields into non-blank preview state`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山", userPreference = "偏好智取")
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"content":"指导正文"}""")
        val review = DirectorReviewResult(
            selfCheckJson = JSONObject().apply { put("core_conflict", "选择类·阶段1/2") },
            playerPlan = playerPlanJson().toString()
        )

        val merged = service.mergeDirectorResults(outline, preview, review, null)

        val state = JSONObject(merged.plotPreviewState)
        assertTrue("selfCheck injected into non-blank state", state.has("selfCheck"))
        assertEquals("chapterTitle injected from A", "血洗北山", state.getString("chapterTitle"))
        assertEquals("userPreference injected from A", "偏好智取", state.getString("userPreference"))
        assertEquals("step preserved", 2, state.getInt("step"))
        assertEquals("C playerPlan wins", "寻妻",
            JSONObject(merged.playerPlan).getJSONObject("primary").getString("goal"))
    }

    @Test
    fun `merge seeds valid state when preview blank but A produced chapter anchor`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(
            selfCheckJson = JSONObject().apply { put("core_conflict", "x") },
            playerPlan = ""
        )

        val merged = service.mergeDirectorResults(outline, preview, review, null)

        assertTrue("must seed valid 4-step state, not broken selfCheck-only", merged.plotPreviewState.isNotBlank())
        val state = JSONObject(merged.plotPreviewState)
        assertTrue("must carry step", state.has("step"))
        assertTrue("must carry duration", state.has("duration"))
        assertEquals("chapterTitle preserved cross-round", "血洗北山", state.getString("chapterTitle"))
        assertTrue("selfCheck preserved", state.has("selfCheck"))
    }

    @Test
    fun `merge seeds step from previous state and increments duration when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")
        val prevState = """{"step":3,"duration":2,"content":"上轮指导正文"}"""

        val merged = service.mergeDirectorResults(outline, preview, review, null, prevState)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("step carried from previous", 3, state.getInt("step"))
        assertEquals("duration incremented while step unchanged", 3, state.getInt("duration"))
    }

    @Test
    fun `merge stays blank when all branches empty`() {
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"duration":1}""")

        assertEquals("total director failure → blank state → summary fallback", "", merged.plotPreviewState)
    }

    @Test
    fun `merge seeds default step 1 duration 1 when no valid previous state`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        // 无上轮状态 → 兜底 step=1/duration=1
        val mergedNoPrev = service.mergeDirectorResults(outline, preview, review, null, null)
        val stateNoPrev = JSONObject(mergedNoPrev.plotPreviewState)
        assertEquals("step defaults to 1", 1, stateNoPrev.getInt("step"))
        assertEquals("duration defaults to 1", 1, stateNoPrev.getInt("duration"))

        // 上轮状态非法（step 越界）→ 同样兜底 step=1/duration=1
        val mergedBadPrev = service.mergeDirectorResults(outline, preview, review, null, """{"step":9,"duration":3}""")
        val stateBadPrev = JSONObject(mergedBadPrev.plotPreviewState)
        assertEquals("invalid step defaults to 1", 1, stateBadPrev.getInt("step"))
        assertEquals("invalid step resets duration to 1", 1, stateBadPrev.getInt("duration"))
    }

    @Test
    fun `merge seeds duration 1 when previous step valid but duration missing`() {
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        // legacy 数据：有 step 无 duration → duration 归 1，不因 coerce 从 2 起
        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"content":"x"}""")

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("step carried", 2, state.getInt("step"))
        assertEquals("missing duration seeds 1", 1, state.getInt("duration"))
    }

    @Test
    fun `merge passes non-blank preview state through unchanged when A C empty`() {
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"content":"指导正文"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, null)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("content untouched", "指导正文", state.getString("content"))
        assertFalse("no chapterTitle injected when A empty", state.has("chapterTitle"))
        assertFalse("no selfCheck injected when C empty", state.has("selfCheck"))
    }

    @Test
    fun `merge playerPlan precedence C then previous`() {
        // C 有 → C 胜
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = playerPlanJson().toString())
        assertEquals("C playerPlan wins", "寻妻",
            JSONObject(service.mergeDirectorResults(outline, preview, review, null).playerPlan)
                .getJSONObject("primary").getString("goal"))

        // C 空 → 上一轮计划（导演失败时保留旧计划，不清空）
        val review2 = DirectorReviewResult(selfCheckJson = null, playerPlan = "")
        assertEquals("previous plan fallback", "寻妻",
            JSONObject(service.mergeDirectorResults(outline, preview, review2, playerPlanJson().toString()).playerPlan)
                .getJSONObject("primary").getString("goal"))
    }

    @Test
    fun `double merge idempotent counters match between preTurn injection and background persistence`() {
        // 导演链前置迁移（2026-09-10）：回复前第一次 merge（4r/3.5 注入用，空 review）+
        // 后台第二次 merge（B=preTurn rawPreview 原文，带 C selfCheck）落库——
        // 计数器函数均从 previousPlotPreviewState + B 语义字段重算（非自累加），两次必须一致
        val outline = DirectorOutlineResult(chapterTitle = "血洗北山", userPreference = "偏好智取")
        val rawPreview = """{"step":2,"duration":1,"chapterName":"再探·前夜","content":"指导正文"}"""
        val prevState = """{"step":2,"duration":3,"deferralCount":1,"settleGap":2}"""
        val review = DirectorReviewResult(
            selfCheckJson = JSONObject().apply { put("core_conflict", "选择类·阶段1/2") },
            playerPlan = ""
        )

        val preTurn = service.mergeDirectorResults(
            outline, DirectorPreviewResult(plotPreviewState = rawPreview),
            DirectorReviewResult(), null, prevState
        )
        val background = service.mergeDirectorResults(
            outline, DirectorPreviewResult(plotPreviewState = rawPreview),
            review, null, prevState
        )

        val pre = JSONObject(preTurn.plotPreviewState)
        val bg = JSONObject(background.plotPreviewState)
        for (key in listOf("step", "duration", "deferralCount", "settleGap", "chapterTitle", "userPreference")) {
            assertEquals("key [$key] identical across double merge", pre.opt(key), bg.opt(key))
        }
        assertTrue("background merge adds selfCheck for persistence", bg.has("selfCheck"))
        assertFalse("preTurn injection has no selfCheck (C not yet run)", pre.has("selfCheck"))
    }

    // ==================== 跨轮同 step 停滞计数（修复B：不信任 B 自报 duration） ====================

    @Test
    fun `merge increments duration when B step unchanged from previous round`() {
        // B 每轮自报 step=2/duration=1（重置 duration）→ 代码按跨轮连续轮数自算 duration，
        // 堵死「探索停滞≥3轮」门禁被 duration 重置绕过
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":1,"content":"继续铺垫"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")
        val prevState = """{"step":2,"duration":1}"""

        val merged = service.mergeDirectorResults(outline, preview, review, null, prevState)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("step unchanged → duration incremented by code", 2, state.getInt("duration"))
    }

    @Test
    fun `merge resets duration when B step switched from previous round`() {
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":4,"duration":1,"content":"进入高潮"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")
        val prevState = """{"step":2,"duration":3}"""

        val merged = service.mergeDirectorResults(outline, preview, review, null, prevState)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("step switched → duration resets to 1", 1, state.getInt("duration"))
        assertEquals("step preserved from B", 4, state.getInt("step"))
    }

    @Test
    fun `merge keeps B duration when no previous state`() {
        // 无上轮状态（首轮）→ 沿用 B 自报 duration，不凭空自算
        val outline = DirectorOutlineResult()
        val preview = DirectorPreviewResult(plotPreviewState = """{"step":2,"duration":2,"content":"指导正文"}""")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, null)

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("no previous → B duration kept", 2, state.getInt("duration"))
    }

    // ==================== computeCarriedIntents（意图过滤：只传未实现） ====================

    @Test
    fun `computeCarriedIntents empty input yields empty`() {
        assertEquals("empty current + empty realized", emptyList<String>(), service.computeCarriedIntents(emptyList(), emptyList()))
    }

    @Test
    fun `computeCarriedIntents drops first intent when realized empty`() {
        // C 未标记（失败/空）：本轮报告按「指导-细纲关系」以首节点开场（一轮=一章），至少消费第一章 →
        // 保守丢弃首条，不做更激进裁剪防丢内容
        assertEquals("realized empty → drop first", listOf("b", "c"), service.computeCarriedIntents(listOf("a", "b", "c"), emptyList()))
        assertEquals("realized empty → drop first", listOf("b", "c", "d"), service.computeCarriedIntents(listOf("a", "b", "c", "d"), emptyList()))
    }

    @Test
    fun `computeCarriedIntents single intent realized empty collapses`() {
        assertEquals("single intent → empty", emptyList<String>(), service.computeCarriedIntents(listOf("a"), emptyList()))
    }

    @Test
    fun `computeCarriedIntents filters partial realized`() {
        assertEquals("partial realized", listOf("b"), service.computeCarriedIntents(listOf("a", "b", "c"), listOf(0, 2)))
    }

    @Test
    fun `computeCarriedIntents all realized yields empty`() {
        assertEquals("all realized", emptyList<String>(), service.computeCarriedIntents(listOf("a", "b", "c"), listOf(0, 1, 2)))
    }

    @Test
    fun `computeCarriedIntents out of bounds index no effect`() {
        assertEquals("out of bounds ignored", listOf("a", "b", "c"), service.computeCarriedIntents(listOf("a", "b", "c"), listOf(5)))
    }

    @Test
    fun `computeCarriedIntents duplicate realized deduped`() {
        assertEquals("duplicate realized", listOf("a", "c"), service.computeCarriedIntents(listOf("a", "b", "c"), listOf(1, 1)))
    }

    // ==================== parseDirectorOutlineResponse（A：细纲） ====================

    @Test
    fun `parse director outline extracts first_node chapter and preference`() {
        val response = directorOutlineResponse(
            firstNode = "前往北山断崖寻找铸剑师",
            chapterTitle = "血洗北山",
            userPreference = "偏好智取"
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("firstNode must be parsed", "前往北山断崖寻找铸剑师", result.firstNode)
        assertEquals("chapterTitle must be parsed", "血洗北山", result.chapterTitle)
        assertEquals("userPreference must be parsed", "偏好智取", result.userPreference)
        assertTrue("chapter preview still parsed", result.chapterPreview.isNotBlank())
    }

    @Test
    fun `parse director outline prefers plot_direction and falls back to legacy plot_outline`() {
        // 新 schema：plot_direction 优先
        val response = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply {
                        put("content", JSONObject().apply {
                            put("plot_direction", "新的弧线方向")
                            put("plot_outline", "旧的逐章细纲")
                            put("chapter_title", "血洗北山")
                            put("first_node", "前往北山断崖")
                        }.toString())
                    })
                })
            })
        }
        val newResult = service.parseDirectorOutlineResponse(response)
        assertEquals("plot_direction preferred over plot_outline", "新的弧线方向", newResult.chapterPreview)

        // legacy 回退：仅 plot_outline 时仍可读（老 DB 行/旧模型输出兼容）
        val legacy = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply {
                        put("content", JSONObject().apply {
                            put("plot_outline", "旧的逐章细纲")
                            put("chapter_title", "血洗北山")
                            put("first_node", "前往北山断崖")
                        }.toString())
                    })
                })
            })
        }
        val legacyResult = service.parseDirectorOutlineResponse(legacy)
        assertEquals("legacy plot_outline still readable", "旧的逐章细纲", legacyResult.chapterPreview)
    }

    @Test
    fun `parse director outline first_node defaults to blank when absent`() {
        val response = directorOutlineResponse(firstNode = "")

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("firstNode blank when absent", "", result.firstNode)
    }

    @Test
    fun `parse director outline extracts node_intents`() {
        val response = directorOutlineResponse(
            firstNode = "前往北山断崖寻找铸剑师",
            nodeIntents = listOf("查清遗物下落", "与血月楼对峙摊牌", "拿到玄铁令牌")
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("node_intents parsed in order", listOf("查清遗物下落", "与血月楼对峙摊牌", "拿到玄铁令牌"), result.nodeIntents)
    }

    @Test
    fun `parse director outline node_intents defaults empty when absent`() {
        val response = directorOutlineResponse(firstNode = "")

        val result = service.parseDirectorOutlineResponse(response)

        assertTrue("absent node_intents → empty", result.nodeIntents.isEmpty())
    }

    @Test
    fun `parse director outline skips blank node_intents`() {
        val response = directorOutlineResponse(
            firstNode = "",
            nodeIntents = listOf("查清遗物下落", "", "   ")
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("blank intents filtered", listOf("查清遗物下落"), result.nodeIntents)
    }

    @Test
    fun `parse director outline extracts plot_brainstorm`() {
        val response = directorOutlineResponse(
            firstNode = "前往北山断崖寻找铸剑师",
            plotBrainstorm = listOf(
                "路过的商队恰好携有解毒灵草" to "助力",
                "边境巡逻队反常换防" to "压力"
            )
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("must parse 2 catalysts", 2, result.plotBrainstorm.size)
        assertEquals("catalyst carried", "路过的商队恰好携有解毒灵草", result.plotBrainstorm[0].catalyst)
        assertEquals("type carried", "助力", result.plotBrainstorm[0].type)
        assertEquals("pressure type carried", "压力", result.plotBrainstorm[1].type)
    }

    @Test
    fun `parse director outline plot_brainstorm defaults empty when absent`() {
        val response = directorOutlineResponse(firstNode = "")

        val result = service.parseDirectorOutlineResponse(response)

        assertTrue("absent plot_brainstorm → empty", result.plotBrainstorm.isEmpty())
    }

    @Test
    fun `parse director outline filters blank catalysts and normalizes type`() {
        val response = directorOutlineResponse(
            firstNode = "",
            plotBrainstorm = listOf(
                "有效催化剂" to "助力",
                "" to "压力",           // 空 catalyst 过滤
                "非标准类型归一" to "帮助"  // 非"压力" → "助力"
            )
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("blank catalyst filtered, non-pressure normalized", 2, result.plotBrainstorm.size)
        assertEquals("帮助 normalized to 助力", "助力", result.plotBrainstorm[1].type)
    }

    @Test
    fun `parse director outline preserves plot_brainstorm type 收获`() {
        val response = directorOutlineResponse(
            firstNode = "",
            plotBrainstorm = listOf(
                "获得宗门收徒资格" to "收获",
                "灵草到手" to "助力"
            )
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("must preserve 收获 type", "收获", result.plotBrainstorm[0].type)
        assertEquals("助力 type kept", "助力", result.plotBrainstorm[1].type)
    }

    @Test
    fun `parse director outline preserves plot_brainstorm type 阻力`() {
        // 2026-08-30 二修：脑洞池新增阻力型（世界危险/敌意行动/事故灾祸类制造实质碰撞的外部事件），
        // type 归一白名单必须放行「阻力」，否则危险催化剂全部被错误归一为助力
        val response = directorOutlineResponse(
            firstNode = "",
            plotBrainstorm = listOf(
                "魔潮前锋三日内抵达汐港外海" to "阻力",
                "矿难封洞困住债科巡查队" to "阻力"
            )
        )

        val result = service.parseDirectorOutlineResponse(response)

        assertEquals("must parse 2 resistance catalysts", 2, result.plotBrainstorm.size)
        assertEquals("must preserve 阻力 type", "阻力", result.plotBrainstorm[0].type)
        assertEquals("阻力 type kept for second catalyst", "阻力", result.plotBrainstorm[1].type)
    }

    // ==================== parseActorSchemesResponse（D：独立谋划） ====================

    @Test
    fun `parse actor schemes extracts full list`() {
        val response = actorSchemesResponse(
            JSONObject().apply {
                put("actor_schemes", JSONArray().apply {
                    put(JSONObject().apply {
                        put("actor", "青虹宗")
                        put("goal", "吞并北山矿脉垄断灵石来源")
                        put("motive", "宗门灵石短缺，secret_plan 列明扩张计划")
                        put("current_step", "已派密使接触矿脉管事")
                        put("next_move", "向掌权者施压索要矿脉开采权")
                        put("conflict_with_player", "主角计划前往北山断崖")
                        put("timeline", "2轮后引爆")
                        put("status", "ACTIVE")
                    })
                    put(JSONObject().apply {
                        put("actor", "血月楼主")
                        put("goal", "追查遗物下落")
                        put("motive", "旧主遗愿")
                        put("current_step", "锁定线索指向北山")
                        put("next_move", "派影卫暗中监视")
                        put("status", "ACTIVE")
                    })
                })
            }
        )

        val result = service.parseActorSchemesResponse(response)

        assertEquals("must parse 2 schemes", 2, result.schemes.size)
        val first = result.schemes[0]
        assertEquals("actor carried", "青虹宗", first.actor)
        assertEquals("goal carried", "吞并北山矿脉垄断灵石来源", first.goal)
        assertEquals("next_move carried", "向掌权者施压索要矿脉开采权", first.nextMove)
        assertEquals("timeline carried", "2轮后引爆", first.timeline)
        assertEquals("status defaults ACTIVE", "ACTIVE", first.status)
    }

    @Test
    fun `parse actor schemes normalizes status and skips blank actor`() {
        val response = actorSchemesResponse(
            JSONObject().apply {
                put("actor_schemes", JSONArray().apply {
                    put(JSONObject().apply {
                        put("actor", "青虹宗")
                        put("goal", "吞并北山矿脉")
                        put("next_move", "向掌权者施压索要矿脉开采权")
                        put("status", "resolved")  // 小写 → 大写归一 RESOLVED（白名单命中）
                    })
                    put(JSONObject().apply {
                        put("actor", "")
                        put("goal", "空 actor 应跳过")
                    })
                    put(JSONObject().apply {
                        put("actor", "血月楼主")
                        put("goal", "追查遗物下落")
                        put("next_move", "派影卫暗中监视")
                        put("status", "DROPPED")
                    })
                })
            }
        )

        val result = service.parseActorSchemesResponse(response)

        assertEquals("blank actor skipped → 2 kept", 2, result.schemes.size)
        assertEquals("resolved lowercased normalized to RESOLVED", "RESOLVED", result.schemes[0].status)
        assertEquals("DROPPED carried", "DROPPED", result.schemes[1].status)
    }

    @Test
    fun `parse actor schemes returns empty when array missing or malformed`() {
        // 无 actor_schemes 键
        val noArray = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", """{"self_check":{}}""") })
                })
            })
        }
        assertTrue("missing array → empty", service.parseActorSchemesResponse(noArray).schemes.isEmpty())

        // 非法 JSON
        val malformed = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", "{not-json") })
                })
            })
        }
        assertTrue("malformed → empty", service.parseActorSchemesResponse(malformed).schemes.isEmpty())
    }

    // ==================== helpers ====================

    /** 导演复盘 LLM 输出层响应（snake_case 键） */
    private fun reviewResponse(
        selfCheck: JSONObject?,
        playerPlan: JSONObject,
        realizedIntents: List<Int> = emptyList()
    ): JSONObject {
        val content = JSONObject().apply {
            if (selfCheck != null) put("self_check", selfCheck)
            if (playerPlan.length() > 0) put("player_plan", playerPlan)
            if (realizedIntents.isNotEmpty()) put("realized_intents", JSONArray(realizedIntents))
        }
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", content.toString()) })
                })
            })
        }
    }

    /** 合法的 player_plan 样例 */
    private fun playerPlanJson(): JSONObject {
        return JSONObject().apply {
            put("primary", JSONObject().apply {
                put("goal", "寻妻")
                put("motive", "履行旧约")
                put("progress", "已抵达临安")
                put("next_step", "前往北山断崖寻找铸剑师")
                put("needs", "玄铁令牌")
                put("status", "ACTIVE")
            })
            put("secondary", JSONArray())
        }
    }

    /** 导演独立谋划 LLM 输出层响应（D：actor_schemes） */
    private fun actorSchemesResponse(content: JSONObject): JSONObject {
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", content.toString()) })
                })
            })
        }
    }

    /** 导演弧线方向 LLM 输出层响应（A：章节名+弧线方向+first_node+node_intents+plot_brainstorm） */
    private fun directorOutlineResponse(
        firstNode: String,
        chapterTitle: String = "血洗北山",
        userPreference: String = "",
        nodeIntents: List<String> = emptyList(),
        plotBrainstorm: List<Pair<String, String>> = emptyList()
    ): JSONObject {
        val content = JSONObject().apply {
            put("chapter_title", chapterTitle)
            put("plot_direction", "弧线方向正文")
            put("user_preference", userPreference)
            if (firstNode.isNotBlank()) put("first_node", firstNode)
            if (nodeIntents.isNotEmpty()) put("node_intents", JSONArray(nodeIntents))
            if (plotBrainstorm.isNotEmpty()) {
                put("plot_brainstorm", JSONArray().apply {
                    plotBrainstorm.forEach { (c, t) -> put(JSONObject().apply { put("catalyst", c); put("type", t) }) }
                })
            }
        }
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply { put("content", content.toString()) })
                })
            })
        }
    }
}

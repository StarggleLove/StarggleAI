package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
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
 * 验证导演结构化伏笔建议（foreshadowingSet / foreshadowingRecycle）的解析与下发链路：
 * 1. [RoomAdventureCallService.buildDirectorForeshadowingDirective]：从内部状态层 plot_preview 渲染登记授权源文本
 * 2. [RoomAdventureCallService.parseDirectorPreviewResponse]（B：剧情指导）：从导演输出（snake_case）写入内部状态层（camelCase）
 *
 * 目标：主 LLM 埋伏笔完全按导演建议执行——导演建议缺失时 C 降级为压力源/用户深究/名场面。
 */
class ForeshadowingDirectorDirectiveTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== buildDirectorForeshadowingDirective ====================

    @Test
    fun `directive renders set and recycle from internal camelCase keys`() {
        val preview = plotPreviewState(
            setHooks = listOf("神秘玉佩似乎认得主角"),
            recycleRefs = listOf("铁匠老王的秘密")
        )

        val directive = service.buildDirectorForeshadowingDirective(preview)

        assertNotNull("Must produce directive when arrays present", directive)
        directive?.let {
            assertTrue("Must render 导演伏笔建议 header", it.contains("导演伏笔建议"))
            assertTrue("Must render 埋设建议 header", it.contains("埋设建议"))
            assertTrue("Must include director-arranged hook", it.contains("神秘玉佩似乎认得主角"))
            assertTrue("Must include type tag", it.contains("[I-CLUE]"))
            assertTrue("Must render 兑现/推进建议 header", it.contains("兑现/推进建议"))
            assertTrue("Must include recycle reference", it.contains("铁匠老王的秘密"))
        }
    }

    @Test
    fun `directive renders only set when recycle absent`() {
        val preview = plotPreviewState(
            setHooks = listOf("符文短剑似有隐藏铭文"),
            recycleRefs = emptyList()
        )

        val directive = service.buildDirectorForeshadowingDirective(preview)

        assertNotNull(directive)
        directive?.let {
            assertTrue("Must include set hook", it.contains("符文短剑似有隐藏铭文"))
            assertFalse("Must NOT render 兑现/推进建议 header", it.contains("兑现/推进建议"))
        }
    }

    @Test
    fun `directive returns null when no arrays present`() {
        val preview = plotPreviewState(setHooks = emptyList(), recycleRefs = emptyList())
        assertNull("Must return null when arrays absent", service.buildDirectorForeshadowingDirective(preview))
    }

    @Test
    fun `directive returns null on null or malformed input`() {
        assertNull("Must return null on null", service.buildDirectorForeshadowingDirective(null))
        assertNull("Must return null on blank", service.buildDirectorForeshadowingDirective(""))
        assertNull("Must return null on malformed JSON", service.buildDirectorForeshadowingDirective("{not-json"))
    }

    @Test
    fun `directive ignores items without hook or content`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("foreshadowingSet", JSONArray().apply {
                put(JSONObject().apply { put("type", "I-CLUE"); put("recycle_criteria", "x") })  // no hook
                put(JSONObject().apply { put("hook", "有效勾子") })  // has hook
            })
            put("foreshadowingRecycle", JSONArray().apply {
                put(JSONObject().apply { put("stage", "1/2") })  // no content
                put(JSONObject().apply { put("content", "有效回收") })  // has content
            })
        }.toString()

        val directive = service.buildDirectorForeshadowingDirective(preview)

        directive?.let {
            assertTrue("Must include valid hook", it.contains("有效勾子"))
            assertTrue("Must include valid recycle", it.contains("有效回收"))
        }
        // 纯空项时 directive 仍可能非空（有有效项），此处验证有效项正确保留
    }

    @Test
    fun `directive renders director full_text so C can copy it verbatim`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("foreshadowingSet", JSONArray().apply {
                put(JSONObject().apply {
                    put("hook", "铁匠老王暗中与山贼有联系")
                    put("type", "C-SECRET")
                    put("recycle_criteria", "联系暴露")
                    put("full_text", "老王当年被山贼头目救过一命，欠下人情债，暗中为其传递镇内消息；真相揭露于山贼劫掠时老王被迫现身。")
                })
            })
        }.toString()

        val directive = service.buildDirectorForeshadowingDirective(preview)

        assertNotNull("Must produce directive when set present", directive)
        directive?.let {
            assertTrue("Must render hook", it.contains("铁匠老王暗中与山贼有联系"))
            assertTrue("Must render 完整设定 header", it.contains("完整设定："))
            assertTrue("Must render director full_text content", it.contains("山贼头目救过一命"))
        }
    }

    @Test
    fun `directive omits full_text line when director did not provide it`() {
        val preview = plotPreviewState(setHooks = listOf("神秘玉佩"), recycleRefs = emptyList())

        val directive = service.buildDirectorForeshadowingDirective(preview)

        assertNotNull(directive)
        directive?.let {
            assertTrue("Must render hook", it.contains("神秘玉佩"))
            assertFalse("Must NOT render 完整设定 line when absent", it.contains("完整设定："))
        }
    }

    // ==================== parseDirectorPreviewResponse ====================

    @Test
    fun `parse keeps foreshadowing arrays and uses camelCase internal keys`() {
        val response = directorResponse(
            setHooks = listOf("神秘玉佩"),
            recycleRefs = listOf("铁匠老王的秘密")
        )

        val result = service.parseDirectorPreviewResponse(response)
        val previewState = result.plotPreviewState

        assertTrue("plotPreviewState must be present", previewState.isNotBlank())
        val obj = JSONObject(previewState)
        assertTrue("Internal state must use camelCase foreshadowingSet",
            obj.has("foreshadowingSet"))
        assertFalse("Internal state must NOT keep snake_case foreshadowing_set",
            obj.has("foreshadowing_set"))
        assertTrue("Internal state must use camelCase foreshadowingRecycle",
            obj.has("foreshadowingRecycle"))
        assertEquals("set length must match", 1, obj.getJSONArray("foreshadowingSet").length())
        assertEquals("recycle length must match", 1, obj.getJSONArray("foreshadowingRecycle").length())
    }

    @Test
    fun `parse keeps full_text through internal state for director plant`() {
        val response = directorResponse(
            setHooks = listOf("神秘玉佩"),
            recycleRefs = emptyList(),
            setFullText = "玉佩是千年前封印之钥，血脉觉醒后开启封印"
        )

        val result = service.parseDirectorPreviewResponse(response)
        val obj = JSONObject(result.plotPreviewState)
        val set = obj.getJSONArray("foreshadowingSet")

        assertEquals("full_text must survive parse into internal state",
            "玉佩是千年前封印之钥，血脉觉醒后开启封印",
            set.getJSONObject(0).getString("full_text"))
    }

    @Test
    fun `parse keeps preview state when content blank but foreshadowing arrays present`() {
        val response = directorResponse(
            content = "",
            setHooks = listOf("仅埋伏笔无指导正文"),
            recycleRefs = emptyList()
        )

        val result = service.parseDirectorPreviewResponse(response)

        assertTrue("Preview state must be preserved even with blank content",
            result.plotPreviewState.isNotBlank())
        val obj = JSONObject(result.plotPreviewState)
        assertTrue("Must carry foreshadowingSet", obj.has("foreshadowingSet"))
    }

    @Test
    fun `parse drops preview state when everything blank`() {
        val response = directorResponse(
            content = "",
            setHooks = emptyList(),
            recycleRefs = emptyList()
        )

        val result = service.parseDirectorPreviewResponse(response)
        assertEquals("No useful fields → empty state", "", result.plotPreviewState)
    }

    @Test
    fun `parse keeps brainstorm_activated into internal camelCase key`() {
        val response = directorResponse(
            setHooks = emptyList(),
            recycleRefs = emptyList(),
            brainstorm = "路过的商队恰好携有解毒灵草|助力"
        )

        val result = service.parseDirectorPreviewResponse(response)
        val obj = JSONObject(result.plotPreviewState)

        assertTrue("Internal state must carry camelCase brainstormActivated", obj.has("brainstormActivated"))
        assertEquals("catalyst carried", "路过的商队恰好携有解毒灵草",
            obj.getJSONArray("brainstormActivated").getJSONObject(0).getString("catalyst"))
        assertEquals("type carried", "助力",
            obj.getJSONArray("brainstormActivated").getJSONObject(0).getString("type"))
        assertFalse("snake_case key must not survive", obj.has("brainstorm_activated"))
    }

    @Test
    fun `parse carries brainstorm_activated type 收获`() {
        val response = directorResponse(
            setHooks = emptyList(),
            recycleRefs = emptyList(),
            brainstorm = "获得宗门收徒资格|收获"
        )

        val result = service.parseDirectorPreviewResponse(response)
        val obj = JSONObject(result.plotPreviewState)

        assertTrue("must carry brainstormActivated", obj.has("brainstormActivated"))
        assertEquals("type 收获 carried", "收获",
            obj.getJSONArray("brainstormActivated").getJSONObject(0).getString("type"))
    }

    @Test
    fun `parse drops brainstorm_activated when catalyst blank`() {
        val response = directorResponse(
            setHooks = emptyList(),
            recycleRefs = emptyList(),
            brainstorm = "|助力"  // 空 catalyst → 丢弃
        )

        val result = service.parseDirectorPreviewResponse(response)
        val obj = JSONObject(result.plotPreviewState)

        assertFalse("blank catalyst must be dropped", obj.has("brainstormActivated"))
    }

    @Test
    fun `parse keeps preview state when only brainstorm present`() {
        val response = directorResponse(
            content = "",
            setHooks = emptyList(),
            recycleRefs = emptyList(),
            brainstorm = "边境巡逻队反常换防|压力"
        )

        val result = service.parseDirectorPreviewResponse(response)

        assertTrue("state preserved when only brainstorm present", result.plotPreviewState.isNotBlank())
        val obj = JSONObject(result.plotPreviewState)
        assertTrue("must carry brainstormActivated", obj.has("brainstormActivated"))
        assertEquals("type carried", "压力",
            obj.getJSONArray("brainstormActivated").getJSONObject(0).getString("type"))
    }

    @Test
    fun `parse maps snake_case satisfying_type to camelCase internal`() {
        // LLM 把整份 plot_preview 规范化成 snake_case 时（satisfying_type），解析须回退映射
        val response = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply {
                        put("content", JSONObject().apply {
                            put("plot_preview", JSONObject().apply {
                                put("step", 4)
                                put("duration", 1)
                                put("content", "指导正文")
                                put("satisfying_type", "实力碾压,逆天改命")
                            })
                        }.toString())
                    })
                })
            })
        }

        val result = service.parseDirectorPreviewResponse(response)

        assertTrue("state must be preserved", result.plotPreviewState.isNotBlank())
        val obj = JSONObject(result.plotPreviewState)
        assertEquals("snake_case satisfying_type mapped to camelCase", "实力碾压,逆天改命", obj.getString("satisfyingType"))
    }

    @Test
    fun `parse treats JSON null satisfyingType as blank and falls back to snake_case`() {
        // LLM 留下 "satisfyingType":null 但填了 snake_case：optString 返回字面 "null"，
        // 必须归一为空并回退，否则会渲染 "爽点方向：null" 且高潮分级 classifySatisfyingType("null") 失效
        val response = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply {
                        put("content", JSONObject().apply {
                            put("plot_preview", JSONObject().apply {
                                put("step", 4)
                                put("duration", 1)
                                put("content", "指导正文")
                                put("satisfyingType", JSONObject.NULL)
                                put("satisfying_type", "实力碾压")
                            })
                        }.toString())
                    })
                })
            })
        }

        val result = service.parseDirectorPreviewResponse(response)

        val obj = JSONObject(result.plotPreviewState)
        assertEquals("null camelCase falls back to snake_case", "实力碾压", obj.getString("satisfyingType"))
        assertFalse("state must not store literal null", result.plotPreviewState.contains("\"null\""))
    }

    // ==================== helpers ====================

    /** 内部状态层 plot_preview（camelCase 键），模拟已写入 plotPreviewState 的 JSON */
    private fun plotPreviewState(setHooks: List<String>, recycleRefs: List<String>, setFullText: String? = null): String {
        return JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            if (setHooks.isNotEmpty()) {
                put("foreshadowingSet", JSONArray().apply {
                    setHooks.forEach { put(JSONObject().apply {
                        put("hook", it); put("type", "I-CLUE"); put("recycle_criteria", "回收判定")
                        if (setFullText != null) put("full_text", setFullText)
                    }) }
                })
            }
            if (recycleRefs.isNotEmpty()) {
                put("foreshadowingRecycle", JSONArray().apply {
                    recycleRefs.forEach { put(JSONObject().apply {
                        put("content", it); put("stage", "阶段1/2")
                    }) }
                })
            }
        }.toString()
    }

    /** 导演指导 LLM 输出层响应（snake_case 键，模拟 B 的原始返回） */
    private fun directorResponse(
        content: String = "指导正文",
        setHooks: List<String>,
        recycleRefs: List<String>,
        setFullText: String? = null,
        brainstorm: String? = null  // "催化剂|type"（type=助力/压力），null=不填
    ): JSONObject {
        val plotPreview = JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            if (content.isNotBlank()) put("content", content)
            if (setHooks.isNotEmpty()) {
                put("foreshadowing_set", JSONArray().apply {
                    setHooks.forEach { put(JSONObject().apply {
                        put("hook", it); put("type", "I-CLUE"); put("recycle_criteria", "回收判定")
                        if (setFullText != null) put("full_text", setFullText)
                    }) }
                })
            }
            if (recycleRefs.isNotEmpty()) {
                put("foreshadowing_recycle", JSONArray().apply {
                    recycleRefs.forEach { put(JSONObject().apply {
                        put("content", it); put("stage", "阶段1/2")
                    }) }
                })
            }
            if (brainstorm != null) {
                // 2026-09-07 起 brainstorm_activated 为数组（B 激活至多3条），fixture 按新格式构造
                put("brainstorm_activated", JSONArray().apply {
                    put(JSONObject().apply {
                        put("catalyst", brainstorm.substringBefore('|'))
                        put("type", brainstorm.substringAfter('|', "助力"))
                    })
                })
            }
        }
        return JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().apply {
                        put("content", JSONObject().apply {
                            put("plot_direction", "弧线方向")
                            put("plot_preview", plotPreview)
                        }.toString())
                    })
                })
            })
        }
    }
}

package com.ai.stargglechat.network.service

import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证金手指链路的导演B报告解析：
 * - [RoomAdventureCallService.parseDirectorPreviewResponse] 白名单重建保留 golden_finger_complete
 *   （键名转 camelCase goldenFingerComplete）与 foreshadowing_recycle 的 unlock/unlock_layer 子字段透传；
 * - 空对象/缺 mechanism 的 golden_finger_complete 被过滤（防占位残留）；
 * - 普通报告（无金手指字段）不受影响，白名单外新键仍被剥除。
 */
class GoldenFingerPreviewParseTest {

    private val service = RoomAdventureCallService(mockk<com.ai.stargglechat.data.repository.UserInfoRepository>(), mockk(relaxed = true))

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

    // ==================== golden_finger_complete 白名单保留 ====================

    @Test
    fun `parse keeps golden_finger_complete as camelCase key`() {
        val layers = JSONArray().apply {
            put(JSONObject().apply {
                put("layer", 1)
                put("title", "凡铁异象")
                put("content", "此剑原为上古雷帝佩剑残片，坠入凡尘被铁匠淬火重铸")
                put("unlock", "驭雷：引动天地雷电伤敌")
            })
            put(JSONObject().apply {
                put("layer", 2)
                put("title", "铁匠之谜")
                put("content", "铁匠实为雷帝座下护剑人转世，等待有缘者")
                put("unlock", "雷体：肉身蕴雷，免疫凡俗电击")
            })
        }
        val response = previewResponse(JSONObject().apply {
            put("step", 2)
            put("chapter_title", "残剑初鸣")
            put("golden_finger_complete", JSONObject().apply {
                put("form", "佩剑")
                put("mechanism", "引动雷电伤敌，雷雨日威力倍增")
                put("uniqueness", "上古雷帝佩剑残片，世界仅此一件")
                put("limits", "每日至多引雷三次，透支折损寿元")
                put("growth_path", "练气驭雷——筑基雷体——金丹雷域")
                put("layers", layers)
                put("hook", "剑身雷纹遇血微亮，来历成谜")
            })
        })

        val result = service.parseDirectorPreviewResponse(response)
        val state = JSONObject(result.plotPreviewState)

        assertTrue("goldenFingerComplete 应在白名单内", state.has("goldenFingerComplete"))
        val gf = state.getJSONObject("goldenFingerComplete")
        assertEquals("佩剑", gf.getString("form"))
        assertEquals("引动雷电伤敌，雷雨日威力倍增", gf.getString("mechanism"))
        assertEquals("layers 数组透传", 2, gf.getJSONArray("layers").length())
        assertEquals("layer content 透传", "此剑原为上古雷帝佩剑残片，坠入凡尘被铁匠淬火重铸",
            gf.getJSONArray("layers").getJSONObject(0).getString("content"))
    }

    @Test
    fun `parse drops empty golden_finger_complete placeholder`() {
        val response = previewResponse(JSONObject().apply {
            put("step", 2)
            put("golden_finger_complete", JSONObject())   // 空对象占位
        })
        val result = service.parseDirectorPreviewResponse(response)
        val raw = result.plotPreviewState
        assertTrue(
            "空对象应被过滤（无其他字段时 state 整体为空）",
            raw.isBlank() || !JSONObject(raw).has("goldenFingerComplete")
        )
    }

    @Test
    fun `parse drops golden_finger_complete without mechanism and form`() {
        val response = previewResponse(JSONObject().apply {
            put("step", 2)
            put("golden_finger_complete", JSONObject().apply {
                put("hook", "只有勾子没有本体")
            })
        })
        val result = service.parseDirectorPreviewResponse(response)
        val raw = result.plotPreviewState
        assertTrue(
            "缺 mechanism/form 应被过滤（轻过滤口径）",
            raw.isBlank() || !JSONObject(raw).has("goldenFingerComplete")
        )
    }

    // ==================== recycle unlock 子字段透传 ====================

    @Test
    fun `parse passes through recycle unlock payload verbatim`() {
        val recycle = JSONArray().apply {
            put(JSONObject().apply {
                put("content", "残剑雷纹来历")
                put("stage", "阶段1/总3")
                put("unlock", "驭雷：引动天地雷电伤敌")
                put("unlock_layer", 1)
            })
        }
        val response = previewResponse(JSONObject().apply {
            put("step", 3)
            put("foreshadowing_recycle", recycle)
        })

        val result = service.parseDirectorPreviewResponse(response)
        val state = JSONObject(result.plotPreviewState)

        assertTrue(state.has("foreshadowingRecycle"))
        val out = state.getJSONArray("foreshadowingRecycle")
        assertEquals(1, out.length())
        val item = out.getJSONObject(0)
        assertEquals("unlock 子字段原样透传（零解析成本）", "驭雷：引动天地雷电伤敌", item.optString("unlock"))
        assertEquals("unlock_layer 子字段原样透传", 1, item.optInt("unlock_layer"))
    }

    // ==================== 负向：白名单外字段照旧剥除 ====================

    @Test
    fun `parse strips non-whitelisted keys and keeps baseline behavior`() {
        val response = previewResponse(JSONObject().apply {
            put("step", 2)
            put("chapter_title", "夜市风波")
            put("gf_breakthrough", true)          // 上轮回写标记：B 正常产出轮被白名单重建剥除
            put("rogue_new_field", "应被剥除")
        })
        val result = service.parseDirectorPreviewResponse(response)
        val state = JSONObject(result.plotPreviewState)
        assertEquals("夜市风波", state.getString("chapterName"))
        assertFalse("gf_breakthrough 不入下一轮状态", state.has("gf_breakthrough"))
        assertFalse(state.has("rogue_new_field"))
        assertFalse("无金手指字段时不产生空键", state.has("goldenFingerComplete"))
    }

    // ==================== 空报告兜底 ====================

    @Test
    fun `parse returns empty state for blank content`() {
        val result: DirectorPreviewResult = service.parseDirectorPreviewResponse(JSONObject())
        assertEquals("", result.plotPreviewState)
    }
}

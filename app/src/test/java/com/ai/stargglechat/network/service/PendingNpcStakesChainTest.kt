package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorOutlineResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorReviewResult
import io.mockk.mockk
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证 NPC/反派 stakes 双向因果链（2026-09-07 二期，一期=主角 pendingStakes）：
 * 1. [RoomAdventureCallService.nextPendingNpcStakes]：全量替换制——B 本轮 characterMotivation
 *    非主角条目（name+stakes 非空）即用新值（反派置顶、上限 8 条防膨胀）；B 缺失/数组空/
 *    条目全剔空 → 保留上轮（链不断，口径同 nextPendingStakes）
 * 2. [RoomAdventureCallService.buildPendingNpcStakesSection]：遗留非空注入「上章遗留角色赌注」节
 *    （阵营口径：反派赌注=主角目标镜像攻防 / 友方赌注=动机+反派可攻击薄弱点 / 中立=自身动机代价；
 *    退场须有交代，禁无声蒸发），空/损坏则不注入
 * 3. mergeDirectorResults 主分支/空白兜底分支均持久化 pendingNpcStakes，与 pendingStakes 互不干扰
 *
 * 用户裁决（双向攻防语义）：赌注通用公式=胜面动机/负面代价；反派赌注胜面=主角目标的挫败
 * （互为镜像——反派得手即主角受挫，主角推进即反派赌注告急）；友方赌注=可被反派攻击的薄弱点。
 */
class PendingNpcStakesChainTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextPendingNpcStakes ====================

    @Test
    fun `extracts npc stakes excluding protagonist`() {
        val preview = previewWithMotivation(
            entry("陈让", "主角", "张三怀恨在心伺机报复"),
            entry("黑风寨主", "反派", "夺宝失败则身死道消"),
            entry("李掌柜", "配角", "商路断了血本无归"),
            entry("王老汉", "关键中立", "儿子被掳，救不回就绝后")
        )
        val result = service.nextPendingNpcStakes(preview, null)
        val arr = JSONArray(result)
        assertEquals("protagonist must be excluded", 3, arr.length())
        assertTrue(
            "must carry name/role/stakes",
            arr.optJSONObject(0)!!.let { it.optString("name") == "黑风寨主" && it.optString("stakes") == "夺宝失败则身死道消" }
        )
    }

    @Test
    fun `replaces stale npc stakes with newest`() {
        val preview = previewWithMotivation(entry("新反派", "反派", "新的攻防线"))
        val result = service.nextPendingNpcStakes(
            preview, """{"step":2,"pendingNpcStakes":"[{\"name\":\"旧反派\",\"role\":\"反派\",\"stakes\":\"旧攻防线\"}]"}"""
        )
        val arr = JSONArray(result)
        assertEquals("stale line must be replaced wholesale", 1, arr.length())
        assertEquals("新反派", arr.optJSONObject(0)!!.optString("name"))
    }

    @Test
    fun `keeps previous when npc stakes all blank`() {
        // B 输出了 NPC 条目但 stakes 全空白 → 剔空后无有效条目 → 保留上轮（链不断）
        val preview = previewWithMotivation(entry("黑风寨主", "反派", ""), entry("李掌柜", "配角", ""))
        assertEquals(
            """[{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"}]""",
            service.nextPendingNpcStakes(
                preview,
                """{"pendingNpcStakes":"[{\"name\":\"黑风寨主\",\"role\":\"反派\",\"stakes\":\"夺宝失败则身死道消\"}]"}"""
            )
        )
    }

    @Test
    fun `keeps previous when characterMotivation missing or protagonist only`() {
        assertEquals(
            """[{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"}]""",
            service.nextPendingNpcStakes(
                previewWithMotivation(entry("陈让", "主角", "张三怀恨在心伺机报复")),
                """{"pendingNpcStakes":"[{\"name\":\"黑风寨主\",\"role\":\"反派\",\"stakes\":\"夺宝失败则身死道消\"}]"}"""
            )
        )
        assertEquals(
            """[{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"}]""",
            service.nextPendingNpcStakes(
                DirectorPreviewResult(plotPreviewState = """{"step":2}"""),
                """{"pendingNpcStakes":"[{\"name\":\"黑风寨主\",\"role\":\"反派\",\"stakes\":\"夺宝失败则身死道消\"}]"}"""
            )
        )
    }

    @Test
    fun `drops entries with blank name or stakes but keeps valid ones`() {
        // 混合：有效条目存在即全量替换（剔空后保留有效条目）
        val preview = previewWithMotivation(
            entry("", "反派", "无名黑手"),
            entry("李掌柜", "配角", ""),
            entry("王老汉", "关键中立", "儿子被掳，救不回就绝后")
        )
        val arr = JSONArray(service.nextPendingNpcStakes(preview, null))
        assertEquals("invalid entries must be dropped", 1, arr.length())
        assertEquals("王老汉", arr.optJSONObject(0)!!.optString("name"))
    }

    @Test
    fun `sorts villains first keeping others order`() {
        val preview = previewWithMotivation(
            entry("李掌柜", "配角", "商路断了血本无归"),
            entry("黑风寨主", "反派", "夺宝失败则身死道消"),
            entry("王老汉", "关键中立", "儿子被掳"),
            entry("血衣楼主", "反派", "杀子之仇不共戴天")
        )
        val arr = JSONArray(service.nextPendingNpcStakes(preview, null))
        assertEquals("黑风寨主", arr.optJSONObject(0)!!.optString("name"))
        assertEquals("血衣楼主", arr.optJSONObject(1)!!.optString("name"))
        assertEquals("李掌柜", arr.optJSONObject(2)!!.optString("name"))
        assertEquals("王老汉", arr.optJSONObject(3)!!.optString("name"))
    }

    @Test
    fun `caps at 8 entries keeping villains`() {
        val entries = buildList {
            add(entry("黑风寨主", "反派", "夺宝失败则身死道消"))
            repeat(9) { i -> add(entry("路人$i", "关键中立", "无关紧要的赌注$i")) }
        }
        val preview = previewWithMotificationCompat(entries)
        val arr = JSONArray(service.nextPendingNpcStakes(preview, null))
        assertEquals("must cap at 8", 8, arr.length())
        assertEquals("villain must survive trim", "黑风寨主", arr.optJSONObject(0)!!.optString("name"))
    }

    @Test
    fun `no npc stakes anywhere yields empty`() {
        assertEquals("", service.nextPendingNpcStakes(previewWithMotivation(entry("陈让", "主角", "孤注一掷")), null))
        assertEquals("", service.nextPendingNpcStakes(DirectorPreviewResult(plotPreviewState = ""), null))
    }

    @Test
    fun `keeps previous when preview blank`() {
        // B 失败轮不丢链
        assertEquals(
            """[{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"}]""",
            service.nextPendingNpcStakes(
                DirectorPreviewResult(plotPreviewState = ""),
                """{"pendingNpcStakes":"[{\"name\":\"黑风寨主\",\"role\":\"反派\",\"stakes\":\"夺宝失败则身死道消\"}]"}"""
            )
        )
    }

    @Test
    fun `tolerates invalid states`() {
        // 当前损坏 → 保留上轮
        assertEquals(
            """[{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"}]""",
            service.nextPendingNpcStakes(
                DirectorPreviewResult(plotPreviewState = "not-json"),
                """{"pendingNpcStakes":"[{\"name\":\"黑风寨主\",\"role\":\"反派\",\"stakes\":\"夺宝失败则身死道消\"}]"}"""
            )
        )
        // 上轮损坏 → 只用当前
        val preview = previewWithMotivation(entry("新反派", "反派", "新的攻防线"))
        val arr = JSONArray(service.nextPendingNpcStakes(preview, "not-json"))
        assertEquals("新反派", arr.optJSONObject(0)!!.optString("name"))
    }

    private fun entry(name: String, role: String, stakes: String): JSONObject = JSONObject().apply {
        put("name", name)
        put("role", role)
        if (stakes.isNotBlank()) put("stakes", stakes)
    }

    private fun previewWithMotivation(vararg entries: JSONObject): DirectorPreviewResult =
        previewWithMotificationCompat(entries.toList())

    private fun previewWithMotificationCompat(entries: List<JSONObject>): DirectorPreviewResult {
        val state = JSONObject().apply {
            put("step", 2)
            if (entries.isNotEmpty()) put("characterMotivation", JSONArray(entries))
        }
        return DirectorPreviewResult(plotPreviewState = state.toString())
    }

    // ==================== buildPendingNpcStakesSection ====================

    @Test
    fun `section empty when no npc stakes`() {
        assertEquals("", service.buildPendingNpcStakesSection(""))
        assertEquals("", service.buildPendingNpcStakesSection(null))
        assertEquals("", service.buildPendingNpcStakesSection("not-json"))
    }

    @Test
    fun `section renders faction criteria and entries`() {
        val list = """[{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"},{"name":"李掌柜","role":"配角","stakes":"商路断了血本无归"}]"""
        val section = service.buildPendingNpcStakesSection(list)

        assertTrue("must render header", section.contains("上章遗留角色赌注"))
        assertTrue("must render villain entry", section.contains("黑风寨主"))
        assertTrue("must render ally entry", section.contains("李掌柜"))
        assertTrue("must carry stakes text", section.contains("夺宝失败则身死道消"))
        assertTrue("must anchor mirror attack-defense", section.contains("镜像"))
        assertTrue("must mark ally weak point", section.contains("薄弱点"))
        assertTrue("must mark neutral cost", section.contains("代价"))
        assertTrue("must demand exit settlement", section.contains("交代"))
        assertTrue("must forbid silent evaporation", section.contains("无声蒸发"))
    }

    // ==================== mergeDirectorResults 持久化 pendingNpcStakes ====================

    @Test
    fun `merge persists npc stakes in main path alongside protagonist stakes`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(
            plotPreviewState = """{"step":3,"duration":1,"characterMotivation":[{"name":"陈让","role":"主角","stakes":"张三怀恨在心伺机报复"},{"name":"黑风寨主","role":"反派","stakes":"夺宝失败则身死道消"}]}"""
        )
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(outline, preview, review, null, """{"step":2,"duration":1}""")

        val state = JSONObject(merged.plotPreviewState)
        assertEquals("张三怀恨在心伺机报复", state.optString("pendingStakes"))
        val npc = JSONArray(state.optString("pendingNpcStakes"))
        assertEquals("黑风寨主", npc.optJSONObject(0)!!.optString("name"))
    }

    @Test
    fun `merge keeps previous npc stakes in fallback path when preview blank`() {
        val outline = DirectorOutlineResult(chapterTitle = "妖族夜袭")
        val preview = DirectorPreviewResult(plotPreviewState = "")
        val review = DirectorReviewResult(selfCheckJson = null, playerPlan = "")

        val merged = service.mergeDirectorResults(
            outline, preview, review, null,
            """{"step":2,"duration":1,"pendingNpcStakes":"[{\"name\":\"黑风寨主\",\"role\":\"反派\",\"stakes\":\"夺宝失败则身死道消\"}]"}"""
        )

        val state = JSONObject(merged.plotPreviewState)
        val npc = JSONArray(state.optString("pendingNpcStakes"))
        assertEquals("fallback path must carry pendingNpcStakes", "黑风寨主", npc.optJSONObject(0)!!.optString("name"))
    }
}

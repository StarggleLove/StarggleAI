package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.RoomAdventureCallService.DirectorPreviewResult
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证「结算窗口门禁」链路（两轮一结算硬下限，防悬疑片式连续慢热）：
 * 1. [RoomAdventureCallService.nextSettleGap]：B 报告未落地危机/爽点 → 计数累加，落地 → 归 0
 *    （step=4 视为已结算；step=3 须 safetyCore 含「杀/伤」级硬威胁交叉印证；
 *     step<=2 按 satisfyingType 判定，铺垫型假兑现不结算）
 *    注意：本文件 fixture 一律用 camelCase "safetyCore"——与 parseDirectorPreviewResponse
 *    re-key 后的 plotPreviewState 键名对齐（2026-09-06 实锤：生产状态是 camelCase，
 *     旧 fixture 用 snake_case 绕过了键名 bug，导致 isSettledRoundPreview 读
 *    "safety_core" 恒 null、交叉印证失效未被测试发现）
 * 2. [RoomAdventureCallService.buildDirectorSettlementGuard]：prevSettleGap>=1 时强制本章结算
 * 3. A 弧线规则/B 强制要求/终检清单/JSON 模板的静态锚点
 *
 * 背景：2026-08-31 实测两轮悬疑慢热——第一章对峙（结算）后第二章整章观察/试探/预演
 * （satisfyingType 填「智谋破局预演」绕过爽点结算，突查有惊无险不算危机结算）。
 * 2026-09-04 实测假危机轮——B 把读档/监视/口水仗自评成 step=3 蒙混「step>=3 视为已结算」
 * 豁免（安全垫全「疑/诱/窥探」软威胁），settleGap 永不累加、悬疑漂移无纠偏。
 * 用户产品定位为快节奏冒险游戏：任意两轮内必须落地一次危机或爽点。
 */
class SettlementGapGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextSettleGap ====================

    @Test
    fun `conflict and climax rounds count as settled`() {
        // step=3 无 safety_core 字段 → 威胁裸奔落地（弱肉强食默认），仍算已结算
        assertEquals(0, service.nextSettleGap(preview("""{"step":3,"satisfyingType":""}"""), """{"settleGap":2}"""))
        assertEquals(0, service.nextSettleGap(preview("""{"step":4,"satisfyingType":""}"""), """{"settleGap":2}"""))
        // step=3 + 「杀」级硬威胁 → 已结算
        assertEquals(
            0,
            service.nextSettleGap(
                preview("""{"step":3,"satisfyingType":"","safetyCore":["威胁烈度：黑风寨主对主角为「杀」（劫宝灭口），主角反制：借地形滚落悬崖（来源：场景规则）"]}"""),
                """{"settleGap":2}"""
            )
        )
    }

    @Test
    fun `fake crisis round with soft threats accumulates gap`() {
        // 2026-09-04 实测假危机轮原文：step=3 但安全垫全软威胁（疑/诱/窥探）——读档/监视/口水仗轮
        val fakeCrisis = """{"step":3,"satisfyingType":"信息获取与力量初步觉醒","safetyCore":[""" +
            """"威胁烈度：姬不渡对陈让为「疑」（暗中监视评估威胁），主角反制：不露破绽（来源：场景规则）",""" +
            """"威胁烈度：姜拂衣对陈让为「诱」（以美色与利益拉拢），主角反制：虚与委蛇（来源：用户状态）",""" +
            """"威胁烈度：暗处监视者对陈让为「窥探」（意图不明），主角反制：隐匿身形（来源：用户状态）"]}"""
        // gap 须累加（下一轮触发结算窗口门禁），不再被假 step=3 蒙混
        assertEquals(1, service.nextSettleGap(preview(fakeCrisis), null))
        assertEquals(2, service.nextSettleGap(preview(fakeCrisis), """{"settleGap":1}"""))
    }

    @Test
    fun `step three with injury-level threat counts as settled`() {
        assertEquals(
            0,
            service.nextSettleGap(
                preview("""{"step":3,"satisfyingType":"","safetyCore":["威胁烈度：追兵对主角为「伤」（箭矢穿透肩甲），主角反制：金疮药压制（来源：装备）"]}"""),
                """{"settleGap":3}"""
            )
        )
    }

    @Test
    fun `step three with empty safety core counts as settled`() {
        // 空数组 = 主角无反制资本，威胁按弱肉强食默认落地 → 危机已结算
        assertEquals(
            0,
            service.nextSettleGap(preview("""{"step":3,"satisfyingType":"","safetyCore":[]}"""), """{"settleGap":1}""")
        )
    }

    @Test
    fun `exploration round without satisfying accumulates gap`() {
        assertEquals(1, service.nextSettleGap(preview("""{"step":2,"satisfyingType":""}"""), null))
        assertEquals(2, service.nextSettleGap(preview("""{"step":2,"satisfyingType":""}"""), """{"settleGap":1}"""))
    }

    @Test
    fun `setup-flavored satisfying type does not count as settled`() {
        // 实测违规原文：第二章「智谋破局预演」——预演不等于兑现
        assertEquals(
            2,
            service.nextSettleGap(
                preview("""{"step":2,"satisfyingType":"智谋破局预演——以凡人之躯摸清脉络，掌握关键物证"}"""),
                """{"settleGap":1}"""
            )
        )
        assertEquals(
            1,
            service.nextSettleGap(
                preview("""{"step":1,"satisfyingType":"实力印证蓄势中"}"""),
                null
            )
        )
    }

    @Test
    fun `realized satisfying type on exploration round counts as settled`() {
        assertEquals(
            0,
            service.nextSettleGap(
                preview("""{"step":2,"satisfyingType":"资源到手——捡到半截精钢枪头"}"""),
                """{"settleGap":1}"""
            )
        )
    }

    @Test
    fun `blank or invalid preview resets gap like failed rounds`() {
        // B 空白/解析失败视为已结算归 0（失败轮不误累加，与 prepRound 同口径）
        assertEquals(0, service.nextSettleGap(preview(""), """{"settleGap":3}"""))
        assertEquals(0, service.nextSettleGap(preview("not-json"), """{"settleGap":3}"""))
    }

    @Test
    fun `settle gap tolerates invalid previous state`() {
        assertEquals(1, service.nextSettleGap(preview("""{"step":2,"satisfyingType":""}"""), "not-json"))
        assertEquals(1, service.nextSettleGap(preview("""{"step":2,"satisfyingType":""}"""), """{"settleGap":-5}"""))
        assertEquals(100, service.nextSettleGap(preview("""{"step":2,"satisfyingType":""}"""), """{"settleGap":999}"""))
    }

    // ==================== isSettledRoundPreview ====================

    @Test
    fun `climax round is settled regardless of satisfying type`() {
        assertTrue(service.isSettledRoundPreview(preview("""{"step":4,"satisfyingType":""}""")))
    }

    @Test
    fun `step three settled without safety core field`() {
        assertTrue(service.isSettledRoundPreview(preview("""{"step":3,"satisfyingType":""}""")))
    }

    @Test
    fun `step three with only soft threats is not settled`() {
        // 假危机轮：监视/拉拢/窥探自评 step=3 —— 交叉印证不通过
        assertFalse(
            service.isSettledRoundPreview(
                preview("""{"step":3,"satisfyingType":"信息获取","safetyCore":["威胁烈度：长老对主角为「疑」（监视），主角反制：不露破绽（来源：场景规则）"]}""")
            )
        )
    }

    @Test
    fun `step three with kill-level threat is settled`() {
        assertTrue(
            service.isSettledRoundPreview(
                preview("""{"step":3,"satisfyingType":"","safetyCore":["威胁烈度：杀手对主角为「杀」（灭口），主角反制：翻窗撤离（来源：场景规则）"]}""")
            )
        )
    }

    @Test
    fun `exploration with blank satisfying is not settled`() {
        assertFalse(service.isSettledRoundPreview(preview("""{"step":2,"satisfyingType":""}""")))
    }

    @Test
    fun `exploration with setup-flavored satisfying is not settled`() {
        assertFalse(service.isSettledRoundPreview(preview("""{"step":2,"satisfyingType":"埋下伏笔，静待时机"}""")))
        assertFalse(service.isSettledRoundPreview(preview("""{"step":2,"satisfyingType":"突破即将到来"}""")))
    }

    @Test
    fun `exploration with realized satisfying is settled`() {
        assertTrue(service.isSettledRoundPreview(preview("""{"step":2,"satisfyingType":"打脸——当众驳倒赵六"}""")))
    }

    @Test
    fun `blank preview counts as settled to avoid false escalation`() {
        assertTrue(service.isSettledRoundPreview(preview("")))
    }

    // ==================== parser 全链路回归（snake_case → camelCase） ====================

    @Test
    fun `parser full chain keeps soft-threat step3 unsettled`() {
        // 2026-09-06 实锤回归：B 原始输出用 snake_case "safety_core"（与兄弟字段一致），
        // parser re-key 成 camelCase "safetyCore" 存入 plotPreviewState；isSettledRoundPreview
        // 必须读 camelCase 才能拿到——历史 bug 读 snake_case 恒 null，假危机交叉印证全链路失效。
        val parsed = service.parseDirectorPreviewResponse(
            previewResponse("""{"step":3,"satisfyingType":"信息获取","safety_core":["威胁烈度：长老对主角为「疑」（监视），主角反制：不露破绽（来源：场景规则）"]}""")
        )

        // 假危机轮（软威胁）经真实 parser 链路后仍须判为未结算 → settleGap 累加
        assertFalse("soft-threat step3 must stay unsettled through parser", service.isSettledRoundPreview(parsed))
        assertEquals(1, service.nextSettleGap(parsed, null))
    }

    @Test
    fun `parser full chain kill-level threat counts as settled`() {
        val parsed = service.parseDirectorPreviewResponse(
            previewResponse("""{"step":3,"satisfyingType":"","safety_core":["威胁烈度：杀手对主角为「杀」（灭口），主角反制：翻窗撤离（来源：场景规则）"]}""")
        )

        assertTrue("kill-level threat = real crisis settled", service.isSettledRoundPreview(parsed))
        assertEquals(0, service.nextSettleGap(parsed, """{"settleGap":2}"""))
    }

    // ==================== buildDirectorSettlementGuard ====================

    @Test
    fun `settlement guard empty when previous round settled`() {
        assertEquals("", service.buildDirectorSettlementGuard(0))
    }

    @Test
    fun `settlement guard forces current chapter to settle`() {
        val guard = service.buildDirectorSettlementGuard(1)

        assertTrue("must render 门禁 header", guard.contains("结算窗口门禁"))
        assertTrue("must force a substantive settlement", guard.contains("必须完成一次实质结算"))
        assertTrue("must define crisis settlement with real consequences", guard.contains("事后无账」不算结算"))
        assertTrue("must define satisfying settlement as realized", guard.contains("在本轮内兑现完成"))
        assertTrue("must pin step into conflict segment or above", guard.contains("step 必须为 2、3 或 4"))
        assertTrue("must forbid setup opening", guard.contains("禁止再以纯观察/日常休整开头"))
        assertTrue("must keep satisfyingType honest", guard.contains("宁空勿假"))
    }

    @Test
    fun `settlement guard renders accumulated rounds`() {
        val guard = service.buildDirectorSettlementGuard(2)
        assertTrue("must reference accumulated setup rounds", guard.contains("已连续 2 轮"))
    }

    // ==================== 静态规则锚点 ====================

    @Test
    fun `arc direction rules carry settlement window gate`() {
        val rules = service.buildArcDirectionRules("4-6")
        assertTrue("arc layer must carry two-round settlement gate", rules.contains("结算窗口门禁（两轮一结算"))
        assertTrue("must define what counts as settlement", rules.contains("有惊无险、事后无账不算"))
        assertTrue("must forbid consecutive setup intents", rules.contains("铺垫型意图"))
        assertTrue("must state product pacing", rules.contains("快节奏冒险游戏"))
    }

    @Test
    fun `mandatory rules carry settlement definition and two-round window`() {
        val rules = service.buildGuidanceMandatoryRules()
        assertTrue("must carry settlement definition for institutional collisions", rules.contains("结算口径"))
        assertTrue("must carry two-round window", rules.contains("两轮窗口（强制）"))
        assertTrue("must forbid consecutive pure-setup rounds", rules.contains("纯铺垫轮（只观察/试探/发现线索/蓄势）不得连续"))
    }

    @Test
    fun `final checklist carries settlement compliance`() {
        val checklist = service.buildDirectorFinalChecklist()
        assertTrue("checklist must carry settlement compliance", checklist.contains("14. **结算合规**"))
        assertTrue("checklist must reference settlement guard", checklist.contains("结算窗口门禁"))
    }

    @Test
    fun `preview json template keeps satisfyingType honest`() {
        val template = service.buildDirectorPreviewJsonTemplate()
        assertTrue("satisfyingType must require realized events", template.contains("本轮内兑现完成"))
        assertTrue("satisfyingType must reject setup flavor", template.contains("宁空勿假"))
    }

    private fun preview(state: String): DirectorPreviewResult = DirectorPreviewResult(plotPreviewState = state)

    /** 导演 B 剧情指导 LLM 输出层响应（plot_preview 嵌套对象），供 parser 全链路回归用 */
    private fun previewResponse(plotPreviewJson: String): org.json.JSONObject {
        val content = org.json.JSONObject().put("plot_preview", org.json.JSONObject(plotPreviewJson))
        return org.json.JSONObject().apply {
            put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", org.json.JSONObject().put("content", content.toString()))))
        }
    }
}

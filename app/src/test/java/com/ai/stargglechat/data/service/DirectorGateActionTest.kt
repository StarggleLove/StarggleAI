package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 0.5 导演B硬门禁裁决测试（2026-09-09 门禁收紧）。
 *
 * 背景：旧门禁整体包在 backgroundJobFutures[key]?.let {} 内，导演B失败「拦截一次后自清」，
 * 下次触发无条目 → 门禁整体跳过 → 主LLM拿 DB 陈旧/合成预告裸跑。收紧后门禁以 armed 持久
 * 武装标记为前提，无新鲜B（B无内容/链死亡/上一轮isError未启动链）一律同步重跑A+B，
 * 拿不到剧情建议绝不执行主LLM（用户裁决）。
 *
 * 判定优先级：debug旁路 > 武装 > B状态 > 在跑链。
 */
class DirectorGateActionTest {

    @Test
    fun `debug旁路优先于一切状态`() {
        assertEquals(
            "armed+B已交付 仍豁免（调试工具语义：单独观察主LLM）",
            DirectorGateAction.PASS_DEBUG_BYPASS,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = true, prevJobActive = false, debugBypass = true
            )
        )
        assertEquals(
            "armed+B失败 仍豁免",
            DirectorGateAction.PASS_DEBUG_BYPASS,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = false, prevJobActive = false, debugBypass = true
            )
        )
    }

    @Test
    fun `未武装一律放行不重跑`() {
        for (bDelivered in listOf(true, false, null)) {
            assertEquals(
                "未武装（真首轮/上一轮debug轮/冷启动）→ 放行，首轮由 Phase 3.5c 供料 (bDelivered=$bDelivered)",
                DirectorGateAction.PASS_UNARMED,
                AdventureAgentService.Companion.resolveDirectorGateAction(
                    armed = false, bDelivered = bDelivered, prevJobActive = false, debugBypass = false
                )
            )
        }
    }

    @Test
    fun `armed且B已交付则放行并消费`() {
        assertEquals(
            "唯一「有新鲜B」放行（B 已随 6.5-merge 落库）",
            DirectorGateAction.PASS_FRESH_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = true, prevJobActive = false, debugBypass = false
            )
        )
        assertEquals(
            "状态先于在跑链判定：B 已交付即放行（Job 收尾竞态不拦截）",
            DirectorGateAction.PASS_FRESH_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = true, prevJobActive = true, debugBypass = false
            )
        )
    }

    @Test
    fun `armed且B执行但无内容则重跑`() {
        assertEquals(
            "FAILED（B 失败/整链降级/合并写跳过）→ 同步重跑A+B，不再自清放行",
            DirectorGateAction.RETRY_A_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = false, prevJobActive = false, debugBypass = false
            )
        )
        assertEquals(
            "FAILED 优先于在跑链判定（状态已落定即事实）",
            DirectorGateAction.RETRY_A_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = false, prevJobActive = true, debugBypass = false
            )
        )
    }

    @Test
    fun `armed且B未返回且链在跑则拦截自愈`() {
        assertEquals(
            "join 超时 B 未落状态、链仍在跑 → BLOCK 保留状态（B 稍后落地下次重试自愈；不重跑防双写竞态）",
            DirectorGateAction.BLOCK_B_IN_FLIGHT,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = true, debugBypass = false
            )
        )
    }

    @Test
    fun `armed且链死亡或未启动则重跑`() {
        assertEquals(
            "链异常死亡（外层 catch 吞掉，状态未落定）→ 同步重跑A+B",
            DirectorGateAction.RETRY_A_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false, debugBypass = false
            )
        )
        assertEquals(
            "上一轮 isError（内容过滤/主LLM失败）后台链未启动（无 Job 条目）→ 一并强制重跑（用户裁决）",
            DirectorGateAction.RETRY_A_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false, debugBypass = false
            )
        )
    }

    // ===== preTurnOnly（关模式：后台链不产B，2026-09-10 导演链前置迁移）=====

    @Test
    fun `关模式武装轮一律重跑无视B状态`() {
        for (bDelivered in listOf(true, false, null)) {
            assertEquals(
                "后台链不再产B，OK/FAILED/PENDING 均不可作为放行依据 (bDelivered=$bDelivered)",
                DirectorGateAction.RETRY_A_B,
                AdventureAgentService.Companion.resolveDirectorGateAction(
                    armed = true, bDelivered = bDelivered, prevJobActive = false,
                    debugBypass = false, preTurnOnly = true
                )
            )
        }
    }

    @Test
    fun `关模式在跑链仍拦截防脏读双跑`() {
        assertEquals(
            "join 100s 超时旧后台链仍 active：6.5-merge 未落库时重跑会脏读旧锚点+双耗 LLM → BLOCK 保留",
            DirectorGateAction.BLOCK_B_IN_FLIGHT,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = true,
                debugBypass = false, preTurnOnly = true
            )
        )
    }

    @Test
    fun `关模式debug旁路仍最优先`() {
        assertEquals(
            "调试语义先于 preTurnOnly：无前置A+B、后台链跳过、不武装",
            DirectorGateAction.PASS_DEBUG_BYPASS,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false,
                debugBypass = true, preTurnOnly = true
            )
        )
    }

    @Test
    fun `关模式未武装轮仍放行走4q兜底`() {
        assertEquals(
            "未武装（冷启动/debug前轮）→ PASS_UNARMED，由 shouldRetryUnarmedMissingAnchor(preTurnOnly) 接管重跑",
            DirectorGateAction.PASS_UNARMED,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = false, bDelivered = true, prevJobActive = false,
                debugBypass = false, preTurnOnly = true
            )
        )
    }

    @Test
    fun `开模式默认参数判定序与旧版一致`() {
        assertEquals(
            "preTurnOnly 默认 false：armed+OK+链在跑仍 PASS_FRESH_B（状态先于在跑链）",
            DirectorGateAction.PASS_FRESH_B,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = true, prevJobActive = true, debugBypass = false
            )
        )
        assertEquals(
            "preTurnOnly 默认 false：armed+null+链在跑仍 BLOCK（旧版自愈语义）",
            DirectorGateAction.BLOCK_B_IN_FLIGHT,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = true, debugBypass = false
            )
        )
    }

    // ===== reuseAnchor（重回复用，2026-09-11）=====

    @Test
    fun `重回复用优先于武装与B状态`() {
        for (armed in listOf(true, false)) {
            for (bDelivered in listOf(true, false, null)) {
                assertEquals(
                    "锚点已在手 → 直接复用，不看 armed/B状态/在跑链 " +
                            "(armed=$armed, bDelivered=$bDelivered)",
                    DirectorGateAction.PASS_REUSE_ANCHOR,
                    AdventureAgentService.Companion.resolveDirectorGateAction(
                        armed = armed, bDelivered = bDelivered, prevJobActive = true,
                        debugBypass = false, reuseAnchor = true
                    )
                )
            }
        }
    }

    @Test
    fun `重回复用先于关模式前置重跑`() {
        assertEquals(
            "关模式下 armed 会无条件判 RETRY_A_B——复用必须插在它之前，" +
                    "否则重回仍会重跑 A+B，省不下成本",
            DirectorGateAction.PASS_REUSE_ANCHOR,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false,
                debugBypass = false, preTurnOnly = true, reuseAnchor = true
            )
        )
    }

    @Test
    fun `debug旁路优先于重回复用`() {
        assertEquals(
            "调试语义先于复用：debug 轮不短路、不读锚点，状态机与旧版完全一致",
            DirectorGateAction.PASS_DEBUG_BYPASS,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = true, prevJobActive = false,
                debugBypass = true, reuseAnchor = true
            )
        )
    }

    @Test
    fun `reuseAnchor缺省时判定序与旧版逐字一致`() {
        val combos: List<Triple<Boolean, Boolean?, Boolean>> = listOf(
            Triple(true, true, false),
            Triple(true, false, false),
            Triple(true, null, false),
            Triple(true, null, true),
            Triple(false, true, false),
            Triple(false, null, true)
        )
        for ((armed, bDelivered, prevJobActive) in combos) {
            for (preTurnOnly in listOf(true, false)) {
                assertEquals(
                    "reuseAnchor 缺省与显式 false 同值 (armed=$armed, b=$bDelivered, " +
                            "job=$prevJobActive, preTurnOnly=$preTurnOnly)",
                    AdventureAgentService.Companion.resolveDirectorGateAction(
                        armed = armed, bDelivered = bDelivered, prevJobActive = prevJobActive,
                        debugBypass = false, preTurnOnly = preTurnOnly, reuseAnchor = false
                    ),
                    AdventureAgentService.Companion.resolveDirectorGateAction(
                        armed = armed, bDelivered = bDelivered, prevJobActive = prevJobActive,
                        debugBypass = false, preTurnOnly = preTurnOnly
                    )
                )
            }
        }
    }

    // ===== stopReuse（终止复用，2026-09-12：用户主动终止后再次请求复用未消费指导）=====

    @Test
    fun `终止复用优先于武装与B状态`() {
        for (armed in listOf(true, false)) {
            for (bDelivered in listOf(true, false, null)) {
                assertEquals(
                    "DB 锚点已在手（上一轮终止时 4r 已落库未消费）→ 直接复用，" +
                            "不看 armed/B状态/在跑链 (armed=$armed, bDelivered=$bDelivered)",
                    DirectorGateAction.PASS_REUSE_STOP,
                    AdventureAgentService.Companion.resolveDirectorGateAction(
                        armed = armed, bDelivered = bDelivered, prevJobActive = true,
                        debugBypass = false, stopReuse = true
                    )
                )
            }
        }
    }

    @Test
    fun `终止复用先于关模式前置重跑`() {
        assertEquals(
            "关模式 armed 无条件 RETRY_A_B——终止复用必须插在它之前，" +
                    "否则终止后重发仍会重跑 A+B，省不下成本",
            DirectorGateAction.PASS_REUSE_STOP,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false,
                debugBypass = false, preTurnOnly = true, stopReuse = true
            )
        )
    }

    @Test
    fun `debug旁路与重回复用优先于终止复用`() {
        assertEquals(
            "调试语义最优先：debug 轮不短路复用，状态机与旧版一致",
            DirectorGateAction.PASS_DEBUG_BYPASS,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false,
                debugBypass = true, stopReuse = true
            )
        )
        assertEquals(
            "重回与终止标记实际互斥（重回先清标记），排序仅防御性：锚点已在手的优先",
            DirectorGateAction.PASS_REUSE_ANCHOR,
            AdventureAgentService.Companion.resolveDirectorGateAction(
                armed = true, bDelivered = null, prevJobActive = false,
                debugBypass = false, reuseAnchor = true, stopReuse = true
            )
        )
    }

    @Test
    fun `stopReuse缺省时判定序与旧版逐字一致`() {
        val combos: List<Triple<Boolean, Boolean?, Boolean>> = listOf(
            Triple(true, true, false),
            Triple(true, null, true),
            Triple(false, null, false)
        )
        for ((armed, bDelivered, prevJobActive) in combos) {
            for (preTurnOnly in listOf(true, false)) {
                assertEquals(
                    "stopReuse 缺省与显式 false 同值 (armed=$armed, b=$bDelivered, " +
                            "job=$prevJobActive, preTurnOnly=$preTurnOnly)",
                    AdventureAgentService.Companion.resolveDirectorGateAction(
                        armed = armed, bDelivered = bDelivered, prevJobActive = prevJobActive,
                        debugBypass = false, preTurnOnly = preTurnOnly, stopReuse = false
                    ),
                    AdventureAgentService.Companion.resolveDirectorGateAction(
                        armed = armed, bDelivered = bDelivered, prevJobActive = prevJobActive,
                        debugBypass = false, preTurnOnly = preTurnOnly
                    )
                )
            }
        }
    }

    // ===== shouldReuseAfterStop（终止复用三条件判定，2026-09-12）=====

    @Test
    fun `终止复用三条件齐备才生效`() {
        assertEquals(
            "标记+开关+锚点齐备 → 复用（跳过 A+B 重跑）",
            true,
            AdventureAgentService.Companion.shouldReuseAfterStop(
                markerPresent = true, switchEnabled = true, anchorPresent = true
            )
        )
        val label = mapOf(
            "标记缺失（非终止后首轮）" to listOf(false, true, true),
            "开关关（回滚：终止后照常重跑AB）" to listOf(true, false, true),
            "锚点为空（该轮 4r 失败未落库）" to listOf(true, true, false)
        )
        for ((name, args) in label) {
            assertEquals(
                "任一条件缺失 → 落回常规重跑通路：$name",
                false,
                AdventureAgentService.Companion.shouldReuseAfterStop(
                    markerPresent = args[0], switchEnabled = args[1], anchorPresent = args[2]
                )
            )
        }
    }
}

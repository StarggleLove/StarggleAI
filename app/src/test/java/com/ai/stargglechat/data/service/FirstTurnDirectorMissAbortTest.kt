package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首轮/未武装轮硬锚定测试（2026-09-10 用户裁决）。
 *
 * 背景：实测服务端未配异步模型（503）时，首轮前置导演链 A+B 失败 → 旧逻辑「降级全量
 * 设定注入」主LLM裸跑；进程重启 armed 丢失 + DB 无锚点时同样裸跑。收紧后与 Phase 0.5
 * 硬门禁同一口径：拿不到剧情建议绝不执行主LLM——首轮无产出终止报错，未武装轮无 DB
 * 锚点交 Phase 4r 重跑（失败同样报错）。
 */
class FirstTurnDirectorMissAbortTest {

    // ===== shouldAbortOnFirstTurnDirectorMiss：首轮前置链无产出终止判定 =====

    @Test
    fun `前置链已启动且无产出即终止`() {
        assertTrue(
            "A/B 调用失败（如服务端未配异步模型 503）产出空串 → 终止本轮",
            AdventureAgentService.Companion.shouldAbortOnFirstTurnDirectorMiss(
                directorChainStarted = true, previewPresent = false,
                contentFiltered = false, debugBypass = false
            )
        )
    }

    @Test
    fun `前置链有产出则放行`() {
        assertFalse(
            "3.5c 正常产出 → 注入本轮，不终止",
            AdventureAgentService.Companion.shouldAbortOnFirstTurnDirectorMiss(
                directorChainStarted = true, previewPresent = true,
                contentFiltered = false, debugBypass = false
            )
        )
    }

    @Test
    fun `链未启动不终止`() {
        assertFalse(
            "FULL_REUSE（DB 开场白记录已有预告锚点）或无开场白房间：链未启动，不在管辖内",
            AdventureAgentService.Companion.shouldAbortOnFirstTurnDirectorMiss(
                directorChainStarted = false, previewPresent = false,
                contentFiltered = false, debugBypass = false
            )
        )
    }

    @Test
    fun `内容过滤不走本终止`() {
        assertFalse(
            "firstTurnFiltered 走 Phase 5 前落过滤文案机制（含 isError 记录落库），不重复终止",
            AdventureAgentService.Companion.shouldAbortOnFirstTurnDirectorMiss(
                directorChainStarted = true, previewPresent = false,
                contentFiltered = true, debugBypass = false
            )
        )
    }

    @Test
    fun `debug旁路维持旧降级放行`() {
        assertFalse(
            "调试语义：异步基建故障不阻塞调试（否则服务端未配异步模型时无法调试）",
            AdventureAgentService.Companion.shouldAbortOnFirstTurnDirectorMiss(
                directorChainStarted = true, previewPresent = false,
                contentFiltered = false, debugBypass = true
            )
        )
    }

    // ===== shouldRetryUnarmedMissingAnchor：未武装轮 DB 锚点兜底判定 =====

    @Test
    fun `未武装且非首轮且无DB锚点则交4r重跑`() {
        assertTrue(
            "进程重启 armed 丢失 + 最新成功 AI 记录无 plot_preview_state → Phase 4r 重跑",
            AdventureAgentService.Companion.shouldRetryUnarmedMissingAnchor(
                gateAction = DirectorGateAction.PASS_UNARMED,
                isFirstTurn = false, storedPreviewPresent = false
            )
        )
    }

    @Test
    fun `未武装但有DB锚点则放行`() {
        assertFalse(
            "最新成功 AI 记录有预告（健康故事冷启动）→ 锚定 DB 锚点放行",
            AdventureAgentService.Companion.shouldRetryUnarmedMissingAnchor(
                gateAction = DirectorGateAction.PASS_UNARMED,
                isFirstTurn = false, storedPreviewPresent = true
            )
        )
    }

    @Test
    fun `首轮不适用DB锚点兜底`() {
        assertFalse(
            "首轮锚点由 3.5 前置链供给并独立裁决（shouldAbortOnFirstTurnDirectorMiss），双轨会重复重跑",
            AdventureAgentService.Companion.shouldRetryUnarmedMissingAnchor(
                gateAction = DirectorGateAction.PASS_UNARMED,
                isFirstTurn = true, storedPreviewPresent = false
            )
        )
    }

    @Test
    fun `非未武装动作不触发兜底`() {
        for (action in listOf(
            DirectorGateAction.PASS_DEBUG_BYPASS,
            DirectorGateAction.PASS_FRESH_B,
            DirectorGateAction.RETRY_A_B,
            DirectorGateAction.BLOCK_B_IN_FLIGHT
        )) {
            assertFalse(
                "debug 旁路/B 已交付/已判重跑/在跑拦截均有各自通路，不重复触发 (action=$action)",
                AdventureAgentService.Companion.shouldRetryUnarmedMissingAnchor(
                    gateAction = action,
                    isFirstTurn = false, storedPreviewPresent = false
                )
            )
        }
    }

    // ===== resolveRetryBaseAiReply：4r 重跑基准正文判定（开场白回退） =====

    @Test
    fun `最新AI正文优先于开场白`() {
        assertEquals(
            "有 AI 正文时重跑锚定最新正文，不回退开场白（中途撤回开场白语义不变）",
            "最新章节正文",
            AdventureAgentService.Companion.resolveRetryBaseAiReply(
                latestReplyText = "最新章节正文", openingLine = "开场白"
            )
        )
    }

    @Test
    fun `AI正文缺失回退开场白`() {
        assertEquals(
            "recentHistory 无 AI 正文（开场白被剔除/正文已撤回）→ 开场白=round 0 AI 回复作重跑输入",
            "开场白",
            AdventureAgentService.Companion.resolveRetryBaseAiReply(
                latestReplyText = null, openingLine = "开场白"
            )
        )
        assertEquals(
            "空白串正文视为缺失，同样回退",
            "开场白",
            AdventureAgentService.Companion.resolveRetryBaseAiReply(
                latestReplyText = "   ", openingLine = "开场白"
            )
        )
    }

    @Test
    fun `两者皆无返回null按重跑失败终止`() {
        assertNull(
            "无 AI 正文且无开场白（异常态）→ null，调用方终止本轮绝不裸跑主LLM",
            AdventureAgentService.Companion.resolveRetryBaseAiReply(
                latestReplyText = null, openingLine = null
            )
        )
        assertNull(
            "空白开场白同样视为缺失",
            AdventureAgentService.Companion.resolveRetryBaseAiReply(
                latestReplyText = null, openingLine = "  "
            )
        )
    }

    // ===== shouldRetryUnarmedMissingAnchor 的 preTurnOnly 关模式分支 =====

    @Test
    fun `关模式未武装轮有锚点也重跑`() {
        assertTrue(
            "后台链不产B，DB 锚点必是上轮 preTurn 产物被消费后的陈旧态 → 未武装轮一律重跑",
            AdventureAgentService.Companion.shouldRetryUnarmedMissingAnchor(
                gateAction = DirectorGateAction.PASS_UNARMED,
                isFirstTurn = false, storedPreviewPresent = true, preTurnOnly = true
            )
        )
    }

    @Test
    fun `开模式有锚点不重跑口径不变`() {
        assertFalse(
            "preTurnOnly 默认 false：armed 丢失+有 DB 锚点 → 锚定 DB 锚点放行（旧行为）",
            AdventureAgentService.Companion.shouldRetryUnarmedMissingAnchor(
                gateAction = DirectorGateAction.PASS_UNARMED,
                isFirstTurn = false, storedPreviewPresent = true
            )
        )
    }
}

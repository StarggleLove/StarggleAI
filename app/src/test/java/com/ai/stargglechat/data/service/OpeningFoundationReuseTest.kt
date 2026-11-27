package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Phase 3.5 开场白前置产物复用闸档位判定测试（2026-09-09 撤回/重回保留世界地基）。
 *
 * 背景：首轮前置产物落库有先后序——主角快照（3.5b 写开场白记录 player_snapshot）先于
 * 导演B产物（3.5d 写同一记录 plot_preview_state）。撤回/重回首条回复时按档位复用，
 * 不重跑 3.5（防 LLM 非确定性重骰实力/金手指/导演B方向，与既有大纲错位）。
 */
class OpeningFoundationReuseTest {

    @Test
    fun `stored preview implies full reuse`() {
        assertEquals(
            "导演B在库即地基全在（快照先于 B 落库）→ 整段跳过零 LLM 调用",
            OpeningFoundationReuse.FULL_REUSE,
            AdventureAgentService.Companion.resolveOpeningFoundationReuse(hasStoredSnapshot = true, hasStoredPreview = true)
        )
        assertEquals(
            "仅 B 在、快照缺失（极端：快照落库失败但 B 成功）→ 仍按 FULL_REUSE（B 当时输入即无快照，口径一致）",
            OpeningFoundationReuse.FULL_REUSE,
            AdventureAgentService.Companion.resolveOpeningFoundationReuse(hasStoredSnapshot = false, hasStoredPreview = true)
        )
    }

    @Test
    fun `stored snapshot without preview means director only`() {
        assertEquals(
            "上次 3.5c 失败/中断（快照已落、B 未落）→ 只补跑前置导演B，不重骰快照",
            OpeningFoundationReuse.DIRECTOR_ONLY,
            AdventureAgentService.Companion.resolveOpeningFoundationReuse(hasStoredSnapshot = true, hasStoredPreview = false)
        )
    }

    @Test
    fun `no stored artifacts means full rerun`() {
        assertEquals(
            "全新首轮（或开场白记录不存在/为空）→ 照常 3.5a→b→c→d",
            OpeningFoundationReuse.FULL_RERUN,
            AdventureAgentService.Companion.resolveOpeningFoundationReuse(hasStoredSnapshot = false, hasStoredPreview = false)
        )
    }
}

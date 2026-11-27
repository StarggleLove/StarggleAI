package com.ai.stargglechat.data.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 重回复用判定测试（2026-09-11）。
 *
 * 开关 [com.ai.stargglechat.data.util.SwitchUtils.REVISIT_OR_STOP_REUSE_DIRECTOR_PREVIEW] 是 `const val`
 * （编译期内联，mockk/反射都翻不动），因此口径一律作为纯函数入参、两态各跑一遍——
 * 沿用 [DirectorGateActionTest] 的既有做法。
 */
class RevisitAnchorReuseTest {

    @Test
    fun `开关开且锚点非空才复用`() {
        assertTrue(
            "重回传入的被删记录指导非空 + 开关开 → 复用（跳过 A+B 重跑）",
            AdventureAgentService.Companion.shouldReuseRevisitAnchor(
                anchorPreview = """{"step":2,"chapterName":"坦白或诱惑"}""",
                switchEnabled = true
            )
        )
    }

    @Test
    fun `开关关时任何锚点都不复用`() {
        assertFalse(
            "开关关=回滚：即使 ViewModel 把锚点传了过来也一律忽略，重跑 A+B",
            AdventureAgentService.Companion.shouldReuseRevisitAnchor(
                anchorPreview = """{"step":2,"chapterName":"坦白或诱惑"}""",
                switchEnabled = false
            )
        )
        assertFalse(
            "开关关 + 非重回（未传锚点）",
            AdventureAgentService.Companion.shouldReuseRevisitAnchor(null, switchEnabled = false)
        )
    }

    @Test
    fun `锚点缺失或空白时回退重跑通路`() {
        assertFalse(
            "非重回（未传锚点）→ 走现有 Phase 4r",
            AdventureAgentService.Companion.shouldReuseRevisitAnchor(null, switchEnabled = true)
        )
        assertFalse(
            "被删记录无 plot_preview_state（后台链被掐断等）→ 软兜底重跑，不报错",
            AdventureAgentService.Companion.shouldReuseRevisitAnchor("", switchEnabled = true)
        )
        assertFalse(
            "纯空白同样按缺失处理",
            AdventureAgentService.Companion.shouldReuseRevisitAnchor("   ", switchEnabled = true)
        )
    }
}

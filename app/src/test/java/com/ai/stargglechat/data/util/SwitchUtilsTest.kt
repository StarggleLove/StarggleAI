package com.ai.stargglechat.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SwitchUtils 死常量开关取值口径测试（"0"=开 / "1"=关，全库 String 口径）。
 */
class SwitchUtilsTest {

    @Test
    fun `导演后台链开关默认关模式`() {
        assertEquals(
            "默认 \"1\"=关：主LLM结束后不调用导演A+B，剧情建议每轮回复前同步执行",
            "1",
            SwitchUtils.DIRECTOR_ASYNC_AFTER_MAIN_LLM
        )
        assertFalse(SwitchUtils.directorAsyncAfterMainEnabled)
    }

    @Test
    fun `取值口径零为开一为关`() {
        assertTrue(
            "\"0\"=开：后台预取现状模式",
            "0" == "0" && SwitchUtils.DIRECTOR_ASYNC_AFTER_MAIN_LLM.let { it == "0" || it == "1" }
        )
        // 口径固化：helper 与常量严格联动（"0"→true / 其他→false）
        org.junit.Assert.assertEquals(
            SwitchUtils.DIRECTOR_ASYNC_AFTER_MAIN_LLM == "0",
            SwitchUtils.directorAsyncAfterMainEnabled
        )
    }

    @Test
    fun `重回终止复用开关默认开`() {
        assertEquals(
            "默认 \"0\"=开：重回复用被删记录的剧情指导；终止后再次请求复用上一轮未消费指导，均不重跑导演A+B",
            "0",
            SwitchUtils.REVISIT_OR_STOP_REUSE_DIRECTOR_PREVIEW
        )
        assertTrue(SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled)
    }

    @Test
    fun `重回终止复用开关口径零为一为关`() {
        assertEquals(
            SwitchUtils.REVISIT_OR_STOP_REUSE_DIRECTOR_PREVIEW == "0",
            SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled
        )
    }
}

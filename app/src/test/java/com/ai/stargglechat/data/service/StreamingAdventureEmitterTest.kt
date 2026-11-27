package com.ai.stargglechat.data.service

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 验证 [STATE] 注意力锚在流式剥离中的完整性：
 * - 严格管道格式 [STATE:action|target] 正常剥离（回归保护）
 * - 流中断时 flush 残留的部分标记（[STATE / [STATE:ok）不得以裸 STATE 泄漏到正文
 * - STATE_MARKER_PATTERN 未命中的宽松格式（裸 [STATE]、逗号格式 [STATE:group_check,自洽:...]、
 *   空格格式 [STATE:ok 说明]）不得泄漏
 */
class StreamingAdventureEmitterTest {

    // 说明：AppLogger 内部使用 android.util.Log。JVM 单测通过
    // testOptions.unitTests.isReturnDefaultValues = true 让 Log 返回默认值而非抛异常，
    // 因此无需 mock，emitter 真实日志路径可直接运行。

    /** 逐 chunk feed 后 flush，返回 (flush 完整文本, 已 emit 文本拼接) */
    private suspend fun feedAndFlush(roleName: String = "旁白", vararg chunks: String): Pair<String, String> {
        val emitter = StreamingAdventureEmitter(roleName)
        val emitted = StringBuilder()
        chunks.forEach { chunk ->
            emitter.feed(chunk) { emitted.append(it) }
        }
        val result = emitter.flush { emitted.append(it) }
        return result to emitted.toString()
    }

    private suspend fun assertNoStateLeak(chunks: Array<out String>, expected: String, roleName: String = "旁白") {
        val (result, emitted) = feedAndFlush(roleName, *chunks)
        assertFalse("flush 结果不应包含裸 STATE: '$result'", result.contains("STATE"))
        assertFalse("emit 文本不应包含裸 STATE: '$emitted'", emitted.contains("STATE"))
        assertEquals("flush 完整文本", expected, result)
        assertEquals("emit 文本", expected, emitted)
    }

    // ==================== 回归保护：严格管道格式 ====================

    @Test
    fun `strict pipe-format marker is stripped`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE:ok]"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `strict pipe-format change marker is stripped`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE:add_item|铁剑]"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `consecutive strict markers both stripped`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE:ok][STATE:role_check]"),
            "他推开石门，走进密室。"
        )
    }

    // ==================== flush 残留部分标记（用户报告场景） ====================

    @Test
    fun `partial STATE prefix at stream end does not leak`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `partial STATE colon prefix at stream end does not leak`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE:ok"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `Chinese bracket partial marker at stream end does not leak`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。【STATE:group_check"),
            "他推开石门，走进密室。"
        )
    }

    // ==================== 宽松格式（STATE_MARKER_PATTERN 未命中） ====================

    @Test
    fun `bare STATE marker without colon is stripped`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE]"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `comma-format self-check marker is stripped`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE:group_check,自洽原因:主角正在密室独自研究，无群像对白叙述条件]"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `space-format marker is stripped`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。[STATE:ok 说明]"),
            "他推开石门，走进密室。"
        )
    }

    @Test
    fun `split comma-format marker across chunks is stripped`() = runTest {
        assertNoStateLeak(
            arrayOf(
                "他推开石门，走进密室。[STATE:group",
                "check,自洽原因:主角正在密室独自研究]"
            ),
            "他推开石门，走进密室。"
        )
    }

    // ==================== 正常正文不受影响 ====================

    @Test
    fun `normal narration without markers is unchanged`() = runTest {
        assertNoStateLeak(
            arrayOf("他推开石门，走进密室。火把照亮了墙上的壁画。"),
            "他推开石门，走进密室。火把照亮了墙上的壁画。"
        )
    }
}

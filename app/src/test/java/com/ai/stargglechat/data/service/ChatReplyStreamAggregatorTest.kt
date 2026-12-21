package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * ChatReplyStreamAggregator 单测：覆盖流式增量、整包单 chunk（isStream=false 路径）、
 * 纯文本兜底、截断 JSON、空输出等分支。
 *
 * 注：错误 chunk（"错误:"/"SystemError," 前缀）由 ChatStreamService 的 collect
 * 先抛异常，不会进入聚合器，此处不覆盖。
 */
class ChatReplyStreamAggregatorTest {

    private companion object {
        val FULL_JSON =
            "{\"char_core_check\":\"心\",\"check_scene\":\"景\",\"role_basic_msg\":\"衣\",\"main_content\":\"正文内容\",\"summary_content\":\"关键摘要\"}"

        const val BODY = "正文内容"
        const val SUMMARY = "关键摘要"
        const val CHUNK_SIZE = 21
    }

    @Test
    fun `streamed chunks yield deltas then finish`() {
        val agg = ChatReplyStreamAggregator()
        val acc = StringBuilder()
        var idx = 0
        while (idx < FULL_JSON.length) {
            val end = minOf(FULL_JSON.length, idx + CHUNK_SIZE)
            agg.feed(FULL_JSON.substring(idx, end))?.let { acc.append(it) }
            idx = end
        }
        assertNull("流式过就不再整包补发", agg.flushTail())

        val reply = agg.finish()
        assertEquals(BODY, acc.toString())
        assertEquals(BODY, reply.fullContent)
        assertEquals(SUMMARY, reply.summaryContent)
        assertNull(reply.fallbackText)
    }

    @Test
    fun `single whole package chunk streams once`() {
        // isStream=false / 网关降级：整包单 chunk，行为与旧路径等价
        val agg = ChatReplyStreamAggregator()
        assertEquals(BODY, agg.feed(FULL_JSON))

        val reply = agg.finish()
        assertEquals(BODY, reply.fullContent)
        assertEquals(SUMMARY, reply.summaryContent)
        assertNull(reply.fallbackText)
    }

    @Test
    fun `plain text falls back to whole package`() {
        val agg = ChatReplyStreamAggregator()
        assertNull(agg.feed("今晚"))
        assertNull(agg.feed("月色很好"))
        assertNull(agg.flushTail())

        val reply = agg.finish()
        assertEquals("今晚月色很好", reply.fullContent)
        assertEquals("", reply.summaryContent)
        assertEquals("今晚月色很好", reply.fallbackText)
    }

    @Test
    fun `truncated json keeps partial body without summary`() {
        val agg = ChatReplyStreamAggregator()
        assertEquals("说到一半", agg.feed("{\"main_content\":\"说到一半"))

        val reply = agg.finish()
        assertEquals("说到一半", reply.fullContent)
        assertEquals("", reply.summaryContent)
        assertNull(reply.fallbackText)
    }

    @Test
    fun `garbage json without main content falls back to raw`() {
        // 与旧路径 parseReplyChunk 的兜底一致：完整 JSON 缺 main_content 时原文当正文
        // （ChatReplyChunkParseTest#json without main content falls back to raw 锁定同款行为）
        val raw = "{\"summary_content\":\"只有摘要\"}"
        val agg = ChatReplyStreamAggregator()
        assertNull(agg.feed(raw))

        val reply = agg.finish()
        assertEquals(raw, reply.fullContent)
        assertEquals(raw, reply.fallbackText)
    }

    @Test
    fun `no input reports blank`() {
        val agg = ChatReplyStreamAggregator()
        assertNull(agg.flushTail())

        val reply = agg.finish()
        assertEquals("", reply.fullContent)
        assertEquals("", reply.summaryContent)
        assertNull(reply.fallbackText)
    }

    @Test
    fun `finish result fields are consistent for fallback`() {
        // fallbackText 非 null 时必须与 fullContent 一致，调用方整段 emit 一次后不会双份
        val agg = ChatReplyStreamAggregator()
        assertNull(agg.feed("纯文本回复"))
        val reply = agg.finish()
        assertNotNull(reply.fallbackText)
        assertEquals(reply.fullContent, reply.fallbackText)
    }
}

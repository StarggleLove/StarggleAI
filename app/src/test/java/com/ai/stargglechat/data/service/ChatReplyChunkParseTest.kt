package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatReplyChunkParseTest {

    @Test
    fun `json reply extracts main and summary`() {
        val parsed = ChatStreamService.parseReplyChunk(
            """{"main_content":"你好呀","summary_content":"角色打了声招呼"}"""
        )

        assertEquals("你好呀", parsed.mainContent)
        assertEquals("角色打了声招呼", parsed.summaryContent)
    }

    @Test
    fun `fenced json reply still extracts`() {
        val parsed = ChatStreamService.parseReplyChunk(
            "```json\n{\"main_content\":\"正文\",\"summary_content\":\"摘要\"}\n```"
        )

        assertEquals("正文", parsed.mainContent)
        assertEquals("摘要", parsed.summaryContent)
    }

    @Test
    fun `plain text falls back to raw content`() {
        val parsed = ChatStreamService.parseReplyChunk("  今晚月色很好  ")

        assertEquals("今晚月色很好", parsed.mainContent)
        assertEquals("", parsed.summaryContent)
    }

    @Test
    fun `partial json does not throw`() {
        val parsed = ChatStreamService.parseReplyChunk("""{"main_content":"说到一半""")

        assertTrue(parsed.mainContent.isNotBlank())
    }

    @Test
    fun `json without main content falls back to raw`() {
        val raw = """{"summary_content":"只有摘要"}"""
        val parsed = ChatStreamService.parseReplyChunk(raw)

        assertEquals(raw, parsed.mainContent)
        assertEquals("", parsed.summaryContent)
    }

    @Test
    fun `dealOutMsg keeps line breaks`() {
        val out = ChatStreamService.dealOutMsg("第一段\n\n第二段", "小明")

        assertTrue("多段回复不应被折成一行", out.contains("\n"))
    }
}

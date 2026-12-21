package com.ai.stargglechat.data.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * MainContentStreamExtractor 单测：覆盖 key 拆块、转义跨块拆分、闭引号截停、
 * 纯文本兜底、截断流 flush 等边界（对应 1v1 聊天 SSE 流式正文提取）。
 */
class MainContentStreamExtractorTest {

    private companion object {
        /** 模型整包 JSON 模板，CONTENT 为占位正文 */
        val FULL_JSON =
            "{\"char_core_check\":\"警觉\",\"check_scene\":\"前台\",\"role_basic_msg\":\"坐着\",\"main_content\":\"CONTENT\",\"summary_content\":\"记\"}"

        /** main_content 之后的尾段 */
        const val TAIL = "\",\"summary_content\":\"s\"}"

        val BODY = "今晚月色很好"
    }

    /** 依次 feed 多个 chunk（含末尾 flush），返回发射文本拼接 */
    private fun extract(vararg chunks: String): String {
        val ex = MainContentStreamExtractor()
        return chunks.map { ex.feed(it) }.joinToString("") + ex.flush()
    }

    @Test
    fun `full json in one feed emits whole body`() {
        assertEquals(BODY, extract(FULL_JSON.replace("CONTENT", BODY)))
    }

    @Test
    fun `key at very start emits`() {
        assertEquals("直接开头", extract("{\"main_content\":\"直接开头$TAIL"))
    }

    @Test
    fun `per character feed keeps monotone prefix`() {
        val raw = FULL_JSON.replace("CONTENT", BODY)
        val ex = MainContentStreamExtractor()
        val acc = StringBuilder()
        for (c in raw) {
            acc.append(ex.feed(c.toString()))
            assertTrue("累积结果必须是最终值的前缀：$acc", BODY.startsWith(acc.toString()))
        }
        assertEquals(BODY, acc.toString())
        assertEquals("", ex.flush())
    }

    @Test
    fun `key split across chunks`() {
        assertEquals(
            "你好",
            extract("{\"char_core_check\":\"x\",\"main_con", "tent\":\"你好$TAIL")
        )
    }

    @Test
    fun `colon and quote split across chunks`() {
        assertEquals(
            "值",
            extract("{\"main_content\"", " :\r\n \"", "值$TAIL")
        )
    }

    @Test
    fun `escapes decode`() {
        val raw = "{\"main_content\":\"a\\nb\\tc\\\"d\\\\e\\/f你\",\"summary_content\":\"s\"}"
        assertEquals("a\nb\tc\"d\\e/f你", extract(raw))
    }

    @Test
    fun `escape split across chunks`() {
        assertEquals(
            "第一\n行",
            extract("{\"main_content\":\"第一\\", "n行$TAIL")
        )
    }

    @Test
    fun `unicode escape split in hex`() {
        assertEquals(
            "你",
            extract("{\"main_content\":\"\\u4f", "60$TAIL")
        )
    }

    @Test
    fun `unicode escape split after backslash`() {
        assertEquals(
            "你",
            extract("{\"main_content\":\"", "\\", "u4f60$TAIL")
        )
    }

    @Test
    fun `stops after closing quote and summary never leaks`() {
        val ex = MainContentStreamExtractor()
        assertEquals("正文", ex.feed("{\"main_content\":\"正文\",\"summary_content\":\"摘要\"}"))
        assertEquals("", ex.feed("后续任意文本"))
        assertEquals("", ex.flush())
    }

    @Test
    fun `feed after done returns empty`() {
        val ex = MainContentStreamExtractor()
        ex.feed(FULL_JSON.replace("CONTENT", BODY))
        repeat(3) { assertEquals("", ex.feed("更多内容$it")) }
    }

    @Test
    fun `plain text never emits`() {
        val ex = MainContentStreamExtractor()
        for (part in listOf("今晚", "月色", "很好")) {
            assertEquals("", ex.feed(part))
        }
        assertEquals("", ex.flush())
    }

    @Test
    fun `flush drops truncated escape`() {
        val ex = MainContentStreamExtractor()
        assertEquals("abc", ex.feed("{\"main_content\":\"abc\\"))
        assertEquals("", ex.flush())
    }

    @Test
    fun `flush no residue after complete stream`() {
        val ex = MainContentStreamExtractor()
        ex.feed(FULL_JSON.replace("CONTENT", BODY))
        assertEquals("", ex.flush())
    }

    @Test
    fun `escaped quotes inside value do not close`() {
        val raw = "{\"main_content\":\"他说\\\"你好\\\"然后\",\"summary_content\":\"s\"}"
        assertEquals("他说\"你好\"然后", extract(raw))
    }

    @Test
    fun `escaped quote split across chunks does not close`() {
        assertEquals(
            "他说\"你好",
            extract("{\"main_content\":\"他说\\", "\"你好$TAIL")
        )
    }

    @Test
    fun `escaped key inside earlier value does not trigger`() {
        val raw =
            "{\"char_core_check\":\"他说\\\"main_content\\\":\\\"假\\\"\",\"main_content\":\"真值\",\"summary_content\":\"s\"}"
        assertEquals("真值", extract(raw))
    }

    @Test
    fun `empty main content emits nothing`() {
        assertEquals("", extract("{\"main_content\":\"\",\"summary_content\":\"x\"}"))
    }

    @Test
    fun `fenced json swallows fence text`() {
        val raw = "```json\n{\"main_content\":\"正文\",\"summary_content\":\"s\"}\n```"
        assertEquals("正文", extract(raw))
    }

    @Test
    fun `think tags before key are swallowed`() {
        val raw = "<think>思考中</think>\n{\"main_content\":\"正文\",\"summary_content\":\"s\"}"
        assertEquals("正文", extract(raw))
    }

    @Test
    fun `random split equals whole parse`() {
        // 原始 JSON（含换行/引号/斜杠/Unicode 转义），预期解码值
        val raw =
            "{\"char_core_check\":\"心\",\"check_scene\":\"景\",\"role_basic_msg\":\"衣\",\"main_content\":\"第一\\n行\\\"引\\\"\\/斜\\/你\",\"summary_content\":\"摘\"}"
        val expected = "第一\n行\"引\"/斜/你"
        repeat(1000) { i ->
            val rnd = Random(42L + i)
            val ex = MainContentStreamExtractor()
            val acc = StringBuilder()
            var idx = 0
            while (idx < raw.length) {
                val end = minOf(raw.length, idx + 1 + rnd.nextInt(7))
                acc.append(ex.feed(raw.substring(idx, end)))
                assertTrue("seed=${42L + i} 累积必须是前缀：$acc", expected.startsWith(acc.toString()))
                idx = end
            }
            assertEquals("seed=${42L + i}", expected, acc.toString())
            assertEquals("seed=${42L + i}", "", ex.flush())
        }
    }

    @Test
    fun `oversized single chunk before key still emits`() {
        val noise = "a".repeat(70_000)
        assertEquals(BODY, extract(noise + FULL_JSON.replace("CONTENT", BODY)))
    }
}

package com.ai.stargglechat.network.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 临时探针：复刻 AIRoomScreen.RoomMessageItem 里的文本换行 pipeline，
 * 验证 \n\n 之后字符串末尾的换行是否真的能被 trimEnd('\n') 清掉。
 */
class TrailingNewlineProbeTest {

    private fun format(text0: String, doubleNl: Boolean): String {
        val PUNCT_BEFORE_QUOTE = Regex("。\\s*([「」『』])")
        val CONSECUTIVE_QUOTES = Regex("([」』])\\s*([「『])")
        val sep = if (doubleNl) "\n\n" else "\n"
        var text = text0
        text = text
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .replace("\n", "")
            .replace("“", "「")
            .replace("”", "」")
            .replace(PUNCT_BEFORE_QUOTE, "$1")
            .replace("」。", "」")
            .replace("』。", "』")
            .replace(Regex("「[^」]*」|『[^』]*』|。")) { match ->
                if (match.value == "。") "。$sep" else match.value
            }
            .replace(CONSECUTIVE_QUOTES, "$1\n$2")
            .replace("」、「", "」$sep「")
            .replace("』、『", "』$sep『")
            .replace("』『", "』$sep『")
            .replace(Regex("(?<![，,\n])[「『]"), { "\n${it.value}" })
            .trimStart('\n')
            .trimEnd('\n')
        return text
    }

    private fun assertNoTrailingNl(input: String, doubleNl: Boolean) {
        val out = format(input, doubleNl)
        assertFalse("input=$input -> ${out.last()} should not be \\n", out.endsWith("\n"))
        assertFalse("input=$input -> contains trailing \\n\\n", out.endsWith("\n\n"))
    }

    @Test
    fun `period at end - single nl`() {
        assertEquals("他转身离开。", format("他转身离开。", doubleNl = false))
    }

    @Test
    fun `period at end - double nl`() {
        assertEquals("他转身离开。", format("他转身离开。", doubleNl = true))
    }

    @Test
    fun `two sentences - double nl keeps interior blank line`() {
        assertEquals("他转身离开。\n\n夜风微凉。", format("他转身离开。夜风微凉。", doubleNl = true))
    }

    @Test
    fun `no trailing newline for any normal ending`() {
        val cases = listOf(
            "他转身离开。",
            "他转身离开。夜风微凉。",
            "他说：「你好。」",
            "他低声道：「你走吧」。",
            "他微微一笑。「那就这样吧。」",
            "他说「他很开心。真的。」",
            "「你好。」「再见。」",
            "第一句。他说：「好」",
        )
        cases.forEach { c -> assertNoTrailingNl(c, true) }
    }

    @Test
    fun `trailing space after period survives trimEnd newline`() {
        // 模型偶尔会在句末带一个空格；trimEnd('\n') 只去 \n，去不掉前面的空格
        assertEquals("他转身离开。\n\n ", format("他转身离开。 ", true))
        assertEquals("他转身离开。\n ", format("他转身离开。 ", false))
    }
}

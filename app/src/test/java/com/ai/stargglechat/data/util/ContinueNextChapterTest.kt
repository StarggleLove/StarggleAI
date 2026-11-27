package com.ai.stargglechat.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 固化 [isContinueNextChapterCommand] 判定口径 + [buildContinueNextChapterCommand] 构造口径：
 * - 整体等于指令本体（`续写下一章` / `续写下一章《章节名》`），允许尾随中文/英文标点与空白 → 识别为控制指令
 * - 含多余剧情文字 → 不识别（避免误伤真实输入）
 * - 改造前的历史触发语仍识别（存量触发记录须继续参与孤儿剔除）
 */
class ContinueNextChapterTest {

    // ==================== 构造：服务端补全具体章节名 ====================

    @Test
    fun `build fills chapter name into book title marks`() {
        assertEquals("续写下一章《风起云涌》", buildContinueNextChapterCommand("风起云涌"))
    }

    @Test
    fun `build trims blank and surrounding book title marks`() {
        assertEquals("续写下一章《风起云涌》", buildContinueNextChapterCommand("  风起云涌  "))
        assertEquals("续写下一章《风起云涌》", buildContinueNextChapterCommand("《风起云涌》"))
    }

    @Test
    fun `build degrades to bare prefix when chapter name missing`() {
        val bare = CONTINUE_NEXT_CHAPTER_PREFIX
        assertEquals(bare, buildContinueNextChapterCommand(null))
        assertEquals(bare, buildContinueNextChapterCommand(""))
        assertEquals(bare, buildContinueNextChapterCommand("   "))
        assertEquals(bare, buildContinueNextChapterCommand("《》"))
    }

    @Test
    fun `built command is recognized`() {
        assertTrue(isContinueNextChapterCommand(buildContinueNextChapterCommand("风起云涌")))
        assertTrue(isContinueNextChapterCommand(buildContinueNextChapterCommand(null)))
    }

    // ==================== 识别：新格式 ====================

    @Test
    fun `bare prefix is recognized`() {
        assertTrue(isContinueNextChapterCommand(CONTINUE_NEXT_CHAPTER_PREFIX))
    }

    @Test
    fun `prefix with chapter name is recognized`() {
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》"))
        assertTrue(isContinueNextChapterCommand("续写下一章《第一章：入城》"))
    }

    @Test
    fun `trailing chinese punctuation is recognized`() {
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》。"))
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》！"))
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》…"))
        assertTrue(isContinueNextChapterCommand("续写下一章。"))
    }

    @Test
    fun `trailing ascii punctuation and whitespace is recognized`() {
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》."))
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》  "))
        assertTrue(isContinueNextChapterCommand("续写下一章《风起云涌》\n"))
    }

    // ==================== 识别：负例（真实用户输入不得误伤） ====================

    @Test
    fun `command with extra story text is not recognized`() {
        assertFalse(isContinueNextChapterCommand("续写下一章《风起云涌》，我要去城门"))
        assertFalse(isContinueNextChapterCommand("续写下一章《风起云涌》之后打起来"))
        assertFalse(isContinueNextChapterCommand("续写下一章《风起云涌》第二部"))
        assertFalse(isContinueNextChapterCommand("续写下一章的剧情"))
        assertFalse(isContinueNextChapterCommand("请续写下一章"))
    }

    @Test
    fun `blank and null are not recognized`() {
        assertFalse(isContinueNextChapterCommand(null))
        assertFalse(isContinueNextChapterCommand(""))
        assertFalse(isContinueNextChapterCommand("  "))
    }

    @Test
    fun `other control-like words are not recognized`() {
        assertFalse(isContinueNextChapterCommand("继续"))
        assertFalse(isContinueNextChapterCommand("下一章"))
        assertFalse(isContinueNextChapterCommand("继续下一章"))
        assertFalse(isContinueNextChapterCommand("继续对话"))
    }

    // ==================== 识别：存量历史触发语兼容 ====================

    @Test
    fun `legacy trigger commands are still recognized`() {
        assertTrue(isContinueNextChapterCommand("保证角色立体，情绪真实，继续下一章。"))
        assertTrue(isContinueNextChapterCommand("保证角色立体，情绪真实，优先参考本章剧情指导规则续写下一章。"))
    }
}

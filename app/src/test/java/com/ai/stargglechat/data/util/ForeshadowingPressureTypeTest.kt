package com.ai.stargglechat.data.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证中长线名场面伏笔（M-CLIMAX）与助力类伏笔（A-ALLY 盟约长线 / A-BOON 临时机缘）
 * 的类型判定与回收窗口。
 *
 * 仅覆盖纯函数（isLongLineType/isMidLineType/isAllyType/isAllianceType/
 * typeWindowMax/typeWindowLabel），不触碰 Native 压力计算（calculate 路径），
 * 可在 JVM 单测直接运行。
 */
class ForeshadowingPressureTypeTest {

    @Test
    fun `M-CLIMAX is mid-line type`() {
        assertTrue(ForeshadowingPressure.isMidLineType("M-CLIMAX"))
    }

    @Test
    fun `M-CLIMAX is NOT long-line type`() {
        assertFalse(ForeshadowingPressure.isLongLineType("M-CLIMAX"))
    }

    @Test
    fun `long-line and normal types are NOT mid-line`() {
        listOf("W-MYSTERY", "C-SECRET", "P-GROWTH", "E-THREAT", "R-TENSION", "I-CLUE", "未知").forEach {
            assertFalse("$it 不应判定为中长线", ForeshadowingPressure.isMidLineType(it))
        }
    }

    @Test
    fun `M-CLIMAX recycle window is 25 rounds`() {
        assertEquals(25, ForeshadowingPressure.typeWindowMax("M-CLIMAX"))
        assertEquals("25轮", ForeshadowingPressure.typeWindowLabel("M-CLIMAX"))
    }

    @Test
    fun `M-CLIMAX does not disturb existing windows`() {
        assertEquals(50, ForeshadowingPressure.typeWindowMax("W-MYSTERY"))
        assertEquals(8, ForeshadowingPressure.typeWindowMax("E-THREAT"))
        assertNull(ForeshadowingPressure.typeWindowMax("未知类型"))
    }

    // ==================== 助力类伏笔（A-ALLY 盟约长线 / A-BOON 临时机缘） ====================

    @Test
    fun `A-ALLY is alliance type`() {
        assertTrue(ForeshadowingPressure.isAllianceType("A-ALLY"))
        // A-BOON 是临时机缘，不享盟约独立单槽/免间距/蛰伏例外
        assertFalse(ForeshadowingPressure.isAllianceType("A-BOON"))
    }

    @Test
    fun `ally types are recognized by isAllyType`() {
        assertTrue(ForeshadowingPressure.isAllyType("A-ALLY"))
        assertTrue(ForeshadowingPressure.isAllyType("A-BOON"))
    }

    @Test
    fun `alliance types are NOT long-line or mid-line`() {
        // 不进长线池（否则吃长线 2 槽配额）、不进中长线（「·名场面」标签会错标）
        listOf("A-ALLY", "A-BOON").forEach {
            assertFalse("$it 不应判定为长线", ForeshadowingPressure.isLongLineType(it))
            assertFalse("$it 不应判定为中长线", ForeshadowingPressure.isMidLineType(it))
        }
    }

    @Test
    fun `A-ALLY recycle window is 30 rounds`() {
        assertEquals(30, ForeshadowingPressure.typeWindowMax("A-ALLY"))
        assertEquals("30轮", ForeshadowingPressure.typeWindowLabel("A-ALLY"))
    }

    @Test
    fun `A-BOON recycle window is 10 rounds`() {
        assertEquals(10, ForeshadowingPressure.typeWindowMax("A-BOON"))
        assertEquals("10轮", ForeshadowingPressure.typeWindowLabel("A-BOON"))
    }

    // ==================== 金手指来历线（A-GOLD） ====================

    @Test
    fun `A-GOLD is golden finger type and others are not`() {
        assertTrue(ForeshadowingPressure.isGoldenFingerType("A-GOLD"))
        // 邻近类型不误判
        listOf("A-ALLY", "A-BOON", "I-CLUE", "未知").forEach {
            assertFalse("$it 不应判定为金手指来历线", ForeshadowingPressure.isGoldenFingerType(it))
        }
    }

    @Test
    fun `A-GOLD has no auto-FADE window - null intentional`() {
        assertNull("A-GOLD null 窗口=永不自动 FADE（有意为之，来历线由代码侧按揭露进度 RESOLVED）",
            ForeshadowingPressure.typeWindowMax("A-GOLD"))
        assertEquals("逐层", ForeshadowingPressure.typeWindowLabel("A-GOLD"))
    }

    @Test
    fun `A-GOLD stays out of long-line mid-line and ally pools`() {
        // 不进长线池（否则吃长线 2 槽配额）、不进中长线（「·名场面」标签会错标）、不进盟约池
        assertFalse(ForeshadowingPressure.isLongLineType("A-GOLD"))
        assertFalse(ForeshadowingPressure.isMidLineType("A-GOLD"))
        assertFalse(ForeshadowingPressure.isAllianceType("A-GOLD"))
        assertFalse(ForeshadowingPressure.isAllyType("A-GOLD"))
    }
}

package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证「流程章压缩门禁」+「弱势期冲突形态阶梯」锚点：
 * 1. [RoomAdventureCallService.nextTransitStreak]：章节名命中流程/位移标记 → 累加，实质事件 → 归 0
 * 2. [RoomAdventureCallService.buildDirectorTransitGuard]：≥1 注入压缩令，≥2 加严（跳过流程里程碑）
 * 3. A 弧线规则 10（章节里程碑划分/流程章禁令/不可回退变化）静态锚点
 * 4. [RoomAdventureCallService.buildDirectorUnderdogConflictRule]：仅超凡注入，阶梯四形态 + 嘴炮唯一化禁令
 *
 * 背景：2026-09-06 实测「前往仙宗/入住外院/熟悉仙宗」连水三章——deferralGuard 只认「前奏/前夕」
 * 拦不住流程流水线；主角境界 0 期间 B 手里「不死人」的合法冲突形态只剩嘴炮（连续 7 章全程嘴炮）。
 */
class TransitChapterGuardTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== nextTransitStreak ====================

    @Test
    fun `transit chapter names accumulate streak`() {
        assertEquals(1, service.nextTransitStreak("前往仙宗", null))
        assertEquals(2, service.nextTransitStreak("入住外院", """{"transitStreak":1}"""))
        assertEquals(3, service.nextTransitStreak("熟悉仙宗", """{"transitStreak":2}"""))
    }

    @Test
    fun `transit keywords cover measured disease names`() {
        // 实测病灶章节名逐一命中
        val names = listOf("前往仙宗", "赶路", "启程之日", "旅途见闻", "入住外院", "落脚小城",
            "安顿下来", "报到第一天", "参观藏经阁", "游览坊市", "逛街", "熟悉仙宗")
        for (name in names) {
            assertTrue("「$name」须命中流程标记", service.nextTransitStreak(name, null) == 1)
        }
    }

    @Test
    fun `real event chapter resets streak`() {
        assertEquals(0, service.nextTransitStreak("夜径引燃", """{"transitStreak":3}"""))
        assertEquals(0, service.nextTransitStreak("", """{"transitStreak":3}"""))
    }

    @Test
    fun `adventure verbs are not transit keywords`() {
        // 冒险动词可承载冲突，不算流程章
        for (name in listOf("探索秘境", "历练归来", "秘境夺宝", "潜入黑风寨")) {
            assertEquals("「$name」不算流程章", 0, service.nextTransitStreak(name, null))
        }
    }

    // ==================== buildDirectorTransitGuard ====================

    @Test
    fun `transit guard empty below threshold`() {
        assertEquals("", service.buildDirectorTransitGuard(0))
    }

    @Test
    fun `transit guard forces substantive conflict chapter`() {
        val guard = service.buildDirectorTransitGuard(1)
        assertTrue("must render 门禁 header", guard.contains("流程章压缩门禁"))
        assertTrue("transit must be compressed to transition", guard.contains("至多 2 句带过"))
        assertTrue("chapter must carry substantive conflict", guard.contains("必须以实质冲突事件为主体"))
        assertTrue("chapter name must reflect collision", guard.contains("不得再以地点转移/安顿/参观流程命名"))
        assertFalse("first hit must not escalate to skip-yet", guard.contains("直接跳过"))
    }

    @Test
    fun `transit guard escalates to milestone skip at two`() {
        val guard = service.buildDirectorTransitGuard(2)
        assertTrue("must render accumulated rounds", guard.contains("已连续 2 章流程章"))
        assertTrue("must skip transit milestone entirely", guard.contains("直接跳过"))
    }

    // ==================== A 弧线规则 10（流程章禁令） ====================

    @Test
    fun `arc direction rules carry chapter milestone rule`() {
        val rules = service.buildArcDirectionRules("4-6")
        assertTrue("must carry milestone-based chapter division", rules.contains("章节里程碑划分（流程章禁令）"))
        assertTrue("must compress transit events into transitions", rules.contains("禁独占成章"))
        assertTrue("must require irreversible change", rules.contains("不可回退变化"))
    }

    // ==================== 弱势期冲突形态阶梯 ====================

    @Test
    fun `underdog conflict rule empty for modern genre`() {
        assertEquals("", service.buildDirectorUnderdogConflictRule(isModern = true))
    }

    @Test
    fun `underdog conflict rule carries conflict form ladder for fantasy`() {
        val rule = service.buildDirectorUnderdogConflictRule(isModern = false)
        assertTrue("must render ladder header", rule.contains("弱势期冲突形态阶梯"))
        assertTrue("form 1: plight with cost", rule.contains("处境险境"))
        assertTrue("form 2: leverage-based counter", rule.contains("借势反制"))
        assertTrue("form 3: humiliation with delayed payback", rule.contains("受辱记仇"))
        assertTrue("form 4: accidental mutual standoff", rule.contains("意外互角"))
        assertTrue("verbal sparring is lowest form, no monopolizing", rule.contains("不得连续多章作为唯一冲突形态"))
        assertTrue("death gate must stay intact", rule.contains("不死即不触负结局门禁"))
        assertTrue("avoidance must pay price (衔接避战升级令)", rule.contains("避战必须付代价"))
    }
}

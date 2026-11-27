package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演A 助力资产盘点段（2026-09-07 保底发育线）：
 * [RoomAdventureCallService.buildDirectorAssistAssetInventory] 注入 A 弧线设计层（四向设计段之后）——
 * 盘点主角长线助力资产（师承/势力靠山/护道人/强力道具/够硬的金手指），全空（孤家寡人开局）→
 * 弧线前 1-3 章必须安排一个获得性节点（拜师/入宗/得宝/护道人/亲缘庇护任一），把「找到靠山」
 * 排成剧情线——保底主角发育时间，免遭小危机无限骚扰；获得性节点照常带门槛与代价，非空降靠山。
 *
 * 背景：实测开局三连危机（抓矿炮灰→断臂杀监察逃跑→残臂被追杀）——主角零助力资产+零长线
 * 获得计划，弧线层无人安排「找到靠山」的发育节点，B 轮级又只顾加压，主角全程孤军挨打。
 */
class DirectorAssistAssetInventoryTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `inventory mandates asset check before arc design`() {
        val section = service.buildDirectorAssistAssetInventory()

        assertTrue("must mandate inventory", section.contains("助力资产盘点"))
        assertTrue("must list asset categories", section.contains("师承"))
        assertTrue("must list patron", section.contains("护道人"))
        assertTrue("must list golden finger", section.contains("金手指"))
    }

    @Test
    fun `empty assets force acquisition node in early arc`() {
        val section = service.buildDirectorAssistAssetInventory()

        assertTrue("must detect loner start", section.contains("孤家寡人"))
        assertTrue("must force acquisition node", section.contains("获得性节点"))
        assertTrue("must offer apprenticeship", section.contains("拜"))
        assertTrue("must offer sect joining", section.contains("势力"))
        assertTrue("must offer guardian appearance", section.contains("护道人"))
        assertTrue("must bound to early arc", section.contains("1-3 章") || section.contains("1-3章"))
    }

    @Test
    fun `kin庇护 requires plausible rationale`() {
        // 强者亲缘（妈/爹/哥/姐）合法性：须配合理性（失散/封印/主角不知情），防「爹妈强为啥开局这么惨」
        val section = service.buildDirectorAssistAssetInventory()

        assertTrue("must mention kin庇护", section.contains("亲缘"))
        assertTrue("must require rationale", section.contains("失散") || section.contains("封印") || section.contains("不知情"))
    }

    @Test
    fun `acquisition node keeps cost discipline`() {
        // 获得性节点非空降靠山：照常带门槛与代价（助力价值导向/白捡后置代价同款纪律）
        val section = service.buildDirectorAssistAssetInventory()

        assertTrue("must keep threshold discipline", section.contains("门槛"))
        assertTrue("must keep cost discipline", section.contains("代价"))
        assertTrue("must ban free parachute patron", section.contains("空降"))
    }

    @Test
    fun `no emoji in injected section`() {
        val section = service.buildDirectorAssistAssetInventory()
        val hasEmoji = section.any { it.code > 0x2600 && !it.isLetterOrDigit() && it !in ' '..'~' && it !in '　'..'～' }
        assertTrue("injected prompts must not contain emoji (外部系统报错)", !hasEmoji)
    }
}

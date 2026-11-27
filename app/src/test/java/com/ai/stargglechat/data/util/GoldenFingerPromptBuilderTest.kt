package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity
import com.ai.stargglechat.data.local.entity.adventure.GoldenFingerLayer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 金手指导演注入构建器测试：
 * - SEED 态：注种子 + 补全指令（golden_finger_complete 输出要求 + 三检验）；
 * - ACTIVE 态：完整设定 + 已揭露 N/M 层进度 + 未揭露层「禁止本轮倒出」标注 + 排期纪律；
 * - 泄底防线（核心负向断言）：[GoldenFingerPromptBuilder.buildSafeFullText] 不含任何
 *   layer.content 隐藏真相与未揭露层 unlock——安全表设定会进旁白主LLM system prompt；
 * - layers 序列化/解析 round-trip 与损坏 JSON 降级。
 */
class GoldenFingerPromptBuilderTest {

    private fun seedEntity() = AdventureGoldenFingerEntity(
        goldenFingerId = "gf-1",
        roomId = "room-1",
        sceneId = "scene-1",
        name = "噬雷残剑",
        form = "佩剑",
        functionBrief = "引动雷电伤敌",
        sourceQuote = "剑身雷纹遇血微亮",
        status = "SEED"
    )

    private fun activeEntity(revealedLayers: Int = 1) = AdventureGoldenFingerEntity(
        goldenFingerId = "gf-1",
        roomId = "room-1",
        sceneId = "scene-1",
        name = "噬雷残剑",
        form = "佩剑",
        functionBrief = "引动雷电伤敌",
        mechanism = "引动天地雷电伤敌，雷雨日威力倍增",
        uniqueness = "上古雷帝佩剑残片，世界仅此一件",
        limits = "每日至多引雷三次，透支折损寿元",
        growthPath = "练气驭雷——筑基雷体——金丹雷域",
        hook = "剑身雷纹遇血微亮，来历成谜",
        layersJson = AdventureGoldenFingerEntity.serializeLayers(
            listOf(
                GoldenFingerLayer(1, "凡铁异象", "此剑原为上古雷帝佩剑残片，坠入凡尘被铁匠淬火重铸", "驭雷：引动天地雷电伤敌"),
                GoldenFingerLayer(2, "铁匠之谜", "铁匠实为雷帝座下护剑人转世，等待有缘者", "雷体：肉身蕴雷，免疫凡俗电击"),
                GoldenFingerLayer(3, "雷帝遗诏", "剑中封存雷帝传承意志，认主后开启雷域", "雷域：方圆百丈雷电领域")
            )
        ),
        revealedLayers = revealedLayers,
        status = "ACTIVE"
    )

    // ==================== SEED 态 ====================

    @Test
    fun `seed section injects seed info and completion instruction`() {
        val text = GoldenFingerPromptBuilder.buildDirectorSection(seedEntity())
        assertTrue("种子名注入", text.contains("噬雷残剑"))
        assertTrue("形态注入", text.contains("佩剑"))
        assertTrue("功能简述注入", text.contains("引动雷电伤敌"))
        assertTrue("补全指令：golden_finger_complete", text.contains("golden_finger_complete"))
        assertTrue("补全指令：三检验（反套路）", text.contains("反套路"))
        assertTrue("补全指令：反套路点名", text.contains("系统面板/签到/老爷爷"))
        assertTrue("补全指令：世界唯一", text.contains("世界唯一"))
        assertTrue("补全指令：硬核可结算", text.contains("硬核可结算"))
        assertTrue("补全指令：保底生存（2026-09-07 第四检验：同境界不轻易被弄死+可成长翻盘路径，保底发育非开局无敌）", text.contains("保底生存"))
        assertTrue("补全指令：每层配 unlock", text.contains("每层必配一项 unlock"))
        assertTrue("hook 防泄底：不含任何层 content", text.contains("不含任何层 content"))
    }

    @Test
    fun `seed section never fabricates hidden layers`() {
        val text = GoldenFingerPromptBuilder.buildDirectorSection(seedEntity())
        assertFalse("种子态禁止虚构来历", text.contains("雷帝"))
    }

    // ==================== ACTIVE 态 ====================

    @Test
    fun `active section injects full setting with revealed progress`() {
        val text = GoldenFingerPromptBuilder.buildDirectorSection(activeEntity(revealedLayers = 1))
        assertTrue("机制注入", text.contains("引动天地雷电伤敌"))
        assertTrue("不可替代性注入", text.contains("世界仅此一件"))
        assertTrue("限制注入", text.contains("透支折损寿元"))
        assertTrue("成长路径注入（排期输入）", text.contains("练气驭雷"))
        assertTrue("揭露进度", text.contains("已揭露 1/3 层"))
        assertTrue("已揭露层带解锁功能", text.contains("驭雷"))
    }

    @Test
    fun `active section marks unrevealed layers as no-dump`() {
        val text = GoldenFingerPromptBuilder.buildDirectorSection(activeEntity(revealedLayers = 1))
        assertTrue("未揭露层禁倒出标注", text.contains("禁止本轮正文或指导直接倒出"))
        assertTrue("逐层揭露纪律", text.contains("禁止一轮倒出多层"))
        assertTrue("排期进弧线方向", text.contains("排进弧线方向"))
        assertTrue("未揭露层标题可见（排期用）", text.contains("铁匠之谜"))
    }

    // ==================== 泄底防线（核心负向断言） ====================

    @Test
    fun `safe full text never leaks hidden layer content`() {
        val entity = activeEntity(revealedLayers = 1)
        val safe = GoldenFingerPromptBuilder.buildSafeFullText(entity)

        // 旁白主LLM可见 full_text：严禁出现任何层的隐藏真相
        entity.layerList().forEach { layer ->
            assertFalse(
                "安全表设定泄露第${layer.layer}层真相: ${layer.content.take(15)}",
                safe.contains(layer.content)
            )
            assertFalse(
                "安全表设定泄露第${layer.layer}层标题",
                safe.contains(layer.title)
            )
        }
        // 未揭露层的 unlock 也不得泄露（仅已揭露层功能经 recycle 渲染下发）
        assertFalse("泄露未揭露层 unlock（雷体）", safe.contains("雷体"))
        assertFalse("泄露未揭露层 unlock（雷域）", safe.contains("雷域"))
        // 机制细节不进安全表（保守口径：只写已知功能与悬念）
        assertFalse("泄露机制细节", safe.contains("透支折损寿元"))
    }

    @Test
    fun `safe full text keeps surface only`() {
        val safe = GoldenFingerPromptBuilder.buildSafeFullText(activeEntity(revealedLayers = 1))
        assertTrue("表面：名称", safe.contains("噬雷残剑"))
        assertTrue("表面：形态", safe.contains("佩剑"))
        assertTrue("表面：种子级功能简述", safe.contains("引动雷电伤敌"))
        assertTrue("表面：表层悬念", safe.contains("来历成谜"))
        // 泄底总闸：隐藏真相关键词
        assertFalse(safe.contains("雷帝佩剑残片"))
        assertFalse(safe.contains("护剑人转世"))
        assertFalse(safe.contains("传承意志"))
    }

    // ==================== layers 序列化 round-trip ====================

    @Test
    fun `layers serialize and parse round-trip`() {
        val entity = activeEntity(revealedLayers = 2)
        val layers = entity.layerList()
        assertTrue(layers.size == 3)
        assertTrue(layers[0].layer == 1 && layers[0].title == "凡铁异象")
        assertTrue(layers[2].unlock == "雷域：方圆百丈雷电领域")
        assertTrue("已揭露层过滤", entity.revealedLayerList().size == 2)
    }

    @Test
    fun `corrupted layers json degrades to empty list`() {
        val entity = activeEntity().copy(layersJson = "{broken json")
        assertTrue("损坏 JSON 降级为空列表", entity.layerList().isEmpty())
    }
}

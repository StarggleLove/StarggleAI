package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 金手指注入提示词锚点测试（零 emoji 纪律）：
 * - 字段定义：golden_finger_complete 三检验（反套路/世界唯一/硬核可结算）+ 2-4 层每层配 unlock
 *   + hook 不含隐藏真相 + 「仅注入时输出，禁止凭空构造」闸；
 * - JSON 模板：golden_finger_complete 示例 + recycle unlock/unlock_layer 子字段；
 * - 终检清单：第 17 条金手指合规；
 * - 金手指门禁：无金手指空串 / 突破轮强制揭示或解锁 / 常规轮铺设暗示；
 * - 伏笔埋设禁令：A-GOLD 禁止导演经 foreshadowing_set 埋设（防双注册）。
 */
class GoldenFingerPromptAnchorTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    // ==================== 字段定义（buildDirectorFieldDefinitions） ====================

    @Test
    fun `field definitions contain golden finger layer with three checks`() {
        val text = service.buildDirectorFieldDefinitions()
        assertTrue(text.contains("golden_finger_complete"))
        assertTrue("反套路检验", text.contains("反套路"))
        assertTrue("世界唯一检验", text.contains("世界唯一"))
        assertTrue("硬核可结算检验", text.contains("硬核可结算"))
        assertTrue("保底生存检验（2026-09-07 第四检验：保底发育非开局无敌）", text.contains("保底生存"))
        assertTrue("反套路三套路点名", text.contains("系统面板/签到/老爷爷"))
        assertTrue("用户自设豁免", text.contains("用户设定明确写了则按用户设定豁免"))
        assertTrue("编造锚定世界自洽", text.contains("锚定世界设定自洽"))
    }

    @Test
    fun `field definitions require 2-4 layers each with unlock`() {
        val text = service.buildDirectorFieldDefinitions()
        assertTrue("2-4 层要求", text.contains("2-4层"))
        assertTrue("每层必配 unlock", text.contains("每层必配一项 unlock"))
        assertTrue("hook 不含隐藏真相", text.contains("不含任何层 content"))
    }

    @Test
    fun `field definitions gate on injection only`() {
        val text = service.buildDirectorFieldDefinitions()
        assertTrue("仅注入金手指设定时输出", text.contains("仅注入了「金手指设定」时输出一次"))
        assertTrue("未注入禁止凭空构造", text.contains("禁止凭空构造"))
    }

    // ==================== JSON 模板（buildDirectorPreviewJsonTemplate） ====================

    @Test
    fun `json template contains golden_finger_complete example`() {
        val text = service.buildDirectorPreviewJsonTemplate()
        assertTrue(text.contains("\"golden_finger_complete\""))
        assertTrue(text.contains("\"layers\""))
        assertTrue(text.contains("\"unlock\""))
    }

    @Test
    fun `json template recycle example carries unlock fields`() {
        val text = service.buildDirectorPreviewJsonTemplate()
        assertTrue(text.contains("\"unlock_layer\""))
        assertTrue(text.contains("仅回收金手指来历线时填"))
    }

    // ==================== 终检清单（buildDirectorFinalChecklist） ====================

    @Test
    fun `final checklist item 17 is golden finger compliance`() {
        val text = service.buildDirectorFinalChecklist()
        assertTrue("第 17 条存在", text.contains("17. **金手指合规**"))
        assertTrue("三检验锚点", text.contains("反套路"))
        assertTrue("世界唯一锚点", text.contains("世界唯一"))
        assertTrue("硬核可结算锚点", text.contains("硬核可结算"))
        assertTrue("hook 防泄底锚点", text.contains("hook 为表层勾子"))
    }

    // ==================== 金手指门禁（buildDirectorGoldenFingerGuard） ====================

    @Test
    fun `guard is empty when no golden finger exists`() {
        val text = service.buildDirectorGoldenFingerGuard(prevGfBreakthrough = true, hasGoldenFinger = false)
        assertTrue("无金手指不注入任何门禁（无金手指文章不构造）", text.isEmpty())
        val text2 = service.buildDirectorGoldenFingerGuard(prevGfBreakthrough = false, hasGoldenFinger = false)
        assertTrue(text2.isEmpty())
    }

    @Test
    fun `guard mandates reveal or unlock after breakthrough round`() {
        val text = service.buildDirectorGoldenFingerGuard(prevGfBreakthrough = true, hasGoldenFinger = true)
        assertTrue("突破响应标题", text.contains("金手指突破响应"))
        assertTrue("揭示态：recycle 带 unlock", text.contains("unlock_layer"))
        assertTrue("解锁态：正文功能生效", text.contains("解锁"))
        assertTrue("二者必落其一", text.contains("二者必落其一"))
        assertTrue("防一轮倒多层", text.contains("禁止一轮倒出多层"))
    }

    @Test
    fun `guard regular state is light planting hint`() {
        val text = service.buildDirectorGoldenFingerGuard(prevGfBreakthrough = false, hasGoldenFinger = true)
        assertTrue("常规铺设态", text.contains("金手指铺设"))
        assertTrue("禁强行插入主线", text.contains("禁止强行插入打断本章主线"))
        assertFalse("常规态不应出现突破强制令", text.contains("二者必落其一"))
    }

    // ==================== A-GOLD 双注册禁令（buildDirectorForeshadowingSetRule） ====================

    @Test
    fun `foreshadowing set rule bans A-GOLD registration by director`() {
        val text = service.buildDirectorForeshadowingSetRule()
        assertTrue("A-GOLD 禁令存在", text.contains("A-GOLD 金手指来历线禁止在本字段使用"))
        assertTrue("禁令理由=双注册", text.contains("双注册"))
    }

    // ==================== 注入节（GoldenFingerPromptBuilder 导演节防泄底锚） ====================

    @Test
    fun `no emoji in golden finger injected prompts`() {
        // 精确扫描：只报增补平面字符（emoji 主区），BMP 符号不误伤 CJK
        fun offender(text: String): String =
            text.codePoints().filter { it >= 0x1F000 }
                .mapToObj { "U+" + Integer.toHexString(it) }
                .findFirst().orElse("")
        val racsTexts = mapOf(
            "fieldDefinitions" to service.buildDirectorFieldDefinitions(),
            "jsonTemplate" to service.buildDirectorPreviewJsonTemplate(),
            "finalChecklist" to service.buildDirectorFinalChecklist(),
            "guardBreakthrough" to service.buildDirectorGoldenFingerGuard(true, true),
            "guardRegular" to service.buildDirectorGoldenFingerGuard(false, true),
            "foreshadowingSetRule" to service.buildDirectorForeshadowingSetRule()
        )
        racsTexts.forEach { (name, text) ->
            assertTrue("$name 含 emoji: ${offender(text)}", offender(text).isEmpty())
        }
    }
}

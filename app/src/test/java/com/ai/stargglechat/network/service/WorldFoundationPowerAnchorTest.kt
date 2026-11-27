package com.ai.stargglechat.network.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 6.5c 首轮世界基础提取 prompt 锚点测试（2026-09-06 实力坐标锚）。
 *
 * 病根：首轮实力描述链路全是「初入此界，尚未展现任何实力」式实力空白表述，
 * 且提取 prompt 未注入力量体系、示例本身教「凡人，尚未踏入修行之门」类空泛输出，
 * 导致主角实力未知，主LLM 写什么都是试探性动作（畏手畏脚）。
 *
 * 锚点：power_description 必须非空 + 禁止实力空白表述 + 按力量体系术语锚定确切入门档位。
 */
class WorldFoundationPowerAnchorTest {

    @Test
    fun `power_description 要求必须非空且禁止实力空白表述`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationSystemPrompt()
        assertTrue("power_description 节存在", prompt.contains("power_description"))
        assertTrue("必须非空硬约束", prompt.contains("必须非空"))
        assertTrue("实力坐标正向要求", prompt.contains("实力坐标"))
        assertTrue("实力空白类别禁令", prompt.contains("实力空白"))
    }

    @Test
    fun `旧的实力空白示例已删除`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationSystemPrompt()
        // 旧示例教 LLM 输出「无实力」句式，是畏手畏脚的根源之一
        assertFalse("旧示例「凡人，尚未踏入修行之门」应删除", prompt.contains("尚未踏入修行之门"))
        assertFalse("旧示例「未经基因强化」应删除", prompt.contains("未经基因强化"))
        assertFalse("旧示例「精神阈值处于基准线」应删除", prompt.contains("精神阈值处于基准线"))
    }

    @Test
    fun `power_description 要求锚定力量体系术语的确切入门档位`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationSystemPrompt()
        assertTrue("力量体系术语锚定", prompt.contains("力量体系术语"))
        assertTrue("确切入门档位要求", prompt.contains("入门档位"))
        assertTrue("保留成长空间定位", prompt.contains("成长空间"))
    }

    @Test
    fun `现代非超凡世界观的实力坐标等于社会位置`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationSystemPrompt()
        assertTrue("言情/都市分支存在（社会位置坐标）", prompt.contains("社会位置"))
        assertTrue("圈层边界要素", prompt.contains("圈层"))
        assertTrue("言情示例存在", prompt.contains("试用期行政助理"))
        assertTrue("禁套用境界句式", prompt.contains("禁止套用修仙/武侠等境界句式"))
        assertTrue("禁「普通人」空泛表述", prompt.contains("禁止输出「普通人」"))
    }

    @Test
    fun `user prompt 注入力量体系节`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationUserPrompt(
            sceneDescription = "仙侠世界",
            openingLine = "你醒来时身在青云宗山门外",
            userMessage = "我看看四周",
            aiReply = "山风呼啸……",
            roomPowerDesc = "练气、筑基、金丹、元婴",
            userMainSettings = null
        )
        assertTrue("力量体系独立节", prompt.contains("## 力量体系"))
        assertTrue("体系内容完整注入", prompt.contains("练气、筑基、金丹、元婴"))
        // 力量体系属世界上下文，应位于叙事输入（开场白）之前
        assertTrue(
            "力量体系节在世界设定之后、开场白之前",
            prompt.indexOf("## 世界设定") < prompt.indexOf("## 力量体系") &&
                    prompt.indexOf("## 力量体系") < prompt.indexOf("## 开场白")
        )
    }

    @Test
    fun `user prompt 无力量体系时不注入力量体系节`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationUserPrompt(
            sceneDescription = "都市世界",
            openingLine = "清晨的地铁",
            userMessage = "",
            aiReply = "……",
            roomPowerDesc = "   ",
            userMainSettings = null
        )
        assertFalse("空白力量体系不注入节", prompt.contains("## 力量体系"))
        // 原有输入节不缺失
        assertTrue(prompt.contains("## 世界设定"))
        assertTrue(prompt.contains("## 开场白"))
        assertTrue(prompt.contains("（用户未发言，系统触发旁白回复）"))
    }

    @Test
    fun `user prompt 透传用户核心设定`() {
        val prompt = RoomAdventureCallService.buildWorldFoundationUserPrompt(
            sceneDescription = "s",
            openingLine = "o",
            userMessage = "m",
            aiReply = "r",
            roomPowerDesc = null,
            userMainSettings = "祖传玉佩"
        )
        assertTrue(prompt.contains("## 用户核心设定"))
        assertTrue(prompt.contains("祖传玉佩"))
    }

    @Test
    fun `注入提示词不含emoji`() {
        val prompts = listOf(
            RoomAdventureCallService.buildWorldFoundationSystemPrompt(),
            RoomAdventureCallService.buildWorldFoundationUserPrompt(
                sceneDescription = "s", openingLine = "o", userMessage = "m",
                aiReply = "r", roomPowerDesc = "p", userMainSettings = "u"
            )
        )
        for (prompt in prompts) {
            assertTrue(
                "注入外部 LLM 的提示词禁止 emoji（外部系统对 emoji 报错）",
                prompt.hasNoEmoji()
            )
        }
    }

    /** 注入外部 LLM 的提示词禁止 emoji：检查 emoji 主区与符号区（中文/全角标点不在检查区） */
    private fun String.hasNoEmoji(): Boolean =
        codePoints().noneMatch { cp -> (cp in 0x1F300..0x1FAFF) || (cp in 0x2600..0x27BF) }
}

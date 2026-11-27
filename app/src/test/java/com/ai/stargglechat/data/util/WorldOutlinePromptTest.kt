package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity
import com.ai.stargglechat.data.local.entity.adventure.OutlineFaction
import com.ai.stargglechat.data.local.entity.adventure.OutlineRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 全书大纲 prompt 构建与导演注入节测试（2026-09-09 大纲系统落地）。
 *
 * 覆盖：
 * - WorldOutlinePromptBuilder.buildSystemPrompt：全局终点锚定 / 骨不写肉 / 势力网完备（敌友中立）/
 *   跨区主线≤3 / 配角实名含势力归属 / 主角锚只引用不另造 / 世界内生引用既有势力/NPC预设 / JSON 输出契约 / 禁 emoji
 * - buildUserInstruction：既有势力/NPC 预设段渲染与空段跳过
 * - GenrePromptConfig.getOutlineTemplate：超凡（境界阶地区链）vs 现代非超凡（社会圈层）分流
 * - buildDirectorOutlineSection：当前地区标记 / 势力格局渲染 / 防泄底纪律 / 降级分支
 * - buildDungeonContext：只投影当前地区段+下一地区概要，**后续地区幕后计划不外泄**（投影裁剪）
 * - AdventureWorldOutlineEntity：regions/mainLines 解析与损坏 JSON 降级 / 滚动延伸闸 needsExtension /
 *   主线合并 mergeMainLines（旧优先去重、总量≤3）
 * - 滚动延伸（骨架续写）：append-only 铁律锚点 / 骨架全量渲染（已走过/当前/未启标记）/ 禁 emoji
 */
class WorldOutlinePromptTest {

    // ==================== 生成 system prompt ====================

    private fun systemPrompt() = WorldOutlinePromptBuilder.buildSystemPrompt(
        WorldOutlinePromptBuilder.WorldOutlineDesignInput(genreOutlineTemplate = "模板")
    )

    @Test
    fun `system prompt anchors global endpoint and bone-not-meat principle`() {
        val prompt = systemPrompt()
        assertTrue("全局终点锚定必须写死（治长线漂移）", prompt.contains("global_endpoint"))
        assertTrue("骨不写肉纪律（大纲写细=完形填空）", prompt.contains("只写骨，不写肉"))
        assertTrue("地区结束条件必须可判定具象事件", prompt.contains("可判定的具象事件"))
    }

    @Test
    fun `system prompt requires complete faction web with stances`() {
        val prompt = systemPrompt()
        assertTrue("每地区 3-4 势力、敌/友/中立齐全", prompt.contains("敌/友/中立"))
        assertTrue("每个势力必须有幕后计划（导演设计因果的暗面素材）", prompt.contains("幕后计划"))
        assertTrue("必须有与主角的根本冲突", prompt.contains("根本冲突"))
        assertTrue("必须有主角卷入方式", prompt.contains("卷入方式"))
    }

    @Test
    fun `system prompt caps cross-region mainlines and requires named cast`() {
        val prompt = systemPrompt()
        assertTrue("跨区主线至多 3 条（防稀释焦点）", prompt.contains("3"))
        assertTrue("核心配角实名且身份含势力归属", prompt.contains("名字:身份"))
        assertTrue("配角名字一经确定不得更换（全视角资产稳定性）", prompt.contains("不得更换"))
    }

    @Test
    fun `system prompt forbids inventing second protagonist backstory`() {
        val prompt = systemPrompt()
        assertTrue("主角锚只引用已有金手指/背景，禁止另造第二套来历", prompt.contains("禁止另造"))
    }

    @Test
    fun `system prompt world-born principle anchors preset data sources`() {
        val prompt = systemPrompt()
        assertTrue(
            "世界内生原则须点名既有势力/NPC预设（首轮势力网不另起炉灶的数据支撑）",
            prompt.contains("既有势力/NPC预设")
        )
    }

    @Test
    fun `outline user instruction carries preset faction and npc data`() {
        val input = WorldOutlinePromptBuilder.WorldOutlineDesignInput(
            genreOutlineTemplate = "模板",
            presetMapSummary = "「血刀门」：盘踞城西，采生炼功",
            presetNpcSummary = "赵虎(血刀门外门弟子)"
        )
        val instruction = WorldOutlinePromptBuilder.buildUserInstruction(input)
        assertTrue("既有势力预设段渲染", instruction.contains("既有势力/组织预设") && instruction.contains("采生炼功"))
        assertTrue("既有NPC预设段渲染", instruction.contains("既有NPC预设") && instruction.contains("赵虎"))

        val bare = WorldOutlinePromptBuilder.buildUserInstruction(
            WorldOutlinePromptBuilder.WorldOutlineDesignInput(genreOutlineTemplate = "模板")
        )
        assertFalse("空预设段不占位", bare.contains("既有势力/组织预设") || bare.contains("既有NPC预设"))
    }

    @Test
    fun `system prompt declares json output contract and region count`() {
        val prompt = systemPrompt()
        assertTrue(prompt.contains("\"outline\"") && prompt.contains("\"regions\""))
        assertTrue("regions 数量 3-6", prompt.contains("3-6 个"))
        assertTrue("stance 三值枚举契约", prompt.contains("敌|友|中立"))
    }

    @Test
    fun `system prompt contains no emoji`() {
        assertTrue("注入外部 LLM 的提示词禁止 emoji（外部系统对 emoji 报错）", systemPrompt().hasNoEmoji())
    }

    // ==================== 题材大纲模板分流 ====================

    @Test
    fun `supernatural template anchors realm-tier region chain`() {
        val template = GenrePromptConfig.getOutlineTemplate("仙侠,冒险")
        assertTrue("超凡流派=境界阶档位递进", template.contains("境界阶"))
        assertTrue("全局终点=终点境界/毕生大事", template.contains("终点境界"))
    }

    @Test
    fun `modern template anchors social-circle region chain`() {
        val template = GenrePromptConfig.getOutlineTemplate("都市,言情")
        assertTrue("现代流派=社会圈层档位递进", template.contains("社会圈层"))
        assertTrue("全局终点=社会位置/关系归宿", template.contains("关系归宿"))
    }

    @Test
    fun `null tags fall back to supernatural outline template`() {
        assertTrue(GenrePromptConfig.getOutlineTemplate(null).contains("境界阶"))
    }

    // ==================== 导演 A 注入节 ====================

    /** 两地区大纲工厂：地区1（当前）有完整势力网，地区2 有专属幕后计划（用于投影裁剪断言）。 */
    private fun outline(regionIndex: Int = 0) = AdventureWorldOutlineEntity(
        outlineId = "o1",
        roomId = "r1",
        sceneId = "s1",
        userId = "u1",
        title = "魔渊之路",
        globalEndpoint = "突破元婴",
        protagonistAnchor = "撞破采生被卷入",
        regionsJson = AdventureWorldOutlineEntity.serializeRegions(
            listOf(
                OutlineRegion(
                    name = "青云城", tier = "练气档",
                    factions = listOf(
                        OutlineFaction(
                            name = "血刀门", stance = "敌",
                            coreCast = listOf("赵虎:血刀门外门弟子"),
                            secretPlan = "城内采生炼功",
                            conflictWithPlayer = "撞破采生现场",
                            involvement = "客栈冲突"
                        ),
                        OutlineFaction(name = "万宝楼", stance = "中立", coreCast = listOf("钱掌柜:万宝楼大掌柜"))
                    ),
                    coreEvent = "揭开采生案", endCondition = "采生案当众揭穿", exit = "前往黑石城"
                ),
                OutlineRegion(
                    name = "黑石城", tier = "筑基档",
                    factions = listOf(
                        OutlineFaction(name = "魔宗分坛", stance = "敌", secretPlan = "黑石城独家暗线XZ")
                    ),
                    coreEvent = "端掉魔宗分坛", endCondition = "分坛覆灭", exit = "终局"
                )
            )
        ),
        mainLinesJson = AdventureWorldOutlineEntity.serializeMainLines(listOf("血案线:青云城→黑石城")),
        currentRegionIndex = regionIndex,
        status = "ACTIVE"
    )

    @Test
    fun `director section marks current region in chain`() {
        val section = WorldOutlinePromptBuilder.buildDirectorOutlineSection(outline(regionIndex = 0))
        assertTrue("地区链当前标记", section.contains("←当前"))
        assertTrue("全局位置口径（第 N/M 地区）", section.contains("第 1 地区") && section.contains("共 2 地区"))
        assertTrue("当前地区档位渲染", section.contains("练气档"))
    }

    @Test
    fun `director section renders faction web with stance and cast`() {
        val section = WorldOutlinePromptBuilder.buildDirectorOutlineSection(outline())
        assertTrue("阵营标签渲染", section.contains("血刀门[敌]") && section.contains("万宝楼[中立]"))
        assertTrue("核心配角名册渲染（A 选角通路的数据源）", section.contains("赵虎:血刀门外门弟子"))
        assertTrue("幕后计划渲染（A 是导演层可见暗面）", section.contains("城内采生炼功"))
        assertTrue("本篇核心事件与出口渲染", section.contains("揭开采生案") && section.contains("前往黑石城"))
        assertTrue("跨区主线渲染", section.contains("血案线"))
    }

    @Test
    fun `director section forbids leaking secrets into direction and preview`() {
        val section = WorldOutlinePromptBuilder.buildDirectorOutlineSection(outline())
        assertTrue("须写明未揭示的秘密禁止直接写进剧情方向与预告（防经 A 产物泄底）", section.contains("禁止直接写进"))
    }

    @Test
    fun `director section degrades gracefully on broken regions`() {
        val broken = outline().copy(regionsJson = "not json", currentRegionIndex = 0)
        val section = WorldOutlinePromptBuilder.buildDirectorOutlineSection(broken)
        assertTrue("损坏 regions 降级为背景参考，不崩溃不约束", section.contains("地区链缺失"))
    }

    @Test
    fun `director section contains no emoji`() {
        assertTrue("导演注入节同样禁止 emoji", WorldOutlinePromptBuilder.buildDirectorOutlineSection(outline()).hasNoEmoji())
    }

    // ==================== 副本生成投影（防泄底裁剪） ====================

    @Test
    fun `dungeon context projects current region and next region only`() {
        val ctx = WorldOutlinePromptBuilder.buildDungeonContext(outline(regionIndex = 0))

        ctx!!
        assertTrue("当前地区与势力网投影", ctx.contains("青云城") && ctx.contains("城内采生炼功"))
        assertTrue("地区结束条件投影（region_action 判定锚）", ctx.contains("采生案当众揭穿"))
        assertTrue("下一地区概要投影（advance 时设计开局副本的素材）", ctx.contains("黑石城") && ctx.contains("端掉魔宗分坛"))
        assertTrue("全局终点投影", ctx.contains("突破元婴"))
    }

    @Test
    fun `dungeon context does not leak future region secret plans`() {
        val ctx = WorldOutlinePromptBuilder.buildDungeonContext(outline(regionIndex = 0))
        assertFalse(
            "后续地区幕后计划不得进入副本生成投影（投影裁剪防泄底+省上下文）",
            ctx!!.contains("黑石城独家暗线XZ")
        )
    }

    @Test
    fun `dungeon context returns null when regions broken`() {
        val broken = outline().copy(regionsJson = "not json")
        assertNull("损坏 regions 返回 null（副本退回自由生成）", WorldOutlinePromptBuilder.buildDungeonContext(broken))
    }

    // ==================== 实体解析 ====================

    @Test
    fun `regionList parses regions and factions`() {
        val o = outline()
        assertEquals(2, o.regionList().size)
        assertEquals("黑石城", o.regionList()[1].name)
        assertEquals(2, o.regionList()[0].factions.size)
        assertEquals("index=0 → 当前地区是青云城", "练气档", o.currentRegion()!!.tier)
    }

    @Test
    fun `currentRegion returns null when index out of range`() {
        assertNull("越界降级 null（地区链走完）", outline(regionIndex = 5).currentRegion())
    }

    @Test
    fun `regionList and mainLineList degrade to empty on broken json`() {
        val broken = outline().copy(regionsJson = "not json", mainLinesJson = "not json")
        assertEquals(0, broken.regionList().size)
        assertEquals(0, broken.mainLineList().size)
    }

    @Test
    fun `mainLineList caps nothing but skips blanks`() {
        val o = outline().copy(mainLinesJson = """["线1","","线2"]""")
        assertEquals("空段剔除，非空保留", listOf("线1", "线2"), o.mainLineList())
    }

    // ==================== 滚动延伸（骨架续写） ====================

    /** 三地区大纲工厂：末段魔渊（用于 needsExtension 的 false 案例与 [未启] 标记断言）。 */
    private fun outline3(regionIndex: Int = 0) = outline(regionIndex).copy(
        regionsJson = AdventureWorldOutlineEntity.serializeRegions(
            outline().regionList() + OutlineRegion(
                name = "魔渊", tier = "金丹档",
                factions = listOf(OutlineFaction(name = "魔宗总坛", stance = "敌", secretPlan = "魔渊总坛暗线AB")),
                coreEvent = "了结血案线", endCondition = "魔宗总坛覆灭", exit = "终局"
            )
        )
    )

    @Test
    fun `needsExtension triggers at last region and one before`() {
        assertTrue("到顶（距末段 0）必须延伸", outline(regionIndex = 1).needsExtension())
        assertTrue("剩 1 个地区时已触发（留出副本按下一地区设计的提前量）", outline(regionIndex = 0).needsExtension())
    }

    @Test
    fun `needsExtension stays closed with two or more regions remaining`() {
        assertFalse("距末段还有 2 个地区不延伸（闸关闭）", outline3(regionIndex = 0).needsExtension())
    }

    @Test
    fun `needsExtension never fires on broken regions`() {
        assertFalse("损坏 regions 无法续写，永不延伸", outline().copy(regionsJson = "not json").needsExtension())
    }

    @Test
    fun `mergeMainLines keeps old first appends new dedup and caps at three`() {
        val merged = AdventureWorldOutlineEntity.mergeMainLines(
            old = listOf("旧1", "旧2"),
            new = listOf("旧2", "新1", "")
        )
        assertEquals("旧主线在前原样保留，新线追加去重，空段剔除", listOf("旧1", "旧2", "新1"), merged)

        val capped = AdventureWorldOutlineEntity.mergeMainLines(
            old = listOf("旧1", "旧2", "旧3"),
            new = listOf("新1", "新2")
        )
        assertEquals("旧满 3 条时新线整体不收（总量硬上限 3）", listOf("旧1", "旧2", "旧3"), capped)
    }

    @Test
    fun `extension context renders full skeleton with progress markers`() {
        // index=1：青云城=已走过 / 黑石城=当前 / 魔渊=未启，三种行进标记齐现
        val ctx = WorldOutlinePromptBuilder.buildExtensionContext(outline3(regionIndex = 1))!!

        assertTrue("骨架头（不可改动声明）", ctx.contains("既有大纲骨架") && ctx.contains("不可更改"))
        assertTrue("全局终点渲染", ctx.contains("突破元婴"))
        assertTrue("既有主线渲染", ctx.contains("血案线"))
        assertTrue("已走过标记", ctx.contains("[已走过]"))
        assertTrue("当前标记", ctx.contains("[当前]"))
        assertTrue("未启标记", ctx.contains("[未启]"))
        assertTrue("势力与幕后计划全量渲染（续写接续前情的素材）", ctx.contains("血刀门[敌]") && ctx.contains("城内采生炼功"))
        assertTrue("末段新地区渲染", ctx.contains("魔渊") && ctx.contains("魔宗总坛"))
    }

    @Test
    fun `extension context returns null on broken regions`() {
        assertNull("损坏 regions 无法续写，返回 null 跳过延伸", WorldOutlinePromptBuilder.buildExtensionContext(outline().copy(regionsJson = "not json")))
    }

    @Test
    fun `extension system prompt anchors append only discipline`() {
        val prompt = WorldOutlinePromptBuilder.buildExtensionSystemPrompt()
        assertTrue("只增不改（append-only 铁律）", prompt.contains("只增不改"))
        assertTrue("全局终点不可更改（远锚不动）", prompt.contains("不可更改"))
        assertTrue("新段须接续末段出口", prompt.contains("接续"))
        assertTrue("档位接续禁跳档回退", prompt.contains("禁止跳档"))
        assertTrue("旧主线必须保留 + 总量至多 3 条", prompt.contains("原样保留") && prompt.contains("至多 3 条"))
        assertTrue("新段地区数量 3-6 个", prompt.contains("3-6 个"))
        assertTrue("stance 三值枚举契约", prompt.contains("敌|友|中立"))
        assertTrue("配角实名含势力归属", prompt.contains("名字:身份"))
        assertTrue("新配角禁与既有配角重名", prompt.contains("重复"))
        assertTrue("输出契约是 extension 包裹", prompt.contains("\"extension\""))
        assertTrue("防泄底纪律（幕后计划仅供设计）", prompt.contains("幕后计划"))
    }

    @Test
    fun `extension prompts contain no emoji`() {
        assertTrue("延伸 system prompt 禁 emoji", WorldOutlinePromptBuilder.buildExtensionSystemPrompt().hasNoEmoji())
        assertTrue(
            "延伸上下文禁 emoji",
            WorldOutlinePromptBuilder.buildExtensionContext(outline())!!.hasNoEmoji()
        )
    }

    @Test
    fun `extension user instruction carries guarded inputs`() {
        val ctx = WorldOutlinePromptBuilder.buildExtensionContext(outline())!!
        val full = WorldOutlinePromptBuilder.buildExtensionUserInstruction(ctx, "练气二层", "最近打了个小的")
        assertTrue("骨架上下文必带", full.contains(ctx))
        assertTrue("主角现状段", full.contains("练气二层"))
        assertTrue("最近剧情段", full.contains("最近打了个小的"))

        val bare = WorldOutlinePromptBuilder.buildExtensionUserInstruction(ctx, null, null)
        assertTrue("空输入段不占位", !bare.contains("主角当前状态") && !bare.contains("最近剧情"))
    }

    /** 注入外部 LLM 的提示词禁止 emoji：检查 emoji 主区与符号区（中文/全角标点不在检查区） */
    private fun String.hasNoEmoji(): Boolean =
        codePoints().noneMatch { cp -> (cp in 0x1F300..0x1FAFF) || (cp in 0x2600..0x27BF) }
}

// data/util/WorldOutlinePromptBuilder.kt
package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity

/**
 * 全书大纲生成 prompt 构建器（async15 独立调用：房间内幂等生成一次，非每轮）。
 *
 * 设计哲学（大纲=骨，剧情=肉）：
 * - 大纲只回答 谁/哪里/为什么/走向哪：跨地区故事链、势力网、跨区主线、全局终点；
 * - 具体剧情归导演 A/B（弧线与本章），正文归主 LLM——大纲写细了就是完形填空；
 * - 注入纪律：导演 A 见当前地区段（含势力幕后计划，供设计因果链）；导演 B 与主 LLM 不直连
 *   大纲（防泄底，势力身份走 A 的选角通路）。
 * 注入外部的提示词禁止 emoji（外部系统对 emoji 报错），用纯文字标记替代。
 */
object WorldOutlinePromptBuilder {

    /** 大纲生成输入（各输入均可空降级，空段直接跳过不占位）。 */
    data class WorldOutlineDesignInput(
        val genreOutlineTemplate: String,      // 题材大纲模板（GenrePromptConfig.getOutlineTemplate）
        val worldFoundation: String? = null,   // 世界基础设定（世界是什么样的）
        val playerSnapshotText: String? = null, // 主角状态快照（实力/财富/金手指——主角锚与档位递进的真源）
        val userPreference: String? = null,    // 用户核心欲望（全局终点须服务此欲望的满足）
        val recentSummaries: String? = null,   // 最近剧情（开局地区的卷入方式须与之衔接）
        val actorSchemesText: String? = null,  // 世界独立运转现状（既有角色/势力优先编入势力网）
        val presetMapSummary: String? = null,  // 既有势力/组织预设（room_map 组织地图摘录，势力网优先从中取材）
        val presetNpcSummary: String? = null   // 既有NPC预设（room_map_role_info 场景NPC档案，核心配角名册优先从中取材）
    )

    /**
     * system prompt：全书大纲策划师角色 + P0 设计原则 + 输出 JSON 契约 + 地区链要求。
     */
    fun buildSystemPrompt(input: WorldOutlineDesignInput): String = buildString {
        append("""
### 角色设定
你是资深长篇网文总编（全书大纲视角），为快节奏冒险游戏规划整局故事的「全书大纲」。
大纲是全视角的结构层：你站在上帝视角，规划主角将途经的地区链、每片地区的势力格局与幕后因果、跨地区的长线主线，以及全局终点。
大纲只写骨，不写肉：只回答 谁/哪里/为什么/走向哪；具体剧情、对白、桥段由后续的导演层与正文层创作，大纲写细了反而捆死创作。

### 设计总原则（强制）
1. **全局终点锚定**：global_endpoint 定死主角最终达成什么（终点境界/毕生大事/关系归宿）；全部地区按档位从低到高递进，主角每换一个地区档位抬升一级，终点地区=终点达成之地。
2. **骨不写肉**：每地区只写 势力格局+本篇核心事件+结束条件+出口；核心事件与结束条件按可判定的具象事件口径写，禁止展开剧情桥段与对白细节。
3. **势力网完备**：每地区 3-4 个势力，敌/友/中立齐全；每个势力给出 幕后计划（主角未知的暗面，供导演层设计因果）、与主角的根本冲突（无冲突的中立势力写自身代价点）、主角卷入方式。
4. **核心配角实名**：每个势力 2-4 名核心配角，写成「名字:身份」——身份必须含势力归属（如「赵虎:血刀门外门弟子」），后续导演层将按此名册选角；配角是全视角资产，名字一经确定不得更换。
5. **跨区主线至多3条**：main_lines 每条是一条跨地区因果链（「主线名:起点地区→中继→兑现」），一端埋下的祸种或恩情在另一端兑现；超过 3 条稀释焦点。
6. **主角锚只引用不另造**：protagonist_anchor 写主角如何被卷入世界大势，底牌与来历引用「主角当前状态」输入中已有的金手指/背景，禁止另造第二套来历。
7. **世界内生**：势力与冲突从「世界基础设定+既有势力/NPC预设+世界独立运转现状」取材，与既有角色/势力对齐；输入含既有势力/NPC预设时，势力名与核心配角优先沿用预设，禁止凭空另起炉灶。

${input.genreOutlineTemplate}

### 输出格式（严格 JSON，禁止输出 JSON 之外的任何文字）
{"outline":{"title":"全书主线名≤12字","global_endpoint":"全局终点≤40字","protagonist_anchor":"卷入方式+底牌挂钩≤80字","main_lines":["主线名:起点地区→中继→兑现≤40字"],"regions":[{"name":"地区名≤8字","tier":"档位（境界阶/社会坐标，≤20字）","factions":[{"name":"势力名≤10字","stance":"敌|友|中立","core_cast":["名字:身份≤20字"],"secret_plan":"幕后计划≤60字","conflict_with_player":"与主角根本冲突≤50字","involvement":"主角卷入方式≤50字"}],"core_event":"本篇核心事件≤60字","end_condition":"结束条件（可判定具象事件，≤50字）","exit":"出口：通往哪个地区/推进哪条主线≤40字"}]}}

### 地区链要求
- regions 数量 3-6 个，按主角行进顺序排列；第 1 个地区是开局所在（须与最近剧情衔接）。
- 每地区 end_condition 是该地区故事完结的判定锚（后续将据此推进地区指针），写成第三方可见的具象事实。
- exit 写清去向：下一地区名 + 推进了哪条跨区主线。
"""
        )
    }

    /**
     * user 消息层：输入数据区 + 开始指令。空输入段直接跳过不占位（与副本生成共享上下文的裁剪口径一致）。
     */
    fun buildUserInstruction(input: WorldOutlineDesignInput): String = buildString {
        append("基于以下世界与主角现状，规划全书大纲。所有设定必须与输入自洽，禁止凭空另起炉灶。\n")

        if (!input.worldFoundation.isNullOrBlank()) {
            append("\n## 世界基础设定\n${input.worldFoundation}\n")
        }
        if (!input.playerSnapshotText.isNullOrBlank()) {
            append("\n## 主角当前状态（实力/财富/金手指真源，主角锚与档位递进的基准）\n${input.playerSnapshotText}\n")
        }
        if (!input.userPreference.isNullOrBlank()) {
            append("\n## 用户核心欲望（全局终点须服务此欲望的满足）\n${input.userPreference}\n")
        }
        if (!input.recentSummaries.isNullOrBlank()) {
            append("\n## 最近剧情（开局地区与卷入方式须与之衔接）\n${input.recentSummaries}\n")
        }
        if (!input.actorSchemesText.isNullOrBlank()) {
            append("\n## 世界独立运转现状（各角色/势力当前谋划，势力网优先从中取材）\n${input.actorSchemesText}\n")
        }
        if (!input.presetMapSummary.isNullOrBlank()) {
            append("\n## 既有势力/组织预设（世界势力地图摘录，势力网与幕后计划优先从中取材，禁止与预设冲突）\n${input.presetMapSummary}\n")
        }
        if (!input.presetNpcSummary.isNullOrBlank()) {
            append("\n## 既有NPC预设（场景NPC档案，核心配角名册优先从中取材，身份与归属须与预设一致）\n${input.presetNpcSummary}\n")
        }

        append("\n现在开始规划全书大纲，按 system 约定的 JSON 格式输出。\n")
    }

    /**
     * 导演 A 注入节：全书大纲当前地区段（仅导演 A 可见；导演 B 与主 LLM 不注入——防泄底）。
     *
     * 包含：全局骨架（终点/主角锚/跨区主线）+ 地区链总览（当前标记）+ 当前地区细节（势力网/核心事件/出口）。
     * 幕后计划全量可见（A 是导演层，需要暗面设计因果），但附防泄底纪律句。
     */
    fun buildDirectorOutlineSection(entity: AdventureWorldOutlineEntity): String = buildString {
        val regions = entity.regionList()

        append("## 全书大纲（导演A专属）\n")
        append("全书主线：「${entity.title}」\n")
        append("全局终点：${entity.globalEndpoint}\n")
        entity.protagonistAnchor?.takeIf { it.isNotBlank() }?.let { append("主角锚：$it\n") }
        val lines = entity.mainLineList()
        if (lines.isNotEmpty()) {
            append("跨区主线（一端埋因，另一端兑现）：\n")
            lines.forEachIndexed { i, line -> append("${i + 1}. $line\n") }
        }

        val current = regions.getOrNull(entity.currentRegionIndex)
        if (current == null) {
            append("地区链缺失（大纲解析降级），本节仅作背景参考，不约束弧线设计。\n\n")
            return@buildString
        }

        append("地区链（共 ${regions.size} 地区，当前第 ${entity.currentRegionIndex + 1} 地区）：\n")
        regions.forEachIndexed { i, r ->
            val marker = if (i == entity.currentRegionIndex) " ←当前" else ""
            append("${i + 1}. ${r.name}（${r.tier}）$marker\n")
        }

        append("\n当前地区「${current.name}」细节：\n")
        if (current.factions.isNotEmpty()) {
            append("势力格局：\n")
            current.factions.forEach { f ->
                append("- ${f.name}[${f.stance}]")
                if (f.coreCast.isNotEmpty()) append("；核心配角：${f.coreCast.joinToString("、")}")
                if (f.secretPlan.isNotBlank()) append("；幕后计划：${f.secretPlan}")
                if (f.conflictWithPlayer.isNotBlank()) append("；与主角根本冲突：${f.conflictWithPlayer}")
                if (f.involvement.isNotBlank()) append("；卷入方式：${f.involvement}")
                append("\n")
            }
        }
        if (current.coreEvent.isNotBlank()) append("本篇核心事件：${current.coreEvent}\n")
        if (current.endCondition.isNotBlank()) append("地区结束条件：${current.endCondition}\n")
        if (current.exit.isNotBlank()) append("地区出口：${current.exit}\n")

        append("弧线方向在当前地区框架内设计：选角优先取当前地区核心配角名册，剧情向本篇核心事件推进；地区结束条件达成后故事向出口地区迁徙。\n")
        append("势力幕后计划仅供设计因果与伏笔，未揭示的秘密禁止直接写进剧情方向与预告；本节是方向不是剧本，具体剧情由你自由设计。\n\n")
    }

    /**
     * 副本生成上下文投影（Phase 7 完整副本生成用）：只投影当前地区段 + 下一地区概要，
     * 不投影后续地区（防稀释 async14 关键信息密度；后续地区细节与副本设计无关）。
     * region_action 的判定口径在 DungeonPromptBuilder 的输出契约里，此处只供数据。
     */
    fun buildDungeonContext(entity: AdventureWorldOutlineEntity): String? {
        val regions = entity.regionList()
        val current = regions.getOrNull(entity.currentRegionIndex) ?: return null
        return buildString {
            append("## 全书大纲·当前地区段\n")
            append("全局终点：${entity.globalEndpoint}（全书共 ${regions.size} 地区，当前第 ${entity.currentRegionIndex + 1} 地区）\n")
            val lines = entity.mainLineList()
            if (lines.isNotEmpty()) {
                append("跨区主线：${lines.joinToString("；")}\n")
            }
            append("当前地区：「${current.name}」（档位：${current.tier}）\n")
            if (current.factions.isNotEmpty()) {
                append("势力格局：\n")
                current.factions.forEach { f ->
                    append("- ${f.name}[${f.stance}]")
                    if (f.coreCast.isNotEmpty()) append("；核心配角：${f.coreCast.joinToString("、")}")
                    if (f.secretPlan.isNotBlank()) append("；幕后计划：${f.secretPlan}")
                    if (f.conflictWithPlayer.isNotBlank()) append("；与主角根本冲突：${f.conflictWithPlayer}")
                    append("\n")
                }
            }
            if (current.coreEvent.isNotBlank()) append("本篇核心事件：${current.coreEvent}\n")
            if (current.endCondition.isNotBlank()) append("地区结束条件：${current.endCondition}\n")
            if (current.exit.isNotBlank()) append("地区出口：${current.exit}\n")
            regions.getOrNull(entity.currentRegionIndex + 1)?.let { next ->
                append("下一地区：「${next.name}」（档位：${next.tier}），核心事件：${next.coreEvent}\n")
            }
        }
    }

    // ==================== 滚动延伸（骨架续写模式） ====================

    /**
     * 延伸 system prompt：不是重写大纲，而是为一部已有大纲续写下一段地区链（append-only）。
     *
     * 与初次生成的差异（强制）：
     * - 全局终点/既有地区/既有势力/既有配角一律不可改动；
     * - 新段必须接续末段出口与档位递进；
     * - main_lines 返回完整清单（旧+新），旧主线必须原样保留，总量至多 3 条。
     */
    fun buildExtensionSystemPrompt(): String = buildString {
        append("""
### 角色设定
你是资深长篇网文总编（全书大纲视角）。本次任务不是重写大纲，而是为一部**已有**的全书大纲续写下一段地区链（滚动延伸）：读者已走过的地区已经成文，你只在既有骨架的末尾续写新地区。

### 续写铁律（强制）
1. **只增不改**：既有地区、既有势力、既有配角的名字与设定一律不得删除、改名或改写；输出 regions 只包含**新增**地区。
2. **全局终点不可更改**：global_endpoint 是全书的远锚，续写不得改动、不得提前兑现。
3. **接续末段出口**：新段第 1 个地区必须从末段地区的「出口」接续（末段出口指向哪，新段就从哪开始）。
4. **档位接续递进**：新段档位从末段档位继续逐档上行（境界阶/社会坐标），禁止跳档、禁止回退到已走过的档位。
5. **主线延续**：既有跨区主线必须延续兑现；如需提出新主线，在 main_lines 返回**完整清单**（未改动的旧主线 + 新主线），旧主线必须原样保留在前，总量至多 3 条，超出 3 条的新主线将被忽略。
6. **骨不写肉**：每地区只写 势力格局+本篇核心事件+结束条件+出口；核心事件与结束条件按可判定的具象事件口径写，禁止展开剧情桥段与对白细节。
7. **势力网完备**：每地区 3-4 个势力，敌/友/中立齐全；每个势力给出 幕后计划（主角未知的暗面，供导演层设计因果）、与主角的根本冲突（无冲突的中立势力写自身代价点）、主角卷入方式。
8. **核心配角实名**：每个势力 2-4 名核心配角，写成「名字:身份」——身份必须含势力归属；新配角名字不得与既有配角重复；既有势力的残党、分支、仇家可以跨地区延续（因果链不因换地区断线）。
9. **吸收已发生剧情**：骨架中标记[已走过]的地区是既成事实，[当前]是进行中——续写须与最近剧情摘要自洽，把已埋下但未兑现的因果（未回收伏笔、逃走的仇家、未揭穿的阴谋）在新段安排兑现。

### 输出格式（严格 JSON，禁止输出 JSON 之外的任何文字）
{"extension":{"regions":[{"name":"地区名≤8字","tier":"档位（境界阶/社会坐标，≤20字）","factions":[{"name":"势力名≤10字","stance":"敌|友|中立","core_cast":["名字:身份≤20字"],"secret_plan":"幕后计划≤60字","conflict_with_player":"与主角根本冲突≤50字","involvement":"主角卷入方式≤50字"}],"core_event":"本篇核心事件≤60字","end_condition":"结束条件（可判定具象事件，≤50字）","exit":"出口：通往哪个地区/推进哪条主线≤40字"}],"main_lines":["完整主线清单（旧+新）≤3条"]}}

### 新段地区要求
- regions 数量 3-6 个，按主角行进顺序排列；第 1 个地区接续末段出口。
- 每地区 end_condition 是该地区故事完结的判定锚（后续将据此推进地区指针），写成第三方可见的具象事实。
- exit 写清去向：下一地区名 + 推进了哪条跨区主线。
""")
    }

    /**
     * 延伸 user 消息层：既有骨架上下文 + 主角现状 + 最近剧情。空输入段直接跳过不占位。
     */
    fun buildExtensionUserInstruction(
        extensionContext: String,
        playerSnapshotText: String?,
        recentSummaries: String?
    ): String = buildString {
        append("基于以下既有大纲骨架与最新局势，续写下一段地区链。既有骨架不可改动，只输出新增地区。\n")

        append("\n$extensionContext\n")
        if (!playerSnapshotText.isNullOrBlank()) {
            append("\n## 主角当前状态（新段档位递进的基准）\n${playerSnapshotText}\n")
        }
        if (!recentSummaries.isNullOrBlank()) {
            append("\n## 最近剧情（已发生的事实，新段因果须与之自洽）\n${recentSummaries}\n")
        }

        append("\n现在开始续写新段地区链，按 system 约定的 JSON 格式输出。\n")
    }

    /**
     * 延伸上下文：既有大纲骨架的紧凑全量渲染（供续写 LLM 接续，不落任何注入链路）。
     * 与导演 A 注入节不同——这里渲染**全部**地区（含已走过的），因为续写需要完整前情；
     * 地区按 [已走过]/[当前]/[未启] 标记行进状态。
     * regions 损坏（空）返回 null：无法续写，调用方跳过延伸。
     */
    fun buildExtensionContext(entity: AdventureWorldOutlineEntity): String? {
        val regions = entity.regionList()
        if (regions.isEmpty()) return null
        return buildString {
            append("## 既有大纲骨架（不可改动，仅供接续）\n")
            append("书名：「${entity.title}」\n")
            append("全局终点（不可更改）：${entity.globalEndpoint}\n")
            entity.protagonistAnchor?.takeIf { it.isNotBlank() }?.let { append("主角锚：$it\n") }
            val lines = entity.mainLineList()
            append("既有跨区主线（延续兑现，不得删除）：\n")
            if (lines.isEmpty()) {
                append("（无）\n")
            } else {
                lines.forEachIndexed { i, line -> append("${i + 1}. $line\n") }
            }
            append("地区链（按行进顺序）：\n")
            regions.forEachIndexed { i, r ->
                val marker = when {
                    i < entity.currentRegionIndex -> "[已走过]"
                    i == entity.currentRegionIndex -> "[当前]"
                    else -> "[未启]"
                }
                append("${i + 1}. ${r.name}（${r.tier}）$marker\n")
                if (r.coreEvent.isNotBlank()) append("   核心事件：${r.coreEvent}；结束条件：${r.endCondition}；出口：${r.exit}\n")
                if (r.factions.isNotEmpty()) {
                    append("   势力：")
                    r.factions.forEach { f ->
                        append("${f.name}[${f.stance}]")
                        if (f.coreCast.isNotEmpty()) append("（核心配角：${f.coreCast.joinToString("、")}）")
                        if (f.secretPlan.isNotBlank()) append("（幕后计划：${f.secretPlan}）")
                        append("、")
                    }
                    append("\n")
                }
            }
        }
    }
}

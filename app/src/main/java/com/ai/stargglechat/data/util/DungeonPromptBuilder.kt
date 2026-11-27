// data/util/DungeonPromptBuilder.kt
package com.ai.stargglechat.data.util

/**
 * 完整副本生成 prompt 构建器（async14 独立调用：上一副本完成/冷启动时一次性生成，非每轮）。
 *
 * 设计哲学（结构层与血肉层分层）：
 * - 完整副本 = 脊骨：世界中预先建制完成（配角就位/矛盾运转中），主角作为旅行者后进场；
 * - 伏笔子副本 = 血肉：由导演层在副本骨架内照常埋设，本 prompt 不产出伏笔；
 * - 总纲仅注入导演层，主 LLM 不可见（防正文提前泄底终局）。
 * 注入外部的提示词禁止 emoji（外部系统对 emoji 报错），用纯文字标记替代。
 */
object DungeonPromptBuilder {

    /** 副本生成输入（各输入均可空降级，空段直接跳过不占位）。 */
    data class DungeonDesignInput(
        val genreGoalTemplate: String,      // 题材目标模板（GenrePromptConfig.getDungeonGoalTemplate）
        val worldFoundation: String? = null,   // 世界基础设定
        val playerSnapshotText: String? = null, // 主角状态快照（实力/财富/资产/势力/声望/人脉——实力与欲望真源）
        val userPreference: String? = null,    // 用户核心欲望
        val recentSummaries: String? = null,   // 最近剧情摘要（副本矛盾必须从中长出）
        val lastDungeonContext: String? = null, // 上一副本结算与未回收伏笔遗留
        val actorSchemesText: String? = null,  // 世界独立运转现状（各角色/势力当前谋划——副本矛盾的内生来源）
        val outlineContext: String? = null     // 全书大纲·当前地区段投影（WorldOutlinePromptBuilder.buildDungeonContext，副本按大纲当前地区生成）
    )

    /**
     * system prompt：副本策划师角色 + P0 设计原则 + 输出 JSON 契约 + brief 条目式要求。
     */
    fun buildSystemPrompt(input: DungeonDesignInput): String = buildString {
        append("""
### 角色设定
你是资深副本策划师（网文结构 + 游戏关卡设计双背景），为快节奏冒险游戏设计「完整副本」。
完整副本是预先建制的结构层容器：在世界中配角就位、矛盾早已运转，主角作为旅行者后进场——世界不针对主角，也不亏待主角。
副本终点定死为「获得感」：主角走完此副本后**永久获得什么**（境界跃迁/情感需求满足/关键资产），不是做完一件事即清零的事件。

### 设计总原则（强制）
1. **获得感锚定**：final_goal 定死为「获得什么」；completion_criteria 写成**可判定的具象事件**（第三方可见的事实，如「当众突破至筑基」「在双方亲友见证下确认关系」），禁止抽象形容（「变强」「感情更深」不合格）——完成条件将被逐轮对账。
2. **实力保底**：综合实力对账满足 主角+助力 > 反派（按输入的主角状态与配角实力定位逐项对账，写入 power_guarantee）；实力保底**仅是结算层的可赢性保证，不是过程轻松**——每场战斗/危机仍须险象环生，反转、极限求生、反杀是本副本的默认张力装置。
3. **世界内生**：副本矛盾必须从「世界设定+主角现状+最近剧情」中自然长出（现有矛盾的升级/既有伏笔的收束/世界局势的必然碰撞），禁止与当前剧情无关的随机关卡模板；配角各有自身欲望与价值支点（对照「世界独立运转现状」输入），禁止无支点献殷勤的工具人。
4. **阶段规划**：把最终目标拆为 3-5 个阶段（stages，如境界档/关系档/资产档），每阶段一个子目标——后续导演将按阶段锚定伏笔子副本；不同阶段给出各自的精简剧情走向。
5. **张力拉满**：事件流程中显式安排 反转 / 极限求生 / 反杀 / 爱恨情仇 至少三类张力装置，标注各装置落在哪个事件；风土人情与特色道具/装备按世界设定取材，服务而非装饰剧情。
6. **轮数预算**：round_budget 预估副本总轮数（参考：一轮=一章约2000字正文；按阶段数 x 每阶段4-6轮估算，总预算 12-30 轮），副本须在预算内可完成。

${input.genreGoalTemplate}

### 输出格式（严格 JSON，禁止输出 JSON 之外的任何文字）
{"dungeon":{"title":"副本名≤12字","final_goal":"最终目标（获得什么，≤40字）","completion_criteria":"完成条件（可判定具象事件，≤60字）","power_guarantee":"实力保底对账（主角+助力 vs 反派，≤80字）","entry_hook":"引子（把主角引进副本的事件或NPC钩子，≤80字，须与最近剧情衔接）","stages":["阶段名:子目标≤20字","..."],"round_budget":18,"brief":"1500-2000字条目式总纲","region_action":"stay或advance"}}

### region_action 判定（全书大纲联动）
仅当输入含「全书大纲·当前地区段」时执行判定，否则 region_action 固定写 "stay"：
- 对照「地区结束条件」与「最近剧情」逐条核对：当前地区本篇核心事件尚未达成 → region_action="stay"，本副本服务当前地区的本篇核心事件；
- 当前地区本篇核心事件已按最近剧情达成（结束条件的具象事件已发生）→ region_action="advance"，本副本按「下一地区」设计开局副本（获得感目标按下一地区档位与本篇核心事件锚定，引子写主角向下一地区迁徙的动因）。

### brief 条目式总纲要求
高信息密度、文字精悍、**不要求通顺**，禁止散文腔与总结腔。条目化组织，必须覆盖以下板块：
【背景与矛盾源】副本矛盾的起因与现状（主角进场前已在运转）
【配角阵容】反派/助力/中立逐一分条：姓名 | 实力定位 | 自身欲望 | 价值支点（为何与主角产生交集/为何助力） | 与主角的初始关系
【事件流程】按阶段列关键事件与转折点（事件名+一句话推进）
【特色道具与装备】名称 | 来历 | 用途 | 与哪个事件绑定
【风土人情】副本所在地域的规则/习俗/禁忌（影响主角行动的硬规则）
【张力装置点位】反转/极限求生/反杀/爱恨情仇各落在哪个事件、一句话写明反转前后信息差
【各阶段精简剧情】每阶段2-4句：进入条件、核心冲突、阶段结算（获得什么）
"""
        )
    }

    /**
     * user 消息层：输入数据区 + 开始指令。空输入段直接跳过不占位（与导演层共享上下文的裁剪口径一致）。
     */
    fun buildUserInstruction(input: DungeonDesignInput): String = buildString {
        append("基于以下世界与主角现状，设计完整副本。所有设定必须与输入自洽，禁止凭空另起炉灶。\n")

        if (!input.worldFoundation.isNullOrBlank()) {
            append("\n## 世界基础设定\n${input.worldFoundation}\n")
        }
        if (!input.playerSnapshotText.isNullOrBlank()) {
            append("\n## 主角当前状态（实力与资产真源，实力保底对账的基准）\n${input.playerSnapshotText}\n")
        }
        if (!input.userPreference.isNullOrBlank()) {
            append("\n## 用户核心欲望（副本终点须服务此欲望的满足）\n${input.userPreference}\n")
        }
        if (!input.recentSummaries.isNullOrBlank()) {
            append("\n## 最近剧情（副本矛盾从这里自然长出，引子须与之衔接）\n${input.recentSummaries}\n")
        }
        if (!input.lastDungeonContext.isNullOrBlank()) {
            append("\n## 上一副本结算与遗留（未回收伏笔可择机编入本副本收束，禁止无视遗留另起炉灶）\n${input.lastDungeonContext}\n")
        }
        if (!input.actorSchemesText.isNullOrBlank()) {
            append("\n## 世界独立运转现状（各角色/势力当前谋划，配角阵容与矛盾源优先从中取材）\n${input.actorSchemesText}\n")
        }
        if (!input.outlineContext.isNullOrBlank()) {
            // 自带「## 全书大纲·当前地区段」节头（WorldOutlinePromptBuilder.buildDungeonContext 产出），直接追加
            append("\n${input.outlineContext}\n")
        }

        append("\n现在开始设计完整副本，按 system 约定的 JSON 格式输出。\n")
    }

    /**
     * 导演层注入节：完整副本设定（仅导演 A/B 可见，主 LLM 不注入——防正文提前泄底终局）。
     *
     * 包含：核心设定四元组 + 阶段规划（当前阶段标记）+ 轮数预算与剩余 + 保险丝（预算临近时硬收敛文案）。
     * 轮数用量按 [activatedRound] 与 currentRound 差值实时计算，不依赖持久化累加。
     *
     * @param entity 活跃副本（调用方保证 status=ACTIVE）
     * @param currentRound 当前轮次（与 activatedRound 同口径）
     */
    fun buildDirectorDungeonSection(entity: com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity, currentRound: Long): String = buildString {
        val stages = entity.stageList()
        val roundsUsed = entity.activatedRound?.let { (currentRound - it).coerceAtLeast(0).toInt() } ?: 0
        val roundsLeft = (entity.roundBudget - roundsUsed).coerceAtLeast(0)

        append("## 完整副本设定（导演专属）\n")
        append("当前副本：「${entity.title}」\n")
        append("最终目标：${entity.finalGoal}\n")
        append("完成条件：${entity.completionCriteria}\n")
        entity.powerGuarantee?.takeIf { it.isNotBlank() }?.let { append("实力保底：$it（实力保底仅是结算层可赢性保证，非过程轻松——每场战斗/危机仍须险象环生，反转/极限求生/反杀照常设计）\n") }
        entity.entryHook?.takeIf { it.isNotBlank() }?.let { append("引子：$it（副本刚激活时优先以引子事件自然开场，禁止生硬传送）\n") }

        if (stages.isNotEmpty()) {
            append("阶段规划（当前第 ${entity.currentStageIndex + 1}/${stages.size} 阶段）：\n")
            stages.forEachIndexed { i, stage ->
                val marker = if (i == entity.currentStageIndex) " ←当前" else ""
                append("${i + 1}. $stage$marker\n")
            }
            append("弧线方向与本章指导须服务当前阶段子目标；当前阶段完成后向下一阶段推进。\n")
        }

        append("副本轮数预算：总 ${entity.roundBudget} 轮，已用约 $roundsUsed 轮，剩余约 $roundsLeft 轮。\n")
        if (roundsLeft <= 2) {
            append("**副本预算保险丝（强制）**：副本轮数已临近预算上限，弧线方向与本章指导须立即向完成条件收敛——未来 ${roundsLeft.coerceAtLeast(1)} 轮内抵达终局（完成条件兑现），禁止再开启新的支线或铺垫。\n")
        }
        append("伏笔子副本围绕当前阶段小目标埋设与回收；正文与角色对白禁止提前泄露未到阶段的终局信息。\n\n")
    }
}

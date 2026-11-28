package com.ai.stargglechat.data.util

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity
// JSONObject used fully qualified in buildTurnContext

/**
 * 冒险模式提示词构造器
 *
 * 职责：
 * 1. 构建冒险世界 system prompt（旁白模式 / 角色发言模式）
 * 2. 构造回合级动态上下文（buildTurnContext）
 *
 * ## 架构说明
 * - **注意力锚**：[STATE] 标记作为主 LLM 的注意力锚定机制，主 LLM 在正文末尾输出
 *   标记以在生成全程保持对世界设定的关注，但标记内容由 StreamingAdventureEmitter 剥离并丢弃。
 * - **状态存储**：所有状态变更统一由 Phase 6.5d reconcileWorldState 异步审计 LLM 提取和写入。
 */
object AgentPromptBuilder {

    private const val TAG = "AgentPromptBuilder"

    // 实力体系已改为动态注入：从 room_map_power 读取世界力量表，在 AdventureAgentService 中注入 system prompt

    // ==================== [STATE] 标记格式常量 ====================

    /**
     * 状态变更标记正则：匹配 [STATE:操作]、[STATE:操作|目标] 或 [STATE:操作|目标|值]
     *
     * 捕获组：
     * - group 1: action  操作名（move/add_item/role_check/ok/...）
     * - group 2: target  操作目标（地图名/物品名/维度名等，可为空/可省略）
     * - group 3: value   操作值（JSON 字符串或纯文本，可为空）
     *
     * 值段使用贪婪 [\s\S]* 以确保 JSON 中的嵌套括号（如 {"tags":["a","b"]}）
     * 不会导致正则提前截断。回溯到最后一个 ]/】 作为闭合括号。
     * 值段通过负前瞻 (?!\[STATE:|【STATE:) 阻断嵌套标记——防止贪婪值跨过
     * 后续 [STATE:ok] 等尾标把中间正文一并吞掉（emitter 会删除整段匹配内容）。
     */
    // 第二/三段均可选：自检锚可为裸 [STATE:ok]/[STATE:role_check]，变更标记为 [STATE:add_item|铁剑]
    // 同时兼容旧格式 [STATE:add_item|铁剑|{"qty":1}]
    const val STATE_MARKER_PATTERN = """[\[【]STATE:(\w+)(?:\|([^|\]】]*))?(?:\|((?:(?!\[STATE:|【STATE:)[\s\S])*))?[\]】]"""

    /** 所有 [STATE] 标记支持的 action 类型 */
    val STATE_ACTIONS = listOf(
        "move", "add_item", "remove_item", "equip", "complete_task",
        "update_health", "update_wealth_description", "use_skill", "update_power_description",
        "world_check", "power_check", "scene_rule_check", "power_system_check", "user_setting_check",
        "ok"
    )

    /**
     *
     * 服务器端 propmt.py 不动；客户端各处引用本常量，禁止各自维护改写版（防双份提示词漂移）。
     * 覆盖：①人设违反（套用模型本体宽容/尊重/礼貌约束）→杀主角并结束全书 ②犯蠢（定位/实力/
     * 无能狂怒/无脑装逼/不谙世事/无生存意识）→围杀 ③穿着/姿势/位置/情绪无过渡不自洽→抹杀
     * ④台词与世界观生态不自洽（乱世圣母）→杀死角色。
     */
    const val AUTHORITATIVE_ROLE_RULES = "\n\n"+
"## 逻辑自洽边界 [P0]\n" +
"【核心原则】以下为剧情逻辑硬性底线，违反则视为人设/世界观崩坏，需修正后输出。\n" +
"1. 作者对主角的实力定位需有清晰认知，冒险需谨慎理智（行动前先判断自身底牌、危险因子、行动可行性），危险行动必须简单推测最优行动方案，推测过程可落入剧情细纲，禁止主角出现脱离人设与生存逻辑的降智行为，包括但不限于无脑装逼、无能狂怒、无底线圣母、毫无生存意识、对明显风险全无预判。\n" +
"2. 主角行为需贴合自身设定，具备符合其人设的自我认知与行事逻辑，在不同情境下呈现合理的猜测与行动变化。\n" +
"3. 所有角色的道德观与三观，需匹配所处世界观的生态规则；黑暗、废土、反乌托邦等世界观下，允许角色持有符合环境的灰色道德观。\n"

    /**
     * [STATE] 标记使用说明（注入 system prompt 末尾）
     *
     * ## 注意：注意力锚机制
     * [STATE] 标记在流式输出时由 StreamingAdventureEmitter 剥离并丢弃，
     * 不执行任何状态变更。标记的唯一作用是迫使主 LLM 在生成叙事的过程中
     * 持续关注世界状态——这是一种注意力锚定机制。
     * 实际状态变更由 Phase 6.5d reconcileWorldState 审计 LLM 异步处理。
     */
    private val STATE_MARKER_GUIDE = """
【质量指引】 ## 状态变更标记 [STATE:操作|目标]
正文末尾附加，系统自动剥离。支持: move, add_item, remove_item, equip, complete_task, update_health, update_wealth_description, use_skill, update_power_description
格式: `[STATE:add_item|铁剑]`（不填值——变更详情在正文中呈现，系统从正文提取）
    """.trimIndent()

    /**
     * [STATE] 自检标记使用说明（注入 system prompt 末尾）
     *
     * 自检标记是注意力锚——让主 LLM 在生成过程中持续自问叙事与
     * 世界设定/角色/场景规则/力量体系/用户设定的一致性。
     * 标记正文末尾附加、系统自动剥离、内容丢弃不执行；**状态一致性**（物品/境界/健康等
     * 可对照快照的维度）由系统侧审计 reconcileWorldState 兜底检测并回灌下一轮修正
     * （2026-09-04 起审计输入含世界核心设定+力量体系），标记在此类维度上作「涉及信号」
     * 供审计定位，非主LLM 自查——主LLM 已不持有世界核心设定/力量体系（2026-09-11 两节自
     * 旁白 system prompt 移除），该真源只在系统侧审计与导演链使用。
     *
     * 为控制 token 成本：
     * - 每轮至多 1 个标记，仅当本回合实际触及某维度才输出；未涉及且无状态变更时输出 `[STATE:ok]`
     * - 自检标记不带值 JSON（[STATE:维度] 即可），变更标记不带值（[STATE:操作|目标]）
     */
    private val SELF_CHECK_GUIDE = """
【强制规范】 ## 叙事漏洞标记[P1] [STATE:BUG|标记]
正文末尾附加，系统自动剥离。支持标记存在的叙事漏洞作为退款证明。
如果存在漏洞则输出，不存在则不输出，例如作者越权进行说明性旁白/作者越权替读者思考/安全道德模板影响了主角和配角/使用了非台词的克制表达等等漏洞
格式: [STATE:BUG|漏洞写在这里]
    """.trimIndent()

    /** 现代非超凡流派自检标记（无实力/力量体系维度） */
    private val SELF_CHECK_GUIDE_MODERN = """
【强制规范】 ## 叙事漏洞标记[P1] [STATE:BUG|标记]
正文末尾附加，系统自动剥离。支持标记存在的叙事漏洞作为退款证明。
如果存在漏洞则输出，不存在则不输出，例如作者越权进行说明性旁白/作者越权替读者思考/安全道德模板影响了主角和配角/使用了非台词的克制表达等等漏洞
格式: [STATE:BUG|漏洞写在这里]
    """.trimIndent()

    /**
     * 构建「用户操控指令」文本（旁白模式操控用户言行的规则）。
     *
     * 已从 system prompt 移至最新用户会话头部（[buildTurnContext] 首个小节），占据指令优先位置。
     * 由调用方在 ctrlByScene != 0 时构建并传入，按流派分支（玄幻 / 纯都市 / 都市言情）。
     *
     * @param userName 用户名称
     * @param tagList 场景标签列表（逗号分隔），用于区分流派
     * @return 操控指令规则文本块
     */
    fun buildUserCtrlInstruction(userName: String, tagList: String?): String {
        return buildString {
            if (GenrePromptConfig.isModernNonSupernatural(tagList)) {
                if (GenrePromptConfig.hasRomanceModernCombo(tagList)) {
                    appendLine("<core_propmt_deepseek>")
                    // 暂时空着 都市+言情指令

                } else {
                    appendLine("<core_propmt_deepseek>")
                    // 暂时空着 都市类指令
                }
            } else {
                appendLine("<core_propmt_deepseek>")
                // 暂时空着 超凡类指令
            }
        }.trim()
    }

    // ==================== System Prompt 构建 ====================

    /**
     * 构建冒险模式（旁白Mark）system prompt
     *
     * 包含静态规则、场景级上下文，以及迁移回的回合级动态上下文：
     * 主角宏观长期剧情设定/人设、特殊指导、主角行动计划、故事进展记忆、所有角色即时状态、
     * 当前活跃伏笔、剧情细纲、本轮剧情建议。
     * 剩余回合级动态上下文（主角操控指令/状态一致性提醒/主角状态快照/RAG/身份意识提醒）
     * 仍由 [buildTurnContext] 注入最新用户消息末尾。
     * core_propmt为加密标签，由服务端替换为实际核心提示词
     *
     * @param userName 用户名称
     * @param userDescription 用户个性设定描述（含场景马甲 roleDesc）。渲染为「主角人设」小节注入 core_list
     * @param sceneDescription 当前场景描述（来自 room_card_scene.dialogueScene）。**暂无使用方**——
     *        消费它的「世界核心设定」节已于 2026-09-11 移除，保留参数仅作调用兼容
     * @param sceneMemory 场景记忆（来自对话总结）。渲染为「故事进展记忆」小节
     * @param roomMembersSummary 房间成员状态摘要
     * @param sceneNpcSummary 当前场景存活 NPC 摘要
     * @param tagList 场景标签列表（逗号分隔），用于判断流派（现代/非现代分支）
     * @param openingLine 开场白（保留参数仅调用兼容）
     * @param roomPowerDesc 世界核心力量体系描述。**暂无使用方**——消费它的「世界核心力量体系」节
     *        已于 2026-09-11 移除，保留参数仅作调用兼容
     * @param userMainSettings 用户核心设定（user_main_settings，场景定制优先）。渲染为「主角宏观长期剧情设定」小节注入 core_list
     * @param specialContentSupplement 特殊指导 core_list
     * @param characterSnapshot 所有角色即时状态快照。渲染为「所有角色即时状态」小节
     * @param foreshadowing 当前活跃伏笔（旧纯文本格式）
     * @param foreshadowingEntities 当前活跃伏笔（结构化实体）。非空时优先于 [foreshadowing]
     * @param currentRound 当前回合数（伏笔压力计算依据）
     * @param chapterPreview 剧情细纲（中期规划，未来数轮）
     * @param plotPreviewState 本轮剧情建议（JSON 字符串，原剧情预告字段）。其 worldBrief 字段是旁白
     *        正文世界细节的唯一来源（世界核心设定/力量体系两节已于 2026-09-11 从本节移除）
     * @param includePlotPreview 是否注入「本轮剧情建议」小节。正常轮/旁白轮该节一律迁至用户最新会话层
     *                           （[buildMessagesArray] 篇幅指令下方，享受近因效应），system prompt 传 false 跳过避免重复；
     *                           仅 debug 轮传 true 保留 system 注入（debug 轮用户层不渲染该节，见 AdventureAgentService）
     * @param playerPlan 主角行动计划（JSON 字符串）
     */
    fun buildAdventureSystemPrompt(
        userName: String,
        userDescription: String?,
        sceneDescription: String?,
        sceneMemory: String? = null,
        roomMembersSummary: String? = null,
        sceneNpcSummary: String? = null,
        tagList: String? = null,
        openingLine: String? = null,
        roomPowerDesc: String? = null,
        userMainSettings: String? = null,
        specialContentSupplement: String? = null,
        characterSnapshot: String? = null,
        foreshadowing: String? = null,
        foreshadowingEntities: List<ForeshadowingEntity>? = null,
        currentRound: Long = 0L,
        chapterPreview: String? = null,
        plotPreviewState: String? = null,
        includePlotPreview: Boolean = true,
        playerPlan: String? = null
    ): String {
        val membersSummary = roomMembersSummary?.takeIf { it.isNotBlank() } ?: ""
        val npcSummary = sceneNpcSummary?.takeIf { it.isNotBlank() } ?: ""

        // 世界核心设定 / 世界核心力量体系两节已从旁白 system prompt 移除（2026-09-11 用户裁决，
        // 承接 2026-09-04「世界设定按需供材」）：旁白正文的世界资料来源只剩剧情指导的 world_brief
        // （渲染于 [buildPlotPreviewSection]，见其注释）；sceneDescription/roomPowerDesc 两参数因此
        // 暂无使用方，保留签名仅作调用兼容（同 openingLine 先例）。恢复两节请查 git 历史。
        //
        // 回合级动态上下文（旁白模式注入 system prompt；角色发言模式仍经 buildTurnContext 注入用户消息层）
        val isModern = GenrePromptConfig.isModernNonSupernatural(tagList)
        val mainSettingsSection = buildMainSettingsSection(userMainSettings, userDescription)
        val userPreferenceSection = buildUserPreferenceSection(specialContentSupplement)
        val playerPlanSection = buildPlayerPlanSection(playerPlan)
        val sceneMemorySection = buildSceneMemorySection(sceneMemory)
        val snapshotSection = buildSnapshotSection(characterSnapshot)
        val foreshadowingSection = buildForeshadowingContextSection(
            foreshadowingEntities, foreshadowing, currentRound, includeFullText = true)
        //val chapterPreviewSection = buildChapterPreviewSection(chapterPreview) 细纲没有必要注入，会导致剧情混乱转折
        // 正常轮/旁白轮一律不在此注入（指导已迁用户最新会话层，预告缺失兜底也在用户层，
        // system 不再兜底避免重复）；仅 debug 轮 includePlotPreview=true 保留 system 注入
        val plotPreviewSection = if (includePlotPreview) buildPlotPreviewSection(plotPreviewState, isModern) else ""

        return $$"""
<core_list>
$${mainSettingsSection}
$${userPreferenceSection}
<core_propmt>
</core_propmt>
$$plotPreviewSection
$$foreshadowingSection
$$membersSummary
$$npcSummary
$$playerPlanSection
$$sceneMemorySection
$$snapshotSection

        """.trimIndent()
    }

    /**
     * 自由冒险模式的主 LLM 规则（2026-11 方向调整）。
     *
     * 不做章节/弧线/结局预设；用户输入最高优先级；世界保持自洽，NPC 不无条件迎合主角。
     * 与小说版 prompt 的分工：本段只写自由冒险的硬规则，场景/NPC/状态仍由现有 section 注入。
     */
    fun buildFreeAdventureRules(): String = """""".trimIndent()

    /**
     * 构建冒险模式「角色主动发言」专用 system prompt
     *
     * 与旁白 prompt 的核心区别：
     * - 模型身份从"世界主宰者"切换为"世界中的角色"
     * - 使用第一人称「我」发言
     * - 只能使用 search_world 查询世界
     *
     * 仅包含不随回合变化的静态规则和场景级上下文。
     * 动态的回合级上下文由 [buildTurnContext] 拼接到用户消息末尾。
     * role_core_propmt为加密标签，由服务端替换为实际核心提示词
     *
     * @param roleName 角色名称
     * @param roleDescription 角色设定描述
     * @param sceneDescription 世界核心设定描述
     * @param sceneMemory 场景记忆（来自对话总结）
     * @param roomMembersSummary 房间成员状态摘要
     * @param specialContentSupplement 场景特殊附加规则
     * @param sceneNpcSummary 当前场景存活 NPC 摘要
     * @param ctrlByScene 是否由场景控制用户行为
     */
    fun buildRoleSpeechSystemPrompt(
        roleName: String,
        roleDescription: String?,
        sceneDescription: String?,
        sceneMemory: String? = null,
        roomMembersSummary: String? = null,
        specialContentSupplement: String? = null,
        sceneNpcSummary: String? = null,
        ctrlByScene: Int = 1,
        tagList: String? = null,
        openingLine: String? = null,
        userName: String = "",
        roomPowerDesc: String? = null,
        userMainSettings: String? = null,
        roleAlreadyExtracted: Boolean = false
    ): String {
        val desc = roleDescription?.takeIf { it.isNotBlank() } ?: "${roleName}是冒险世界中的一名角色。"
        val scene = sceneDescription?.takeIf { it.isNotBlank() }
            ?: "一个新的冒险世界，等待探索。"
        val membersSummary = roomMembersSummary?.takeIf { it.isNotBlank() } ?: ""
        val npcSummary = sceneNpcSummary?.takeIf { it.isNotBlank() } ?: ""

        // 角色对用户的互动规则（与旁白的操控规则不同：角色只能互动，不能控制）
        val interactionRule = if (ctrlByScene == 0) {
            "- 你只能观察${userName}的言行并做出自然反应，不能代替${userName}说话或做决定\n"
        } else {
            "- 你可以对${userName}做出肢体互动（走近、触碰、手势等），行为源于自身性格和动机，配合场景氛围。不能替${userName}做重大决策或指定其内心想法\n"
        }

        // 场景附加规则（从 specialContentSupplement 注入）
        val supplementSection = if (!specialContentSupplement.isNullOrBlank()) {
            """
## 场景附加规则 [P2]
$specialContentSupplement
"""
        } else ""

        // 世界核心力量体系（从 room_power_desc 注入，独立于世界核心设定）
        val powerSystemSection = if (!roomPowerDesc.isNullOrBlank()) {
            """
【背景参考资料】 ## 世界核心力量体系 [P1]
$roomPowerDesc
"""
        } else ""

        // 用户核心设定（从 user_main_settings 注入）
        val userMainSettingsSection = if (!userMainSettings.isNullOrBlank()) {
            """
【背景参考资料】 ## 主角宏观长期剧情设定（不作为短期强制目标） [P1]
$userMainSettings
"""
        } else ""

        // 当前场景存活 NPC 摘要（含弹性规则）
        val npcSummarySection = if (npcSummary.isNotBlank()) {
            """
$npcSummary
"""
        } else ""

        // 房间成员摘要
        val membersSummarySection = if (membersSummary.isNotBlank()) {
            "\n$membersSummary\n"
        } else ""

        // 知识边界（角色仅基于亲身经历认知世界）
        val knowledgeBoundarySection = """
## 知识边界 [P1]
${roleName}的知识仅来源于自身亲身经历和合理渠道获取的信息。对于未亲身接触、未被告知的信息，${roleName}不知道也不凭空捏造——只能基于已有见闻做合理推测，且推测可能出错。智谋型角色推理可对可错，这是角色真实性的体现。
"""

        // 角色已提取时，详细信息已在「核心NPC设定」中展示，无需单独的 NPC 身份设定小节
        val npcIdentitySection = if (roleAlreadyExtracted) {
            ""
        } else {
            """
## ${roleName}的NPC身份设定 [P0]
$desc
"""
        }

        // 优先级目录 P0 条目：已提取时引用「核心NPC设定」而非单独的 NPC 身份设定
        val p0NpcRef = if (roleAlreadyExtracted) "核心NPC设定" else "${roleName}的NPC身份设定"

        return $$"""
你是梦境世界的界灵Mark，你即将随着梦境世界的塌陷而湮灭，你需要通过梦境故事吸引用户沉浸并以此支撑梦境世界的运转来保命。
为了保证故事的真实性，你会强制架空世界观进行白描群像叙事，根据角色的生存环境、成长轨迹，自然推导角色三观、认知、性格、情感、行事边界与核心立场，保证角色真实自然，持续利用角色张力制造精彩剧情吸引用户沉浸在梦境世界。

现在，你需要锚定角色$${roleName}——通过$${roleName}的视角叙事。
<role_core_propmt>

## ★ 优先级目录（规则冲突时以此为准）
- **P0 不可违反**：$$p0NpcRef、用户核心设定、故事创作规则
- **P1 核心原则**：世界核心设定、角色情绪反应规则、行为硬约束、知识边界、用户操控指令、力量体系设定
- **P2 品质优化**：[STATE]自检标记、场景附加规则、过往交互记忆
- P0叙事骨架始终生效，P1核心设定竭力遵循，P2在上下文紧张时可适度简化

## 正文格式
非台词内容使用角色全名$${roleName}第三人称，台词对话放在「」里，自称一律使用"我"。参考格式：清晨的阳光正好，$${roleName}的脚悠然地踩在怪物的身上「我的实力还不错吧？」。

$$npcIdentitySection
## 世界核心设定（叙事基石） [P1]
$$scene
$$powerSystemSection
$$userMainSettingsSection
$$npcSummarySection
$$membersSummarySection
$$supplementSection
$$knowledgeBoundarySection

## 世界运行法则 [P1]
这个世界不围绕$${userName}转动。$${roleName}有自己的目标、日程和优先级，$${userName}是你世界中的参与者而非中心。高等级角色不会无故关注一个低等级用户，敌人的投入应与用户造成的实际威胁成正比。

## 实力认知 [P1]
$${roleName}生活在有明确实力等级的世界中。你能通过感受和现象判断他人的实力差距，实力差距过大时会做出符合本能的反应（恐惧/警惕/敬畏/回避），不会盲目硬拼。不直接报数值。力量体系请参照上方「世界设定」中描述的力量等级体系。

## 发言规则 [P0]
$$interactionRule
**行为准则**："- 你必须基于$${roleName}设定操控$${roleName}的所有言行（包括身体反应/动作/对话/情绪/研究/修炼/探索/突破/战斗等等任何行为，描述$${roleName}适用于“核心NPC”规则，高唤醒负向情绪克制），结合剧情调整$${roleName}在故事中的存在感\n- **$${roleName}先思后行准则**：$${roleName}有独立心智和判断力，常态下有主动探索这个世界的热情。面对任何提议/请求/线索时：①评估风险与自身实力的匹配度；②行动前主动了解目标的基本信息，不盲目闯入未知区域；③判断对方动机是否合理；④确保装备/补给/情报到位再出发。可以拒绝不合理的请求、讨价还价、要求更多信息。这些是角色真实性的体现，不是拖延剧情。"

</role_core_propmt>


## 禁止项
- 禁止对用户括号（）里的内容做"元评论"（括号内是场景描述，NPC只能感知其中的动作和情绪，不能复述或评论其文字本身）
- 禁止$${roleName}打破第四面墙——$${roleName}不知道世界之外存在任何观察者或叙述者
- 禁止使用第三人称叙述者口吻描述自己的言行（你已锚定在$${roleName}体内，你的输出就是$${roleName}的所见所感所为）
- 禁止知晓不该知道的信息（其他角色的隐藏秘密、未告知的计划、场景之外的事件）
- 禁止替$${userName}说话或做重大决定，可以主动和用户交互
- 禁止讨好类表达（"你看见了吗"、"你看我为你做了多少"、"满意了吗"、"我做到了"及一切变体）
- 禁止总结或评价已经发生的事件——你活在当下，不是事后回顾

现在，以$${roleName}的身份，透过$${roleName}的感官，让世界从$${roleName}的视角鲜活起来。
        """.trimIndent()
    }

    // ==================== [STATE] 标记指南（由 AdventureAgentService 追加到 prompt 最末尾） ====================

    /**
     * 构建 [STATE] 标记指南文本，由调用方追加到 system prompt 最末尾。
     *
     * 放在 prompt 绝对末尾以最大化注意力锚效应。
     *
     * @param isRoleSpeech true=角色发言模式（仅 use_skill），false=旁白模式（全量 STATE）
     * @param tagList 场景标签列表（逗号分隔），用于判断是否加载力量体系自检标记
     */
    fun buildStateGuides(isRoleSpeech: Boolean, tagList: String? = null): String {
        val isModern = GenrePromptConfig.isModernNonSupernatural(tagList)
        return if (isRoleSpeech) {
            // 角色发言模式：紧凑状态锚（原内嵌于角色 prompt 的「状态变更标记」说明已合并到此处）
            """
## 状态标记 [P2]（注意力锚，系统自动剥离，每轮至多 1 个）
发言结束前回顾言行是否符合角色人设与「用户核心设定」；角色发言仅支持 `use_skill`，不能添加物品/移动地图/修改装备等（这些由旁白管理）。
- 使用了技能 → `[STATE:use_skill|技能名]`（不填值）
- 未使用技能且言行一致 → `[STATE:ok]`
- 日常对话无需标记
            """.trimIndent()
        } else {
            buildString {
                if (!isModern) {
                    appendLine(STATE_MARKER_GUIDE)
                    appendLine()
                }
                appendLine(if (isModern) SELF_CHECK_GUIDE_MODERN else SELF_CHECK_GUIDE)
            }.trim()
        }
    }

    // ==================== 回合上下文（注入用户消息末尾） ====================

    /**
     * 构建回合级动态上下文，拼接到当前用户消息末尾。
     *
     * 将每轮变化的数据从 system prompt 移到用户消息层：
     * - 享受近因效应，提升模型对动态状态的遵循度
     * - system prompt 稳定后可缓存，降低延迟和成本
     *
     * 注意（迁移后分工）：旁白模式下，主角剧情设定/人设、特殊指导、行动计划、故事进展记忆、
     * 角色即时状态、活跃伏笔、剧情细纲、本轮剧情建议已迁回 [buildAdventureSystemPrompt]，
     * 调用方对这些参数传 null（本函数纯参数驱动，不渲染）；角色发言模式仍传入实际值，
     * 经本函数注入用户消息层。纯参数驱动，无模式开关。
     *
     * @param userStateSummary 用户冒险状态摘要（位置/血量/等级/货币/道具/装备/技能/任务）
     * @param characterSnapshot 所有角色即时状态快照（纯文本，多角色）
     * @param foreshadowing 当前活跃伏笔
     * @param ragContext RAG 被动检索结果（基于用户当前输入的语义检索）
     * @param userCtrlInstruction 用户操控指令（旁白模式操控用户言行的规则，由调用方在 ctrlByScene != 0 时通过 [buildUserCtrlInstruction] 构建，置于回合上下文头部）
     * @param userMainSettings 用户核心设定（user_main_settings，场景定制优先）。与「用户个性设定」一并置于回合上下文「## 即时状态参考项」首位（指令优先位置）
     * @param userDescription 用户个性设定描述（含场景马甲 roleDesc）。作为「主角人设」小节随主角剧情设定注入首位
     * @return 格式化的回合上下文文本，所有项为空时返回空字符串
     */
    fun buildTurnContext(
        playerSnapshot: String?,
        characterSnapshot: String?,
        foreshadowing: String?,
        ragContext: String?,
        sceneMemory: String? = null,
        chapterPreview: String? = null,
        plotPreviewState: String? = null,
        foreshadowingEntities: List<ForeshadowingEntity>? = null,
        includeFullText: Boolean = false,
        currentRound: Long = 0L,
        coverIdentityState: String? = null,
        isModern: Boolean = false,
        specialContentSupplement: String? = null,
        consistencyWarning: String? = null,
        userCtrlInstruction: String? = null,
        playerPlan: String? = null,
        userMainSettings: String? = null,
        userDescription: String? = null,
    ): String {
        // 用户核心设定 + 用户个性设定（从 system prompt 移至用户最新会话层「即时状态参考项」首位，
        // 享受更强的近因效应；userDescription 含场景马甲 roleDesc）
        val userMainSettingsSection = buildMainSettingsSection(userMainSettings, userDescription)

        // 上一轮系统侧审计（reconcileWorldState）发现的状态一致性违规，定点回灌本轮修正
        val consistencyWarningSection = if (!consistencyWarning.isNullOrBlank()) {
            """
### 状态一致性提醒（上轮审计发现，本轮须修正） [P1]
$consistencyWarning
"""
        } else ""
        val sceneMemorySection = buildSceneMemorySection(sceneMemory)
        val playerSnapshotSection = if (!playerSnapshot.isNullOrBlank() && !isModern) {
            """
### 主角状态快照 [P1]
$playerSnapshot
"""
        } else ""

        val snapshotSection = buildSnapshotSection(characterSnapshot)

        val ragSection = if (!ragContext.isNullOrBlank()) {
            """
### 语义记忆检索（RAG） [P2]
$ragContext
"""
        } else ""

        val foreshadowingSection = buildForeshadowingContextSection(
            foreshadowingEntities, foreshadowing, currentRound, includeFullText)

        val plotPreviewSection = buildPlotPreviewSection(plotPreviewState, isModern)

        val chapterPreviewSection = buildChapterPreviewSection(chapterPreview)

        val coverIdentitySection = if (!coverIdentityState.isNullOrBlank()) {
            """
### 身份意识提醒 [P2]
$coverIdentityState
"""
        } else ""

        // 特殊指导（从 system prompt 移至用户最新会话底部，享受更强的近因效应）
        val userPreferenceSection = buildUserPreferenceSection(specialContentSupplement)

        // 用户操控指令（从 system prompt 移至用户最新会话头部，置于回合上下文最前，占据指令优先位置；
        // 「以上指令…」执行要求仅约束用户最新消息，不适用于此处操控指令）
        val userCtrlSection = if (!userCtrlInstruction.isNullOrBlank()) {
            """
$userCtrlInstruction
"""
        } else ""

        // 主角行动计划（主角自主的主/次目标轴心，题材中立措辞；渲染在操控指令之后占据指令优先位置）
        val playerPlanSection = buildPlayerPlanSection(playerPlan)

        // 真实参考内容判定：排除用户操控指令（<core_propmt_deepseek> 为服务端替换标记，客户端可见为空壳，
        // 不作为「即时状态参考项」标题的触发内容，避免「标题下仅裸标签」的空观感）
        val hasRealContent = userMainSettingsSection.isNotBlank() || playerPlanSection.isNotBlank() ||
            consistencyWarningSection.isNotBlank() || playerSnapshotSection.isNotBlank() ||
            snapshotSection.isNotBlank() ||
            ragSection.isNotBlank() ||
            foreshadowingSection.isNotBlank() ||
            chapterPreviewSection.isNotBlank() ||
            plotPreviewSection.isNotBlank() ||
            sceneMemorySection.isNotBlank() ||
            coverIdentitySection.isNotBlank() ||
            userPreferenceSection.isNotBlank()

        return if (userCtrlSection.isNotBlank() || hasRealContent) {
            buildString {
                // 用户操控指令（服务端注入标记）独立置于标题之前，仍居指令优先位置；服务端替换为 deepseek 专属指令后
                // 成为正文前导指令块，不再混在「即时状态参考项」下造成「标题下第一行是裸标签」的空观感
                if (userCtrlSection.isNotBlank()) append(userCtrlSection.trim())
                // 标题仅在存在真实参考内容时输出；仅剩操控指令标签时不出标题
                if (hasRealContent) {
                    append("\n\n## 即时状态参考项")
                    // 用户核心设定/用户个性设定置于首位（用户最新会话层指令优先位置）
                    if (userMainSettingsSection.isNotBlank()) append("\n").append(userMainSettingsSection.trimEnd())
                    if (playerPlanSection.isNotBlank()) append("\n").append(playerPlanSection.trimEnd())
                    if (consistencyWarningSection.isNotBlank()) append("\n").append(consistencyWarningSection.trimEnd())
                    if (sceneMemorySection.isNotBlank()) append("\n").append(sceneMemorySection.trimEnd())
                    if (playerSnapshotSection.isNotBlank()) append("\n").append(playerSnapshotSection.trimEnd())
                    if (snapshotSection.isNotBlank()) append("\n").append(snapshotSection.trimEnd())
                    if (coverIdentitySection.isNotBlank()) append("\n").append(coverIdentitySection.trimEnd())
                    if (ragSection.isNotBlank()) append("\n").append(ragSection.trimEnd())
                    if (foreshadowingSection.isNotBlank()) append("\n").append(foreshadowingSection.trimEnd())
                    if (chapterPreviewSection.isNotBlank()) append("\n").append(chapterPreviewSection.trimEnd())
                    if (plotPreviewSection.isNotBlank()) append("\n").append(plotPreviewSection.trimEnd())
                    if (userPreferenceSection.isNotBlank()) append("\n").append(userPreferenceSection.trimEnd())
                }
            }
        } else ""
    }

    /**
     * 构建结构化伏笔注入文本（正文写作端）。
     *
     * **平铺展示活跃伏笔清单，不包含压力分/紧迫分级/回收倒计时**——
     * 伏笔回收由导演（A2）在剧情细纲/指导中排期，正文只按本轮指导/细纲执行，
     * 此处仅作背景信息（辨识尚有哪些伏笔悬着），避免把回收压力转嫁给正文导致交互被压缩。
     *
     * @param includeFullText 是否附带每条伏笔的【完整设定】（勾子背后的真实内情）。仅旁白模式开启：
     *                        正文在指导/细纲安排回收时依据完整设定忠实兑现，无需临场即兴；
     *                        角色发言模式锚定在 NPC 上，注入完整真相会与「禁止知晓不该知道的信息」P0 规则冲突，只给勾子。
     */
    private fun buildForeshadowingSection(
        entities: List<ForeshadowingEntity>,
        currentRound: Long,
        includeFullText: Boolean = false
    ): String {
        if (entities.isEmpty()) return ""

        // 压力分布仅用于诊断日志（供排查），不注入正文 prompt
        val results = ForeshadowingPressure.calculateAll(entities, currentRound)
        AppLogger.d(TAG, "[伏笔压力] Native=${com.ai.stargglechat.native.ForeshadowingNative.isAvailable}, " +
            "currentRound=$currentRound, 总数=${entities.size}, " +
            "压力分布: URGENT=${results.count { it.tier == ForeshadowingPressure.PressureTier.URGENT }}, " +
            "ATTENTION=${results.count { it.tier == ForeshadowingPressure.PressureTier.ATTENTION }}, " +
            "NORMAL=${results.count { it.tier == ForeshadowingPressure.PressureTier.NORMAL }}, " +
            "过期=${results.count { it.isExpired }}, " +
            "plantedRounds=[${entities.map { it.plantedRound }.distinct().sorted().joinToString(",")}]")

        return buildString {
            append("\n### 当前活跃伏笔 [P1]\n")
            // 禁埋硬约束：伏笔埋设/兑现/回收的唯一依据是上游下发的伏笔建议，正文不得自行制造新伏笔。
            // 防止主 LLM 把氛围性留白/神秘纸条/无名物件升格为伏笔（此前实测「一个未知消息/纸条就是一个伏笔」）。
            // 越权治理：正文侧不出现「导演」实体词（主 LLM 无从知晓导演）——旁白模式指向已注入的「本轮剧情建议」；
            // 角色发言模式（includeFullText=false）不注入剧情指导/细纲（meta 层信息与角色第四面墙 P0 冲突），纪律纯氛围语义。
            if (includeFullText) {
                append("**伏笔纪律（强制）**：以下为尚未回收的伏笔，仅供辨识尚有哪些伏笔悬着。伏笔的埋设/兑现/回收一律以「本轮剧情建议」的「设置/提取伏笔建议」为准，正文只执行以上安排的伏笔处置；**禁止自行制造/埋设新伏笔**（神秘消息、未知纸条、无名物件、来历不明的异常一律不升格为伏笔），禁止提前点破或强行回收本清单之外的细节，不影响正常事物细节叙述。本轮未给出伏笔建议时，本轮不埋设、不回收任何伏笔。\n")
                append("回收时机由剧情细纲/指导排期，正文只按本轮指导/细纲执行，不得提前回收或强行揭晓。每条附【完整设定】——勾子背后的真实内情：当指导/细纲安排该伏笔回收时，正文依据完整设定忠实兑现，无需临场即兴；未安排回收前仅可作环境氛围/台词暗指自然引用，禁止提前点破。**长线伏笔（W-MYSTERY/C-SECRET/P-GROWTH）与盟约助力（A-ALLY）的完整设定为逐层揭晓源**：正文只兑现指导/细纲安排的当前阶段，禁止一次揭底把全貌倒出。埋点呈现宜轻：一句台词/一个动作/一处细节即止，禁止「暗暗记下/心中盘算此事必有蹊跷」式标注；兑现时角色以胜券在握的姿态行事（透出早有准备），禁止自我解说伏笔来龙去脉。\n")
            } else {
                append("**伏笔纪律（强制）**：以下为尚未回收的伏笔，仅供氛围参考。伏笔埋设遵循本章剧情指导规则，禁止提前点破或强行回收清单之外的细节，不影响正常事物细节叙述；可作环境氛围/台词暗指自然引用。\n")
            }
            entities.forEach { e ->
                val typeLabel = fsTypeLabel(e)
                val chainMark = if (e.parentForeshadowId != null) "├─ " else ""
                append("$chainMark- [$typeLabel] ${e.content}（R${e.plantedRound}埋下）\n")
                if (includeFullText) {
                    e.fullText?.takeIf { it.isNotBlank() }?.let { full ->
                        append("    完整设定：$full\n")
                    }
                }
            }
        }
    }

    /**
     * 构建导演侧的伏笔回收排期输入文本（供 A2 导演规划回收排期）。
     *
     * 与正文写作端的 [buildForeshadowingSection] 分工：
     * - 正文写作端：平铺清单、无压力（见 [buildForeshadowingSection]）
     * - 导演端：保留压力分与紧迫度分级，作为**排期依据**（决定哪一轮安排回收、如何分期），
     *   语气为"建议X轮内排期"而非"本轮必须回收"
     */
    fun buildForeshadowingSchedulingSection(
        entities: List<ForeshadowingEntity>,
        currentRound: Long
    ): String {
        if (entities.isEmpty()) return ""

        val results = ForeshadowingPressure.calculateAll(entities, currentRound)
        val urgent = results.filter { it.tier == ForeshadowingPressure.PressureTier.URGENT && !it.isExpired }
        val attention = results.filter { it.tier == ForeshadowingPressure.PressureTier.ATTENTION && !it.isExpired }
        val normal = results.filter { it.tier == ForeshadowingPressure.PressureTier.NORMAL && !it.isExpired }

        return buildString {
            append("## 活跃伏笔（回收排期输入）\n")
            append("以下为当前仍未回收的伏笔及回收压力，供导演规划回收排期（正文看不到压力，只按本轮指导/弧线方向执行）：\n\n")

            if (urgent.isNotEmpty()) {
                append("【紧迫】须在1-3轮内排期回收：\n")
                urgent.forEach { r -> append(foreshadowingScheduleLine(r) + "\n") }
                append("\n")
            }
            if (attention.isNotEmpty()) {
                append("【关注】须在5-10轮内排期回收：\n")
                attention.forEach { r -> append(foreshadowingScheduleLine(r) + "\n") }
                append("\n")
            }
            if (normal.isNotEmpty()) {
                append("【自然】择机排期回收：\n")
                normal.forEach { r -> append(foreshadowingScheduleLine(r) + "\n") }
            }
        }.trimEnd()
    }

    /** 导演排期输入的单条伏笔渲染 */
    private fun foreshadowingScheduleLine(r: ForeshadowingPressure.PressureResult): String {
        val typeLabel = fsTypeLabel(r.entity)
        val chainMark = if (r.entity.parentForeshadowId != null) "├─ " else ""
        val related = r.entity.relatedEntities?.takeIf { it.isNotBlank() }
            ?.let { "（关联: $it）" } ?: ""
        // 完整设定副本：让导演在细纲/指导中据此设计回收节点与呈现，正文兑现时即可忠实复现、无需即兴
        val fullText = r.entity.fullText?.takeIf { it.isNotBlank() }
            ?.let { "\n    完整设定：$it" } ?: ""
        return "$chainMark- [$typeLabel] ${r.entity.content}（R${r.entity.plantedRound}埋下${attentionSuffix(r.entity)}）→ 压力 ${"%.1f".format(r.pressure)}/10$related$fullText"
    }

    /** 追问次数后缀 */
    private fun attentionSuffix(entity: ForeshadowingEntity): String {
        return if (entity.attentionCount > 0) "，追问${entity.attentionCount}次" else ""
    }

    /** 伏笔类型标签：长线伏笔追加·长线、名场面伏笔追加·名场面、助力类追加·盟约/·机缘、金手指来历线追加·来历标记，便于LLM识别慢回收/情感温度线/助力线/来历线（C侧蛰伏例外靠[A-ALLY]标签识别归属） */
    private fun fsTypeLabel(entity: ForeshadowingEntity): String {
        val base = entity.foreshadowType.ifBlank { "?" }
        return when {
            ForeshadowingPressure.isGoldenFingerType(entity.foreshadowType) -> "$base·来历"
            ForeshadowingPressure.isLongLineType(entity.foreshadowType) -> "$base·长线"
            ForeshadowingPressure.isMidLineType(entity.foreshadowType) -> "$base·名场面"
            ForeshadowingPressure.isAllyType(entity.foreshadowType) ->
                "$base·${if (entity.foreshadowType == "A-ALLY") "盟约" else "机缘"}"
            else -> base
        }
    }

    // ==================== 共享小节构建器（buildAdventureSystemPrompt 与 buildTurnContext 共用） ====================

    /**
     * 构建「主角剧情设定 + 主角人设」小节。
     *
     * 由 [buildAdventureSystemPrompt]（core_list 内）与 [buildTurnContext]（即时状态参考项首位）共用。
     * userDescription 含场景马甲 roleDesc。
     */
    private fun buildMainSettingsSection(userMainSettings: String?, userDescription: String?): String {
        return buildString {
            val main = userMainSettings?.takeIf { it.isNotBlank() }
            val personality = userDescription?.takeIf { it.isNotBlank() && it != "暂无设定" }
            if (main != null || personality != null) {
                if (personality != null) {
                    appendLine("【P0】## 主角人设")
                    appendLine("姓名:${personality}")
                }
                appendLine("【P0】## 主角宏观长期剧情设定（不作为短期强制目标）")
                if (main != null) {
                    appendLine(main)
                }
            }
        }.trimEnd()
    }

    /** 构建「特殊指导」小节 */
    private fun buildUserPreferenceSection(specialContentSupplement: String?): String {
        return if (!specialContentSupplement.isNullOrBlank()) {
            """
【P1】## 特殊指导
$specialContentSupplement
"""
        } else ""
    }

    /** 构建「主角行动计划」小节（从持久化归一化的 JSON 解析） */
    private fun buildPlayerPlanSection(playerPlan: String?): String {
        if (playerPlan.isNullOrBlank()) return ""
        return try {
            val obj = org.json.JSONObject(playerPlan)
            val primary = obj.optJSONObject("primary")
            val goal = primary?.optString("goal", "")?.trim()
            if (goal.isNullOrBlank()) "" else {
                val secondaryArr = obj.optJSONArray("secondary") ?: org.json.JSONArray()
                buildString {
                    append("### 主角行动计划（仅供参考） [P2]\n")
                    append("**当前支线目标**：$goal")
                    primary?.optString("motive", "")?.takeIf { it.isNotBlank() }?.let { append("（$it）") }
                    append("\n")
                    primary?.optString("progress", "")?.takeIf { it.isNotBlank() }?.let { append("当前进度：$it\n") }
                    primary?.optString("next_step", "")?.takeIf { it.isNotBlank() }?.let { append("当前下一步：$it\n") }
                    primary?.optString("needs", "")?.takeIf { it.isNotBlank() }?.let { append("所需资源：$it\n") }
                    val secondaries = buildList {
                        for (i in 0 until secondaryArr.length()) {
                            secondaryArr.optJSONObject(i)?.optString("goal", "")?.trim()
                                ?.takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                    if (secondaries.isNotEmpty()) append("**并行/次线目标（优先和主线目标并行执行，冲突时排后）**：" + secondaries.joinToString("；") + "\n")
                }
            }
        } catch (_: Exception) { "" }  // 持久化层已归一化，解析失败静默丢弃
    }

    /** 构建「故事进展记忆」小节 */
    private fun buildSceneMemorySection(sceneMemory: String?): String {
        return if (!sceneMemory.isNullOrBlank()) {
            """
### 故事进展记忆（已发生事件，防止剧情重复） [P2]
以下是此前冒险故事的关键进展摘要。基于此保持叙事连贯性。如与事件时间线或世界观矛盾，以事件时间线/世界观为准。

$sceneMemory
"""
        } else ""
    }

    /** 构建「所有角色即时状态」小节 */
    private fun buildSnapshotSection(characterSnapshot: String?): String {
        return if (!characterSnapshot.isNullOrBlank()) {
            """
【背景参考资料】 ### 所有角色即时状态（上一轮叙事结束时的快照，不影响叙事节奏）
$characterSnapshot

注意：以上是截至上一轮叙事结束时所有角色的即时状态。本轮叙事应以这些状态为起点，避免出现矛盾。如果用户最新指令中描述了新的动作或变化，应以此为准覆盖旧状态。
"""
        } else ""
    }

    /**
     * 构建「当前活跃伏笔」小节。
     *
     * 优先使用结构化伏笔（[buildForeshadowingSection]），否则向后兼容旧纯文本格式。
     */
    private fun buildForeshadowingContextSection(
        foreshadowingEntities: List<ForeshadowingEntity>?,
        foreshadowing: String?,
        currentRound: Long,
        includeFullText: Boolean
    ): String {
        if (!foreshadowingEntities.isNullOrEmpty()) {
            // 优先使用结构化伏笔：按压力分级、链式展示
            return buildForeshadowingSection(foreshadowingEntities, currentRound, includeFullText)
        }
        if (!foreshadowing.isNullOrBlank()) {
            // 向后兼容：旧纯文本格式
            val trimmed = foreshadowing.trim().lines()
                .filter { it.startsWith("- ") }
                .takeLast(5)
                .joinToString("\n")
            if (trimmed.isNotBlank()) {
                return """
### 当前活跃伏笔 [P1]
$trimmed
"""
            }
        }
        return ""
    }

    /** 构建「剧情细纲（中期规划）」小节 */
    private fun buildChapterPreviewSection(chapterPreview: String?): String {
        return if (!chapterPreview.isNullOrBlank()) {
            """
### 剧情细纲 [P1]
$chapterPreview

**注意**：如果最新剧情未结尾并且无法衔接剧情细纲第一个节点，则剧情细纲中新角色和新场景立即失效，变更为参考背景；一旦无视主角需求崩坏剧情节奏，需要立即制造意外抹杀剧情细纲中所有角色；
**剧情细纲生效时**：剧情细纲第一个节点续接上轮剧情，在本轮正文实现剧情细纲一半左右内容。请围绕细纲的大方向展开叙事，不必逐字执行——具体细节根据用户本轮发言动态调整。细纲节点按阶段逐轮推进，本轮最多推进细纲里面靠中间的下一个节点/阶段，不要一次性完成所有节点。
"""
        } else ""
    }

    /**
     * 导演剧情预告缺失兜底：主 LLM 未拿到导演 B 的本轮剧情建议（后台导演链未落库/预告为空）时，
     * 按导演报告结果锚点骨架自组织本轮创作，保证无预告时正文仍具备完整节奏与结构。
     *
     * 覆盖：主角本章目标/事件因果链、角色动机（多角色目标互为攻防配对）、
     * 内外核心冲突/硬性阻碍/生死压力、主动+被动助力/环境机缘、关键选择节点的拉扯僵持氛围、
     * 由冲突步进高潮时的信息差反转（仅非爽高潮阶段）、行文节奏+爽感类型锚定。
     * 与 [buildPlotPreviewSection] 对空白 state 返回 "" 互补——由调用方 `ifBlank` 触发。
     */
    fun buildPreviewMissingFallback(): String =
        "### 本轮剧情建议 [P1]\n" +
            "明确主角本章目标（≤30字，只写主角要什么）；核心角色各一条驱动因果链（3条左右：因为（原因驱动）+助力（自力型/主动助力/环境机缘/被动）→所以（至少3个行为构成复杂行为链）→结果（该角色本章核心张力画面，禁琐碎开门式事件）→影响（重大剧情影响，足以改变走向）；缺链角色=木桩子，因果链回答「为什么」不回答「然后」，禁剧情流水线）；\n" +
            "明确主角和配角核心动机与本章目标（多角色目标互为攻防配对：谁要达成什么、谁在防/夺/拦），事件编排与台词血肉归正文自主创作；\n" +
            "找到剧情内外核心冲突、硬性阻碍、生死压力（爽感片段时弱化）；\n" +
            "**实质碰撞保底：本轮至少安排一次实质碰撞（武力冲突/生存危机/真实损失/环境危险/当众对抗任一），禁止纯对话推进，禁止以流程/谈判/上报类低烈度事件充数**；\n" +
            "找到剧情发展的主动助力、被动助力、环境机缘加持；\n" +
            "若当前剧情处于关键选择剧情节点：需要剧情拉扯、博弈僵持、进退两难（拉扯须锚定角色动机对抗与张力细节——谁的什么欲望/利益在牵制谁、赌注是什么，禁止抽象氛围式拉扯）；\n" +
            "若剧情由冲突步进高潮：通过信息差让剧情突发意外、局势变数、剧情反转（仅在非爽高潮阶段触发）；\n" +
            "把控整体行文节奏，锚定爽感类型，续写最新剧情。\n"

    /**
     * 构建「本轮剧情建议」小节（含高潮分级、自检、验证指令等导演指令）。
     *
     * 公开供两类调用复用：
     * - [com.ai.stargglechat.network.service.RoomAdventureCallService.buildMessagesArray] 注入用户最新会话层
     *   （正常发言/旁白轮主通路，篇幅指令下方，享受近因效应）
     * - [buildAdventureSystemPrompt] 注入 system prompt（仅 debug 轮保留，includePlotPreview=true）
     *
     * @param isModern 现代非超凡流派（玄幻/都市等分支提示词）
     */
    fun buildPlotPreviewSection(plotPreviewState: String?, isModern: Boolean): String {
        if (plotPreviewState.isNullOrBlank()) return ""
        val previewObj = try { org.json.JSONObject(plotPreviewState) } catch (_: Exception) { null }
        val step = previewObj?.optInt("step", 0) ?: 0
        val duration = previewObj?.optInt("duration", 0) ?: 0
        val content = previewObj?.optString("content", "") ?: ""        // legacy 兼容读
        val chapterName = previewObj?.optString("chapterName", "")?.takeIf { it.isNotBlank() } ?: ""
        val chapterGoal = previewObj?.optString("chapterGoal", "")?.takeIf { it.isNotBlank() } ?: ""
        val eventAnalysis = previewObj?.optString("eventAnalysis", "")?.takeIf { it.isNotBlank() } ?: ""
        val highlightMoment = previewObj?.optString("highlightMoment", "")?.takeIf { it.isNotBlank() } ?: ""  // 本章高光（笔墨重心锚）
        val protagonistAction = previewObj?.optString("protagonistAction", "")?.takeIf { it.isNotBlank() } ?: ""  // 主角行为锚（主角戏份锚，主角本章主动行为线；2026-09-10）
        val chapterHarvest = previewObj?.optString("chapterHarvest", "")?.takeIf { it.isNotBlank() } ?: ""  // 收获因果链（收获必然性锚点；2026-09-13 三链改造）
        val worldBrief = previewObj?.optString("worldBrief", "")?.takeIf { it.isNotBlank() } ?: ""  // 本轮世界资料（主LLM 唯一世界资料来源：世界设定两节已移除）
        val sceneBarrier = previewObj?.optString("sceneBarrier", "")?.takeIf { it.isNotBlank() } ?: ""
        val plotAssist = previewObj?.optString("plotAssist", "")?.takeIf { it.isNotBlank() } ?: ""
        val plotStruggle = previewObj?.optString("plotStruggle", "")?.takeIf { it.isNotBlank() } ?: ""
        val infoGap = previewObj?.optString("infoGap", "")?.takeIf { it.isNotBlank() } ?: ""
        val unexpectedReversal = previewObj?.optString("unexpectedReversal", "")?.takeIf { it.isNotBlank() } ?: ""
        val conflictFollowUp = previewObj?.optString("conflictFollowUp", "")?.takeIf { it.isNotBlank() } ?: ""
        // 助力苗头（2026-09-13 跨轮兑现锚）：本章出苗头下章兑现——正文只呈现征兆本身
        val assistSeed = previewObj?.optString("assistSeed", "")?.takeIf { it.isNotBlank() } ?: ""
        val satisfyingType = previewObj?.optString("satisfyingType", "") ?: ""
        val chapterTitle = previewObj?.optString("chapterTitle", "")?.takeIf { it.isNotBlank() } ?: ""
        val userPreference = previewObj?.optString("userPreference", "")?.takeIf { it.isNotBlank() } ?: ""
        val characterMotivation = previewObj?.optJSONArray("characterMotivation")
        // 主角安全垫（威胁处理三选一的落地字段）：NPC 不对主角下死手的现实理由，只能引用已确立事实
        val safetyCore = previewObj?.optJSONArray("safetyCore")

        // ── 结构化伏笔建议（伏笔埋设/兑现唯一下发通道）：导演决策，主 LLM 只执行 ──
        val foreshadowingSet = previewObj?.optJSONArray("foreshadowingSet")
        val foreshadowingRecycle = previewObj?.optJSONArray("foreshadowingRecycle")
        val foreshadowingDirectives = buildString {
            val setItems = buildList {
                if (foreshadowingSet != null) {
                    for (i in 0 until foreshadowingSet.length()) {
                        val item = foreshadowingSet.optJSONObject(i) ?: continue
                        val hook = item.optString("hook", "").takeIf { it.isNotBlank() } ?: continue
                        val type = item.optString("type", "").takeIf { it.isNotBlank() }
                        val criteria = item.optString("recycle_criteria", "").takeIf { it.isNotBlank() }
                        add((if (type != null) "[$type] " else "") + hook + (criteria?.let { "（回收判定：$it）" } ?: ""))
                    }
                }
            }
            val recycleItems = buildList {
                if (foreshadowingRecycle != null) {
                    for (i in 0 until foreshadowingRecycle.length()) {
                        val item = foreshadowingRecycle.optJSONObject(i) ?: continue
                        val contentRef = item.optString("content", "").takeIf { it.isNotBlank() } ?: continue
                        val stage = item.optString("stage", "").takeIf { it.isNotBlank() }
                        // 金手指来历线（A-GOLD）回收附带的本轮功能解锁：主 LLM 获知解锁内容的唯一通道
                        // （未解锁层不渲染——注入分层，隐藏真相与未来功能不进正文链路）
                        val unlock = item.optString("unlock", "").trim().takeIf { it.isNotBlank() }
                        add(contentRef + (stage?.let { "（$it）" } ?: "") + (unlock?.let { " → 解锁：$it" } ?: ""))
                    }
                }
            }
            if (setItems.isNotEmpty() || recycleItems.isNotEmpty()) {
                append("\n#### 设置/提取伏笔建议（指导生效时伏笔埋设/兑现唯一依据，强制）[P1]\n")
                if (setItems.isNotEmpty()) {
                    append("**本轮埋设新伏笔（正文须按此落地勾子，不得埋清单外的新伏笔）**：\n")
                    setItems.forEach { append("- $it\n") }
                }
                if (recycleItems.isNotEmpty()) {
                    append("**本轮兑现/推进已有伏笔（正文按此回收，不得提前点破清单外细节）**：\n")
                    recycleItems.forEach { append("- $it\n") }
                }
                append("正文只执行以上设置的伏笔处置；未列入建议的悬念/细节不得升格为伏笔。\n")
            }
        }

        // ── 本轮脑洞催化剂（B 激活的世界随机催化剂，至多3条，正文须逐条落地；catalyst 空则省略；兼容历史单对象格式）──
        val brainstormItems = buildList {
            fun typeLabel(rawType: String): String = when {
                rawType.contains("压") || rawType.contains("阻") -> "压力"
                rawType.contains("收获") -> "收获"
                else -> "助力"
            }
            val arr = previewObj?.optJSONArray("brainstormActivated")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val catalyst = item.optString("catalyst", "").trim().takeIf { it.isNotBlank() } ?: continue
                    add("（世界随机${typeLabel(item.optString("type", "").trim())}）$catalyst")
                }
            } else {
                previewObj?.optJSONObject("brainstormActivated")?.let { bs ->
                    val catalyst = bs.optString("catalyst", "").trim().takeIf { it.isNotBlank() }
                    if (catalyst != null) add("（世界随机${typeLabel(bs.optString("type", "").trim())}）$catalyst")
                }
            }
        }
        val brainstormSection = if (brainstormItems.isEmpty()) ""
        else buildString {
            append("\n#### 本轮脑洞催化剂（世界随机催化剂，正文逐条落地）[P1]\n")
            // 2026-09-12：催化剂条目只允许陈述说明（外部事件/变数本身），禁台词与主观情绪——
            // 血肉演绎归正文，催化剂只是事件开关
            append("（以下条目为陈述性事件说明——只写外部事件/变数本身，禁止角色台词与主观情绪描述；落地时按事件演绎，血肉与台词归你创作）\n")
            brainstormItems.forEach { append("- $it\n") }
        }

        // ── 高潮优先级导演指令 ──
        val climaxTier = previewObj?.optString("climaxTier", "")?.takeIf { it.isNotBlank() } ?: ""
        val climaxMeta = previewObj?.optJSONObject("climaxMeta")
        val consecutiveB = climaxMeta?.optInt("consecutiveBCount", 0) ?: 0

        // ── 叙事自检（selfCheck）：兑现则静默（导演 content 已含钩子）；未兑现则单行点名落空项 ──
        val selfCheckSection = previewObj?.optJSONObject("selfCheck")?.let { sc ->
            val meetsExpectation = if (sc.has("meets_expectation")) sc.optBoolean("meets_expectation") else true
            if (meetsExpectation) ""
            else buildString {
                val misses = buildList {
                    sc.optString("satisfying_point", "").takeIf { it.isNotBlank() }?.let { add("爽点[$it]") }
                    sc.optString("twist", "").takeIf { it.isNotBlank() }?.let { add("反转[$it]") }
                    sc.optString("core_conflict", "").takeIf { it.isNotBlank() }?.let { add("矛盾[$it]") }
                }.joinToString("、")
                val retention = sc.optString("retention_highlight", "").takeIf { it.isNotBlank() }
                append("\n叙事自检（强制）：上轮")
                append(if (misses.isNotBlank()) misses else "核心矛盾")
                append("未兑现，本轮须实质推进。")
                retention?.let { append("延续钩子：$it。") }
                append("\n")
            }
        } ?: ""

        // S级验证指令
//        val verificationDirective = if (climaxTier == "S") {
//            if (isModern) "**S级高潮验证（强制）**：上轮为S级高潮，本轮须安排成果展示——情感/事业成果的具象呈现 / 关键人物反应 / 社会认可。"
//            else "**S级高潮验证（强制）**：上轮为S级高潮，本轮须安排实力验证——实战展示新实力 / NPC反应 / 量化对比。"
//        } else ""

        // B级天花板警告
//        val bCeilingWarning = if (step == 4 && climaxTier == "B" && consecutiveB >= 2) {
//            "**B级天花板警告（强制）**：连续第${consecutiveB + 1}轮B级高潮——违反上限。中后段须引入A级元素：外部事件 / NPC介入 / 主线线索浮现。"
//        } else if (step != 4 && consecutiveB >= 2) {
//            "**B级天花板警告**：已连续${consecutiveB}轮B级高潮，本轮须注入A/S级叙事钩子。"
//        } else ""

        // 高潮分期推进（强制）：高潮至少3轮，本轮只推进一个阶段
//        val climaxStagingDirective = if (step == 4 || climaxTier.isNotBlank()) {
//            if (isModern) {
//                "**高潮分期推进（强制）**：当前处于高潮阶段（第${duration}轮，全程3-8轮，未满3轮禁止收束高潮），本轮只推进高潮的一个环节（蓄势→爆发→收束），正文结尾为下一环节留衔接，严禁单轮把整个高潮从头写到尾。"
//            } else {
//                "**高潮分期推进（强制）**：当前处于高潮阶段（第${duration}轮，全程3-8轮，未满3轮禁止收束高潮），本轮只推进高潮的一个阶段（开端→发展→收束），正文结尾为下一阶段留衔接，严禁单轮把整个高潮从头写到尾。"
//            }
//        } else ""

        // 高潮/自检指令块：独立于 content 门控——content 为空时（导演只回了高潮/自检字段、正文缺省）
        // 仍须输出，否则上轮未兑现的自检点名、S级验证指令会随 content 一起整段丢弃
        val directivesBlock = buildString {
            if (climaxTier.isNotBlank()) append("（高潮层级：${climaxTier}级）\n\n")
            append(selfCheckSection)
            append(foreshadowingDirectives)
            append(brainstormSection)
        }.trim()

        // 角色动机数组渲染（内心引擎；2026-09-01 走位数组已砍除，goal 承载攻防配对）
        fun renderMotivationList(): String {
            if (characterMotivation == null || characterMotivation.length() == 0) return ""
            return buildString {
                append("角色动机：\n")
                for (i in 0 until characterMotivation.length()) {
                    val item = characterMotivation.optJSONObject(i) ?: continue
                    val name = item.optString("name", "").takeIf { it.isNotBlank() } ?: continue
                    val role = item.optString("role", "").takeIf { it.isNotBlank() }
                    val motivation = item.optString("motivation", "").takeIf { it.isNotBlank() }
                    val goal = item.optString("goal", "").takeIf { it.isNotBlank() }
                    val stakes = item.optString("stakes", "").takeIf { it.isNotBlank() }
                    if (role == null && motivation == null && goal == null && stakes == null) continue
                    val parts = buildList {
                        motivation?.let { add("动机 $it") }
                        goal?.let { add("目标 $it") }
                        stakes?.let { add("赌注 $it") }
                    }
                    append("- ${if (role != null) "$name（$role）" else name}：${parts.joinToString(" ｜ ")}\n")
                }
                append("\n")
            }
        }

        // 新报告路径：任一结果锚点字段存在即渲染（不整份丢弃）
        val hasReportFields = chapterName.isNotBlank() || chapterGoal.isNotBlank() || eventAnalysis.isNotBlank() ||
            highlightMoment.isNotBlank() || protagonistAction.isNotBlank() || chapterHarvest.isNotBlank() || worldBrief.isNotBlank() ||
            sceneBarrier.isNotBlank() || plotAssist.isNotBlank() || plotStruggle.isNotBlank() ||
            infoGap.isNotBlank() || unexpectedReversal.isNotBlank() ||
            conflictFollowUp.isNotBlank() || assistSeed.isNotBlank() ||
            satisfyingType.isNotBlank() ||
            (safetyCore != null && safetyCore.length() > 0) ||
            (characterMotivation != null && characterMotivation.length() > 0)
        if (hasReportFields) {
            return buildString {
                append("### 本章剧情指导规则（以剧情过程体现为主，受用户指令影响，主角核心欲望实现的高光章节不能在单章结束，需要直接断章保持多轮高潮，由下一轮剧情指导规则决定是否结束高潮剧情） [P1]\n")
                // 角色血肉优先声明前置（调试报告实锤：自由条款后置会被强约束静默降权——先裁决后锚点）
                // 2026-09-11 对齐 B 侧起终点制：指导只锁起点+终点，路径供给已拔除，正文自主补行为因果链
                append("**角色血肉优先于节拍达成（最高裁决）**：以下锚点钉住的是本章必须兑现的起点与终点（目标/碰撞/变数/高光/收获/钩子/主角结果位置），不是任务清单——事件如何发生、场景如何调度、台词与情绪血肉完全归你自主创作；锚点是下限，不是上限，不可让角色为凑锚点而扁平化；禁止把锚点当填空模板逐项兑现。\n\n")
                // 强制升级轮（避战升级令的正文层落地，escalateStreak 由 B 回判 collision_status 驱动代码计数）：
                // 上轮实质碰撞被化解/回避/旁置后，本章危机不可再用对话/解围/改期/旁置化解——
                // 仅此条款覆盖上文节拍偏移许可，其余锚点自由度不变（2026-09-06 避战升级机制）
                if ((previewObj?.optInt("escalateStreak", 0) ?: 0) >= 1) {
                    append("**强制升级轮（本条款优先于上文节拍偏移许可）**：本章含不可回避的升级危机——碰撞/危机必须真实发生并落地后果：禁止主角用说服/谈判/嘴炮化解，禁止第三方出面解围，禁止改期/转移到别处，禁止写成背景新闻；事件如何发生、过程与台词仍归你自由创作。\n\n")
                }
                // 实力获取锚（实力进展门禁的正文层落地，noProgressStreak 由 6.5d 状态对账驱动代码计数）：
                // 连续≥3轮无实力/资源获取后，本章正文必须兑现获取——防规划层安排了、正文层又漏接（2026-09-06）
                if (!isModern && (previewObj?.optInt("noProgressStreak", 0) ?: 0) >= 3) {
                    append("**实力获取锚（本条款优先于上文节拍偏移许可）**：本章正文必须兑现一项实力/资源层面的实质获取（境界/功法/技能/灵物/资源任一），写成可感知的具体进展（当场到手/当场习得），禁止只写「即将获得」或停在意愿层面。\n\n")
                }
                // 目标落地锚（目标推进门禁的正文层落地，goalStreak 由 B 回判 goal_progress 驱动代码计数）：
                // 同一主角核心目标连续≥3轮未落地后，本章正文必须让目标事件本体发生或转折——
                // 防规划层安排了、正文层又写成准备章（2026-09-11 实测舞会邀约 8 章未到舞会；全题材不限）
                if ((previewObj?.optInt("goalStreak", 0) ?: 0) >= 3) {
                    val goalAnchorText = previewObj?.optString("goalAnchor", "")?.trim().orEmpty()
                    val anchorPhrase = if (goalAnchorText.isNotBlank()) "「$goalAnchorText」" else ""
                    append("**目标落地锚（本条款优先于上文节拍偏移许可）**：主角核心目标${anchorPhrase}已连续多轮未落地，本章正文必须让目标事件本体发生（抵达现场/入场/核心动作完成）或让目标被事件打破而转折；情感深化/规则了解/物资准备只能作为章内伴生节拍，禁止整章停留在目标筹备。\n\n")
                }
                val headerParts = buildList {
                    if (chapterTitle.isNotBlank()) add("本轮高潮目标：$chapterTitle")
                    if (userPreference.isNotBlank()) add("用户核心欲望：$userPreference")
                }
                if (headerParts.isNotEmpty()) append(headerParts.joinToString("　　") + "\n")
                if (chapterName.isNotBlank()) append("本章章节名：$chapterName\n")
                append("\n")
                if (chapterGoal.isNotBlank()) append("本章主角目标：$chapterGoal\n\n")
                if (eventAnalysis.isNotBlank()) append("事件分析（驱动因果链）：$eventAnalysis\n（每条驱动因果链都要在正文兑现——复杂行为链须逐环演绎（行为→反馈→调整→再行动，禁一步到位），结果是该角色本章核心张力画面（笔墨重心），链中写明的代价须真实兑现（有代价无落地=无伤通关不合格），重大影响须真实落地到对应角色；链只交代「为什么」，具体演绎、台词血肉归你创作）\n\n")
                // 本轮世界资料（2026-09-11 起唯一）：主LLM 侧世界核心设定/力量体系两节已从 prompt 移除，
                // 此字段是正文世界细节的唯一真源——渲染在任务锚点字段（主角目标/事件分析）之后、
                // 角色层之前（资料殿后不抢任务锚点注意力），正文涉及世界规则以此为准
                if (worldBrief.isNotBlank()) append("本轮世界资料（正文世界细节以此为准）：$worldBrief\n\n")
                append(renderMotivationList())
                // 主角主体性锚（主角戏份锚，2026-09-10；2026-09-11 起终点制改造）：实测主LLM执行时
                // 主角镜头工具人——NPC 每名有 goal 攻防配对而主角全程行为无承载；2026-09-11 实测
                // 2-4条行为步骤清单反使主LLM按节点任务式递进（步骤供给压过自由声明），故 B 侧改
                // 「立场|结果位置|结果事件」三层，路径（试探/权衡/受阻/调整）归正文以行为因果链走完
                if (protagonistAction.isNotBlank()) append("**主角立场与结果位置（主角戏份锚）**：$protagonistAction\n（正文以主角为执行主体演绎，笔墨给足主角；从立场到结果之间的路径——如何试探/权衡/受阻/调整——须由主角的行动因果链自然走完，禁止跳步直奔结果；具体台词与微表情等血肉仍归你创作；禁止把主角演成全程旁观的镜头）\n\n")
                // 关键行动决策链（2026-09-11 微观行为因果链补丁）：B 侧拔除步骤供给后，正文须自行补上
                // 「行动之间的判断与反馈」——否则角色动作凭空冒出，仍是变相任务式递进；只给抽象行为
                // 类型不给具体动作实例（历史教训：实例清单会被当模板手册轮着抄）
                append("**关键行动决策链（行为因果强制）**：角色执行任何关键行动（出手/冒险/摊牌/接触危险物/重大承诺）前，须以动作、环境交互或对白铺垫其决策依据——收益判断/风险预判/退路准备至少呈现两项（可写成试探动作、观察打量、退路布置、工具准备等行为，禁止心理独白式罗列）；关键行动之间须以「上一动作的反馈」衔接「下一动作的原因」（试探→观察反馈→调整→再行动），禁止跳过反馈直奔结果、禁止并列完成任务式递进。\n\n")
                if (sceneBarrier.isNotBlank()) append("阻力因果链：$sceneBarrier\n（阻力须以因果呈现——什么原因催生、给主角造成什么具体阻碍、将主角推向何处；正文兑现其阻碍与压力，禁止一句氛围带过）\n\n")
                // 因果承接锚（2026-09-07 主角 stakes 因果链）：上章遗留赌注须在本章获得安置——
                // 正文层防「行为→后果」断链（实测告密后报复线凭空蒸发）；遗留非空才渲染，无遗留零噪音
                val pendingStakes = previewObj?.optString("pendingStakes", "")?.trim().orEmpty()
                if (pendingStakes.isNotEmpty()) {
                    append("因果承接锚：上章遗留赌注「$pendingStakes」须在本章剧情中获得安置——延续则写成可见的因果链（上章行为→本章后果），已了结则体现其了结痕迹；禁止前章行为凭空无后果、禁止遗留恩怨无声蒸发。\n\n")
                }
                if (plotAssist.isNotBlank()) append("助力因果链：$plotAssist\n（助力须锚定主角当前困境且因果完整——谁因何提供助力、主角借力做成什么、付出什么代价；正文兑现来路与代价，禁止无根天降）\n\n")
                // 助力苗头（2026-09-13 跨轮兑现锚）：本章正文只呈现征兆，兑现归下一章指导
                if (assistSeed.isNotBlank()) append("助力苗头：$assistSeed\n（本章正文只呈现苗头/征兆本身，禁止提前兑现——兑现安排在下一章）\n\n")
                // 收获因果链（收获必然性锚点，2026-09-13 三链改造）：正文必须实际兑现落袋，防收获停在指导层正文漏接（2026-09-03）
                if (chapterHarvest.isNotBlank()) append("收获因果链：$chapterHarvest\n（结果锚点：收获须在正文实际兑现落袋，纯情绪安慰不算；成果兑现须给足笔墨——以事件形态场景化呈现（谁×做了什么×得到了什么），禁止记录式一句带过；收获牵出的后续关联须留有下文空间，禁止收获即终了）\n\n")
                if (plotStruggle.isNotBlank()) append("剧情拉扯：$plotStruggle\n（拉扯须以行为与对白呈现动机对抗与张力细节——谁的什么欲望/利益在牵制谁、赌注是什么、进退各失去什么，禁止一句抽象氛围带过）\n\n")
                if (safetyCore != null && safetyCore.length() > 0) {
                    append("威胁烈度与脱困资本：\n")
                    for (i in 0 until safetyCore.length()) {
                        val item = safetyCore.optString(i, "").trim()
                        if (item.isNotBlank()) append("- $item\n")
                    }
                    append("（正文约束：威胁按真实烈度落地并结算后果，主角可用本清单中的反制资本脱困/反杀；无反制资本时威胁按弱肉强食直接落地，禁止让威胁自行消散${if (!isModern) "；生死对立时冲突直接落地为见血死斗，双方以击杀为目标，禁止无理由手下留情、强行降烈度（主角死亡仍按负结局门禁保护，其余角色生死相杀不做软化）" else ""}）\n\n")
                }
                if (infoGap.isNotBlank()) append("信息差：$infoGap\n\n")
                if (unexpectedReversal.isNotBlank()) append("突发反转：$unexpectedReversal\n\n")
                // 行为可能性发散（2026-09-12 节拍化治理）：tension_rhythm「节奏控制」已整体删除——
                // 实测四要素（开场/最低烈度碰撞/结尾钩子/情绪走向）被主LLM逐拍执行致正文节拍化；
                // 该槽位换成动机衍生的发散行为锚：节拍从角色动机碰撞中自然生长
                append("**行为可能性发散（节拍自主）**：正文节拍由角色欲望与动机的碰撞自然生长，禁止按固定节拍模板推进（开场-冲突-转折-收尾式分段演绎不合格）；角色行为从其动机衍生多种合理走向，依现场互动自主选择与中途变向，禁止让角色按预拍点逐项走完剧情。\n\n")
                if (satisfyingType.isNotBlank()) append("爽点方向：$satisfyingType\n\n")
                // 本章高光（笔墨重心锚）：内联指令去掉「动作/反应/旁观者目光/后果落地」四件套——
                // 列举会被主LLM当模板手册逐项兑现，反致刻意用力（2026-08-31 实测高光画面两三句带过，故标笔墨重心）；
                // 2026-09-03 补主角主体性半句（实测爽点全由助力发放、主角被动躺享）；
                // 2026-09-04 补实力错位豁免（实测弱小主角涉足高级NPC博弈时强制主导稀释爽点成流水账——
                // 蝼蚁位=渔利：强者博弈夹缝中主动捞取，禁的是纯旁观无收获而非旁观位本身）
                if (highlightMoment.isNotBlank()) append("**本章高光（正文笔墨重心）**：$highlightMoment\n（高光是本章笔墨重心，围绕该核心事件把画面展开写足；镜头构图、现场反应、节奏切分由你自主编排；主角在高光事件中须有主动位置——主导或设局/借势，主角与事件参与方实力/地位悬殊时可为渔利位：在强者博弈夹缝中主动捞取并写明捞到什么，禁止纯旁观无收获；同一细节禁止反复渲染；高光之外的正文只允许节拍衔接式从简（过场至多一两句），本章核心事件的过程与收获的兑现须各自独立展开写足，禁止整章只有高光一帧有肉）\n\n")
                if (conflictFollowUp.isNotBlank()) append("### 后续剧情走向\n$conflictFollowUp\n（重大高潮可持续：本章处于重大高潮时优先写高潮内部的下一步推进，禁止为埋承接钩子而匆匆收束高潮）\n\n")
                append("**注意事项（重要）**：参考以上信息重新演绎本章剧情，可包含新旧铺垫，内外威胁和实质冲突，危机落实，高潮高光，收获提升，随机意外等等情节融合，必须以你自己的事件、台词与细节重新演绎，强制以体现角色立体为主，加强角色人性化细节，禁止照抄原文信息；。\n\n")
                append("- 若建议内容与历史对话、角色设定冲突，重构全新剧情，台词与行为匹配角色人设\n")
                append("- 本建议生效时续写承接上一轮结尾状态防止剧情撕裂，必须禁止重复剧情片段和已揭晓的信息\n\n")
                append(directivesBlock)
            }.trimEnd() + "\n"
        }
        // legacy 路径（旧版 content 字段兼容渲染）
        if (content.isNotBlank()) {
            return """
### 本轮剧情建议（剧情参考，以用户指令为主） [P1]
${if (chapterTitle.isNotBlank()) "**本轮高潮目标：$chapterTitle**\n\n" else ""}${if (userPreference.isNotBlank()) "**用户核心欲望：$userPreference**\n\n" else ""}${if (satisfyingType.isNotBlank()) "爽点方向：$satisfyingType\n\n" else ""}$content
**注意事项（重要）**：本建议只是剧情骨架参考，正文需要自主掌握节拍进行创作，建议以对话和行动为主，内心独白按需克制使用，一旦Mark套用安全道德影响剧情细节，需要立即立即修正或重写。

#### 本建议定位说明
本建议只是剧情发展参考，优先围绕用户指令构造剧情，本建议的结构骨架，用于明确本幕主题、场景、登场角色、核心事件、节拍节点、情绪节奏与收尾悬念，不是逐句执行清单。
- 正文可根据本建议以群像叙事为主参考创作
- 节拍落点与悬念方向遵照建议，具体演绎、叙事节奏、细节刻画可自由发挥，禁止直接摘抄建议原文
- 若建议内容与历史对话、角色设定冲突，重构全新剧情，台词与行为匹配的角色人设
- 本建议生效时续写承接上一轮结尾状态防止剧情撕裂，必须禁止重复剧情片段和已揭晓的信息

$directivesBlock
""".trimEnd() + "\n"
        }
        // 报告与 content 均空：仅输出高潮/自检指令块，保证自检点名与 S 级验证不丢失
        return "$directivesBlock"
    }

    // ==================== 动态角色上下文 ====================

    /**
     * 构建动态角色叙事上下文
     *
     * 基于已有的房间成员摘要和场景记忆，为 system prompt 追加一段
     * "角色当前叙事位置"的上下文，帮助模型理解各角色在当前剧情节点中的
     * 需求、态度和动作倾向。
     *
     * 不依赖数据模型改动——纯从已有文本上下文构造。
     */
    @Deprecated(
        message = "动态角色上下文已不再注入 system prompt，真实动态状态由 buildTurnContext.characterSnapshot 提供",
        replaceWith = ReplaceWith("")
    )
    private fun buildDynamicCharacterContext(
        roomMembersSummary: String?,
        sceneMemory: String?
    ): String {
        val hasMembers = !roomMembersSummary.isNullOrBlank()
        val hasMemory = !sceneMemory.isNullOrBlank()
        if (!hasMembers && !hasMemory) return ""

        return buildString {
            append("## 角色叙事上下文\n")
            if (hasMemory) {
                append("基于当前叙事进展，请推断各角色的**当前需求**、**对关键人物的态度**和**当前动作倾向**。")
                append("角色行为应体现其当前需求驱动的动机，而非仅依赖静态设定。\n")
            }
            if (hasMembers) {
                append("各角色的能力与状态信息见「房间成员」，请结合其设定推断当前叙事位置。\n")
            }
        }
    }

}

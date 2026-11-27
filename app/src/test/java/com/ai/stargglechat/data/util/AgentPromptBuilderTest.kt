package com.ai.stargglechat.data.util

import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentPromptBuilderTest {

    // ==================== buildAdventureSystemPrompt ====================

    @Test
    fun `adventure prompt contains key sections`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = "一个勇敢的冒险者",
            sceneDescription = "迷雾森林"
        )

        // 核心模板内容：世界核心设定/力量体系两节已于 2026-09-11 自旁白 system prompt 整体移除，
        // 场景描述随之不再作为世界设定注入（角色发言 prompt 仍保留，见 role speech 用例）
        assertTrue("Prompt must contain core_list shell", prompt.contains("<core_list>"))
        assertFalse("Prompt must NOT contain world settings section", prompt.contains("世界核心设定"))
        assertFalse("Prompt must NOT leak scene description as world setting", prompt.contains("迷雾森林"))

        // 用户剧情设定/人设已迁移回 system prompt（core_list 内）
        assertTrue("Prompt must contain 主角人设 section", prompt.contains("主角人设"))
        assertTrue("Prompt must contain user description text", prompt.contains("一个勇敢的冒险者"))
    }

    @Test
    fun `adventure prompt handles null inputs gracefully`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "用户",
            userDescription = null,
            sceneDescription = null
        )

        // 不应崩溃，都应有默认值：userName 不再硬编码进 system prompt（由最新用户会话承载）；
        // 叙述者身份（Mark）已由服务端加密标签 <core_propmt> 替换，仅验证壳与标签结构存在
        assertTrue("Prompt must contain core_list shell", prompt.contains("<core_list>"))
        assertTrue("Prompt must contain encrypted core_propmt placeholder", prompt.contains("<core_propmt>"))
        assertFalse("Prompt must not contain literal null", prompt.contains("null"))
    }

    @Test
    fun `adventure prompt never injects world settings sections`() {
        // 2026-09-11：两节已自旁白 system prompt 整体移除，**不再区分 worldBrief 有无**（原「按需供材」
        // 与「缺失降级兜底」同时作废）。world_brief 仍经「本轮剧情建议」渲染，是旁白正文世界细节唯一来源
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = "迷雾森林，古木参天，雾气终年不散",
            roomPowerDesc = "炼气/筑基/金丹三境",
            plotPreviewState = """{"worldBrief":"北山外围为凡人城镇，炼气期修士已属高位"}"""
        )

        assertFalse("world settings section removed", prompt.contains("世界核心设定"))
        assertFalse("power system section removed", prompt.contains("世界核心力量体系"))
        assertFalse("raw scene must not leak either", prompt.contains("雾气终年不散"))
        // 剧情建议节正常渲染（含世界资料行）
        assertTrue("world brief must render via plot preview", prompt.contains("本轮世界资料"))
        assertTrue("world brief text must be present", prompt.contains("炼气期修士已属高位"))
    }

    @Test
    fun `adventure prompt omits world sections even when worldBrief absent`() {
        // world_brief 缺失（异步失败/旧会话）同样不降级注入——「缺失兜底」随 2026-09-11 两节移除作废；
        // 世界资料缺口由导演 B 的 world_brief 字段负责补齐（真源在导演链，不在主LLM prompt）
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = "迷雾森林",
            roomPowerDesc = "炼气/筑基/金丹三境"
        )

        assertFalse("world settings section must not fall back",
            prompt.contains("世界核心设定"))
        assertFalse("power system section must not fall back",
            prompt.contains("世界核心力量体系"))
        assertFalse("scene text must not fall back", prompt.contains("迷雾森林"))
        assertFalse("anti-leak discipline went away with the section",
            prompt.contains("泄底纪律"))
    }

    @Test
    fun `adventure prompt survives malformed plotPreviewState`() {
        // 解析失败须安全降级：不得崩溃、不得把原始状态串或世界设定节漏出去
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = "迷雾森林",
            roomPowerDesc = "炼气/筑基/金丹三境",
            plotPreviewState = "{not-json"
        )

        assertTrue("Prompt must contain core_list shell", prompt.contains("<core_list>"))
        assertFalse("malformed state must not leak world settings",
            prompt.contains("世界核心设定"))
        assertFalse("malformed state must not leak raw json", prompt.contains("not-json"))
    }

    @Test
    fun `adventure prompt handles blank inputs gracefully`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "用户",
            userDescription = "",
            sceneDescription = "   "
        )

        // 空字符串和空白字符串应该有默认展示
        assertFalse("Prompt must not contain literal 'null'", prompt.contains("null"))
    }

    @Test
    fun `adventure prompt includes story memory section when sceneMemory provided`() {
        val sceneMemory = "上次冒险者击败了森林狼，获得了狼牙项链。"

        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            sceneMemory = sceneMemory
        )

        // "故事进展记忆" 已从 user message 迁移回 system prompt
        assertTrue("Prompt must contain story memory section",
            prompt.contains("故事进展记忆"))
        assertTrue("Prompt must contain scene memory text", prompt.contains("狼牙项链"))
    }

    @Test
    fun `adventure prompt excludes story memory section when sceneMemory is null`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            sceneMemory = null
        )

        assertFalse("Prompt must NOT contain story memory section when sceneMemory is null",
            prompt.contains("故事进展记忆"))
    }

    @Test
    fun `adventure prompt carries narrator core prompt as encrypted placeholder`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null
        )

        // 叙述者身份（Mark）与核心叙事规则已由服务端加密标签 <core_propmt> 替换，
        // 客户端 prompt 仅承载标签结构，不再包含明文核心提示词
        assertTrue("Prompt must contain core_list wrapper", prompt.contains("<core_list>"))
        assertTrue("Prompt must contain encrypted core_propmt placeholder", prompt.contains("<core_propmt>"))
        assertTrue("Prompt must contain core_propmt closing tag", prompt.contains("</core_propmt>"))
    }

    // ==================== buildRoleSpeechSystemPrompt ====================

    // --- 核心身份 ---

    @Test
    fun `role speech prompt retains Mark identity with character anchoring`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = "精灵弓箭手，性格孤傲",
            sceneDescription = null
        )

        // Mark 作为叙事主体保留，将意识锚定到角色中（写作技巧：保持场景鲜活）
        assertTrue("Role speech must retain Mark as narrative anchor", prompt.contains("Mark"))
        assertTrue("Role speech must anchor into character", prompt.contains("锚定角色艾琳"))
        assertTrue("Role speech must describe seeing through character eyes", prompt.contains("艾琳的视角"))
    }

    @Test
    fun `role speech prompt frames Mark as anchored into character`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = "精灵弓箭手，性格孤傲",
            sceneDescription = null
        )

        // Mark 锚定角色：以角色视角发声，但场景保持鲜活
        assertTrue("Must mention anchoring into character", prompt.contains("锚定角色艾琳"))
        assertTrue("Must mention speaking through character perspective", prompt.contains("通过艾琳的视角叙事"))
        assertTrue("Must use character perspective", prompt.contains("艾琳的视角"))
    }

    @Test
    fun `role speech prompt uses first person speech in format rules`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = "精灵弓箭手，性格孤傲",
            sceneDescription = null
        )

        // 第一人称发言格式
        assertTrue("Role speech must use first person '我'", prompt.contains("自称一律使用\"我\""))
        assertTrue("Role speech prompt must contain role name", prompt.contains("艾琳"))
    }

    // --- 基础内容 ---

    @Test
    fun `role speech prompt contains role description when provided`() {
        val desc = "精灵弓箭手，性格孤傲但心地善良"

        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = desc,
            sceneDescription = null
        )

        assertTrue("Prompt must contain role description text", prompt.contains(desc))
    }

    @Test
    fun `role speech prompt contains scene content sections`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = "迷雾森林"
        )

        assertTrue("Prompt must contain scene section", prompt.contains("世界核心设定"))
        assertTrue("Prompt must contain scene description", prompt.contains("迷雾森林"))
        assertTrue("Prompt must contain NPC identity section", prompt.contains("的NPC身份设定"))
    }

    @Test
    fun `role speech prompt omits NPC identity section when role already extracted`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = "精灵弓箭手，性格孤傲但心地善良",
            sceneDescription = "迷雾森林",
            roleAlreadyExtracted = true
        )

        // 已提取角色不应包含单独的 NPC 身份设定小节
        assertFalse("Prompt must NOT contain separate NPC identity section when role already extracted",
            prompt.contains("的NPC身份设定"))
        // 但应引用核心NPC设定
        assertTrue("Prompt must reference 核心NPC设定 in priority directory",
            prompt.contains("核心NPC设定"))
        // 其他核心部分仍应存在
        assertTrue("Prompt must contain scene section", prompt.contains("世界核心设定"))
        assertTrue("Prompt must contain scene description", prompt.contains("迷雾森林"))
    }

    // --- 知识边界 ---

    @Test
    fun `role speech prompt contains knowledge boundary rules`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        assertTrue("Must contain knowledge boundary section", prompt.contains("知识边界"))
        assertTrue("Must mention personal experience only", prompt.contains("亲身经历"))
        assertTrue("Must mention reasonable speculation", prompt.contains("合理推测"))
        assertTrue("Must mention not making up info", prompt.contains("不凭空捏造"))
    }

    // --- 禁止项（7条） ---

    @Test
    fun `role speech prompt has at least 7 forbidden items`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null,
            userName = "张三"
        )

        // 数 "禁止" 出现次数：禁止项 section 标题不算，从内容中数
        val forbidSection = prompt.substringAfter("## 禁止项")
        val forbidCount = forbidSection.lines().count { it.trimStart().startsWith("- 禁止") }
        assertTrue("Forbidden items should be >= 7, got $forbidCount", forbidCount >= 7)
    }

    @Test
    fun `role speech prompt forbids fourth wall breaking`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        assertTrue("Must forbid fourth wall breaking", prompt.contains("第四面墙"))
        assertTrue("Must not know about observers beyond the world", prompt.contains("不知道世界之外存在任何观察者或叙述者"))
    }

    @Test
    fun `role speech prompt forbids third person self narration`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        // 新版提示词中禁止使用第三人称叙述者口吻描述自己的言行
        assertTrue("Must forbid third-person self narration", prompt.contains("第三人称叙述者口吻"))
    }

    @Test
    fun `role speech prompt forbids meta commentary on user input`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        assertTrue("Must forbid meta commentary on brackets", prompt.contains("元评论"))
    }

    // --- 互动规则（替代 userCtrlRule） ---

    @Test
    fun `role speech prompt interactionRule when ctrlByScene is 0`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null,
            ctrlByScene = 0,
            userName = "张三"
        )

        // ctrlByScene=0: 角色只能观察，不能替用户说话
        assertTrue("Must contain observe-only rule", prompt.contains("只能观察"))
        assertTrue("Must forbid speaking for user", prompt.contains("不能代替张三说话或做决定"))
    }

    @Test
    fun `role speech prompt interactionRule when ctrlByScene is 1`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null,
            ctrlByScene = 1,
            userName = "张三"
        )

        // ctrlByScene=1: 角色可以做肢体互动
        assertTrue("Must contain physical interaction rule", prompt.contains("肢体互动"))
        assertTrue("Must mention behavior from own character", prompt.contains("自身性格"))
    }

    // --- 不包含旁白规则 ---

    @Test
    fun `role speech prompt does NOT contain narrator NPC flattening rules`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        // 角色发言不需要 NPC 去扁平化规则（那是给旁白设计 NPC 用的）
        assertFalse("Must NOT contain NPC flattening rules", prompt.contains("NPC去扁平化"))
        assertFalse("Must NOT contain NPC flattening mindset", prompt.contains("去扁平化规则"))
    }

    @Test
    fun `role speech prompt does NOT contain world hierarchy rules`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        // 角色发言不需要世界层级规则（引入新存在是旁白的职责）
        assertFalse("Must NOT contain world hierarchy rules", prompt.contains("世界层级规则"))
    }

    @Test
    fun `role speech prompt contains Mark as narrative anchor`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        // Mark 身份存在，但角色发言模式不会出现旁白专属的第三人称叙事口吻
        assertTrue("Must contain Mark identity as anchor", prompt.contains("界灵Mark"))
        // 不应包含旁白专属规则
        assertFalse("Must NOT contain narrator-only NPC flattening", prompt.contains("人族NPC四维塑造"))
        assertFalse("Must NOT contain narrator-only NPC de-flattening", prompt.contains("NPC去扁平化规则"))
        // 不应包含分镜叙事规则
        assertFalse("Must NOT contain storyboard rules", prompt.contains("分镜叙事规则"))
    }

    // --- 实力体系（按流派） ---

    @Test
    fun `role speech prompt includes power awareness for all genres`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null,
            tagList = "玄幻"
        )

        // 所有冒险模式角色都应有实力认知段落（实力体系表由 DB 动态注入）
        assertTrue("Must have power awareness section", prompt.contains("实力认知"))
        assertTrue("Must reference world setting for power system", prompt.contains("世界设定"))
    }

    @Test
    fun `role speech prompt includes power awareness even for non combat genre`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null,
            tagList = "都市"
        )

        // 实力认知段落无条件存在，都市世界也有相对实力差异（如街头打手 vs 企业巨头）
        assertTrue("Even non-combat genre has power awareness", prompt.contains("实力认知"))
    }

    @Test
    fun `role speech prompt includes power awareness even for romance genre`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null,
            tagList = "言情"
        )

        assertTrue("Even romance genre has power awareness", prompt.contains("实力认知"))
    }

    @Test
    fun `role speech prompt contains priority directory`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        // 新增优先级目录
        assertTrue("Must contain priority directory", prompt.contains("优先级目录"))
        assertTrue("Must contain P0", prompt.contains("P0 不可违反"))
        assertTrue("Must contain P1", prompt.contains("P1 核心原则"))
        assertTrue("Must contain P2", prompt.contains("P2 品质优化"))
    }

    @Test
    fun `role speech prompt includes knowledge boundary section`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        assertTrue("Must contain knowledge boundary", prompt.contains("知识边界"))
        assertTrue("Must mention personal experience", prompt.contains("亲身经历"))
        assertTrue("Must mention reasonable speculation", prompt.contains("合理推测"))
        assertTrue("Must mention not making up info", prompt.contains("不凭空捏造"))
    }

    @Test
    fun `role speech prompt does NOT contain storyboard rules`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = null,
            sceneDescription = null
        )

        // 角色发言不需要分镜叙事规则（那是旁白的职能）
        assertFalse("Must NOT contain storyboard rules", prompt.contains("分镜叙事规则"))
    }

    // --- STATE 标记 ---

    @Test
    fun `role speech prompt uses trimmed STATE marker guide`() {
        // 角色发言模式的精简状态锚由 buildStateGuides(isRoleSpeech=true) 生成（AdventureAgentService 按模式追加），
        // 旁白模式才带完整的世界状态标记——直接测 buildStateGuides 的分流
        val roleGuide = AgentPromptBuilder.buildStateGuides(isRoleSpeech = true, tagList = "玄幻")
        val narratorGuide = AgentPromptBuilder.buildStateGuides(isRoleSpeech = false, tagList = "玄幻")

        // 角色发言：仅支持 use_skill，明确禁止物品/地图/装备等旁白侧世界状态管理
        assertTrue("Role guide must allow only use_skill", roleGuide.contains("仅支持") && roleGuide.contains("use_skill"))
        assertTrue("Role guide must forbid world-state markers", roleGuide.contains("不能添加物品"))
        assertFalse("Role guide must NOT contain add_item", roleGuide.contains("add_item"))
        assertFalse("Role guide must NOT contain move marker", roleGuide.contains("move "))
        assertFalse("Role guide must NOT contain equip", roleGuide.contains("equip"))
        // 对照：旁白侧确实包含世界状态标记，证明两模式分流生效
        assertTrue("Narrator guide must contain add_item", narratorGuide.contains("add_item"))
        assertTrue("Narrator guide must contain move", narratorGuide.contains("move"))
        assertTrue("Narrator guide must contain equip", narratorGuide.contains("equip"))
    }

    @Test
    fun `narrator STATE guide anchors state changes and bug self-check`() {
        // 旁白自检锚现由两节构成（超凡流派）：状态变更标记（move/add_item 等操作）+ 叙事漏洞自检（越权感知）
        val narratorGuide = AgentPromptBuilder.buildStateGuides(isRoleSpeech = false, tagList = "玄幻")

        assertTrue("must anchor state-change markers",
            narratorGuide.contains("状态变更标记") && narratorGuide.contains("add_item"))
        assertTrue("must anchor narrative bug self-check",
            narratorGuide.contains("叙事漏洞标记") && narratorGuide.contains("STATE:BUG"))
        assertTrue("self-check must catch observer/character overreach",
            narratorGuide.contains("越权"))
    }

    // --- 向后兼容 ---

    @Test
    fun `role speech prompt backward compat — all parameters accepted`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "测试角色",
            roleDescription = "角色描述",
            sceneDescription = "场景",
            sceneMemory = "记忆",
            roomMembersSummary = "成员",
            specialContentSupplement = "附加规则",
            sceneNpcSummary = "场景NPC",
            ctrlByScene = 1,
            tagList = "玄幻,系统",
            openingLine = "开场白",
            userName = "用户"
        )

        // 所有参数应正常注入（sceneMemory 已移至 buildTurnContext，不再注入 system prompt；
        // openingLine 已永久固定在 messages[2]，不再注入 system prompt）
        assertTrue("Prompt must contain role name", prompt.contains("测试角色"))
        assertTrue("Prompt must contain role description", prompt.contains("角色描述"))
        assertTrue("Prompt must contain scene", prompt.contains("场景"))
        assertTrue("Prompt must contain room members", prompt.contains("成员"))
        assertTrue("Prompt must contain supplement", prompt.contains("附加规则"))
        assertTrue("Prompt must contain scene NPC", prompt.contains("场景NPC"))
        assertTrue("Prompt must contain user name", prompt.contains("用户"))
    }

    @Test
    fun `role speech prompt handles null and blank inputs gracefully`() {
        val prompt = AgentPromptBuilder.buildRoleSpeechSystemPrompt(
            roleName = "艾琳",
            roleDescription = "",
            sceneDescription = "   "
        )

        // 空/空白字符串不应崩溃，不应出现字面 "null"
        assertFalse("Prompt must not contain literal null", prompt.contains("null"))
        assertTrue("Prompt must contain role name", prompt.contains("艾琳"))
    }

    // ==================== 优化后结构验证 ====================

    @Test
    fun `adventure prompt embeds emotional rules in encrypted core_propmt`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null
        )

        // 情绪规则等核心提示词已由服务端加密标签 <core_propmt> 替换（客户端不可见），仅验证标签结构存在
        assertFalse("Prompt must NOT contain old academic emotional framing",
            prompt.contains("唤醒度高低、社会属性正负两大核心维度"))
        assertTrue("Prompt must contain encrypted core_propmt placeholder", prompt.contains("<core_propmt>"))
        assertTrue("Prompt must contain core_propmt closing tag", prompt.contains("</core_propmt>"))
    }

    @Test
    fun `adventure prompt embeds forbidden actions in encrypted core_propmt`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null
        )

        // 禁止行为清单等核心提示词已由服务端加密标签 <core_propmt> 替换（客户端不可见），仅验证标签结构存在
        assertTrue("Prompt must contain encrypted core_propmt placeholder", prompt.contains("<core_propmt>"))
        assertTrue("Prompt must contain core_propmt closing tag", prompt.contains("</core_propmt>"))
    }

    @Test
    fun `adventure prompt includes NPC behavior constraints`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            tagList = "玄幻"
        )

        // NPC 行为约束规则已移入服务端加密标签 <core_propmt>（客户端不可见），仅验证标签结构与壳存在
        assertTrue("Prompt must contain encrypted core_propmt placeholder", prompt.contains("<core_propmt>"))
        assertTrue("Prompt must contain core_list shell", prompt.contains("<core_list>"))
    }

    @Test
    fun `adventure prompt does NOT contain buildDynamicCharacterContext output`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            sceneMemory = "一些记忆内容",
            roomMembersSummary = "成员列表"
        )

        // 旧版 dynamic context 会输出"请推断各角色的当前需求"——不再出现
        assertFalse("Prompt must NOT contain generic 'infer character needs' directive",
            prompt.contains("请推断各角色的当前需求"))
    }

    @Test
    fun `adventure prompt backward compat — all parameters accepted`() {
        // 所有现有参数仍正常接受，不抛异常
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "用户",
            userDescription = "描述",
            sceneDescription = "场景",
            sceneMemory = "记忆",
            roomMembersSummary = "成员",
            sceneNpcSummary = "场景NPC",
            tagList = "玄幻,系统",
            openingLine = "开场白",
            userMainSettings = "核心设定文本"
        )

        // 所有参数应正常接受
        // 说明：sceneMemory/openingLine 仍在 system prompt 或 messages[2]；specialContentSupplement 未传；
        // 用户核心设定/用户个性设定已迁移回 system prompt（core_list 内）
        assertTrue("Prompt must contain scene", prompt.contains("场景"))
        assertTrue("Prompt must contain room members", prompt.contains("成员"))
        assertTrue("Prompt must contain scene NPC", prompt.contains("场景NPC"))
        assertTrue("Prompt must contain user main settings", prompt.contains("核心设定文本"))
        assertTrue("Prompt must contain 主角人设", prompt.contains("主角人设"))
        // 用户操控指令未迁移（仍在 buildTurnContext 最新用户会话层），system prompt 不包含
        assertFalse("Prompt must NOT contain 用户操控指令 — stays in latest user session",
            prompt.contains("用户操控指令"))
    }

    // ==================== 用户操控指令（已移至最新用户会话底部） ====================

    @Test
    fun `adventure prompt does NOT contain 用户操控指令`() {
        // 操控指令已从 system prompt 完全移走，移至 buildTurnContext（最新用户会话底部）以享受近因效应
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "张三",
            userDescription = null,
            sceneDescription = null,
            tagList = "玄幻"
        )
        assertFalse("Prompt must NOT contain 用户操控指令 section", prompt.contains("用户操控指令"))
        assertFalse("Prompt must NOT contain control rules", prompt.contains("操控张三的所有言行"))
    }

    @Test
    fun `buildTurnContext places 主角剧情设定 as first item under 即时状态参考项`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            userMainSettings = "核心设定文本",
            userDescription = "一个勇敢的冒险者"
        )
        // 小节标题已从「主角剧情设定」更名为「主角宏观长期剧情设定（不作为短期强制目标）」（配合导演A战略层定位）
        assertTrue("Turn context must contain 主角宏观长期剧情设定 section", context.contains("## 主角宏观长期剧情设定"))
        assertTrue("Turn context must contain 主角人设 section", context.contains("## 主角人设"))
        assertTrue("Turn context must contain main settings text", context.contains("核心设定文本"))
        assertTrue("Turn context must contain personality text", context.contains("一个勇敢的冒险者"))

        // 主角剧情设定/人设应位于「## 即时状态参考项」下方（指令优先位置）
        val refIndex = context.indexOf("## 即时状态参考项")
        val userSettingsIndex = context.indexOf("## 主角宏观长期剧情设定")
        val personalityIndex = context.indexOf("## 主角人设")
        assertTrue("即时状态参考项 must be the outer section header", refIndex in 0 until userSettingsIndex)
        assertTrue("主角人设 must precede 主角剧情设定", personalityIndex < userSettingsIndex)
    }

    @Test
    fun `buildTurnContext omits 用户核心设定 when not provided`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null
        )
        assertFalse("Turn context must NOT contain 用户核心设定 when null", context.contains("用户核心设定"))
        assertEquals("Turn context should be empty when nothing provided", "", context)
    }

    @Test
    fun `buildTurnContext omits 用户操控指令 when not provided`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null
        )
        assertFalse("Turn context must NOT contain 用户操控指令 when null", context.contains("用户操控指令"))
        assertEquals("Turn context should be empty when nothing provided", "", context)
    }

    @Test
    fun `buildTurnContext emits ctrl tag without empty title when only tag present`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            userCtrlInstruction = "<core_propmt_deepseek>"
        )
        assertTrue("Ctrl injection tag must still be emitted for server replacement", context.contains("<core_propmt_deepseek>"))
        assertFalse("即时状态参考项 title must NOT appear when only the placeholder tag exists", context.contains("## 即时状态参考项"))
    }

    @Test
    fun `buildTurnContext places ctrl tag before 即时状态参考项 title`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = "位置: 青云城 | 生命: 满",
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            userCtrlInstruction = "<core_propmt_deepseek>"
        )
        val tagIndex = context.indexOf("<core_propmt_deepseek>")
        val titleIndex = context.indexOf("## 即时状态参考项")
        val snapshotIndex = context.indexOf("主角状态快照")
        assertTrue("Ctrl tag must precede 即时状态参考项 title (instruction priority)", tagIndex in 0 until titleIndex)
        assertTrue("Title must have real reference content below it", titleIndex in 0 until snapshotIndex)
    }

    // ==================== 结构化伏笔建议（foreshadowingSet/Recycle 渲染） ====================

    private fun plotPreviewWithForeshadowing(setHooks: List<String>, recycleRefs: List<String>): String {
        return JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("content", "本轮指导正文")
            if (setHooks.isNotEmpty()) {
                put("foreshadowingSet", JSONArray().apply {
                    setHooks.forEach { put(JSONObject().apply {
                        put("hook", it); put("type", "I-CLUE"); put("recycle_criteria", "回收判定")
                    }) }
                })
            }
            if (recycleRefs.isNotEmpty()) {
                put("foreshadowingRecycle", JSONArray().apply {
                    recycleRefs.forEach { put(JSONObject().apply {
                        put("content", it); put("stage", "阶段1/2")
                    }) }
                })
            }
        }.toString()
    }

    @Test
    fun `buildTurnContext renders foreshadowing set and recycle directives`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            plotPreviewState = plotPreviewWithForeshadowing(
                setHooks = listOf("神秘玉佩似乎认得主角"),
                recycleRefs = listOf("铁匠老王的秘密")
            )
        )

        assertTrue("Must render 设置/提取伏笔建议 section", context.contains("设置/提取伏笔建议"))
        assertTrue("Must render 本轮埋设新伏笔 directive", context.contains("本轮埋设新伏笔"))
        assertTrue("Must include director-arranged hook", context.contains("神秘玉佩似乎认得主角"))
        assertTrue("Must render 本轮兑现/推进已有伏笔 directive", context.contains("本轮兑现/推进已有伏笔"))
        assertTrue("Must include recycle reference", context.contains("铁匠老王的秘密"))
        assertTrue("Must include recycle stage", context.contains("阶段1/2"))
        assertTrue("Must include type tag on set hook", context.contains("[I-CLUE]"))
    }

    @Test
    fun `buildTurnContext omits foreshadowing directives when none in plot preview`() {
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            plotPreviewState = plotPreviewWithForeshadowing(emptyList(), emptyList())
        )

        assertFalse("Must NOT render 设置/提取伏笔建议 when no arrays", context.contains("设置/提取伏笔建议"))
        assertFalse("Must NOT render 本轮埋设新伏笔 when set empty", context.contains("本轮埋设新伏笔"))
    }

    @Test
    fun `buildTurnContext renders 伏笔纪律 hard constraint with active foreshadowing entities`() {
        val entity = ForeshadowingEntity(
            foreshadowId = "f1", roomId = "r1", sceneId = "s1",
            content = "符文短剑似有隐藏铭文", foreshadowType = "I-CLUE",
            plantedRound = 3L, roomHistoryId = 1
        )
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            foreshadowingEntities = listOf(entity),
            includeFullText = false
        )

        assertTrue("Must render 当前活跃伏笔 section", context.contains("当前活跃伏笔"))
        assertTrue("Must render 伏笔纪律 constraint", context.contains("伏笔纪律"))
        assertTrue("Must forbid self-planting", context.contains("禁止自行制造/埋设新伏笔"))
        assertTrue("Must forbid upgrading mystery details", context.contains("神秘消息"))
        assertTrue("Must render active foreshadowing content", context.contains("符文短剑似有隐藏铭文"))
    }

    @Test
    fun `buildTurnContext narrator branch carries subtle-plant confident-payoff craft rule`() {
        val entity = ForeshadowingEntity(
            foreshadowId = "f1", roomId = "r1", sceneId = "s1",
            content = "玉佩遇热发烫", foreshadowType = "I-CLUE",
            plantedRound = 3L, roomHistoryId = 1,
            fullText = "玉佩内部封印着上古宗门信物"
        )
        val context = AgentPromptBuilder.buildTurnContext(
            playerSnapshot = null,
            characterSnapshot = null,
            foreshadowing = null,
            ragContext = null,
            foreshadowingEntities = listOf(entity),
            includeFullText = true
        )

        assertTrue("Must carry subtle-plant craft rule", context.contains("埋点呈现宜轻"))
        assertTrue("Must forbid heavy-handed inner-monologue plant", context.contains("暗暗记下"))
        assertTrue("Must require confident payoff demeanor", context.contains("胜券在握"))
        assertTrue("Must forbid self-explaining the foreshadowing", context.contains("禁止自我解说伏笔来龙去脉"))
        assertTrue("Must render full text in narrator mode", context.contains("玉佩内部封印着上古宗门信物"))
    }

    // ==================== 点名旁白：剧情建议注入判定 ====================

    private fun plotPreviewStateJson(): String = JSONObject().apply {
        put("step", 2)
        put("duration", 1)
        put("content", "剧情指导正文")
    }.toString()

    @Test
    fun `adventure prompt skips plot preview section when includePlotPreview false`() {
        // 默认 includePlotPreview=true：剧情建议注入 system prompt（现仅 debug 轮保留此通路）
        val withPreview = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "用户",
            userDescription = null,
            sceneDescription = null,
            plotPreviewState = plotPreviewStateJson()
        )
        assertTrue("默认应注入本轮剧情建议", withPreview.contains("### 本轮剧情建议"))
        assertTrue("默认应渲染剧情指导正文", withPreview.contains("剧情指导正文"))

        // 正常轮/旁白轮：剧情建议迁至用户最新会话层，system prompt 跳过同节避免重复
        val withoutPreview = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "用户",
            userDescription = null,
            sceneDescription = null,
            plotPreviewState = plotPreviewStateJson(),
            includePlotPreview = false
        )
        assertFalse("includePlotPreview=false 不得注入本轮剧情建议", withoutPreview.contains("### 本轮剧情建议"))
        assertFalse("includePlotPreview=false 不得渲染剧情指导正文", withoutPreview.contains("剧情指导正文"))
    }

    @Test
    fun `buildPlotPreviewSection renders directly for user layer injection`() {
        // 正常轮/旁白轮均由 AdventureAgentService 渲染后经 buildMessagesArray 注入用户最新会话层
        val section = AgentPromptBuilder.buildPlotPreviewSection(plotPreviewStateJson(), isModern = false)
        assertTrue("应渲染剧情建议标题", section.contains("### 本轮剧情建议"))
        assertTrue("应渲染剧情指导正文", section.contains("剧情指导正文"))
        assertTrue("应含注意事项", section.contains("注意事项"))
    }

    @Test
    fun `buildPlotPreviewSection renders directives block when content empty`() {
        // content 为空但 selfCheck 未兑现 → 仅输出指令块（自检点名），不输出剧情标题；迁至用户层时同样保持
        val preview = JSONObject().apply {
            put("step", 2)
            put("selfCheck", JSONObject().apply {
                put("meets_expectation", false)
                put("core_conflict", "核心矛盾")
            })
        }.toString()
        val section = AgentPromptBuilder.buildPlotPreviewSection(preview, isModern = false)
        assertFalse("content 为空时不得输出剧情建议标题", section.contains("### 本轮剧情建议"))
        assertTrue("应输出叙事自检指令", section.contains("叙事自检"))
        assertTrue("自检应点名未兑现项", section.contains("核心矛盾"))
    }
}

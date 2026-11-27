package com.ai.stargglechat.data.util

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演 B 结果锚点报告在主 LLM「本轮剧情建议」中的结构化渲染
 * [AgentPromptBuilder.buildPlotPreviewSection]：
 * - 章节名/目标/事件分析/角色动机/阻碍/助力/拉扯/反转/节奏/爽点/高光/后续走向各节均渲染；
 * - 非空字段门控（plot_struggle/unexpected_reversal 空则不渲染）；
 * - 注入契约=结果锚点：角色血肉优先声明前置，走位/剧情详细设计已砍除不渲染；
 * - 指令块（伏笔/脑洞/自检）保留；
 * - legacy content 仍走旧路径。
 */
class PlotPreviewReportRenderTest {

    private fun buildSection(preview: String): String =
        AgentPromptBuilder.buildPlotPreviewSection(preview, isModern = false)

    @Test
    fun `renders full structured report from anchor-field state`() {
        val preview = fullReportState().toString()

        val section = buildSection(preview)

        assertTrue("must render 剧情指导 title with anchor framing", section.contains("### 本章剧情指导规则"))
        assertTrue("must render 高潮目标 from A", section.contains("本轮高潮目标：血洗北山"))
        assertTrue("must render 用户核心欲望 from A", section.contains("用户核心欲望：复仇"))
        assertTrue("must render 章节名", section.contains("本章章节名：夜径引燃"))
        assertTrue("must render 本章主角目标 (2026-09-12 改名：原本章主角目标)", section.contains("本章主角目标"))
        assertTrue("must render 事件分析 with drive-chain framing", section.contains("事件分析（驱动因果链）"))
        // 2026-09-12 五轮：链中写明的代价须真实兑现（防正文无伤通关）
        assertTrue("must require chain cost landing in prose", section.contains("链中写明的代价须真实兑现"))
        // world_brief 是正文世界细节唯一真源（世界设定两节已从主LLM prompt 移除，2026-09-11），
        // 渲染在任务锚点字段（主角目标/事件分析）之后、角色层之前（资料殿后不抢任务锚点注意力）
        assertTrue("must render 本轮世界资料 anchor", section.contains("本轮世界资料"))
        assertTrue("must render world brief text", section.contains("血月楼为本地三流势力"))
        val worldBriefIdx = section.indexOf("本轮世界资料")
        val anchorGoalIdx = section.indexOf("本章主角目标")
        val motivationIdx = section.indexOf("角色动机")
        assertTrue("world brief must follow task anchors", worldBriefIdx > anchorGoalIdx)
        assertTrue("world brief must precede character layer", worldBriefIdx in 0 until motivationIdx)
        assertTrue("must render 角色动机", section.contains("角色动机"))
        assertTrue("must render 阻力因果链 (2026-09-13 三链改造：scene_barrier 升格)", section.contains("阻力因果链"))
        assertTrue("resistance chain must carry causal rendering discipline", section.contains("阻力须以因果呈现"))
        assertTrue("must render 助力因果链 (2026-09-13 三链改造：plot_assist 升格)", section.contains("助力因果链："))
        assertTrue("assist chain must demand provenance and cost landing", section.contains("禁止无根天降"))
        assertTrue("must render 剧情拉扯", section.contains("剧情拉扯"))
        assertTrue("must render 威胁烈度与脱困资本 (2026-08-30 safety_core 口径迁移)", section.contains("威胁烈度与脱困资本"))
        assertTrue("must render safety cushion item", section.contains("坊市禁斗法"))
        assertTrue("must render main-LLM threat constraint", section.contains("威胁按真实烈度落地"))
        // 2026-08-30 二修：制约→主角反制——无反制资本时禁止让威胁自行消散
        assertTrue("threat must land even without counters", section.contains("禁止让威胁自行消散"))
        assertTrue("must render 信息差", section.contains("信息差"))
        assertTrue("must render 突发反转", section.contains("突发反转"))
        // 2026-09-12 节拍化治理：节奏控制行删除，槽位换成行为可能性发散（节拍自主）静态锚
        assertFalse("must NOT render 节奏控制 (2026-09-12 删除)", section.contains("节奏控制"))
        assertTrue("must render 行为可能性发散 anchor", section.contains("行为可能性发散"))
        assertTrue("divergence must forbid beat-template progression", section.contains("禁止按固定节拍模板推进"))
        assertTrue("must render 爽点方向", section.contains("爽点方向"))
        assertTrue("must render 后续剧情走向", section.contains("### 后续剧情走向"))
        assertTrue("follow-up must keep climax sustainable", section.contains("重大高潮可持续"))
        assertTrue("must carry 角色动机 detail", section.contains("动机 守护宗门"))
        // 2026-09-01 注入契约=结果锚点：血肉优先声明前置（先裁决后锚点），走位/详细设计砍除
        assertTrue("must carry flesh-first arbitration before anchors", section.contains("角色血肉优先于节拍达成"))
        val arbitrationIdx = section.indexOf("角色血肉优先于节拍达成")
        val goalIdx = section.indexOf("本章主角目标")
        assertTrue("arbitration must precede anchor fields", arbitrationIdx in 0 until goalIdx)
        assertTrue("must forbid fill-in-the-blank reading", section.contains("禁止把锚点当填空模板逐项兑现"))
        assertFalse("must NOT render 人物走位 (2026-09-01 砍除)", section.contains("人物走位"))
        assertFalse("must NOT render 剧情详细设计 (2026-09-01 砍除)", section.contains("剧情详细设计"))
        // 2026-08-31 笔墨重心锚：高光行渲染、内联笔墨指令；2026-09-11 起终点制：包裹文案改「高光事件」
        assertTrue("must render 本章高光 anchor", section.contains("本章高光"))
        assertTrue("must carry highlight frame text", section.contains("孙悟空当众被砍下头颅"))
        assertTrue("must carry inline ink instruction", section.contains("展开写足"))
        assertTrue("must require protagonist active position in highlight", section.contains("主角在高光事件中须有主动位置"))
        // 2026-09-11 禁画面编排：画面构图/现场反应归正文自主编排（B 只给核心事件句）
        assertTrue("must hand frame direction back to prose", section.contains("镜头构图、现场反应、节奏切分由你自主编排"))
        // 2026-09-04 实力错位豁免：弱小主角涉足高级博弈时渔利位合法，禁的是纯旁观无收获
        assertTrue("must allow gleaning position on power mismatch", section.contains("渔利位"))
        assertTrue("must forbid only the empty-handed spectator", section.contains("禁止纯旁观无收获"))
        // 2026-09-03 收获必然性锚：收获行渲染、正文落袋指令
        assertTrue("must render 收获因果链 anchor (2026-09-13 三链改造)", section.contains("收获因果链："))
        assertTrue("must carry harvest text", section.contains("夺回玄铁令牌"))
        assertTrue("must require harvest lands in prose", section.contains("收获须在正文实际兑现落袋"))
    }

    @Test
    fun `ink allocation forbids single-frame chapters`() {
        // 2026-09-11 笔墨再分配：「其余过渡从简」在言情线被泛化成整章只有高光一帧有肉（笔墨零和）——
        // 收紧为「过场至多一两句 + 核心事件/收获兑现各自独立展开」；成果兑现须场景化非记录式一句带过
        val section = buildSection(fullReportState().toString())

        assertFalse("old blanket concession must be gone", section.contains("其余过渡从简"))
        assertTrue("transitions may be brief but bounded", section.contains("过场至多一两句"))
        assertTrue("core event must unfold independently", section.contains("各自独立展开写足"))
        assertTrue("single-frame chapter must be forbidden", section.contains("禁止整章只有高光一帧有肉"))
        assertTrue("harvest must be scene-ified", section.contains("禁止记录式一句带过"))
        // 高光重心锚保留（不被稀释——防退回「高光两三句带过」旧病）
        assertTrue(section.contains("展开写足"))
        assertTrue(section.contains("收获须在正文实际兑现落袋"))
    }

    @Test
    fun `omits highlight row when absent and rest renders`() {
        val preview = fullReportState().apply { remove("highlightMoment") }.toString()

        val section = buildSection(preview)

        assertFalse("must NOT render 本章高光 when empty", section.contains("本章高光"))
        assertTrue("rest of report intact", section.contains("爽点方向"))
    }

    @Test
    fun `highlight alone triggers report render gate`() {
        // 渲染门控：hasReportFields 须纳入 highlightMoment（旧缓存对象无此 key 时 optString 返回空，自然跳过）
        val preview = JSONObject().apply {
            put("step", 3)
            put("highlightMoment", "孙悟空当众被砍下头颅，四周传来一阵阵惊呼")
        }.toString()

        val section = buildSection(preview)

        assertTrue("highlight alone triggers report render", section.contains("### 本章剧情指导规则"))
        assertTrue("highlight rendered", section.contains("孙悟空当众被砍下头颅"))
    }

    @Test
    fun `harvest alone triggers report render gate`() {
        // 渲染门控：hasReportFields 须纳入 chapterHarvest（收获必然性锚，2026-09-03）
        val preview = JSONObject().apply {
            put("step", 2)
            put("chapterHarvest", "欠下商队人情（人脉筹码）")
        }.toString()

        val section = buildSection(preview)

        assertTrue("harvest alone triggers report render", section.contains("### 本章剧情指导规则"))
        assertTrue("harvest rendered", section.contains("欠下商队人情"))
    }

    @Test
    fun `renders assist seed with no-early-cash-in discipline`() {
        // 2026-09-13 助力苗头跨轮兑现锚：本章正文只呈现征兆，兑现归下一章指导
        val preview = fullReportState().put("assistSeed", "师尊的传讯玉符亮起").toString()

        val section = buildSection(preview)

        assertTrue("must render 助力苗头 row", section.contains("助力苗头：师尊的传讯玉符亮起"))
        assertTrue("must forbid early cash-in", section.contains("禁止提前兑现"))
        assertTrue("must schedule cash-in next chapter", section.contains("兑现安排在下一章"))
    }

    @Test
    fun `omits assist seed row when absent`() {
        // fullReportState 无 assistSeed 键 → 不渲染、零噪音（存量房间兼容）
        val section = buildSection(fullReportState().toString())

        assertFalse("must NOT render 助力苗头 when absent", section.contains("助力苗头"))
    }

    @Test
    fun `assist seed alone triggers report render gate`() {
        // 渲染门控：hasReportFields 须纳入 assistSeed（苗头是 B→正文「本章出苗头」的唯一下发通道）
        val preview = JSONObject().apply {
            put("step", 3)
            put("assistSeed", "追兵营地灯火骤灭")
        }.toString()

        val section = buildSection(preview)

        assertTrue("seed alone triggers report render", section.contains("### 本章剧情指导规则"))
        assertTrue("seed rendered", section.contains("追兵营地灯火骤灭"))
    }

    @Test
    fun `omits optional struggle info-gap and reversal when empty`() {
        val preview = fullReportState().apply {
            remove("plotStruggle")
            remove("infoGap")
            remove("unexpectedReversal")
        }.toString()

        val section = buildSection(preview)

        assertFalse("must NOT render 剧情拉扯 when empty", section.contains("剧情拉扯"))
        assertFalse("must NOT render 信息差 when empty", section.contains("信息差"))
        assertFalse("must NOT render 突发反转 when empty", section.contains("突发反转"))
        assertTrue("rest of report intact", section.contains("本章主角目标"))
    }

    @Test
    fun `legacy tensionRhythm state key is no longer rendered`() {
        // 2026-09-12 节拍化治理：tension_rhythm 字段删除后，存量缓存中的 tensionRhythm 不得再渲染成逐拍执行单
        val preview = fullReportState().apply {
            put("tensionRhythm", "开场绷紧→围杀爆发→喘息→二选一→收束钩子")
        }.toString()

        val section = buildSection(preview)

        assertFalse("节奏控制 must not render", section.contains("节奏控制"))
        assertFalse("raw rhythm text must not leak into prose prompt", section.contains("开场绷紧"))
        assertTrue("rest of report intact", section.contains("### 后续剧情走向"))
    }

    @Test
    fun `renders report when only safety_core present`() {
        // safety_core 非空即触发报告渲染门控（不整份丢弃）
        val preview = JSONObject().apply {
            put("step", 3)
            put("safetyCore", JSONArray().apply { put("坊市禁斗法（来源：场景规则）") })
        }.toString()

        val section = buildSection(preview)

        assertTrue("safety_core alone triggers report render", section.contains("### 本章剧情指导规则"))
        assertTrue("threat intensity rendered", section.contains("威胁烈度与脱困资本"))
        assertTrue("cushion item rendered", section.contains("坊市禁斗法"))
    }

    @Test
    fun `omits safety cushion when absent`() {
        val preview = fullReportState().apply { remove("safetyCore") }.toString()

        val section = buildSection(preview)

        assertFalse("must NOT render 威胁烈度与脱困资本 when absent", section.contains("威胁烈度与脱困资本"))
        assertFalse("must NOT render threat constraint without cushion", section.contains("威胁按真实烈度落地"))
        assertTrue("rest of report intact", section.contains("剧情拉扯"))
    }

    @Test
    fun `renders report fields from minimal anchor state`() {
        // 少数锚点字段非空即渲染（不整份丢弃）——防 max_tokens 截断后半份报告丢失
        val preview = JSONObject().apply {
            put("step", 3)
            put("chapterName", "夜径引燃")
            put("chapterGoal", "主角被迫二选一")
            put("sceneBarrier", "影卫围杀")
            put("characterSceneDetail", JSONArray().apply {  // legacy 数据：已砍除，不得渲染
                put(JSONObject().apply {
                    put("name", "叶尘"); put("location", "北山断崖"); put("action", "背对悬崖")
                    put("interaction", "对峙血月楼主"); put("emotion", "冷厉")
                })
            })
        }.toString()

        val section = buildSection(preview)

        assertTrue("must still render report title", section.contains("### 本章剧情指导规则"))
        assertTrue("must render chapter name", section.contains("本章章节名：夜径引燃"))
        assertTrue("must render chapter goal", section.contains("本章主角目标"))
        assertTrue("must render resistance chain", section.contains("阻力因果链"))
        assertFalse("must NOT render character blocking (2026-09-01 砍除)", section.contains("人物走位"))
        assertFalse("must NOT render 剧情详细设计 heading", section.contains("### 剧情详细设计"))
        assertFalse("density rule removed (2026-08-29 病根=B薄脊骨，结构字段已结构性修复)", section.contains("爽点密度硬规则"))
    }

    @Test
    fun `still injects directives block without density rule`() {
        val preview = fullReportState().apply {
            put("selfCheck", JSONObject().apply {
                put("meets_expectation", false)
                put("core_conflict", "选择类·阶段1/2")
            })
            put("brainstormActivated", JSONObject().apply {
                put("catalyst", "路过的商队恰好携有解毒灵草")
                put("type", "助力")
            })
        }.toString()

        val section = buildSection(preview)

        assertFalse("density rule removed", section.contains("爽点密度硬规则"))
        assertTrue("self-check directive injected", section.contains("叙事自检"))
        assertTrue("brainstorm catalyst injected", section.contains("本轮脑洞催化剂"))
    }

    @Test
    fun `legacy content path still renders`() {
        val preview = JSONObject().apply {
            put("step", 2)
            put("duration", 1)
            put("content", "旧版剧情指导正文")
        }.toString()

        val section = buildSection(preview)

        assertTrue("legacy renders 剧情建议 title", section.contains("### 本轮剧情建议"))
        assertTrue("legacy carries content text", section.contains("旧版剧情指导正文"))
        assertFalse("legacy no longer injects density rule", section.contains("爽点密度硬规则"))
        assertFalse("legacy does not render new report headers", section.contains("本章主角目标"))
    }

    @Test
    fun `blank state renders only directives fallback`() {
        val preview = JSONObject().apply {
            put("step", 4)
            put("selfCheck", JSONObject().apply {
                put("meets_expectation", false)
                put("core_conflict", "核心矛盾")
            })
        }.toString()

        val section = buildSection(preview)

        assertFalse("no 剧情建议 title when blank", section.contains("### 本章剧情指导规则"))
        assertFalse("fallback no longer carries density rule", section.contains("爽点密度硬规则"))
        assertTrue("fallback keeps self-check directive", section.contains("叙事自检"))
    }

    // ==================== 预告缺失兜底（buildPreviewMissingFallback） ====================

    @Test
    fun `preview missing fallback renders full structural skeleton`() {
        val fallback = AgentPromptBuilder.buildPreviewMissingFallback()

        assertTrue("must have 剧情建议 header", fallback.contains("### 本轮剧情建议"))
        assertTrue("must carry 主角目标/驱动因果链 (2026-09-12 口径)", fallback.contains("主角本章目标") && fallback.contains("驱动因果链"))
        assertTrue("fallback chains require complex behavior chain", fallback.contains("至少3个行为构成复杂行为链"))
        assertTrue("fallback causal chain must not be beat linkage", fallback.contains("禁剧情流水线"))
        assertTrue("must carry 角色动机+攻防配对", fallback.contains("核心动机") && fallback.contains("攻防配对"))
        assertTrue("must carry 冲突/阻碍/生死压力", fallback.contains("核心冲突") && fallback.contains("生死压力"))
        assertTrue("must carry 主动+被动助力/机缘", fallback.contains("主动助力") && fallback.contains("环境机缘"))
        assertTrue("must carry 关键选择拉扯僵持", fallback.contains("进退两难") && fallback.contains("博弈僵持"))
        assertTrue("must carry 信息差反转（非爽高潮）", fallback.contains("突发意外") && fallback.contains("非爽高潮阶段"))
        assertTrue("must carry 节奏+爽点锚定", fallback.contains("锚定爽感类型"))
        // 2026-08-30 兜底模板同步烈度锚：裸奔轮也不许纯对话推进
        assertTrue("must carry substantive collision floor", fallback.contains("实质碰撞保底"))
        assertTrue("must forbid pure-dialogue progression", fallback.contains("禁止纯对话推进"))
    }

    @Test
    fun `buildPlotPreviewSection blank still returns empty (fallback via caller)`() {
        // 兜底由调用方 ifBlank 触发，buildPlotPreviewSection 本身对空白 state 保持 return ""，
        // 避免 buildTurnContext 等其他调用方误注入
        assertEquals("", AgentPromptBuilder.buildPlotPreviewSection(null, isModern = false))
        assertEquals("", AgentPromptBuilder.buildPlotPreviewSection("", isModern = false))
    }

    // ==================== system prompt 注入兜底（buildAdventureSystemPrompt） ====================

    @Test
    fun `system prompt does not inject fallback when preview missing (fallback goes to user layer)`() {
        // 预告缺失时兜底由 Phase 5 注入用户最新会话层，system prompt 不再兜底（避免与用户层重复）
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            plotPreviewState = null,
            includePlotPreview = true
        )

        assertFalse("系统层不注入兜底（兜底在用户最新会话层）", prompt.contains("导演预告暂未生成"))
        assertFalse("系统层无剧情建议节", prompt.contains("### 本轮剧情建议"))
    }

    @Test
    fun `system prompt keeps real preview when present`() {
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            plotPreviewState = """{"step":3,"chapterName":"夜径引燃","chapterGoal":"二选一"}""",
            includePlotPreview = true
        )

        assertTrue("real preview rendered", prompt.contains("本章主角目标"))
        assertFalse("no fallback when real preview present", prompt.contains("导演预告暂未生成"))
    }

    @Test
    fun `system prompt skips preview entirely when includePlotPreview false`() {
        // 正常轮/旁白轮 system prompt 均跳过剧情建议（该节已迁用户层注入），兜底也不应出现
        val prompt = AgentPromptBuilder.buildAdventureSystemPrompt(
            userName = "测试用户",
            userDescription = null,
            sceneDescription = null,
            plotPreviewState = null,
            includePlotPreview = false
        )

        assertFalse("点名旁白 system prompt 不注入剧情建议兜底", prompt.contains("本轮剧情建议"))
    }

    // ==================== 金手指分层注入（unlock 渲染 + 代码侧键不外泄） ====================

    @Test
    fun `renders recycle unlock payload for golden finger line`() {
        // 主 LLM 获知本轮解锁内容的唯一通道：recycle 条目的 unlock 渲染为「→ 解锁：…」
        val preview = fullReportState().apply {
            put("foreshadowingRecycle", JSONArray().apply {
                put(JSONObject().apply {
                    put("content", "残剑雷纹来历")
                    put("stage", "阶段1/总3")
                    put("unlock", "驭雷：引动天地雷电伤敌")
                    put("unlock_layer", 1)
                })
            })
        }.toString()

        val section = buildSection(preview)

        assertTrue("unlock 渲染", section.contains("→ 解锁：驭雷：引动天地雷电伤敌"))
        assertTrue("recycle content 照常渲染", section.contains("残剑雷纹来历"))
    }

    @Test
    fun `recycle items without unlock render unchanged`() {
        val preview = fullReportState().apply {
            put("foreshadowingRecycle", JSONArray().apply {
                put(JSONObject().apply {
                    put("content", "旧约之谜")
                    put("stage", "阶段2/总3")
                })
            })
        }.toString()

        val section = buildSection(preview)

        assertTrue(section.contains("旧约之谜"))
        assertFalse("无 unlock 不渲染解锁段", section.contains("→ 解锁："))
    }

    @Test
    fun `does not render code-side golden finger keys`() {
        // 代码侧键（goldenFingerComplete 已消费剥除 / gf_breakthrough 下轮 B 门禁用）
        // 均不得进入主 LLM 渲染——白名单读取口径的负向断言
        val preview = fullReportState().apply {
            put("goldenFingerComplete", JSONObject().apply { put("mechanism", "引雷三次") })
            put("gf_breakthrough", true)
        }.toString()

        val section = buildSection(preview)

        assertFalse("goldenFingerComplete 不入正文链路", section.contains("goldenFingerComplete"))
        assertFalse(section.contains("引雷三次"))
        assertFalse("gf_breakthrough 不入正文链路", section.contains("gf_breakthrough"))
    }

    // ==================== 主角行为锚（protagonistAction，2026-09-10 主角戏份锚） ====================

    @Test
    fun `renders protagonist action line as execution-subject anchor`() {
        val preview = fullReportState().put(
            "protagonistAction",
            "立场：夺回玄铁令牌救师妹 | 结果位置：主导 | 结果事件：识破血月楼埋伏，令牌到手"
        ).toString()

        val section = buildSection(preview)

        // 2026-09-11 起终点制：锚标题改「主角立场与结果位置」，行为步骤清单供给拔除
        assertTrue("must render 主角立场与结果位置 anchor", section.contains("**主角立场与结果位置（主角戏份锚）**"))
        assertTrue("must carry stance text", section.contains("立场：夺回玄铁令牌救师妹"))
        assertTrue("must carry outcome event text", section.contains("识破血月楼埋伏"))
        assertTrue("must demand protagonist as execution subject", section.contains("正文以主角为执行主体演绎"))
        assertTrue("must forbid camera-protagonist rendering", section.contains("禁止把主角演成全程旁观的镜头"))
        // 血肉归正文的边界同时保留
        assertTrue("flesh still belongs to prose", section.contains("血肉仍归你创作"))
        // 路径归正文：试探/权衡/受阻/调整由主角行动因果链走完，禁跳步直奔结果
        assertTrue("must demand behavior causal chain for the path", section.contains("须由主角的行动因果链自然走完"))
        assertTrue("must forbid step-skipping to results", section.contains("禁止跳步直奔结果"))
        // 渲染位置：角色动机之后、阻力因果链之前（主角立场与结果位置是对场面的主动介入）
        val actionIdx = section.indexOf("主角立场与结果位置")
        val motivationIdx = section.indexOf("角色动机")
        val barrierIdx = section.indexOf("阻力因果链")
        assertTrue("action anchor must follow motivation list", actionIdx > motivationIdx)
        assertTrue("action anchor must precede scene barrier", actionIdx in 0 until barrierIdx)
    }

    @Test
    fun `renders micro-behavior causal chain rule unconditionally`() {
        // 2026-09-11 关键行动决策链：B 拔除步骤供给后，正文须自行补行动间的判断与反馈——
        // 无条件渲染（只要有指导就有决策链约束），与 protagonistAction 有无无关
        val section = buildSection(fullReportState().toString())

        assertTrue("must render decision-chain rule", section.contains("关键行动决策链（行为因果强制）"))
        assertTrue("must require dual decision evidence before key actions", section.contains("收益判断/风险预判/退路准备至少呈现两项"))
        assertTrue("decision evidence must be behavioral not introspective", section.contains("禁止心理独白式罗列"))
        assertTrue("actions must chain via feedback", section.contains("以「上一动作的反馈」衔接「下一动作的原因」"))
        assertTrue("must forbid parallel task-style progression", section.contains("禁止并列完成任务式递进"))
    }

    @Test
    fun `protagonist action alone triggers report render gate`() {
        // 渲染门控：hasReportFields 须纳入 protagonistAction（主角戏份锚，2026-09-10）
        val preview = JSONObject().apply {
            put("step", 2)
            put("protagonistAction", "立场：不退 | 结果位置：借势 | 结果事件：借巡山队冲散追兵")
        }.toString()

        val section = buildSection(preview)

        assertTrue("action anchor alone triggers report render", section.contains("### 本章剧情指导规则"))
        assertTrue("action anchor rendered", section.contains("主角立场与结果位置"))
    }

    @Test
    fun `omits protagonist action row when absent`() {
        // 旧缓存状态无 protagonistAction 键 → 不渲染、零噪音（存量房间兼容）
        val section = buildSection(fullReportState().toString())

        assertFalse("must NOT render 主角立场与结果位置 when absent", section.contains("主角立场与结果位置"))
        assertTrue("rest of report intact", section.contains("本章高光"))
    }

    // ==================== helpers ====================

    /** 构造一个完整的 B 结果锚点报告内部状态（camelCase） */
    @Test
    fun `omits escalation block when streak zero`() {
        // 2026-09-06 避战升级机制：escalateStreak 缺失/为 0 时不渲染强制升级轮，契约行原样保留
        val preview = fullReportState().put("escalateStreak", 0).toString()

        val section = buildSection(preview)

        assertFalse("must NOT render 强制升级轮 at streak 0", section.contains("强制升级轮"))
        assertTrue("flesh-first arbitration must stay intact", section.contains("锚点是下限，不是上限"))
    }

    @Test
    fun `renders escalation block overriding beat-slip license when streak positive`() {
        val preview = fullReportState().put("escalateStreak", 2).toString()

        val section = buildSection(preview)

        assertTrue("must render 强制升级轮 anchor", section.contains("强制升级轮"))
        assertTrue("must supersede beat-slip license", section.contains("本条款优先于上文节拍偏移许可"))
        assertTrue("must forbid verbal defusal", section.contains("禁止主角用说服/谈判/嘴炮化解"))
        assertTrue("must forbid third-party rescue", section.contains("禁止第三方出面解围"))
        assertTrue("must forbid postponement", section.contains("禁止改期/转移到别处"))
        assertTrue("must forbid background news", section.contains("禁止写成背景新闻"))
        assertTrue("event freedom must stay", section.contains("事件如何发生、过程与台词仍归你自由创作"))
        val escalationIdx = section.indexOf("强制升级轮")
        val goalIdx = section.indexOf("本轮高潮目标")
        assertTrue("escalation block must precede anchor fields (前置防静默降权)", escalationIdx in 0 until goalIdx)
    }

    private fun fullReportState(): JSONObject {
        return JSONObject().apply {
            put("step", 3)
            put("duration", 2)
            put("chapterTitle", "血洗北山")   // A 注入
            put("userPreference", "复仇")      // A 注入
            put("chapterName", "夜径引燃")      // B 章节名
            put("chapterGoal", "主角被迫在救人与保机缘间二选一")
            put("eventAnalysis", "事件核心：血月楼截杀 | 层次：组织 | 影响：北山平衡被打破")
            put("worldBrief", "北山为凡人城镇外围，血月楼为本地三流势力，炼气期修士已属高位")
            put("characterMotivation", JSONArray().apply {
                put(JSONObject().apply {
                    put("name", "叶尘"); put("role", "主角")
                    put("motivation", "守护宗门"); put("goal", "夺回玄铁令牌"); put("stakes", "师妹性命")
                })
                put(JSONObject().apply {
                    put("name", "血月楼主"); put("role", "反派")
                    put("motivation", "追查遗物下落"); put("goal", "抓住主角逼问"); put("stakes", "旧主遗愿")
                })
            })
            put("sceneBarrier", "外部：影卫围杀；内部：见死不救的两难")
            put("safetyCore", JSONArray().apply {
                put("坊市禁斗法，违者遭执法队缉拿（来源：场景规则）")
                put("主角藏强，对方探查只见到凡人气血（来源：力量体系）")
            })
            put("plotAssist", "路过商队透露埋伏（押注主角回报）")
            put("chapterHarvest", "夺回玄铁令牌（欲望推进），欠下商队人情（人脉筹码）")
            put("plotStruggle", "救师妹还是保机缘")
            put("infoGap", "主角识破埋伏 | 知情者：主角 | 不知情者：楼主 | 激活点：楼主踏入陷阱")
            put("unexpectedReversal", "楼主与主角旧识")
            put("satisfyingType", "突破反杀")
            put("conflictFollowUp", "血月楼全面报复")
            put("highlightMoment", "孙悟空当众被砍下头颅，四周传来一阵阵惊呼")
        }
    }
}

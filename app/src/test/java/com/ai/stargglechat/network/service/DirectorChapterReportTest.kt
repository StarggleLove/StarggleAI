package com.ai.stargglechat.network.service

import com.ai.stargglechat.data.repository.UserInfoRepository
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证导演 B 本章报告的关键提示词契约：
 * - [RoomAdventureCallService.buildDirectorOutlineRelation]：弧线方向=剧情方向（方向对齐，不逐章覆盖），B 自主设计本章报告；
 * - [RoomAdventureCallService.buildDirectorChapterRhythmRule]：章节节奏状态机（五段循环：铺垫→冲突→危机→高潮→收获 + 即兴小高潮）；
 * - [RoomAdventureCallService.buildDirectorFieldDefinitions]：结果锚点字段齐备 + 角色动机数组（goal 互为攻防配对）；
 * - [RoomAdventureCallService.buildDirectorPreviewJsonTemplate]：JSON 输出模板含全部字段。
 *
 * 2026-08-30 减脂（防主LLM当执行清单）：tension_rhythm 三要素化禁节拍编排；
 * safety_core 从「不下死手理由清单」改为「威胁烈度+脱困资本」；威胁处理从「三选一合规检查」
 * 改为「威胁默认真实落地」。
 * 2026-09-01 砍除 character_scene_detail（走位）与 chapter_statement（剧情详细设计）：调试报告实锤
 * 主LLM把走位表当逐行任务清单、把大章总述当填空模板（完形填空），角色按剧本走位、「走完即切」；
 * 攻防配对迁移到 character_motivation 的 goal。本测试防止两字段以旧名复活。
 * 2026-09-03 主角主体性+收获必然：highlight_moment 补「默认由主角主导」（实测爽点全由助力发放、
 * 主角被动躺享）；新增 chapter_harvest 收获层 + 终检第 15 条收获合规（原副本/金手指合规顺延 16/17）。
 */
class DirectorChapterReportTest {

    private val service = RoomAdventureCallService(mockk<UserInfoRepository>(), mockk(relaxed = true))

    @Test
    fun `outline relation treats arc direction as direction not script`() {
        val relation = service.buildDirectorOutlineRelation()

        assertTrue("must carry 方向对齐 header", relation.contains("指导-弧线方向关系"))
        assertTrue("must mark arc direction as direction reference", relation.contains("剧情弧线方向"))
        assertTrue("must say not chapter-by-chapter script", relation.contains("不是逐章脚本"))
        assertTrue("must grant B autonomy", relation.contains("自主设计"))
        assertTrue("must anchor same arc/climax", relation.contains("剧情弧"))
        assertTrue("must anchor first node as opening scene anchor", relation.contains("弧线首节点") && relation.contains("开场场景锚点"))
        assertFalse("must NOT require covering 4+ chapters", relation.contains("至少4个章节") || relation.contains("覆盖4章"))
    }

    @Test
    fun `chapter rhythm state machine carries five-phase loop`() {
        val rhythm = service.buildDirectorChapterRhythmRule()

        assertTrue("must carry 章节节奏状态机", rhythm.contains("章节节奏状态机"))
        assertTrue("must carry five-phase loop", rhythm.contains("铺垫→冲突→危机→高潮→收获"))
        assertTrue("setup phase is exactly 1 round", rhythm.contains("铺垫只允许1轮"))
        assertTrue("conflict round 2 must escalate or settle", rhythm.contains("冲突第2轮必须二选一"))
        assertTrue("conflict outcome branches seed foreshadowing", rhythm.contains("新增敌人信息相关伏笔") && rhythm.contains("新增配角隐秘相关伏笔"))
        assertTrue("crisis outcome priority orders safe-crush last", rhythm.contains("完胜（碾压——危机段慎用"))
        assertTrue("crisis defeat plants comeback foreshadow", rhythm.contains("反杀/涅槃伏笔助力副本"))
        // 2026-09-01 节奏位置锚：危机负结局窗口统一按 step3 总连续轮数口径（B 免推算危机段内轮次）
        assertTrue("crisis defeat window anchored to total-round-5口径", rhythm.contains("总连续第5轮的危机末轮"))
        assertTrue("rhythm rule must point B to code-computed 节奏位置锚", rhythm.contains("节奏位置锚"))
        assertTrue("prev climax → stay climax", rhythm.contains("持续高潮"))
        assertTrue("climax stays 3-8 chapters", rhythm.contains("3-8"))
        assertTrue("climax over 8 rounds → rest period", rhythm.contains("duration≥8"))
        assertTrue("impromptu mini-climax exempt from rhythm", rhythm.contains("即兴小高潮"))
        assertTrue("harvest round carries inventory reflection", rhythm.contains("收获轮"))
        // 2026-09-07 收获轮四面结算：高潮善后正向清账（变现/心态/关系/善后），不止清点+阴影钩子
        assertTrue("harvest round must carry four-way settlement", rhythm.contains("四面结算"))
        assertTrue("settlement must convert climax gains into hard power", rhythm.contains("资源变现"))
        assertTrue("settlement must cover mindset shift", rhythm.contains("心态留痕"))
        assertTrue("settlement must cover social relation shifts", rhythm.contains("关系结算"))
        assertTrue("settlement must settle aftermath debts", rhythm.contains("善后填平"))
        assertTrue("settlement debts must be scheduled not erased", rhythm.contains("禁止凭空一笔勾销"))
        assertTrue("must reject flat padding and branches in climax", rhythm.contains("流水账铺垫"))
    }

    @Test
    fun `step conversion pins physical facts over atmosphere self-assessment`() {
        val rhythm = service.buildDirectorChapterRhythmRule()

        // 2026-09-04 口径钉死：step 判定=物理事实，禁止氛围/心理自评（防假危机轮漂移）
        assertTrue("conversion must require physical facts", rhythm.contains("物理事实判定，禁止按氛围/心理自评"))
        assertTrue("step2 must be bounded to no-contact soft conflict", rhythm.contains("无攻击出手、无身体接触"))
        assertTrue("step3 must list physical fact conditions", rhythm.contains("命中任一物理事实才算"))
        assertTrue("step3 must require landed attack", rhythm.contains("攻击已出手/武器法术已落地/身体已受制"))
        assertTrue("step3 must require materialized kill intent", rhythm.contains("杀意已化为动作"))
        assertTrue("step3 must cover deadly environment", rhythm.contains("必死之局/猎杀场/崩塌禁地"))
        assertTrue("romance adapted to substantive emotional events", rhythm.contains("关系不可逆破裂"))
        assertTrue("step4 built on step3 collision", rhythm.contains("在 step3 的实质碰撞之上"))
        assertTrue("pre-step3 self-check must downgrade honestly", rhythm.contains("报 step=3 前强制自检"))
        assertTrue("soft conflict must not be reported as step3", rhythm.contains("把试探/监视/口水仗/内心紧张报成 step3 = 违规自评"))
        assertTrue("crisis phase definition must reference physical-fact conversion", rhythm.contains("按「step 换算」的物理事实判定执行"))
        assertTrue("tension atmosphere alone is not crisis", rhythm.contains("张力氛围不算危机"))
    }

    @Test
    fun `field definitions carry all 17 anchor fields`() {
        val fields = service.buildDirectorFieldDefinitions()

        assertTrue("field 1 chapter_title", fields.contains("`chapter_title`"))
        assertTrue("field 2 chapter_goal", fields.contains("`chapter_goal`"))
        assertTrue("field 3 event_analysis", fields.contains("`event_analysis`"))
        assertTrue("field 4 character_motivation", fields.contains("`character_motivation`"))
        assertTrue("field 5 safety_core", fields.contains("`safety_core`"))
        assertTrue("field 6 scene_barrier", fields.contains("`scene_barrier`"))
        assertTrue("field 7 plot_assist", fields.contains("`plot_assist`"))
        assertTrue("field 8 plot_struggle", fields.contains("`plot_struggle`"))
        assertTrue("field 9 info_gap", fields.contains("`info_gap`"))
        assertTrue("field 10 unexpected_reversal", fields.contains("`unexpected_reversal`"))
        assertTrue("field 12 satisfying_type", fields.contains("`satisfying_type`"))
        assertTrue("field 13 foreshadowing_set", fields.contains("`foreshadowing_set`"))
        assertTrue("field 14 foreshadowing_recycle", fields.contains("`foreshadowing_recycle`"))
        assertTrue("field 15 conflict_follow_up", fields.contains("`conflict_follow_up`"))
        assertTrue("field 16 brainstorm_activated", fields.contains("`brainstorm_activated`"))
        assertTrue("field 17 highlight_moment", fields.contains("`highlight_moment`"))
        assertTrue("field 18 chapter_harvest", fields.contains("`chapter_harvest`"))
        // 2026-09-01 砍除守卫：走位与剧情详细设计不得以旧名复活
        assertFalse("character_scene_detail removed", fields.contains("`character_scene_detail`"))
        assertFalse("chapter_statement removed", fields.contains("`chapter_statement`"))
        // 2026-09-12 节拍化治理：tension_rhythm 不得复活
        assertFalse("tension_rhythm removed", fields.contains("`tension_rhythm`"))
    }

    @Test
    fun `field definitions carry protagonist goal causal chain and declarative catalysts`() {
        val fields = service.buildDirectorFieldDefinitions()
        val template = service.buildDirectorPreviewJsonTemplate()

        // 2026-09-12 二轮（chapter_goal/event_analysis/tension_rhythm 三字段产出同为节拍衔接——同源供给拔除）：
        // chapter_goal 改本章主角目标 ≤30字，只写主角要什么
        assertTrue("chapter_goal renamed to protagonist goal", fields.contains("`chapter_goal` 本章主角目标"))
        assertTrue("protagonist goal bounded to 30 chars", fields.contains("本章主角目标（≤30字，每轮必答）"))
        assertTrue("protagonist goal tied to long-line anchor", fields.contains("goal_anchor（长线标尺）在本章的具体落点"))
        assertTrue("protagonist goal must not be beat linkage", fields.contains("禁止写成剧情节拍/事件衔接/剧情梗概"))
        assertTrue("template chapter_goal follows new framing", template.contains("本章主角目标"))
        // event_analysis 驱动因果链（2026-09-12 三/四轮：流水线→驱动链→链信息量达标）
        assertTrue("event_analysis must be drive causal chain", fields.contains("事件分析（驱动因果链）"))
        assertTrue("about 3 chains covering core tension parties", fields.contains("3条左右，覆盖本章全部核心张力方"))
        assertTrue("chain structure pinned", fields.contains("「因为→所以→结果→影响」"))
        // 2026-09-13 三链改造：event_analysis 助力槽瘦身（四形态细节归 plot_assist 助力因果链），只留禁恰好型凑数
        assertTrue("event_analysis assist slot delegates to plot_assist", fields.contains("详细助力因果归 plot_assist 助力因果链"))
        assertTrue("four-form taxonomy lives in plot_assist assist chain", fields.contains("自力型 > 主动助力 > 环境机缘 > 被动型"))
        assertTrue("sheer-coincidence assist stacking forbidden", fields.contains("不得全靠「恰好撞见」式事实助力凑数"))
        assertTrue("subjective action must be a 3+ behavior complex chain", fields.contains("至少3个行为构成复杂行为链"))
        assertTrue("behavior chain must be stepwise", fields.contains("行为→对方反馈→调整→再行动"))
        assertTrue("result must be the character's core tension frame", fields.contains("核心张力画面"))
        assertTrue("trivial knock-open-door results forbidden", fields.contains("式琐碎事件不合格"))
        assertTrue("impact must be major plot impact", fields.contains("重大剧情影响"))
        assertTrue("impact must suffice to change plot direction", fields.contains("足以改变后续剧情走向"))
        assertTrue("chain-less character is a prop", fields.contains("缺链角色=木桩子不合格"))
        assertTrue("chain answers why not then", fields.contains("因果链回答「为什么」，不回答「然后」"))
        assertTrue("drive must source from motivation", fields.contains("与 character_motivation 的 motivation 同源"))
        assertTrue("template event_analysis is drive chain", template.contains("驱动因果链（核心角色3条左右"))
        // 2026-09-12 五轮：结果槽增代价保底（至少一条链有代价，禁全员有得无失）
        assertTrue("at least one chain result must carry explicit cost", fields.contains("至少一条链的结果须附带该角色付出的明确代价"))
        assertTrue("all-win no-cost chains forbidden", fields.contains("禁止全部链有得无失"))
        assertTrue("cost should source from stakes", fields.contains("优先从其 character_motivation 的 stakes 取材"))
        assertTrue("template event_analysis carries cost floor", template.contains("至少一条附带明确代价"))
        assertTrue("final checklist carries cost floor", service.buildDirectorFinalChecklist().contains("至少一条链的结果附带明确代价"))
        assertTrue("final checklist forbids all-win chains", service.buildDirectorFinalChecklist().contains("全部链有得无失不合格"))
        // 脑洞催化剂只允许陈述说明（A池/B激活/字段定义/渲染四处同源）
        assertTrue("pool entries must be declarative", fields.contains("只允许陈述说明"))
        assertTrue("catalysts must not carry dialogue or emotion", fields.contains("禁止角色台词与主观情绪描述"))
        assertTrue("template catalyst marks declarative framing", template.contains("陈述说明，禁台词与主观情绪"))
    }

    @Test
    fun `field definitions carry motivation divergence and climax-sustainable follow-up`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-12 节拍化治理：tension_rhythm 删除后，该槽位换成动机衍生的行为可能性发散
        assertTrue("character_motivation must carry divergence rule", fields.contains("行为可能性发散"))
        assertTrue("divergence must be motivation-sourced", fields.contains("欲望/恐惧/利益天然衍生多种合理行为走向"))
        assertTrue("mid-course redirection legal and preferred", fields.contains("改变走向（动摇/加码/反水/沉默/另辟蹊径）合法且优先"))
        assertTrue("divergent path belongs to prose", fields.contains("具体行为路径由正文自主演绎"))
        // conflict_follow_up 改后续剧情走向：重大高潮可持续，禁高潮刚起就转埋钩子
        assertTrue("conflict_follow_up renamed to plot follow-up", fields.contains("`conflict_follow_up` 后续剧情走向"))
        assertTrue("major climax must stay sustainable", fields.contains("重大高潮可持续"))
        assertTrue("follow-up must stay inside climax", fields.contains("高潮内部的下一步推进"))
        assertTrue("must forbid rushing climax into hooks", fields.contains("禁止为埋承接钩子而匆匆收束高潮"))
        assertTrue("must forbid pivoting to new hooks right after climax starts", fields.contains("禁止高潮刚起就转向铺垫新冲突"))
        assertTrue("climax closure follows state machine window", fields.contains("高潮段 3-8 轮窗口收束，未满3轮禁收束"))
        assertTrue("follow-up must grow from character motivation", fields.contains("须从角色当前欲望/动机/未了矛盾自然延伸"))
        // plot_struggle 须体现动机来源与张力细节
        assertTrue("plot_struggle must anchor motivation source", fields.contains("动机来源"))
        assertTrue("plot_struggle must anchor tension detail", fields.contains("张力细节"))
        assertTrue("abstract atmosphere struggle forbidden", fields.contains("禁止无动机来源的抽象氛围拉扯"))
        assertTrue("struggle must align with character_motivation", fields.contains("与 character_motivation 的 motivation/goal/stakes 对齐"))
    }

    @Test
    fun `field definitions carry highlight_moment as ink-weight anchor`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-08-31 笔墨重心锚：主LLM实测拿指导就平铺、高光画面两三句带过——B 显式标出高光供主LLM重笔
        assertTrue("field 19 highlight_moment defined", fields.contains("`highlight_moment`"))
        // 口径：一句话核心事件（谁×对谁×什么碰撞）、本章张力最高点；2026-09-11 起终点制：
        // 「具体画面」改「核心事件句」——旧口径的画面编排（样例带观众惊呼）就是主LLM镜头照抄的源头
        assertTrue("must be one sentence bounded", fields.contains("一句话"))
        assertTrue("must require concrete event (who x whom x collision outcome)", fields.contains("谁×对谁×什么碰撞"))
        assertTrue("must anchor as chapter peak-tension frame", fields.contains("张力最高点"))
        // 2026-09-11 禁画面编排：镜头/现场反应/动作分解一律不给，画面构图归正文
        assertTrue("must forbid frame/staging direction", fields.contains("禁画面编排"))
        assertTrue("must forbid crowd-reaction staging", fields.contains("禁止编排镜头与现场反应"))
        // 定位：正文笔墨重心
        assertTrue("must state ink-weight purpose", fields.contains("笔墨重心"))
        // 禁抽象：加重笔墨只会放大平淡
        assertTrue("must forbid abstract summary", fields.contains("禁止抽象概括"))
        // B 只给骨架不写血肉：高光字段同样禁血肉渲染
        assertTrue("must keep skeleton-only discipline", fields.contains("禁止血肉渲染"))
        // 2026-09-03 主角主体性：默认主角主导，配角高光须写明主角主动位置（实测爽点全由助力发放、主角被动躺享）
        assertTrue("must default to protagonist-led highlight", fields.contains("默认由主角主导"))
        assertTrue("helper-led highlight must name protagonist active position", fields.contains("设局/借势/执棋"))
        // 2026-09-04 实力错位豁免：弱小主角涉足高级NPC博弈时强制主导稀释爽点——蝼蚁位=渔利（夹缝中主动捞取）
        assertTrue("must exempt power-mismatch scenes", fields.contains("实力错位豁免"))
        assertTrue("exemption must anchor felt power-gap evidence", fields.contains("境界/权柄/资源差距"))
        assertTrue("exemption must allow gleaning position", fields.contains("渔利位"))
        assertTrue("exemption must state what is gleaned", fields.contains("高光须写明主角捞到什么"))
        // 禁的是纯旁观无收获，而非旁观位本身（观众位+主动捞=合法）
        assertTrue("must forbid only the pure spectator", fields.contains("禁止纯观众/躺等拯救"))
        assertTrue("spectator position legal when actively gleaning", fields.contains("观众位+主动捞=合法"))
    }

    @Test
    fun `field definitions carry chapter_harvest as per-chapter substantive anchor`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-03 收获必然：四向闭环的收获要求此前只在 A 侧弧线规则，B 无槽位承接、收获链断在 B→主LLM
        assertTrue("must define chapter_harvest", fields.contains("`chapter_harvest` 收获因果链"))
        assertTrue("must enumerate substantive harvest kinds", fields.contains("欲望推进/实力提升/资源获取"))
        assertTrue("protagonist desire line must advance", fields.contains("主角核心欲望线必须推进"))
        // 允许推进型收获（防数值通胀），纯情绪安慰不算（防兑水）
        assertTrue("progression-type harvest allowed", fields.contains("允许推进型收获"))
        assertTrue("pure emotional comfort does not count", fields.contains("纯情绪安慰"))
        // 与助力层分账：落地增益按收获归类（四向闭环口径），禁止混回助力
        assertTrue("harvest must not be laundered as assist", fields.contains("禁止混入 plot_assist 充数"))
        // 2026-09-04 渔利位联动：高光归高级NPC博弈时，收获是主角的存在感承载——须落博弈溢出效应
        assertTrue("harvest must ride spillover when highlight is NPC-carried", fields.contains("收获须落在博弈的溢出效应上"))
        assertTrue("watching the show empty-handed forbidden", fields.contains("禁止看完热闹两手空"))
        // 结果锚点契约：字段枚举行纳入收获
        assertTrue("anchor-kind enumeration includes harvest", fields.contains("目标/碰撞/变数/高光/收获/钩子"))
    }

    @Test
    fun `field definitions carry three causal chains and assist seed anchor`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-13 三链改造（净增零：plot_assist/scene_barrier/chapter_harvest 键不动只改语义）
        // 阻力因果链（scene_barrier）：因为→所以→阻碍→走向→代价，内外分列保留
        assertTrue("scene_barrier renamed to resistance causal chain", fields.contains("`scene_barrier` 阻力因果链"))
        assertTrue("resistance chain must carry because clause", fields.contains("催生了阻力"))
        assertTrue("resistance chain must name the obstacle", fields.contains("给主角造成什么具体阻碍"))
        assertTrue("resistance chain must carry trajectory", fields.contains("导致主角陷入什么冲突/危机"))
        assertTrue("resistance chain must carry cost slot", fields.contains("主角已付出或将付出表面/隐藏的、现在/未来的代价"))
        assertTrue("resistance may be introduced in rest rounds", fields.contains("阻力可休整期引入"))
        assertTrue("resistance may worsen in conflict/crisis rounds", fields.contains("冲突危机轮雪上加霜"))
        assertTrue("inner/outer split preserved", fields.contains("外部=敌人/规则/世道/资源缺口/时间压力/生死压力"))
        // 助力因果链（plot_assist）：五环结构 + 锚定根因困境 + 代价二维 + 兑现锚定 + 危机轮门禁
        assertTrue("plot_assist renamed to assist causal chain", fields.contains("`plot_assist` 助力因果链"))
        assertTrue("assist chain must carry five-link structure", fields.contains("「因为→所以→助力→影响与收获→代价」"))
        assertTrue("assist must anchor protagonist root predicament", fields.contains("须锚定主角当前根因困境/核心目标"))
        assertTrue("generic convenience is not substantive assist", fields.contains("与本章目标无关的泛泛便利不合格"))
        assertTrue("assist cost must cover surface/hidden x present/future", fields.contains("表面或隐藏的、现在或未来的代价"))
        assertTrue("crisis rescue assist must pair a cost", fields.contains("危机轮雪中送炭型助力必须配对代价"))
        assertTrue("crisis must not be gently defused", fields.contains("禁止危机必被温柔化解"))
        // 收获因果链（chapter_harvest）：后续关联事件闭环
        assertTrue("harvest chain must carry follow-up event slot", fields.contains("后续关联事件"))
        assertTrue("harvest follow-up routes to follow-up or shadow hook", fields.contains("落到 conflict_follow_up 或收获阴影钩子"))
        assertTrue("harvest must not end the story", fields.contains("禁止收获即终了无下文"))
    }

    @Test
    fun `field definitions carry world_brief as sole world-source channel`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 主LLM 世界核心设定/力量体系两节已移除（2026-09-11 起无条件），world_brief 是正文世界细节唯一真源
        assertTrue("must define world_brief", fields.contains("`world_brief` 本轮世界资料"))
        assertTrue("must restrict to revealed or chapter-revealed surface", fields.contains("只给「已揭示」或「本轮正文必然揭示」的表层信息"))
        assertTrue("must forbid hidden-layer leakage", fields.contains("禁止任何来历/后续/隐藏层内容"))
        // 漏写后果显性化：flash 模型需知道该字段权重（漏资料=正文世界观漂移）
        assertTrue("must state sole-source contract", fields.contains("唯一世界资料来源"))
    }

    @Test
    fun `final checklist validates world_brief non-leakage`() {
        val checklist = service.buildDirectorFinalChecklist()

        // 终检第 11 条补泄底校验半句：world_brief 是 B→主LLM 的新泄底通道，须锚定
        assertTrue("checklist must validate world_brief surface-only",
            checklist.contains("world_brief 只给已揭示或本轮必然揭示的表层资料"))
        assertTrue("checklist must forbid hidden-setting smuggling",
            checklist.contains("禁止夹带未揭示的来历/后续/隐藏层设定"))
    }

    @Test
    fun `json template includes world_brief slot`() {
        val template = service.buildDirectorPreviewJsonTemplate()

        assertTrue("template must carry world_brief", template.contains("\"world_brief\":"))
    }

    @Test
    fun `field definitions carry collision_status judgement with enum values`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-06 避战升级机制：collision_status 三值回判（对照上轮正文，代码据此累计避战轮数）
        assertTrue("must define collision_status field", fields.contains("`collision_status` 冲突落地回判"))
        assertTrue("must carry landed value", fields.contains("`landed`="))
        assertTrue("must carry avoided value", fields.contains("`avoided`="))
        assertTrue("must carry na value", fields.contains("`na`="))
        assertTrue("must anchor judgement to last prose", fields.contains("对照「本轮 AI 回复」"))
        assertTrue("must forbid impression-based reporting", fields.contains("禁止凭印象"))
    }

    @Test
    fun `json template includes collision_status slot`() {
        val template = service.buildDirectorPreviewJsonTemplate()

        assertTrue("template must carry collision_status", template.contains("\"collision_status\":\"landed|avoided|na"))
    }

    @Test
    fun `final check list validates highlight_moment concreteness`() {
        val checklist = service.buildDirectorFinalChecklist()

        // 终检第 11 条（字段合规）纳入高光校验，防 B 拿过场事件凑数；2026-09-11 起终点制改事件句口径
        assertTrue("checklist must validate highlight concreteness", checklist.contains("highlight_moment 为一句核心事件"))
        assertTrue("checklist must anchor peak-tension", checklist.contains("本章张力最高点"))
        assertTrue("checklist must forbid padding events", checklist.contains("禁止抽象概括、拿过场事件凑数或编排镜头与现场反应"))
    }

    @Test
    fun `final checklist enforces protagonist-led highlight and per-chapter harvest`() {
        val checklist = service.buildDirectorFinalChecklist()

        // 2026-09-03 主角主体性：终检第 11 条校验高光默认主角主导（防爽点全由助力发放、主角被动躺享）
        assertTrue("checklist must validate protagonist-led highlight", checklist.contains("highlight_moment 默认由主角主导"))
        assertTrue("checklist must name helper-led active positions", checklist.contains("设局/借势/执棋"))
        // 2026-09-04 实力错位豁免：高光可由高级NPC博弈承载，主角占渔利位，禁纯观众
        assertTrue("checklist must exempt power-mismatch scenes", checklist.contains("实力错位豁免"))
        assertTrue("checklist must allow gleaning position", checklist.contains("主角占渔利位"))
        assertTrue("checklist must forbid only the pure spectator", checklist.contains("禁止纯观众/躺等拯救"))
        // 2026-09-03 收获必然：终检第 15 条（原副本/金手指合规顺延 16/17）
        assertTrue("checklist must carry harvest compliance", checklist.contains("15. **收获合规**"))
        assertTrue("harvest compliance must advance protagonist desire line", checklist.contains("主角核心欲望线必须推进"))
        assertTrue("harvest compliance must reject emotional comfort", checklist.contains("纯情绪安慰不充数"))
        assertTrue("harvest compliance must forbid assist laundering", checklist.contains("禁止混入 plot_assist 充数"))
        assertTrue("checklist item 11 includes chapter_harvest readiness", checklist.contains("含 safety_core 与 chapter_harvest"))
        assertTrue("dungeon compliance renumbered to 16", checklist.contains("16. **副本合规**"))
    }

    @Test
    fun `field definitions anchor per-character coverage and goal attack-defense pairing`() {
        val fields = service.buildDirectorFieldDefinitions()

        assertTrue("every named character must appear in motivation array", fields.contains("每名有名字的角色"))
        assertTrue("forbids only-protagonist coverage", fields.contains("禁止只写主角"))
        assertTrue("motivation is inner why not behavior", fields.contains("内心的为什么"))
        // 2026-09-01 攻防配对从走位 intent 迁移到 character_motivation 的 goal
        assertTrue("goals must pair into attack-defense loops", fields.contains("goal 须互为攻防配对"))
        assertTrue("goals must not be isolated", fields.contains("禁止全员各干各的"))
        // 2026-09-01 走位砍除守卫：分镜/走位语言不得残留
        assertFalse("scene detail array removed", fields.contains("`character_scene_detail`"))
        assertFalse("movie-storyboard blocking language removed", fields.contains("电影分镜"))
        // 结果锚点契约：字段钉结果不钉事件
        assertTrue("fields must forbid fill-in-the-blank checklist reading", fields.contains("禁止把字段当逐项填空的任务清单"))
        assertTrue("struggle only at key choice node", fields.contains("仅在关键选择节点触发"))
        assertTrue("reversal forbidden in climax release phase", fields.contains("高潮释放阶段禁止新增意外反转"))
        assertTrue("assist requires value anchor", fields.contains("助力者价值支点"))
        assertTrue("info_gap names holder and unaware", fields.contains("知情者"))
        assertTrue("info_gap is reversal activation parameter", fields.contains("激活参数"))
        assertTrue("reversal must anchor to info_gap", fields.contains("锚定 `info_gap`"))
        assertTrue("forbids reversal without info_gap seed", fields.contains("禁止凭空反转"))
    }

    @Test
    fun `tension rhythm field is removed and follow-up reframed in template`() {
        val fields = service.buildDirectorFieldDefinitions()
        val template = service.buildDirectorPreviewJsonTemplate()

        // 2026-09-12 节拍化治理：三要素/情绪走向供给实测被主LLM逐拍执行致正文节拍化——字段整体删除
        assertFalse("tension_rhythm spec removed from definitions", fields.contains("开场状态 / 本轮最低烈度冲突事件"))
        assertFalse("tension_rhythm key removed from template", template.contains("tension_rhythm"))
        // conflict_follow_up 改后续剧情走向：模板同步高潮可持续口径
        assertTrue("template follow-up reframed as plot direction", template.contains("后续剧情走向"))
        assertTrue("template follow-up keeps climax sustainability", template.contains("禁为埋钩子匆匆收束高潮"))
        // plot_struggle 模板样例同步动机对抗口径
        assertTrue("template plot_struggle anchors motivation clash", template.contains("动机对抗的拉扯"))
    }

    @Test
    fun `json template carries full report schema`() {
        val template = service.buildDirectorPreviewJsonTemplate()

        assertTrue("must wrap in plot_preview", template.contains("\"plot_preview\""))
        assertTrue("must carry highlight_moment", template.contains("\"highlight_moment\""))
        assertTrue("must carry chapter_harvest", template.contains("\"chapter_harvest\""))
        // 模板示例必须是具体事件句（谁×对谁×碰撞结果），防 flash 拿抽象空话填字段（flash 漏长规则教训：示例要具体）
        assertTrue("template example must be a concrete event", template.contains("被斩落擂台"))
        assertTrue("must carry satisfyingType", template.contains("\"satisfyingType\""))
        assertTrue("must carry character_motivation array", template.contains("\"character_motivation\""))
        assertTrue("must carry foreshadowing_set", template.contains("\"foreshadowing_set\""))
        assertTrue("must carry conflict_follow_up", template.contains("\"conflict_follow_up\""))
        assertTrue("must carry brainstorm_activated", template.contains("\"brainstorm_activated\""))
        assertTrue("must carry safety_core array", template.contains("\"safety_core\""))
        // 2026-08-30 减脂：flesh 三属性从模板移除；2026-09-01 走位/chapter_statement 整体砍除
        assertFalse("key_line_intent removed from template", template.contains("\"key_line_intent\""))
        assertFalse("emotion removed from template", template.contains("\"emotion\""))
        assertFalse("mindset removed from template", template.contains("\"mindset\""))
        assertFalse("character_scene_detail removed from template", template.contains("\"character_scene_detail\""))
        assertFalse("tension_base removed from template", template.contains("\"tension_base\""))
        assertFalse("intent removed from template", template.contains("\"intent\""))
        assertFalse("chapter_statement removed from template", template.contains("\"chapter_statement\""))
        assertFalse("statement word budget removed", template.contains("250-350字"))
    }

    @Test
    fun `threat response rule defaults to real threat with cost settlement`() {
        val rule = service.buildDirectorThreatResponseRule()

        assertTrue("must carry 威胁处理 header", rule.contains("威胁处理"))
        assertTrue("must mark cost-settlement regime", rule.contains("代价结算制"))
        assertTrue("threat lands as real action (strike/trap/tail/deadline/extort)", rule.contains("威胁默认落地为真实动作"))
        assertTrue("exemption must be earned in-plot", rule.contains("豁免须有现场经营的构建过程"))
        assertTrue("suspicion requires follow-up action", rule.contains("配套后续动作"))
        assertTrue("must forbid fake threats", rule.contains("禁止写「可疑但风平浪静」的假威胁"))
        assertTrue("disguise contrasted with probe ability", rule.contains("伪装与探查对照"))
        assertTrue("probe tied to realm/duty", rule.contains("探查能力与其境界/职能挂钩"))
        assertTrue("no ignoring exposed flaws", rule.contains("禁止无视破绽照常行事"))
    }

    @Test
    fun `safety_core field reframed as threat intensity and escape capital`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-08-30 口径迁移：从「不下死手理由清单」改为「威胁烈度+脱困资本」评估（护主角→定烈度）
        assertTrue("must define safety_core as threat intensity assessment", fields.contains("`safety_core` 威胁烈度与脱困资本数组"))
        assertTrue("each item carries source label", fields.contains("来源：用户状态|力量体系|场景规则|特殊条件"))
        assertTrue("only established facts allowed", fields.contains("禁止凭空新增"))
        // 2026-08-30 二修：制约→主角反制（日志实锤 B 用「制约」栏填威胁方自身顾虑批量生产假威胁）
        assertTrue("threat intensity must be real, no downgrading", fields.contains("禁止降档美化"))
        assertTrue("counter must be protagonist-operable", fields.contains("可操作的反制/脱困资本"))
        assertTrue("empty means threats land by default", fields.contains("无可用反制资本时输出空数组"))
        assertTrue("consumed counters not reused", fields.contains("已消耗/被破坏的反制资本本轮不得再次引用"))
    }

    @Test
    fun `safety_core forbids antagonist-side neutering of threats`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 日志实锤（docs/temp.log B#2）：夺→制约「通道切换削弱收账合理性」、疑→制约「需走流程审批」——
        // 威胁出生即泄压。禁止把威胁方自身顾虑写成威胁不发生的理由
        assertTrue("must forbid antagonist-side顾虑 as threat exemption", fields.contains("禁止把威胁方自身顾虑"))
        assertTrue("must name the process-based neutering patterns", fields.contains("走流程/怕担责/需审批/忌惮暴露"))
        assertTrue("deferred threats must attribute to protagonist-side counter", fields.contains("主角侧反制使其暂缓"))
    }

    @Test
    fun `json template carries protagonist-counter safety_core format and resistance catalyst type`() {
        val template = service.buildDirectorPreviewJsonTemplate()

        // safety_core 示例条目必须示范「威胁烈度+主角反制」格式，禁止回归「制约」泄压格式
        assertTrue("template example must carry 主角反制", template.contains("主角反制"))
        assertFalse("template example must not teach 制约 neutering", template.contains("制约："))
        // 脑洞激活 type 枚举扩展阻力型
        assertTrue("brainstorm_activated must accept 阻力 type", template.contains("助力|收获|压力|阻力"))
    }

    @Test
    fun `safety_core locks intensity to five-tier enum with cross-round escalation`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-07 死水循环归因：日志实锤 B 自造枚举外软档位（「探」「盯」）批量生产假威胁——
        // 横疤统领「必须拔掉的钉子」被写成「盯（派探子跟踪）」，反派降智直源于此
        assertTrue("intensity must be locked to five-tier enum", fields.contains("五档枚举：杀/伤/夺/逐/疑"))
        assertTrue("must forbid invented soft tiers", fields.contains("禁止自造「探/盯/观察/监视/试探」类枚举外软档位"))
        assertTrue("surveillance is preparation form of 夺/杀", fields.contains("监视/盯梢/传话/留信都是「夺/杀」的**筹备形态**"))
        assertTrue("intensity follows what the threat wants", fields.contains("烈度按对方要什么定"))
        // 跨轮升档：同一威胁主体连续两轮停留低档必须升档或兑现
        assertTrue("cross-round escalation required", fields.contains("跨轮升档"))
        assertTrue("escalation must land or upgrade", fields.contains("升档（疑→逐/夺，逐→伤/杀）或让威胁兑现落地"))
    }

    @Test
    fun `highlight_moment forbids pure receiving frames`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-07 死水循环归因：高光「陈让于客舍中展开密信」形式上是主角动作、实质是接收信息——
        // 主角全程被动接收的直因之一（2026-09-11 起终点制：画面→事件口径）
        assertTrue("must forbid pure receiving events", fields.contains("禁止纯接收型事件"))
        assertTrue("receiving must carry adversarial event", fields.contains("看信/收礼/听消息/获告知"))
        assertTrue("info must be seized or explode on the spot", fields.contains("信是夺来的/送信人图穷匕见/消息当场引爆冲突"))
    }

    @Test
    fun `step carries forward and forbids regression mid-conflict`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-07 死水循环归因：B 每轮 step=2 重置，五段升级链被自报打断
        assertTrue("step entry defined in positioning layer", fields.contains("`step` 节奏段承接"))
        assertTrue("regression forbidden while conflict unresolved", fields.contains("禁止回退到更低段位"))
        assertTrue("legal fallback only after settlement", fields.contains("仅当上轮对抗已了断"))
    }

    @Test
    fun `field definitions carry protagonist_action as stance and outcome-position anchor`() {
        val fields = service.buildDirectorFieldDefinitions()

        // 2026-09-10 主角戏份锚：实测主LLM执行时主角镜头工具人——NPC 每名有 goal 攻防配对，
        // 主角只有意图+一帧高光，全程行为线无承载
        // 2026-09-11 起终点制：2-4条行为步骤清单反使主LLM按节点任务式递进（实测），改三层
        // 「立场|结果位置|结果事件」——防工具人的锚保留，步骤供给拔除
        assertTrue("must define protagonist_action", fields.contains("`protagonist_action` 主角主体性锚"))
        assertTrue("must be answered every round", fields.contains("每轮必答"))
        assertTrue("must carry stance layer", fields.contains("立场"))
        assertTrue("must carry outcome-position layer", fields.contains("结果位置"))
        assertTrue("must carry outcome-event layer", fields.contains("结果事件"))
        assertTrue("stance is not an action list", fields.contains("不是动作清单"))
        // 结果位置四型：主导/设局/借势/渔利（主角主体性由此承载，不靠步骤清单）
        assertTrue("outcome position must have four canonical types", fields.contains("主导=本章核心碰撞由主角的选择/决断推动并收束"))
        assertTrue("outcome position must carry scheming type", fields.contains("设局="))
        assertTrue("outcome position must carry leverage type", fields.contains("借势="))
        assertTrue("outcome position must carry gleaning type", fields.contains("渔利="))
        // 血肉纪律：B 只给三层短句，台词文本/微描归正文（走位完形填空教训不复发）
        assertTrue("must keep flesh out of the field", fields.contains("禁止写成具体台词文本"))
        // 真源约束：意图只能来自用户侧，立场落实用户已表态意图，不替用户做「做什么决定」
        assertTrue("must source intent from user input or player_plan", fields.contains("用户最新输入（或其 player_plan"))
        assertTrue("must forbid deciding on user's behalf", fields.contains("禁止替主角做用户未表态的新决定"))
        // 禁步骤纪律：路径（试探/权衡/受阻/调整）归正文，B 不给流程分解
        assertTrue("must forbid ordered action steps", fields.contains("禁止输出顺序动作步骤"))
        assertTrue("must hand the path back to prose", fields.contains("正文须让主角以完整的行为因果链走完这段路径"))
        // 禁镜头工具人：结果位置四型必居其一
        assertTrue("must forbid pure spectator stance", fields.contains("全程看/全程听/被事件带着走（无结果位置）不合格"))
        assertTrue("must forbid camera-protagonist", fields.contains("把主角写成镜头"))
        // 与高光分工：高光=核心事件，主体性锚=全程立场与结果位置
        assertTrue("must divide labor with highlight_moment", fields.contains("高光=本章张力最高点的核心事件"))
        // 渔利位联动：高光归NPC博弈时结果位置须为渔利型
        assertTrue("gleaning exemption must reach outcome position", fields.contains("结果位置须为渔利型并写明捞到什么"))
    }

    @Test
    fun `json template includes protagonist_action slot`() {
        val template = service.buildDirectorPreviewJsonTemplate()

        assertTrue("template must carry protagonist_action", template.contains("\"protagonist_action\":"))
        // 示例必须具体（flash 漏长规则教训：示例要具体，防抽象空话填字段）；2026-09-11 三层结构
        assertTrue("template example must carry stance layer", template.contains("立场：识破毒刃杀局"))
        assertTrue("template example must carry outcome position", template.contains("结果位置：主导"))
        assertTrue("template example must carry outcome event", template.contains("结果事件："))
        // 禁步骤纪律：示例不得回退为顺序动作步骤清单
        assertFalse("template example must not be a step list", template.contains("登台应战，逼李四亮出真实手段"))
    }

    @Test
    fun `final checklist enforces protagonist behavior line`() {
        val checklist = service.buildDirectorFinalChecklist()

        // 2026-09-10 主角戏份锚：第 20 条（主角行为合规）；2026-09-11 起终点制三层校验
        assertTrue("checklist must carry protagonist behavior item", checklist.contains("20. **主角行为合规**"))
        assertTrue("must require non-empty every round", checklist.contains("protagonist_action 每轮必答非空"))
        assertTrue("must require three layers", checklist.contains("含立场/结果位置/结果事件三层"))
        assertTrue("must forbid deciding on user's behalf", checklist.contains("禁止替主角做用户未表态的新决定"))
        assertTrue("outcome position must be one of four types", checklist.contains("结果位置四型（主导/设局/借势/渔利）必居其一"))
        assertTrue("must forbid pure spectator stance", checklist.contains("全程看/全程听/被事件带着走）不合格"))
        assertTrue("gleaning exemption must reach outcome position", checklist.contains("结果位置须为渔利型且写明捞到什么"))
        assertTrue("must keep skeleton discipline", checklist.contains("禁止具体台词文本与肢体微描"))
        // 禁步骤纪律：步骤清单是主LLM任务式递进的直接源头
        assertTrue("must forbid ordered steps in checklist", checklist.contains("禁止顺序动作步骤与流程分解"))
    }
}

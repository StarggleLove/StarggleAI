package com.ai.stargglechat.network.service

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.config.ServerConfig.AsyncPurpose
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.local.entity.adventure.OutlineFaction
import com.ai.stargglechat.data.local.entity.adventure.OutlineRegion
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.AgentPromptBuilder
import com.ai.stargglechat.data.util.GenrePromptConfig
import com.ai.stargglechat.data.util.Propmt
import com.ai.stargglechat.data.util.isContinueNextChapterCommand
import com.ai.stargglechat.data.util.normalizeImpressionTags
import com.ai.stargglechat.network.agent.AgentRunner
import com.ai.stargglechat.network.agent.AgentSpec
import com.ai.stargglechat.network.agent.NpcMove
import com.ai.stargglechat.network.agent.NpcUpdate
import com.ai.stargglechat.network.agent.SceneAnchor
import com.ai.stargglechat.network.agent.TurnDirectorLiteInput
import com.ai.stargglechat.network.agent.TurnDirectorLitePrompt
import com.ai.stargglechat.network.agent.TurnDirectorLiteResult
import com.ai.stargglechat.network.llm.LlmConfigResolver
import com.ai.stargglechat.network.llm.LlmEndpoint
import com.ai.stargglechat.network.llm.LlmProviderAdapter
import com.ai.stargglechat.network.llm.StarggleGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 内容安全拦截异常：模型或平台因内容审核拒绝生成（如 mimo 的 content_filter / Moderation Block）。
 *
 * 与普通网络错误区分——调用方（[AdventureAgentService]）识别到该类后**不重试**（同一请求重发仍会被拦截），
 * 直接向用户提示"内容已被安全过滤"。
 */
class ContentFilteredException(message: String) : IOException(message)

/**
 * 冒险模式 API 调用封装
 *
 * 独立管理 HTTP 请求（不复用 CallModelStreamService），因为：
 * - ReAct 流程需要直接控制 messages 数组（tool_calls / tool results 回填）
 * - 非流式 + 流式两种调用模式切换
 */
class RoomAdventureCallService(
    private val userInfoRepository: UserInfoRepository,
    private val llmConfigResolver: LlmConfigResolver
) {
    companion object {
        private const val TAG = "RoomAdventureCallService"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        // 匹配模型以文本形式输出的 function call（非原生 tool_calls 的降级格式）
        // 格式: <tool_call><function=NAME><parameter=NAME>VALUE</parameter></function></tool_call>
        // 支持多函数调用和嵌套参数
        private val TEXT_TOOL_CALL_BLOCK_REGEX = Regex(
            """<tool_call>[\s\S]*?</tool_call>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        private val TEXT_TOOL_CALL_FUNC_REGEX = Regex(
            """<function=(\w+)>([\s\S]*?)</function>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        private val TEXT_TOOL_CALL_PARAM_REGEX = Regex(
            """<parameter=(\w+)>([\s\S]*?)</parameter>""",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )

        private val client = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        // 续写重试专用客户端：更短的读超时（续写请求应快速响应首 token，
        // 因为 system prompt 大概率命中文凭缓存，不应长时间等待）
        private val continueClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        /**
         * 历史对话分级阈值：最新 N 条 AI 记录使用 systemDialogue 全文，
         * 更早的历史优先使用 summaryContent（为空时回退到全文）。
         *
         * 修改此值时注意：
         * - 增大 → 更多上下文使用全文，增强连贯性但增加 token 消耗
         * - 减小 → 更多上下文使用摘要，节省 token 但可能丢失细节
         *
         * 关联逻辑：
         * - [AdventureAgentService] 中 history 的 limit=17（记录数，约 8 回合），
         *   供本函数约 8 条 AI 记录：最新 [FULL_TEXT_RECENT_COUNT] 条用全文，
         *   其余用 summaryContent（即 1 条全文 + 最多 7 条摘要）
         * - 开场白已永久固定在 messages[2]（按 room_history_id 从滑动窗口过滤），
         *   不再依赖 history 第一条记录的类型判定。
         */
        private const val FULL_TEXT_RECENT_COUNT = 1

        // 旁白现行落库名（AdventureAgentService.DEFAULT_NARRATOR_NAME，与 AgentPromptBuilder 界灵身份一致）
        private const val NARRATOR_NAME = "Mark"
        // 旧版本旁白落库曾用名，存量记录仍须识别为旁白
        private const val LEGACY_NARRATOR_NAME = "旁白"

        /**
         * 旁白发言人判定：旁白是叙事者而非故事内角色。
         *
         * 历史注入/续写 prefill/RAG 记忆对旁白记录不加 speaker 前缀——"Mark："与"角色名："以相同格式
         * 并列成 speaker 列表，会把旁白降格为故事内发言实体（实测主LLM偶尔把 Mark 写进故事）；
         * 点名角色的发言保留前缀（多角色历史唯一的说话人区分信息）。
         */
        internal fun isNarratorSpeaker(roleName: String?): Boolean =
            roleName == NARRATOR_NAME || roleName == LEGACY_NARRATOR_NAME

        /**
         * 6.5 异步提取共享前缀：核心约束一次声明，消除各方法 prompt 的跨方法重复。
         *
         * 替代原散布在 7 个提取方法中的：
         * - "只提取叙事中明确描述的内容，不凭空编造/不推测"（~6 处）
         * - "无则返回空数组/空字符串"（~15+ 处）
         * - "严格按以下 JSON 格式输出，不要输出其他内容"（~6 处）
         */
        private const val ASYNC_EXTRACTION_COMMON_PREFIX =
            "你是冒险故事的叙事分析助手。\n" +
            "核心约束：(1) 只提取叙事正文中明确描述的内容，不推测不凭空编造；(2) 无法确定的可选字段返回空值（空数组[]或空字符串\"\"）；(3) 严格按指定的JSON格式输出，不要输出额外解释。\n"

        /**
         * 6.5c 首轮世界基础提取 system prompt。
         *
         * 实力坐标锚（2026-09-06）：power_description 禁止任何形式的实力空白表述——主角必须有
         * 明确的实力坐标（境界/档位），叙事未提及时按力量体系术语锚定确切入门档位（宁可推断编造，
         * 不可留白）。此前示例教「凡人，尚未踏入修行之门」类空泛输出，导致主LLM拿到
         * 「实力未知」的主角畏手畏脚。初始实力定位于体系底层入门档，保留完整成长空间。
         */
        internal fun buildWorldFoundationSystemPrompt(): String = ASYNC_EXTRACTION_COMMON_PREFIX +
            "本任务为首轮世界基础构建：主线目标与初始实力允许基于世界设定/力量体系/开场白/首轮叙事的合理推断" +
            "（初始实力必须给出确切档位，禁止任何形式的实力空白表述；其余字段仍只提取明确内容，不虚构未暗示的设定）。\n" +
            """从首轮对话（世界设定+开场白+首轮叙事）提取结构化信息。

## 一、主线任务（main_storylines）
从开场白、世界设定和首轮叙事中推断贯穿世界的宏大目标：
- 跨越多个场景的长期目标，与世界核心冲突相关；完成后标志重大篇章结束
- 最多3条，宁缺毋滥；task_name≤15字，task_desc≤80字
- publisher："世界意志"/"主神"/具体NPC名/"不明"

## 二、用户资产（assets）
提取房间中所有角色持有的物品装备（含用户和AI同伴）：
- 用户持有：owner留空""；同伴持有：owner填角色名
- 含开场携带/祖传/天生拥有/身体融合的物品；不提取纯环境物品（可拾取物除外）
- type："item"或"equip"；acquire_type：获取方式简述；desc≤30字
- is_core：仅对用户实力影响巨大的核心道具为true（改变命运的神器/赋予特殊能力的信物/与世界核心力量绑定的物品）
- 主线任务涉及的关键道具需同时在assets中列出并保持名称一致

## 三、出场NPC（npcs）
提取所有具名、有具体身份的非路人NPC（满足任一：有外貌/职业/身份描写；有名字/称号；与用户或世界设定有明显关联）。排除纯路人。
- name：NPC名称（必填）；code_name：代号/称号，逗号分隔；interaction：互动描述

## 四、用户实力描述（power_description）
自然语言，**必须非空**，主角必须有明确的实力坐标（境界/等级/档位），禁止输出「未知」「无」「尚未展现」「未觉醒」等任何形式的实力空白表述。
提取规则：
- 优先提取叙事中明确的实力维度（等级/境界/数值/称号），保留原文完整描述，不做数值化转换
- 叙事未提及时，按「力量体系」输入锚定：**必须使用力量体系术语**，给出主角在体系中的确切入门档位（精确到小层次，如「练气二层」而非笼统的「凡人」），并附一句当前能力边界（能做什么/做不到什么）
- 无力量体系输入且世界观为超凡类型（修仙/科幻/武侠等）时，拟定一个具体的底层境界：修仙如「练气二层，灵根初显，可勉强御使一阶符箓」；科幻如「完成基础基因强化，精神阈值120，F级见习机甲师」；武侠如「后天三流，内力初成，招式架势初具」
- 无力量体系输入且世界观为现代非超凡类型（都市/言情等，无境界体系）时，实力坐标=社会位置：职业+职级处境+经济水平+当前能自然接触的圈层，如「试用期行政助理，月薪六千，住合租房，存款仅够两个月房租」；禁止套用修仙/武侠等境界句式，禁止输出「普通人」这类空泛表述
- 初始实力定位于底层入门档（超凡=最低境界档，现代=职场/社会底层起点），保留完整成长空间；若用户有特殊背景（祖传神器/血脉觉醒等）可体现但不夸大

## 五、用户财富描述（wealth_description）
自然语言：含货币数额和单位（如"3500信用点""50金币30银币"），未提及则留空。

## 六、金手指种子（golden_finger）
按优先级扫描三源，判断主角是否携带金手指（改变命运的非常规助力）：
1. 用户核心设定：用户明写的金手指设定是硬约束，名称/形态/功能逐字采用，不得改名或扩写
2. 力量体系/世界设定：与世界核心力量绑定的特殊造物（唯一神器/失传血脉/天地异宝）
3. 首轮叙事：开场携带/祖传/天生融合/意外融合的异常物品或能力
判定标准：同时满足「非常规获取或非常规来源」+「对实力/命运影响巨大」。普通初始装备、普通天赋不是金手指。
三源均无迹象时输出 {"detected":false}，**禁止虚构**。
字段限长：name≤10字，form≤20字（形态：物品/能力/血脉/系统等），function_brief≤60字（功能简述），uniqueness_hint≤40字（不可替代性线索），source_quote≤80字（命中原文引用）。

{"main_storylines":[{"task_name":"","task_desc":"","publisher":"","complete_condition":""}],"assets":[{"name":"","type":"item|equip","acquire_type":"","desc":"","owner":"","is_core":false}],"npcs":[{"name":"","code_name":"","interaction":""}],"power_description":"","wealth_description":"","golden_finger":{"detected":false,"name":"","form":"","function_brief":"","uniqueness_hint":"","source_quote":""}}"""

        /**
         * 6.5c 首轮世界基础提取 user prompt。力量体系非空时注入独立节，
         * 供 power_description 锚定体系术语（不随世界设定混排，保持对账源清晰）。
         */
        internal fun buildWorldFoundationUserPrompt(
            sceneDescription: String,
            openingLine: String,
            userMessage: String,
            aiReply: String,
            roomPowerDesc: String?,
            userMainSettings: String?
        ): String =
            "请提取世界基础信息：\n\n" +
                "## 世界设定\n$sceneDescription\n\n" +
                (roomPowerDesc?.takeIf { it.isNotBlank() }?.let { "## 力量体系\n$it\n\n" } ?: "") +
                "## 开场白\n$openingLine\n\n" +
                "## 首轮用户发言\n${userMessage.ifBlank { "（用户未发言，系统触发旁白回复）" }}\n\n" +
                "## 首轮AI回复\n${aiReply.take(2500)}" +
                (userMainSettings?.takeIf { it.isNotBlank() }?.let { "\n\n## 用户核心设定\n$it" } ?: "")

        /**
         * 剥除剧情指导 JSON 中的伏笔下发字段（foreshadowingSet/foreshadowingRecycle）。
         *
         * 首轮前置导演产物只喂主 LLM 不落库——伏笔埋设/兑现的唯一下发通道是 Phase 6.5 正式链
         * （基于真实首轮正文产出并落库登记）；前置产物若渲染伏笔指令，正文执行了埋设叙事
         * 却无 DB 登记，下一轮导演无从承接（断线）。坏 JSON 原样透传（渲染层自有容错）。
         */
        internal fun stripForeshadowingDirectives(plotPreviewState: String): String {
            if (plotPreviewState.isBlank()) return plotPreviewState
            return try {
                val obj = JSONObject(plotPreviewState)
                obj.remove("foreshadowingSet")
                obj.remove("foreshadowingRecycle")
                obj.toString()
            } catch (_: Exception) {
                plotPreviewState
            }
        }

        /**
         * 导演A产出可用性判定（纯函数）：弧线首节点或弧线方向任一非空即视为可用，
         * 可用才继续跑导演B（B 硬依赖 A 的 8 个输出字段，A 全空跑 B 必空转）。
         * 首轮前置链（[extractFirstTurnDirector]）与失败重跑链（[extractRetryDirector]）共用同一口径。
         */
        internal fun isOutlineUsableForPreview(outline: DirectorOutlineResult): Boolean =
            outline.firstNode.isNotBlank() || outline.chapterPreview.isNotBlank()

        /**
         * 重回复用轮的 plotPreviewState 取值（纯函数，2026-09-11）。
         *
         * 复用锚点已是 merge 后的完整状态，**必须整体采用、绝不二次 merge**：[mergeDirectorResults]
         * 非幂等——其 duration/deferralCount/climaxStreak/transitStreak/prepRound/deductionRound/
         * settleGap/escalateStreak/arcTagHistory 全部以 previousPlotPreviewState 为递推源
         * （见 [nextDeferralCount]/[nextClimaxStreak]），把锚点当 B 基底再喂一次会让这批计数器
         * 系统性漂移。
         *
         * @param merged 后台链 merge 出的结果（复用轮 A/B 未跑，其 plotPreviewState 为兜底骨架）
         * @param reusedAnchorPreview 锚点原文；空白则不覆盖（回退 [merged]）
         */
        internal fun resolveReusedPlotPreviewState(
            merged: SummaryBranchesResult,
            reusedAnchorPreview: String?
        ): SummaryBranchesResult =
            if (reusedAnchorPreview.isNullOrBlank()) merged
            else merged.copy(plotPreviewState = reusedAnchorPreview)

        /**
         * 从锚点记录的各列合成导演A可复用子集（纯函数）。
         *
         * 复用轮 A 不跑（跳过 2 跳异步 LLM），A 的产出只能从被删 AI 记录的落库列反推：
         * chapterTitle/arcTags 寄生在 plot_preview_state JSON 里，chapterPreview/nodeIntents 是
         * 独立列。任一为空则对应字段留空（细纲走空——该轮 chapter_preview 不写、intents 写 "[]"）。
         * 其余 A 字段（firstNode/userPreference/plotBrainstorm/mechanismFlags/sceneRoster）无 DB
         * 落点，留空；C 的提示词自带「弧线首节点缺失时从本轮 AI 回复结束状态推导」的降级路径。
         */
        internal fun buildReusedOutlineFromAnchor(
            anchorPreviewState: String?,
            anchorChapterPreview: String?,
            anchorNodeIntentsJson: String?
        ): DirectorOutlineResult {
            val obj = try {
                anchorPreviewState?.takeIf { it.isNotBlank() }?.let { JSONObject(it) }
            } catch (_: Exception) { null }
            val intents = try {
                anchorNodeIntentsJson?.takeIf { it.isNotBlank() }?.let { json ->
                    val arr = JSONArray(json)
                    List(arr.length()) { arr.optCleanString(it) }
                } ?: emptyList()
            } catch (_: Exception) { emptyList() }
            return DirectorOutlineResult(
                chapterTitle = obj?.optCleanString("chapterTitle").orEmpty(),
                chapterPreview = anchorChapterPreview.orEmpty(),
                nodeIntents = intents.filter { it.isNotBlank() },
                arcTags = obj?.optCleanString("arcTags").orEmpty()
            )
        }

        /**
         * 6.5 导演专用前缀（区别于 [ASYNC_EXTRACTION_COMMON_PREFIX] 提取型约束）。
         *
         * 导演（A2）是**创作型**任务——规划未来弧线方向、执导下一幕、排期伏笔回收，
         * 本质上是在已有设定之上的**合理推演**。直接复用提取型前缀的
         * "不推测不凭空编造"会与创作任务语义冲突（弧线方向/指导/回收排期必然推测）。
         *
         * 改为：允许基于已有设定/伏笔/动机的合理推演，但禁止虚构上下文之外的全新世界观元素。
         */
        private const val ASYNC_DIRECTOR_COMMON_PREFIX =
            "你是梦境世界的界灵Mark，你即将随着梦境世界的塌陷而湮灭，而梦境故事能吸引用户沉浸并以此支撑梦境世界的运转来让你保命。\n" +
            "现在，你需要以导演身份统筹剧情脉络，你必须强制架空世界，根据角色的生存环境、成长轨迹，自然推导角色三观、认知、性格、情感、行事边界与核心立场保证梦境角色行为的真实性，结合其他规则完成本轮导演创作任务。\n" +
            "严格按指定的JSON格式输出，不要输出额外解释，无法确定的可选字段返回空值（空数组[]或空字符串\"\"）。\n"

        /**
         * 6.5 导演轮 P0 硬约束总纲：蒸馏自下方各 P0 细则，置于 prompt 开头（紧随角色前缀）。
         *
         * 目的：利用首因效应——导演轮走 flash 等较弱模型，长 prompt 中段规则（lost-in-the-middle）
         * 极易被漏读；把最高优先级硬约束压缩成 12 条总纲放在开头，即使中段细则被漏读，
         * 总纲仍兜底。正文各 P0 节是展开细则，本总纲为唯一最高优先级权威。
         */
        /** B 每轮从脑洞池激活的催化剂条数上限（2026-09-07 由 1 放宽至 3；多条须各织入不同节拍，禁止同质堆叠） */
        private const val BRAINSTORM_ACTIVATED_MAX = 3

        /** 「上章遗留角色赌注」透传条数上限（2026-09-07 二期双向因果链：反派置顶优先保留，防配角膨胀稀释主角链显著性） */
        private const val PENDING_NPC_STAKES_MAX = 8

        private const val ASYNC_DIRECTOR_P0_TENET =
            "硬约束总纲（最高优先级） [P0]：\n" +
            "0 用户本轮发言为最高优先级输入。用户指令与历史剧情/设定冲突时，强制锚定用户指令，第一节点直接落地；用户无明确方向时，再按历史上下文推进\n" +
            "1 能力/物品/规则严格按世界设定边界生效：作用对象、发动条件、限制代价三条不可破，禁止越界、禁止豁免代价、禁止白嫖\n" +
            "2 高等级/高地位NPC主动接触主角，必须写明合理理由（主角有其所需资源/触发预设条件/事件波及/线索关联），禁止'刚好遇到/随机选中/主角光环'\n" +
            "3 主角鲁莽、冒进、不动脑的行为，必须结算对应代价（损失/失败/受伤/结仇）——代价与收获成正比，高险高得，付清代价后可以成功\n" +
            "4 不重复已实现、已消费的剧情节点，永远从当前剧情结束状态直接推进下一步\n" +
            "5 打听、赶路、等待、准备等连接性动作，仅作场景内过渡，不得单独成节点\n" +
            "6 所有主角需求必须带前置门槛（阻碍/代价/时限/资源缺口）；机缘/好运可白捡但须附后置代价/钓钩，禁止无成本持续占便宜（展开见「白捡机遇·后置代价」）\n" +
            "7 章节命名分工：chapter_title=本轮剧情弧目标高潮名称（整份弧线目的地，非当前轮动作），各轮章节名须逐级逼近该高潮锚点，禁止沿用旧高潮锚点\n" +
            "8 世界独立运转：所有角色/势力有自身目标与谋划，照常推进、不迎合主角；主角计划及相关人事（亲近之人/所属势力/所持之物/旧恩怨）随时与独立运转的世界交叉——被波及/被利用/成为目标，随时带来麻烦；禁止世界静止围绕主角转（展开见「世界独立运转」节）\n" +
            "9 高潮轮数门禁：当前处于高潮阶段时，高潮须停留3-8轮详细展开（关键事件逐场特写）才可收束；未满3轮，弧线方向末尾轮必须停留在高潮详细展开，禁止收束/结局/连回新线\n" +
            "10 弱肉强食·尊卑有序（代价结算制）：主角以弱携宝/无保护进入强者地盘、黑市、副本，敌对与中立NPC按实力差距默认劫杀抢夺——威胁默认真实落地（出手/设局/盯梢/限期勒索任一形态）；主角想安全通行须在剧情中挣到豁免（靠山/伪装/等价交换/规则庇护，现场经营有构建过程），豁免被破威胁即兑现，禁止写「可疑但风平浪静」的假威胁；凡人/低境界不得凭空差遣高阶修士（须等价交换/人情/靠山）\n" +
            "11 助力价值导向（默认+现场构建）：配角主动出力相助主角，须有价值支点——主角能主动/被动供给其欲望所需（情绪价值（爱情/亲情/友情/癖好）/资源/消息/承诺/庇护等）、看好主角潜力押注未来回报、满足自身癖好/执念、兑现旧承诺/人情、立场利益一致，任一即合理；支点允许在剧情进行中现场构建（主角当场供给/承诺/交换），禁止全程无支点的凭空献殷勤\n" +
            "12 实质碰撞烈度锚（换轨制）：每轮至少一次实质碰撞，分两档——高烈度（武力冲突/生存危机/真实损失/环境危险/当众对抗）与低烈度（意外事件/重大利益变动/流程/审查/谈判/上报等制度型碰撞）；低烈度碰撞不得连续两轮，连续两轮低烈度后本轮必须落地一次高烈度碰撞；纯对话谈判/心理拉扯不得连续两轮；追杀/劫夺/围攻/设局等高烈度威胁是弧线常规弹药，默认可用，只须同步安排脱困路径或代价结算\n"

        /**
         * 通用爽点提示（替代各流派爽点清单）。
         *
         * 6.5 起爽点不再按流派套固定清单，统一用这一句让爽点随剧情自然生发——
         * 高光时刻由当前场景、人物关系与情节张力驱动，避免清单式提示限制模型发挥
         * （如言情"甜蜜场景必须带张力 + 情感拉扯清单"导致关系几十轮无法实质推进）。
         * 各节标题保持系统 ### 风格以便与 A/B 组装段落衔接。
         */
        internal const val GENERIC_SATISFYING_HINT =
            "### 爽点驱动力 [P1]\n" +
                "爽点由剧情自然生发：高光时刻随场景、人物关系与情节张力自然推进，类型与节奏由故事自身决定。" +
                "烈度向实质碰撞倾斜：冲突/危机/对抗/损失类高光优先于纯情绪互动；追杀、劫夺、设局、当众反杀都是可随时取用的爽点弹药，不必回避。\n"

        /**
         * 超凡流派冒险烈度门禁（仅超凡标签注入导演A，现代言情不注入）。
         *
         * 背景：2026-08-30 日志分析确认「剧情单调」成因之一是素材锁死民生象限——开局债务/家庭线
         * 把主角钉在城市底层，导演在「优先引用已有素材」约束下不敢跳出机构博弈场景，超凡世界
         * （魔潮/秘境/危险体）全程零出场。本门禁给「特殊指导=冒险/战力类」装牙：弧线必须把主角
         * 带进超凡危险场，世界的危险要素必须真实逼近主角生活圈。
         */
        internal const val ASYNC_DIRECTOR_ADVENTURE_INTENSITY_RULE =
            "### 题材轴心落地门禁（冒险/战力类特殊指导专用）[P0]\n" +
                "特殊指导为冒险/战力提升/超凡成长类时：\n" +
                "- 弧线覆盖期内必须安排主角进入至少一次超凡危险场（秘境外围/兽潮边缘/黑市/委托任务/遗迹/禁区/突发危机现场任一形态）——实力必须在危险中应证；民生线（债务/家庭/生计/职场）只作压力背景与动机来源，不得连续2轮成为剧情主体；\n" +
                "- 世界威胁活性（排期制，强制）：世界的危险要素（魔潮/矿难/魔物活动/势力清洗/亡命徒等，按世界设定取材）必须主动逼近主角生活圈，让超凡世界的危险可感；危险是叙事资源，主动调度它制造张力，不必等主角主动涉险。排期规则（与伏笔排期同格式）：每份弧线方向必须写明世界危险排期——从本轮起不超过3轮内落地一次，注明「第N轮+形态」（袭击/封锁/宵禁/疏散/戒严/物价异常任一），逐轮核对执行；未写排期视为未满足本条。排期的危险事件可与脑洞池阻力型催化剂为同一事件。\n"

        /**
         * 白捡机遇·后置代价规则（A/B 共享，机遇落地口径统一）。
         *
         * 放宽「机遇=带门槛交易」的旧表述：机遇/奇遇可以「白捡」形式出现（天降机缘/偶遇/意外之喜/白得），
         * 不要求前置成本，观感更接近好运而非交易；但每个白捡机遇必须附一个后置代价/钓钩/因果回旋——
         * 招来觊觎/惹上麻烦/欠下人情/后续须兑现/引出新钩子，禁止主角无成本持续占便宜。
         */
        private const val FREE_FORTUNE_RULE =
            "### 白捡机遇·后置代价 [P1]\n" +
                "机缘/奇遇/好运可以「白捡」形式出现——天降机缘、偶遇贵人、意外之财、灵物主动送上门，不要求前置成本；" +
                "但每个白捡机遇必须附一个**后置代价/钓钩/因果回旋**：招来觊觎/惹上麻烦/欠下人情/后续须兑现/引出新钩子。" +
                "禁止主角无成本持续占便宜——白捡是入口，不是无风险终点。\n"

        /**
         * 按天时间计划跳跃规则（A/B 共享）：约定型未来日期计划禁止逐日倒计时水文。
         *
         * 实测：主角计划「下周六聚会」，导演把聚会拆成「六日倒计时/试衣/群聊/私聊」逐日章节，
         * 每轮预告一天一天往后写，节奏失控（chapter_title 曾输出「试衣诱惑·六日倒计时」）。
         * 约定型未来日期计划应跳过按天等待，直接把约定事件排入本轮。
         * 压力约定（需主角备战的生死战/宗门大比/秘境开启）豁免「直接入本轮」，允许前1-2轮实质备战，
         * 但时间单位不足一年（天/周/月）时硬上限：第三轮细纲必须进入约定剧情。
         */
        private const val ASYNC_DIRECTOR_TIME_JUMP_RULE =
            "### 按天时间计划跳跃（时间跳跃规则，强制）[P0]\n" +
                "主角计划/剧情弧线含**约定型未来日期计划**（下周六聚会、明晚赴约、三天后交易、半年后生死战等主角与相关方约定的具体事件）时：\n" +
                "1. **禁止逐日倒计时水文**：禁止以「六日倒计时/还差N天/第N天/明天准备/后天出发」按天一步步推进成多轮章节——一轮=一章，逐日走完即N轮水文；\n" +
                "2. **普通约定直接入本轮**：无备战需求的约定（聚会/赴约/交易/会面），时间差一句带过（「数日后」「周六如期而至」），本轮直接进入约定事件现场，事件本体即本轮爽点主体；\n" +
                "3. **压力约定豁免（需备战）**：约定带压力且主角需时间准备（一个月后生死战/半年后宗门大比/三日后秘境开启），允许前1-2轮**实质备战**——修炼突破/收集资源/布局试探，每轮须带实质戏剧碰撞（冲突/危机/意外打断/关系推进），禁止纯等待、纯采购、纯闲聊铺垫；\n" +
                "4. **单位（年）以下硬上限（强制）**：约定时间单位不足一年（天/周/月）时，**最迟第三轮细纲（报告）进入约定剧情**——备战最多2轮，第3轮必须进入约定事件，禁止无限备战延期；\n" +
                "5. **限期威胁例外**：限期性威胁/灾难倒计时（如「三天后天劫将至」）作为张力背景可跨轮保留，但同样禁止无戏剧推进的逐日水文。\n"

        /** 公共基底·现代流派块：叙事节奏状态机 + 世界自主事件节拍 + 被动推演机制（三节合为一注入块） */
        private const val ASYNC_DIRECTOR_MODERN_STATE_MACHINE =
            "### 叙事节奏状态机 [P1]\n" +
                    "【指引】主线优先遵循，长线情感羁绊可弹性放宽；情感升温、认知变化均算作有效积累。\n" +
                    "1. 休整期：经营情感、事业与自我成长。每章要有实质积累或伏笔，杜绝流水账；常规1~3章。角色谋求打破日常稳态，转入探索期。\n" +
                    "2. 探索期：脱离现有稳态，探寻机遇、联结与信息，推动局面产生变化。每章需存在有效进展；连续两章无显性突破，若不属于长线情感铺垫，则第三章触发冲突或转折。\n" +
                    "3. 冲突期：人际、利益、情感、立场层面产生对立矛盾。一般不直接从休整期跳转，日常自然滋生的矛盾例外；冲突必须带来关系、认知或局势改变。\n" +
                    "4. 高潮爆发：主线诉求集中兑现。推荐采用「蓄势→爆发→收束」三段式；细腻情感高潮可灵活调整篇幅，不机械强制执行。" +
                "状态转换规则：休整→探索（用户主动/机遇/导演推动）；探索→冲突（对抗升级/外部事件）；冲突/高潮→休整（结束自动进入）；禁止休整直跳冲突/高潮。\n\n" +
                "### 世界自主事件节拍 [P1]\n" +
                    "非高潮剧情支持纯随机生成1项独立世界层面的轻事件，信息向，不直接引爆冲突，主线关键阶段优先机遇 / 谜题，休整期优先尘缘 / 暗流：\n" +
                    "1. 机遇敲门：风口、引荐、社交契机——可白捡出现，白捡须附后置代价/钓钩（见「白捡机遇·后置代价」）\n" +
                    "2. 暗流涌动：各方动向、人际隐患、危机先兆，可介入亦可观望\n" +
                    "3. 尘缘牵动：旧识、亲友相关人物登场，交由用户自主选择应对方式\n" +
                    "4. 谜题浮现：异常迹象、隐秘线索，用于铺设长线伏笔\n" +
                    "\n" +
                    "### 被动推演机制（世界持续独立运转） [P1]\n" +
                    "每章融入至少一类世界自主动态，避免主角计划单向顺畅推进，促成主角行动与世界自发变化相互碰撞：\n" +
                    "- NPC自主行动：遵循自身目标行事，用户多为被事态波及，而非NPC刻意寻来\n" +
                    "- 外界讯息：行业变动、市井传闻、外来信函等，留出反应窗口\n" +
                    "- 因果连锁：过往行为的后续影响逐步显现；多条独立剧情线适时交汇"

        /** 公共基底·现代流派块：探索发现规则 */
//        private const val ASYNC_DIRECTOR_MODERN_EXPLORATION =
//            "### 探索发现规则\n" +
//                    "- 任何新获取信息，需附带至少一类叙事结果：①威胁显现 ②产生代价 ③面临抉择 ④获得实质收益\n" +
//                    "- 禁止单纯堆叠情报，信息获取必须绑定对应的成本、影响或反馈\n" +
//                    "- 连续2轮探索无实质突破时，第3轮触发剧情转折，杜绝无限重复调查\n"

        /** 公共基底·现代流派块：叙事合理性规则 */
        private const val ASYNC_DIRECTOR_MODERN_NARRATIVE_COHERENCE =
            "### 叙事合理性规则 [P1]\n" +
                    "1. 世界独立性：高阶人物与主角产生交集需具备合理途径（业务往来、中间人牵线、自身实绩、公开场合等），不得无来由关注普通个体。\n" +
                    "2. 社会层级：主角财力、身份、人脉约束可接触圈层；跨层级互动需要对应触发条件；反派施压力度，与主角构成的实际威胁相匹配。\n" +
                    "3. 因果链：一切剧情事件遵循因果逻辑；重大事件需提前1~2章预埋线索，铺垫融入现有情节，不单独设置纯粹用于打探信息、铺垫剧情的章节。"

        /** 主 LLM（旁白/角色发言）流式正文生成的最大输出 token */
        private const val MAIN_LLM_MAX_TOKENS = 11000

        /**
         * 判断错误文本是否属于内容安全拦截（content_filter）。
         *
         * 用于识别服务器转发的 `data: [ERROR]` 标记 / 非 2xx 错误体 / 非流式 error 响应。
         * 信号较宽（错误上下文无正文污染风险），覆盖 mimo 等平台的审核拒绝文案：
         * - type=content_filter、message="Moderation Block"、param="...considered high risk"
         * - HTTP 421（mimo 自定义审核拦截码）
         * - 常见中文安全审核文案
         */
        fun isContentFilteredError(text: String): Boolean {
            val lower = text.lowercase(Locale.ROOT)
            return lower.contains("content_filter") ||
                    lower.contains("moderation block") ||
                    lower.contains("high risk") ||
                    lower.contains("内容安全") ||
                    lower.contains("安全审核") ||
                    lower.contains("违禁") ||
                    lower.contains("违规")
        }

        /**
         * 判断模型输出的**正文**是否为内容安全拒绝文案。
         *
         * 用于识别上游返回 200 但 `delta.content` 直接输出审核拒绝句的情况
         * （如 mimo 的 "The request was rejected because it was considered high risk"）。
         * 仅使用强信号（明确的英文拒绝句 / content_filter 标记），避免误伤正常剧情正文。
         */
        fun isContentFilteredRefusal(text: String): Boolean {
            val lower = text.lowercase(Locale.ROOT)
            return lower.contains("considered high risk") ||
                    lower.contains("rejected because it was considered") ||
                    lower.contains("moderation block") ||
                    lower.contains("content_filter")
        }
    }

    // 当前冒险流式请求的底层 OkHttp Call 引用：供 UI 终止按钮直接 cancel 底层连接。
    // 不依赖协程 Job 取消（取消协程会在恢复点抛 JobCancellationException，
    // 触发 ART "No pending exception expected" 崩溃），改为协作式优雅停止。
    @Volatile
    private var activeStreamCall: okhttp3.Call? = null

    /** 终止当前流式请求的底层连接（解除阻塞式 readUtf8Line），协程本身不被取消 */
    fun cancelActiveCall() {
        activeStreamCall?.cancel()
    }

    data class ToolCallInfo(
        val id: String,
        val name: String,
        val arguments: Map<String, String>
    )

    data class ToolCallResponse(
        val toolCalls: List<ToolCallInfo>,
        val content: String?
    )

    sealed class StreamChunk {
        data class Content(val text: String) : StreamChunk()
        data class ToolCalls(val calls: List<ToolCallInfo>) : StreamChunk()
    }

    sealed class StreamDelta {
        data class Content(val text: String) : StreamDelta()
        data class ToolCallDelta(
            val index: Int,
            val id: String? = null,
            val functionName: String? = null,
            val functionArguments: String? = null
        ) : StreamDelta()
    }

    inner class ToolCallAccumulator {
        private val ids = mutableMapOf<Int, String>()
        private val names = mutableMapOf<Int, String>()
        private val argumentsBuilders = mutableMapOf<Int, StringBuilder>()

        fun addDelta(delta: StreamDelta.ToolCallDelta) {
            argumentsBuilders.getOrPut(delta.index) { StringBuilder() }
            delta.id?.let { ids[delta.index] = it }
            delta.functionName?.let { names[delta.index] = it }
            delta.functionArguments?.let { argumentsBuilders[delta.index]?.append(it) }
        }

        fun finalize(): List<ToolCallInfo> {
            return names.mapNotNull { (index, functionName) ->
                if (functionName.isBlank()) return@mapNotNull null
                val id = ids[index] ?: "auto_$functionName"
                val argsJson = argumentsBuilders[index]?.toString() ?: "{}"
                val argsMap = try { parseArguments(argsJson) } catch (_: Exception) {
                    AppLogger.w(TAG, "finalize: 丢弃参数解析失败的 tool_call: $functionName, args=$argsJson")
                    return@mapNotNull null
                }
                ToolCallInfo(id = id, name = functionName, arguments = argsMap)
            }
        }
    }

    data class RefineResult(
        val mainContent: String,
        val summaryContent: String
    )

    // ==================== Messages 构建 ====================

    /**
     * 构建初始 messages 的 JSONArray 格式（可直接序列化为 API 请求体中的 messages 字段）
     *
     * 消息结构：
     * [0] system      — 系统提示词
     * [1] user        — 固定首条 "开始剧情"（大纲锚定，永不出窗口）
     * [2] assistant   — 开场白（永久固定，调用方已从滑动窗口中过滤掉对应 history 记录）
     * [3..N-1]        — 历史对话，逐条迭代，按记录内容（userDialogue/systemDialogue）判断角色类型
     * [N] user        — 当前用户消息（含操控指令和回合上下文）
     *
     * 历史对话分级策略：
     * - 最新 [FULL_TEXT_RECENT_COUNT]=1 条 AI 记录：使用 systemDialogue 全文
     * - 较旧历史：优先使用 summaryContent 压缩记忆，为空时回退到全文
     * - 完整历史约 8 回合（history 来自调用方 limit=17 记录，过滤后 ~16 条），
     *   即约 1 条全文 + 最多 7 条摘要
     *
     * assistant 消息 speaker 前缀规则：旁白记录（Mark/旧版"旁白"）不加前缀（叙事者非故事内角色，
     * 见 [isNarratorSpeaker]）；点名角色发言保留"角色名："前缀；开场白同为纯叙事不加前缀。
     *
     * @param openingLine 场景开场白文本，始终固定在 messages[2]（调用方已从 history 中过滤掉对应记录）
     * @param tagList 场景标签列表（逗号分隔），决定是否注入 <super_core_propmt> 超凡侧指令
     *                （仅含超凡标签时注入，言情/都市/都市言情不注入）
     * @param plotPreviewSection 预渲染的「本轮剧情建议」小节。正常发言/点名旁白（续写下一章）均注入用户最新会话层
     *                           （篇幅指令正下方，旁白轮紧随触发语「续写下一章《章节名》」之后），享受近因效应；
     *                           debug 轮（指导走 system prompt）与角色发言模式（不注入指导）传 null
     */
    fun buildMessagesArray(
        systemPrompt: String,
        userMessage: String,
        history: List<RoomDialogueHistoryEntity>,
        userInfo: UserInfoEntity,
        userName: String,
        sceneBotReplyLength: Int = 300,
        skipGuidance: Boolean = false,
        turnContext: String = "",
        ctrlByScene: Int = 1,
        openingLine: String? = null,
        tagList: String? = null,
        plotPreviewSection: String? = null
    ): JSONArray {
        val messages = JSONArray()

        // system
        messages.put(JSONObject().apply {
            put("role", "system")
            put("content", systemPrompt)
        })

        // [1] 固定首条用户消息（大纲主线锚定，永不出窗口）：
        //     确保 models 在 system prompt 后始终有一条 user 消息，
        //     即使 history 全部由 AI 记录组成也不会违反 role 交替规则。
        messages.put(JSONObject().apply {
            put("role", "user")
            put("content", "<user_top_propmt>")//用户会话层顶部指令
        })

        // [2] 开场白永久固定（sceneCard.openingLine）：
        //     调用方已从 history 滑动窗口中过滤掉开场白对应的记录（按 room_history_id），
        //     此处始终注入，不受滑动窗口影响。
        if (!openingLine.isNullOrBlank()) {
            // 开场白为纯场景叙事，不带旁白 speaker 前缀（与历史旁白记录注入格式一致，防 Mark 被当成故事内角色）
            messages.put(JSONObject().apply {
                put("role", "assistant")
                put("content", openingLine)
            })
        }
        // [3] 固定第二条用户消息（承上启下）：
        //     调用方已从 history 滑动窗口中过滤掉开场白对应的记录（按 room_history_id），
        //     此处始终注入，不受滑动窗口影响。
//        messages.put(JSONObject().apply {
//            put("role", "user")
//            put("content", "<user_sec_propmt>")//用户会话层顶部第二条指令
//        })
        // [4] 固定第二条AI消息（模拟AI视角通读规则）：
        //     调用方已从 history 滑动窗口中过滤掉开场白对应的记录（按 room_history_id），
        //     此处始终注入，不受滑动窗口影响。
//        messages.put(JSONObject().apply {
//            put("role", "assistant")
//            put("content", "<ai_sec_propmt>")//AI会话层顶部第二条指令
//        })
        // ---- 「续写下一章」孤儿触发剔除 ----
        // "续写下一章《章节名》" 仅是旁白/续写的 UI 触发指令，非用户实际输入的剧情内容。
        // 只剔除「孤儿触发记录」：紧随其后无成功 AI 回复的（用户终止/撤回遗留，userContentVisible=0），
        // 这类记录会在历史中累积且无对应叙事产出，注入报文属于污染。
        // 保留「完整回合」中的继续指令（其后有 AI 回复）——它们是真实驱动叙事的用户回合，
        // 一并删除会导致历史报文丢失全部 user 回合、只剩 assistant。
        val isContinueCommand = isContinueNextChapterCommand(userMessage)
        val historyForLoop = history.filterIndexed { index, rec ->
            val isOrphanContinueTrigger = rec.systemDialogue.isNullOrBlank() &&
                isContinueNextChapterCommand(rec.userDialogue) &&
                (index + 1 >= history.size || history[index + 1].systemDialogue.isNullOrBlank())
            !isOrphanContinueTrigger
        }

        // ---- 处理 history：逐条迭代，按内容判断角色类型 ----
        // 开场白记录已由调用方过滤，history 中均为实际对话记录，无需特殊跳过逻辑
        val historySize = historyForLoop.size

        // 统计 history 中 AI 记录（systemDialogue 非空）的总数，用于分级策略
        val totalAiRecords = (0 until historySize).count {
            !historyForLoop[it].systemDialogue.isNullOrBlank()
        }
        var aiRecordsSeen = 0

        // 追踪连续用户消息：用户撤回 AI 消息后可能产生连续 user 记录
        var lastRole: String? = null
        var lastUserMsgIdx = -1

        for (i in 0 until historySize) {
            val record = historyForLoop[i]

            // 用户消息：检测连续 user 记录，重复则去重，不同则合并
            if (!record.userDialogue.isNullOrBlank()) {
                val formattedContent = "${userInfo.userName}：${record.userDialogue}"
                if (lastRole == "user" && lastUserMsgIdx >= 0) {
                    // 连续用户消息
                    val existingContent = messages.getJSONObject(lastUserMsgIdx).getString("content")
                    if (formattedContent == existingContent) {
                        // 完全重复 → 跳过，不重复添加
                    } else {
                        // 内容不同 → 合并到上一条用户消息（仅追加 dialogue 部分，不重复指令前缀）
                        messages.getJSONObject(lastUserMsgIdx).put(
                            "content",
                            existingContent + "\n" + record.userDialogue
                        )
                    }
                } else {
                    messages.put(JSONObject().apply {
                        put("role", "user")
                        put("content", formattedContent)
                    })
                    lastUserMsgIdx = messages.length() - 1
                }
                lastRole = "user"
            }

            // Assistant 消息
            if (!record.systemDialogue.isNullOrBlank()) {
                // 最新 FULL_TEXT_RECENT_COUNT 条 AI 记录使用全文，更早的使用 summaryContent
                val remainingAiRecords = totalAiRecords - aiRecordsSeen
                val isOlderHistory = remainingAiRecords > FULL_TEXT_RECENT_COUNT
                val dialogue = if (isOlderHistory) {
                    record.summaryContent?.takeIf { it.isNotBlank() }
                        ?: record.systemDialogue
                } else {
                    record.systemDialogue
                }
                if (dialogue.isNotBlank()) {
                    // 旁白记录（Mark/旧版"旁白"）不加 speaker 前缀（叙事者非故事内角色）；
                    // 点名角色发言保留前缀（多角色历史唯一的说话人区分信息）
                    val content = if (isNarratorSpeaker(record.roleName)) dialogue
                    else "${record.roleName.ifBlank { "正文" }}：$dialogue"
                    messages.put(JSONObject().apply {
                        put("role", "assistant")
                        put("content", content)
                    })
                }
                aiRecordsSeen++
                lastRole = "assistant"
            }
        }

        // ---- 当前用户消息 [N] ----
        // 结构：用户最新消息（置顶）→ 引导指令 → 回合上下文
        // 用户消息前缀：历史 user 消息用实际 userName：前缀（标记为用户角色的发言/行动，与 Mark 及 NPC 台词区分）；
        // 最新会话统一用"用户即时指令（最高优先级）："前缀（当前指令置顶）。
        // 最新历史记录是否为用户消息（如撤回 AI 后遗留、旁白触发前的一次输入）：
        // 是 → 集成串合并到该条 content 末尾，避免请求报文出现两条相邻 user 会话；
        // 否（最新为 assistant / 无历史）→ 单独新增一条。
        // 基于剔除控制指令后的 historyForLoop 判定，保证合并/前缀逻辑与实际注入报文的历史一致
        val latestHistoryIsUser = historyForLoop.lastOrNull()
            ?.let { !it.userDialogue.isNullOrBlank() } ?: false
        // 当前 userMessage 与最新历史用户记录文本相同（如连续旁白触发/撤回后重复输入、AI 未接上）时，
        // 该文本已包含在合并条中，不再重复追加，仅保留引导指令/回合上下文，避免指令文本重复
        val userMessageAlreadyInHistory = latestHistoryIsUser &&
            historyForLoop.last().userDialogue == userMessage
        val debugFlag = userMessage.contains("调试模式")
        val inputUserMsg = buildString {
            // 1. 当前用户消息 + 引导指令（最新消息内容置顶，模型最先感知用户意图）
            if (skipGuidance) {
                if (!userMessageAlreadyInHistory && !isContinueCommand) append(userMessage)
            } else {
                if (!userMessageAlreadyInHistory) {
                    // 点名旁白（续写下一章）：触发语本体即用户硬指令（承载服务端补全的具体章节名），
                    // 直接注入、不加"用户即时指令（最高优先级）："前缀——近因+最高优先级会把紧随其后的
                    // 本章剧情指导读成逐条执行清单（2026-09-01 实测角色工具人化的诱因）；
                    // 真实用户输入保留前缀（指令与叙事上下文需区分）
                    if (isContinueCommand) append(userMessage)
                    else append("用户即时指令（最高优先级）：$userMessage")
                }
                if (!debugFlag){//非调试模式
//                    if (isContinueCommand) {
//                        // 继续指令本体不注入报文，仅注入默认旁白指令；前有真实用户文本时补换行分隔
//                        append(if (isNotEmpty()) "\n" else "")
//                        append("用户即时指令（最高优先级）：<user_default_propmt>")//点名旁白时默认用户最新会话层执行的指令
//                    } else {
                        //append("\n\nMark，以上指令和**本轮剧情建议**的剧情方向冲突时，必须以用户指令为主，考虑覆盖**本轮剧情建议**执行以上指令构造全新剧情，可合理通过（所有NPC/关键消息/不可抗力因素/天灾人祸/隐藏规则等等）任何第三方力量被动推动让人物和剧情的改变合理，不限制任何剧情近景刻画，否则用户可能会死。\n")
                      //}

                    append("<user_active_propmt>")//用户主动指令防走偏
                    //append("\n**不参考上下文篇幅，提高本章质量和角色张力，必须回复 ${sceneBotReplyLength+500}字-${sceneBotReplyLength + 1500}字。**\n")

                    // 将本轮剧情建议注入用户最新会话层（篇幅指令正下方，享受近因效应）。调用方决定传什么：
                    // 正常发言/点名旁白均传真实预告或兜底（system prompt 已 includePlotPreview=false 跳过，避免重复）；
                    // debug 轮（指导走 system prompt）与角色发言模式（不注入指导）传 null。
                    if (!plotPreviewSection.isNullOrBlank()) {
                        append("\n$plotPreviewSection")
                    }
                    // 超凡侧指令：仅含超凡标签（玄幻/异能/末世等）时注入；言情/都市/言情+都市纯现代组合不注入
                    if (GenrePromptConfig.hasSupernaturalTag(tagList)) {
                        append("\n<super_core_propmt>")  //暂时注释测试新指令效果
                    }
                }
                append("\n<user_core_propmt>")//用户主动指令最新会话层底部实时指令
            }
            // 2. 回合上下文（即时状态参考项、剧情方向、伏笔、特殊指导剧情等）
            if (turnContext.isNotBlank()&&!debugFlag) {
                append("\n\n$turnContext")
            }
        }

        // current user message
        // 合并判定：最新历史消息若为 user 记录（如撤回 AI 后遗留的用户消息、或旁白触发前的一次用户输入），
        // 将最终集成串（用户指令/旁白指令/回合上下文）直接追加到该条 content 末尾，
        // 避免请求报文出现两条相邻 user 会话；否则（最新历史为 assistant / 无历史记录）单独新增一条。
        val lastMsgIdx = messages.length() - 1
        val lastIsUserRecord = lastUserMsgIdx >= 0 && lastUserMsgIdx == lastMsgIdx &&
            messages.getJSONObject(lastMsgIdx).getString("role") == "user"
        if (lastIsUserRecord) {
            val existingContent = messages.getJSONObject(lastMsgIdx).getString("content")
            messages.getJSONObject(lastMsgIdx).put("content", existingContent + "\n" + inputUserMsg)
        } else {
            messages.put(JSONObject().apply {
                put("role", "user")
                put("content", inputUserMsg)
            })
        }

        // 占位符在出站请求体（buildApiRequest / executeNonStreaming）统一展开，
        // 保持构建器输出与既有测试契约不变。
        return messages
    }

    /**
     * 构建续写 messages：将原始 messages 复制一份，末尾追加部分回复作为 assistant prefill。
     *
     * ## 对话前缀续写原理
     *
     * LLM 是自回归模型（给定前缀预测下一个 token）。将已生成的 partialContent 作为
     * assistant 消息附加到 messages 末尾后，模型会将其视为已生成的回复前缀，
     * 并自然地从断点继续生成后续内容。
     *
     * 此技术对 OpenAI 兼容 API（含 DeepSeek、OpenRouter）广泛有效。
     *
     * ## 注意事项
     *
     * - [assistantPrefillContent] 的格式须与 [buildMessagesArray] 中 assistant 消息一致：
     *   点名角色发言带角色名前缀（如 "叶尘：xxx"）；旁白轮不带前缀（叙事者非故事内角色）。
     * - 原始 messages 的最后一个元素应为 user 消息，追加 assistant 消息后
     *   满足 role 交替规则（user → assistant）。
     * - 调用方需确保 prefill 内容不会导致 token 数超限。
     *
     * @param originalMessages 原始 messages 数组（末尾为 user 消息）
     * @param assistantPrefillContent 已生成的部分 assistant 回复文本（格式与历史 assistant 注入一致）
     * @return 新的 messages 数组（末尾追加了 assistant prefill 消息）
     */
    fun buildContinueMessages(
        originalMessages: JSONArray,
        assistantPrefillContent: String
    ): JSONArray {
        val continued = JSONArray()
        for (i in 0 until originalMessages.length()) {
            continued.put(originalMessages.get(i))
        }
        continued.put(JSONObject().apply {
            put("role", "assistant")
            put("content", assistantPrefillContent)
        })
        return continued
    }

    // ==================== API 调用 ====================

    /**
     * 非流式调用（带 tools），用于 ReAct Think 阶段
     */
    suspend fun callWithTools(
        messages: JSONArray,
        tools: JSONArray,
        userInfo: UserInfoEntity
    ): ToolCallResponse {
        val endpoint = llmConfigResolver.resolveText(userInfo.userId, ServerConfig.PURPOSE_MAIN)
        val requestBody = buildApiRequest(messages, tools, isStream = false, endpoint)
        val responseJson = executeNonStreaming(
            requestBody,
            purpose = ServerConfig.PURPOSE_MAIN,
            thinkingEnabled = endpoint.isThink,
            userId = userInfo.userId
        )
        return parseToolCallResponse(responseJson)
    }

    /**
     * 润色 + 总结：对冒险模式正文进行润色并生成摘要记忆。
     * 使用独立的 Mark 设定 + json_object 模式强制 JSON 输出。
     */
//    suspend fun refineReply(
//        content: String,
//        userInfo: UserInfoEntity
//    ): RefineResult {
//        val activeModel = aiModelInfoRepository.getActiveModel(userInfo.userId)
//            ?: throw Exception("未找到可用的模型")
//        val companyInfo = companyInfoRepository.getById(activeModel.comId)
//            ?: throw Exception("未找到模型公司信息: comId=${activeModel.comId}, comName=${activeModel.comName}")
//        AppLogger.d(TAG, "refineReply: model=${activeModel.aiModelName}, comId=${companyInfo.comId}, company=${companyInfo.comName}, url=${companyInfo.comUrl}, apiKeyLen=${companyInfo.apiKey.length}, apiKeyPrefix=${companyInfo.apiKey.take(8)}...")
//        val ctrlByScene = userInfo.ctrlByScene
//        var ctrlBySceneMessage = ""
//        if(ctrlByScene==0){
//            //禁止操控用户发生行为
//            ctrlBySceneMessage = "注意特殊润色要求：如果剧情中用户“"+userInfo.userName+"”主动说出台词和主动做出决策行为，需要删除后优化剧情，只允许用户“"+userInfo.userName+"”出现对剧情方向影响不大的轻微动作，例如抖腿，沉默，苦笑，咬牙，闭眼，看了一眼等等无关紧要的微动作。"
//        }
//        var systemPromptTemp =
//            """你是Mark，一个专业的文本润色师。你的任务是对给定的冒险故事正文并进行润色和总结。
//润色要求：
//1、保持原有剧情推进和叙事风格。
//2、修正表达和语法问题，台词放在「」里。
//3、修正场景中不符合空间位置逻辑和动作逻辑的描述，可添加合理过渡。
//4、修正角色台词使用关系代词表示自己，一律使用“我”，场景描述保持使用全名，例如你老婆→我，你老妈→我，你弟→我，注意确定是指向角色本身时进行修正。
//5、修正角色台词的人机感和戏剧感，允许使用中性语气词，尾音，口头禅等等进行润色，注意不要影响角色实际语感。
//6、谨慎修正：如果剧情出现信息太过密集，可以往前截取进行润色。
//7、不要改变剧情细节和故事走向。
//$ctrlBySceneMessage
//严格按以下JSON格式输出，不要输出其他内容：
//{"main_content":"润色后的正文","summary_content":"总结内容，150字以内的白话总结，保留出现的所有角色、实际台词和关键剧情细节，作为后续对话的记忆"}"""
//
//
//        val messages = JSONArray().apply {
//            put(JSONObject().apply {
//                put("role", "system")
//                put("content", systemPromptTemp)
//            })
//            put(JSONObject().apply {
//                put("role", "user")
//                put("content", "请对以下冒险故事正文进行润色和总结：\n\n$content")
//            })
//        }
//
//        val requestBody = JSONObject().apply {
//            put("model", activeModel.aiModelName)
//            put("messages", messages)
//            put("stream", false)
//            put("max_tokens", 4096)
//            applyProviderParams(this, activeModel.aiModelName, companyInfo.comUrl, isThinkingEnabled = false, temperature = 0.7)
//            put("response_format", JSONObject().apply {
//                put("type", "json_object")
//            })
//        }
//
//        val responseJson = executeNonStreaming(requestBody, companyInfo)
//        return parseRefineResponse(responseJson)
//    }

    /**
     * 异步摘要生成：对冒险模式正文生成 150 字以内的白话摘要记忆。
     * 独立于主流程，失败不影响用户可见内容。
     */
    suspend fun summarizeReply(
        content: String,
        userId: String
    ): String {
        val systemPrompt = ASYNC_EXTRACTION_COMMON_PREFIX +
            "任务：生成 150 字以内白话摘要，保留角色名、台词和剧情细节。\n" +
            """{"summary_content":"摘要内容"}"""

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", "请对以下冒险故事正文进行摘要：\n\n$content")
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 1024)
        }

        val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.SUMMARIZE_REPLY, userId = userId, temperature = 0.5)
        return parseSummaryResponse(responseJson)
    }

    /**
     * 老旧记忆总结（冒险模式专属）：对"世界观基础 + 事件时间线 + 现有故事记忆 + 最新对话"
     * 生成更新的故事进展记忆，写入 room_dialogue_history_summary 表（替代已废弃的
     * RoomAIService.summarizeConversation 的 adventure 分支）。
     *
     * 非流式、async(deepseek-flash) 路由，但保留自由文本输出（不开 json_object），
     * 返回含 [EVENTS]/[SUMMARY] 标记的原文，由 [com.ai.stargglechat.data.service.AdventureAgentService.summarizeAdventureMemory] 解析。
     *
     * @param systemContent 系统提示词
     * @param prompt 三层记忆 + 最新对话 + 任务说明的用户提示词
     * @param maxTokens 最大输出 token（默认 1500，同旧实现）
     * @param temperature 温度（默认 0.9，同旧实现）
     * @return LLM 原始文本；失败或内容为空时返回空串
     */
    suspend fun summarizeConversationMemory(
        systemContent: String,
        prompt: String,
        userId: String,
        maxTokens: Int = 1500,
        temperature: Double = 0.9
    ): String {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemContent)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", prompt)
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", maxTokens)
        }

        val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.CONVERSATION_MEMORY, forceJsonFormat = false, temperature = temperature, userId = userId)
        return extractPlainContent(responseJson)
    }

    /**
     * 提取 choices[0].message.content 的纯文本内容（用于非 JSON 输出的异步调用）。
     * content 可能为 JSON null，需显式处理；缺失或为空返回空串。
     */
    private fun extractPlainContent(response: JSONObject): String {
        val choices = response.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return ""
            val content = message.opt("content")
            if (content != null && content !== JSONObject.NULL) {
                return content.toString().trim()
            }
        }
        return ""
    }

    /**
     * 首轮前置导演（2026-09-06）：主 LLM 回复前以「开场白=round 0 的 AI 回复」预跑 A(弧线方向)+B(剧情指导)，
     * 产出首轮剧情指导（含 world_brief）——旁白正文的世界资料全靠它（世界核心设定/力量体系两节已从
     * 主 LLM system prompt 整体移除，2026-09-11）。
     *
     * 产物仅在内存中喂给首轮主 LLM，**不落库**——首轮回复完成后 Phase 6.5 正式链（基于真实首轮正文）
     * 照常执行并落库，供第 2 轮承接；DB 链不被开场白产物污染。
     * C（复盘/计划，依赖上一轮报告）与 D（actor_schemes，正式链以真实正文重跑并覆盖）不前置。
     * 伏笔下发字段已剥除（[stripForeshadowingDirectives]）。
     *
     * @param sceneNpcSummary 前置提取已注册的开场白 NPC 摘要（buildSceneNpcSummary 格式；前置失败/未注册传空走既有降级文案）
     * @param userStateSummary 前置提取后的主角快照（playerCache.toSnapshot() 格式；前置失败传空走既有降级文案）
     * @return [PreTurnDirectorOutcome] 三元组（injected=merge后已剥伏笔的注入版 /
     *         rawPreview=未strip的B原文供后台merge落库 / outline=A产物供后台复用与C意图对账）；
     *         A/B 均失败或产出为空时返回 null
     *         （调用方按无产出终止本轮报错——2026-09-10 首轮硬锚定，不再降级裸跑主LLM；
     *         仅 debug 旁路轮维持旧降级放行）
     */
    internal suspend fun extractFirstTurnDirector(
        userMessage: String,
        openingLine: String,
        sceneDescription: String,
        roomPowerDesc: String?,
        tagList: String?,
        specialContentSupplement: String?,
        userMainSettings: String?,
        sceneNpcSummary: String = "",
        userStateSummary: String = "",
        userId: String
    ): PreTurnDirectorOutcome? {
        // A：弧线方向（开场白=round 0 的 AI 回复；首轮无历史，其余跨轮输入留空走既有降级文案）
        val outline = try {
            extractDirectorOutline(
                userMessage = userMessage,
                aiReply = openingLine,
                memoryText = "",
                sceneNpcSummary = sceneNpcSummary,
                userStateSummary = userStateSummary,
                sceneDescription = sceneDescription,
                tagList = tagList,
                specialContentSupplement = specialContentSupplement,
                userMainSettings = userMainSettings,
                roomPowerDesc = roomPowerDesc,
                userId = userId
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            // 内容安全拦截不降级：向上传播供主流程终止本轮（Phase 4 await 处统一接管）
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "首轮前置导演A失败: ${e.message}")
            DirectorOutlineResult()
        }
        if (!isOutlineUsableForPreview(outline)) {
            AppLogger.w(TAG, "首轮前置导演A产出为空，跳过B（调用方按无产出终止本轮）")
            return null
        }
        // B：剧情指导（依赖 A 的弧线首节点/高潮锚点/脑洞池/机制开关）
        val preview = try {
            extractDirectorPreview(
                userMessage = userMessage,
                aiReply = openingLine,
                memoryText = "",
                sceneNpcSummary = sceneNpcSummary,
                userStateSummary = userStateSummary,
                sceneDescription = sceneDescription,
                previousPlotPreviewState = null,
                tagList = tagList,
                specialContentSupplement = specialContentSupplement,
                userMainSettings = userMainSettings,
                userDescription = null,
                roomPowerDesc = roomPowerDesc,
                recentDialogueSummaries = null,
                foreshadowingForDirector = null,
                taskLinesSummary = null,
                firstNode = outline.firstNode,
                chapterTitle = outline.chapterTitle,
                userPreference = outline.userPreference,
                plotDirection = outline.chapterPreview,
                brainstormPool = outline.plotBrainstorm,
                mechanismFlags = outline.mechanismFlags,
                sceneRoster = outline.sceneRoster,
                arcTags = outline.arcTags,
                userId = userId
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            // 内容安全拦截不降级：向上传播供主流程终止本轮（Phase 4 await 处统一接管）
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "首轮前置导演B失败: ${e.message}")
            DirectorPreviewResult()
        }
        if (preview.plotPreviewState.isBlank()) {
            AppLogger.w(TAG, "首轮前置导演B产出为空（调用方按无产出终止本轮）")
            return null
        }
        AppLogger.d(TAG, "首轮前置导演完成: previewLen=${preview.plotPreviewState.length}")
        // 注入版 merge（首轮无上一轮状态）+ strip；rawPreview 保留 B 原文供后台 merge 落库
        val mergedForInjection = mergeDirectorResults(
            outline,
            preview,
            DirectorReviewResult(),
            previousPlayerPlan = null,
            previousPlotPreviewState = null
        )
        return PreTurnDirectorOutcome(
            injectedPreviewState = stripForeshadowingDirectives(mergedForInjection.plotPreviewState),
            rawPreview = preview.plotPreviewState,
            outline = outline
        )
    }

    /**
     * 失败重跑导演链（Phase 4r）：上一轮后台链未交付导演B（B 无内容/链异常死亡/上一轮 isError
     * 未启动链）时，在主LLM执行前同步重跑 A→B，拿不到剧情建议绝不执行主LLM（2026-09-09 用户裁决）。
     *
     * 与 [extractFirstTurnDirector] 同构（A 可用性口径见 [isOutlineUsableForPreview]），差异：
     * - `aiReply` 为上一轮真实正文（DB 最新成功 AI 记录），非开场白；
     * - 传入上一轮细纲/预告/兜底/节点意图作跨轮连续性参考；
     * - `dungeonSection/goldenFingerSection/worldOutlineSection/mapDesc` 可选增强输入：
     *   2026-09-10 导演链前置迁移后关模式下本链成为每轮主通路，调用方按后台链同款口径装配传入
     *   （弧线不脱钩副本/大纲/金手指/势力地图）；开模式恢复路径留默认 null 走精简口径。
     *   其余增强型输入（memoryText/recentDialogueSummaries/taskLinesSummary/actorSchemes）仍刻意省略
     *   （B 硬依赖仅 A 的 8 个输出字段，恢复路径无需重载后台链专属上下文）。
     *
     * @return [PreTurnDirectorOutcome] 三元组（injected=merge后已剥伏笔的注入版 /
     *         rawPreview=未strip的B原文供后台merge落库 / outline=A产物供后台复用与C意图对账）；
     *         A 或 B 失败/产出为空时返回 null
     *         （调用方视为重跑失败：终止本轮请求，武装标记保留，用户再次触发再重跑）
     */
    internal suspend fun extractRetryDirector(
        userMessage: String,
        aiReply: String,
        sceneDescription: String,
        roomPowerDesc: String?,
        tagList: String?,
        specialContentSupplement: String?,
        userMainSettings: String?,
        sceneNpcSummary: String,
        userStateSummary: String,
        previousChapterPreview: String?,
        previousPlotPreviewState: String?,
        previousPreviewFallback: String?,
        previousNodeIntents: List<String>?,
        foreshadowingForDirector: String?,
        userId: String,
        // 增强型输入（2026-09-10 导演链前置迁移）：关模式下本链成为每轮主通路，
        // 后台链的副本/金手指/全书大纲/势力地图对账不能丢——调用方按后台链同款口径装配后传入；
        // 开模式恢复路径保持默认 null（与原先精简口径一致）
        dungeonSection: String? = null,
        goldenFingerSection: String? = null,
        worldOutlineSection: String? = null,
        mapDesc: String? = null
    ): PreTurnDirectorOutcome? {
        // A：弧线方向（输入与首轮前置链同为单轮精简口径，跨轮连续性字段单独透传）
        val outline = try {
            extractDirectorOutline(
                userMessage = userMessage,
                aiReply = aiReply,
                memoryText = "",
                sceneNpcSummary = sceneNpcSummary,
                userStateSummary = userStateSummary,
                sceneDescription = sceneDescription,
                previousChapterPreview = previousChapterPreview,
                previousPlotPreviewState = previousPlotPreviewState,
                previousPreviewFallback = previousPreviewFallback,
                tagList = tagList,
                specialContentSupplement = specialContentSupplement,
                userMainSettings = userMainSettings,
                roomPowerDesc = roomPowerDesc,
                foreshadowingForDirector = foreshadowingForDirector,
                previousNodeIntents = previousNodeIntents,
                mapDesc = mapDesc,
                dungeonSection = dungeonSection,
                goldenFingerSection = goldenFingerSection,
                worldOutlineSection = worldOutlineSection,
                userId = userId
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            // 内容安全拦截不降级：向上传播供主流程终止本轮（与首轮前置链同一接管机制）
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "重跑导演A失败: ${e.message}")
            DirectorOutlineResult()
        }
        if (!isOutlineUsableForPreview(outline)) {
            AppLogger.w(TAG, "重跑导演A产出为空，跳过B（本轮判定重跑失败）")
            return null
        }
        // B：剧情指导（依赖 A 的弧线首节点/高潮锚点/脑洞池/机制开关）
        val preview = try {
            extractDirectorPreview(
                userMessage = userMessage,
                aiReply = aiReply,
                memoryText = "",
                sceneNpcSummary = sceneNpcSummary,
                userStateSummary = userStateSummary,
                sceneDescription = sceneDescription,
                previousPlotPreviewState = previousPlotPreviewState,
                tagList = tagList,
                specialContentSupplement = specialContentSupplement,
                userMainSettings = userMainSettings,
                userDescription = null,
                roomPowerDesc = roomPowerDesc,
                recentDialogueSummaries = null,
                foreshadowingForDirector = foreshadowingForDirector,
                taskLinesSummary = null,
                mapDesc = mapDesc,
                dungeonSection = dungeonSection,
                goldenFingerSection = goldenFingerSection,
                firstNode = outline.firstNode,
                chapterTitle = outline.chapterTitle,
                userPreference = outline.userPreference,
                plotDirection = outline.chapterPreview,
                brainstormPool = outline.plotBrainstorm,
                mechanismFlags = outline.mechanismFlags,
                sceneRoster = outline.sceneRoster,
                arcTags = outline.arcTags,
                previousPreviewFallback = previousPreviewFallback,
                userId = userId
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "重跑导演B失败: ${e.message}")
            DirectorPreviewResult()
        }
        if (preview.plotPreviewState.isBlank()) {
            AppLogger.w(TAG, "重跑导演B产出为空（本轮判定重跑失败）")
            return null
        }
        AppLogger.d(TAG, "重跑导演链完成: previewLen=${preview.plotPreviewState.length}")
        // 注入版先 merge（带A锚点+跨轮计数器，与后台落库语义一致）再 strip；
        // rawPreview 保留 B 原文（未 strip），后台链第二次 merge 落库依赖伏笔下发字段不断链
        val mergedForInjection = mergeDirectorResults(
            outline,
            preview,
            DirectorReviewResult(),
            previousPlayerPlan = null,
            previousPlotPreviewState = previousPlotPreviewState
        )
        return PreTurnDirectorOutcome(
            injectedPreviewState = stripForeshadowingDirectives(mergedForInjection.plotPreviewState),
            rawPreview = preview.plotPreviewState,
            outline = outline
        )
    }

    /**
     * 首轮世界基础提取：主线任务 + 用户资产 + NPC 的一次性结构化提取。
     *
     * 仅在首次对话成功后调用一次。开场白原文 openingLine 直接注入 system prompt，
     * 不再需要 LLM 提取基石记忆摘要。
     *
     * @param sceneDescription 当前场景的世界设定描述
     * @param openingLine 场景开场白（场景初始化时预存的 AI 叙事，包含初始 NPC、世界观信息）
     * @param userMessage 首轮用户输入
     * @param aiReply 首轮 AI 回复正文
     * @param userInfo 用户信息（用于获取活跃模型和运营商）
     * @return [WorldFoundationResult] 包含主线列表、资产列表、NPC 列表，失败时返回空结果
     */
    suspend fun extractWorldFoundation(
        sceneDescription: String,
        openingLine: String,
        userMessage: String,
        aiReply: String,
        userId: String,
        userMainSettings: String? = null,
        roomPowerDesc: String? = null
    ): WorldFoundationResult {
        val emptyResult = WorldFoundationResult(
            foundationMemory = "",
            mainStorylines = emptyList(),
            assets = emptyList()
        )
        val systemPrompt = buildWorldFoundationSystemPrompt()

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", buildWorldFoundationUserPrompt(
                    sceneDescription = sceneDescription,
                    openingLine = openingLine,
                    userMessage = userMessage,
                    aiReply = aiReply,
                    roomPowerDesc = roomPowerDesc,
                    userMainSettings = userMainSettings
                ))
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            // 2048：金手指种子节加入后防 JSON 截断连累主线/资产整体丢失（截断面从尾部吃起，金手指字段排最后）
            put("max_tokens", 2048)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.WORLD_FOUNDATION, userId = userId, temperature = 0.3)
            parseWorldFoundationResponse(responseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            // 内容安全拦截不降级：向上传播（首轮 3.5a 供主流程终止本轮；
            // 6.5c 正式链外层有通用 Exception 兜底，按普通失败降级）
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "extractWorldFoundation 失败: ${e.message}")
            emptyResult
        }
    }

    /**
     * 首轮前置提取（2026-09-08）：主 LLM 回复前基于「世界设定+力量体系+开场白+用户消息」提取
     * 出场NPC/主角实力坐标/财富/金手指种子，供首轮导演 A/B 获得实力锚与选角边界（A/B 盲跑修复）。
     *
     * 复用 [extractWorldFoundation] 的提取语义与解析（各字段独立可选，未涉及的 main_storylines/assets
     * 首轮前置阶段自然为空或调用方丢弃）；首轮正文尚未生成，aiReply 以占位说明替代。
     * 返回的 mainStorylines/assets 调用方应丢弃不落库——主线/资产等首轮正文生成后由 Phase 6.5c
     * 正式链基于真实正文提取（质量更高），前置不做双重落库。
     */
    suspend fun extractOpeningFoundation(
        sceneDescription: String,
        openingLine: String,
        userMessage: String,
        userMainSettings: String?,
        roomPowerDesc: String?,
        userId: String
    ): WorldFoundationResult {
        if (openingLine.isBlank()) {
            return WorldFoundationResult(foundationMemory = "", mainStorylines = emptyList(), assets = emptyList())
        }
        return extractWorldFoundation(
            sceneDescription = sceneDescription,
            openingLine = openingLine,
            userMessage = userMessage,
            aiReply = "（首轮AI回复尚未生成，仅基于世界设定与开场白提取）",
            userId = userId,
            userMainSettings = userMainSettings,
            roomPowerDesc = roomPowerDesc
        )
    }

    /**
     * 解析金手指种子（internal 抽出供锚点测试）。
     *
     * 双闸防虚构：detected=false（三源无迹象）或 name 空白均返回 null；命中后各字段截断到限长
     * （name≤10/form≤20/function_brief≤60/uniqueness_hint≤40/source_quote≤80）。
     */
    internal fun parseGoldenFingerSeed(parent: JSONObject): GoldenFingerSeedData? {
        val gf = parent.optJSONObject("golden_finger") ?: return null
        if (!gf.optBoolean("detected", false)) return null
        val name = gf.optCleanString("name", "").trim()
        if (name.isBlank()) return null
        return GoldenFingerSeedData(
            name = name.take(10),
            form = gf.optCleanString("form", "").trim().take(20),
            functionBrief = gf.optCleanString("function_brief", "").trim().take(60),
            uniquenessHint = gf.optCleanString("uniqueness_hint", "").trim().take(40),
            sourceQuote = gf.optCleanString("source_quote", "").trim().take(80)
        )
    }

    /** 解析 [extractWorldFoundation] 的 LLM JSON 响应 */
    private fun parseWorldFoundationResponse(response: JSONObject): WorldFoundationResult {        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)

                    val mainStorylines = mutableListOf<MainStorylineData>()
                    val storylinesJson = json.optJSONArray("main_storylines")
                    if (storylinesJson != null) {
                        for (i in 0 until storylinesJson.length()) {
                            val s = storylinesJson.getJSONObject(i)
                            mainStorylines.add(MainStorylineData(
                                taskName = s.optCleanString("task_name", ""),
                                taskDesc = s.optCleanString("task_desc", ""),
                                taskType = "主线",
                                completeCondition = s.optCleanString("complete_condition", ""),
                                publisher = s.optCleanString("publisher", "")
                            ))
                        }
                    }

                    val assets = mutableListOf<ExtractedAsset>()
                    val assetsJson = json.optJSONArray("assets")
                    if (assetsJson != null) {
                        for (i in 0 until assetsJson.length()) {
                            val a = assetsJson.getJSONObject(i)
                            val owner = a.optCleanString("owner", "").takeIf { it.isNotBlank() }
                            assets.add(ExtractedAsset(
                                name = a.optCleanString("name", ""),
                                type = a.optCleanString("type", "item"),
                                acquireType = a.optCleanString("acquire_type", ""),
                                desc = a.optCleanString("desc", ""),
                                owner = owner,
                                isCore = a.optBoolean("is_core", false)
                            ))
                        }
                    }

                    val npcs = mutableListOf<InteractedNpc>()
                    val npcsJson = json.optJSONArray("npcs")
                    if (npcsJson != null) {
                        for (i in 0 until npcsJson.length()) {
                            val n = npcsJson.getJSONObject(i)
                            val name = n.optCleanString("name", "")
                            if (name.isNotBlank()) {
                                npcs.add(InteractedNpc(
                                    name = name,
                                    codeName = n.optCleanString("code_name", ""),
                                    interaction = n.optCleanString("interaction", "")
                                ))
                            }
                        }
                    }

                    val powerDescription = json.optCleanString("power_description", "").takeIf { it.isNotBlank() }
                    val wealthDescription = json.optCleanString("wealth_description", "").takeIf { it.isNotBlank() }

                    // 金手指种子：detected=true 且 name 非空才视为命中（三源无迹象/虚构防护双闸）
                    val goldenFinger = parseGoldenFingerSeed(json)

                    return WorldFoundationResult(
                        foundationMemory = "",
                        mainStorylines = mainStorylines.filter { it.taskName.isNotBlank() },
                        assets = assets.filter { it.name.isNotBlank() },
                        npcs = npcs,
                        powerDescription = powerDescription,
                        wealthDescription = wealthDescription,
                        goldenFinger = goldenFinger
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析世界基础提取响应失败: ${e.message}")
        }
        return WorldFoundationResult("", emptyList(), emptyList(), emptyList(), null, null)
    }

    /**
     * 首轮世界基础提取结果：主线任务、用户资产、NPC 的一次性结构化提取。
     *
     * foundationMemory 字段已废弃（始终为空串），由 openingLine 原文替代。
     */
    data class WorldFoundationResult(
        val foundationMemory: String,
        val mainStorylines: List<MainStorylineData>,
        val assets: List<ExtractedAsset>,
        val npcs: List<InteractedNpc> = emptyList(),
        val powerDescription: String? = null,
        val wealthDescription: String? = null,
        val goldenFinger: GoldenFingerSeedData? = null
    )

    /**
     * 金手指种子：三源扫描（用户核心设定/世界设定/首轮叙事）命中的最小可信集。
     * 仅 name+form+功能简述级别——完整设定（硬功能机制/限制代价/分层来历）由导演 B 在
     * golden_finger_complete 阶段补全，种子期不虚构。
     */
    data class GoldenFingerSeedData(
        val name: String,           // ≤10字
        val form: String = "",      // 形态：物品/能力/血脉/系统等（≤20字）
        val functionBrief: String = "",   // 功能简述（≤60字）
        val uniquenessHint: String = "",  // 不可替代性线索（≤40字）
        val sourceQuote: String = ""      // 三源命中的原文引用（≤80字，追溯用）
    )

    /**
     * 主线任务数据：从首轮叙事中提取的贯穿整个冒险世界的宏大目标
     */
    data class MainStorylineData(
        val taskName: String,
        val taskDesc: String,
        val taskType: String = "主线",
        val completeCondition: String = "",
        val publisher: String = ""
    )

    /**
     * 资产对账结果：从叙事正文中提取到的物品/装备。
     * owner 为空/null 时归属于当前用户，非空时归属于指定角色。
     */
    data class ExtractedAsset(
        val name: String,
        val type: String,        // "item" 或 "equip"
        val acquireType: String,
        val desc: String,
        val owner: String? = null,  // 归属角色名，null/空 = 用户本人
        val isCore: Boolean = false // 金手指：对用户潜力/实力影响巨大的核心道具
    )

    // ==================== 统一世界状态对账数据类 ====================

    /**
     * 统一世界状态变更：单次 LLM 调用提取的本轮叙事中所有状态变化。
     * 替代 [reconcileAssets] 仅提取资产的局限，覆盖物品/装备/技能/生命/货币/等级/任务。
     */
    data class WorldStateChanges(
        val assetsGained: List<ExtractedAsset> = emptyList(),
        val assetsRemoved: List<RemovedAsset> = emptyList(),
        val skillsUsed: List<ExtractedSkill> = emptyList(),
        val healthChanges: List<HealthStateChange> = emptyList(),
        val tasksCompleted: List<TaskCompletionChange> = emptyList(),
        val mapsCreated: List<MapCreated> = emptyList(),
        val identityChanges: List<IdentityChange> = emptyList(),
        val codeNameChanges: List<CodeNameChange> = emptyList(),
        val locationChanges: List<LocationChange> = emptyList(),
        /** 财富描述更新（6.5 新版：自由文本，替代旧增量模式） */
        val wealthDescriptionUpdates: List<WealthDescriptionUpdate> = emptyList(),
        /** 实力描述更新（6.5 新版：自由文本，替代旧数字等级模式） */
        val powerDescriptionUpdates: List<PowerDescriptionUpdate> = emptyList(),
        /** 用户社会资本更新（真源：势力背景/声望/人脉，导演信息差对账的"真侧"素材；仅用户，无 owner） */
        val socialCapitalUpdates: List<SocialCapitalUpdate> = emptyList(),
        /** 状态一致性违规（叙事与用户当前状态/世界设定的明确矛盾，每行一条，回灌下一轮修正） */
        val consistencyIssues: List<String> = emptyList()
    ) {
        val isEmpty: Boolean get() =
            assetsGained.isEmpty() && assetsRemoved.isEmpty() && skillsUsed.isEmpty() &&
                    healthChanges.isEmpty() &&
                    wealthDescriptionUpdates.isEmpty() && powerDescriptionUpdates.isEmpty() &&
                    socialCapitalUpdates.isEmpty() &&
                    tasksCompleted.isEmpty() && mapsCreated.isEmpty() &&
                    identityChanges.isEmpty() && codeNameChanges.isEmpty() &&
                    locationChanges.isEmpty() && consistencyIssues.isEmpty()
    }

    data class RemovedAsset(val name: String, val qty: Int = 1, val owner: String? = null)
    data class ExtractedSkill(val name: String, val desc: String = "", val target: String = "")
    data class HealthStateChange(val target: String, val status: String)
    /** 财富描述更新：完整的自由文本财富描述 */
    data class WealthDescriptionUpdate(val description: String, val owner: String? = null)
    /** 实力描述更新：完整的自由文本实力描述 */
    data class PowerDescriptionUpdate(val description: String, val owner: String? = null)
    /** 用户社会资本更新：type ∈ faction(势力背景/靠山) | reputation(声望/名声) | connections(人脉)；全量覆盖 */
    data class SocialCapitalUpdate(val type: String, val description: String)
    data class TaskCompletionChange(val taskName: String)

    /** 本轮发现的新地图（地标级地点，细小场景不入库） */
    data class MapCreated(
        val name: String,                  // 地图名，如"幽暗渔村"
        val desc: String? = null,          // 简要描述
        val level: Int? = null,            // 等级（默认 1）
        val parentMapName: String? = null  // 父地图名（自然语言，引用已知地图列表中的名称）
    )

    /** 身份变更 */
    data class IdentityChange(val identity: String, val owner: String? = null)

    /** 称号变更 */
    data class CodeNameChange(val codeName: String, val owner: String? = null)

    /** 位置变更（用户移动到新地点） */
    data class LocationChange(
        val mapName: String,             // 新地图名称
        val previousMapName: String? = null  // 之前的地图名称（可选，用于日志）
    )

    // ==================== NPC 对账数据类 ====================

    /** 从叙事中提取的交互 NPC 信息 */
    data class InteractedNpc(
        val name: String,              // 叙事中使用的正式名称
        val codeName: String = "",     // 代号/绰号/称号，多个逗号分隔
        val interaction: String = ""   // 一句话概括实际互动内容（≤60字）
    )

    /** NPC 匹配来源，指导 LLM #3 如何处理每条输入 */
    enum class MatchSource {
        /** 代码层通过 roleName/codeName 精确命中 DB */
        CODE_EXACT,
        /** 代码层命中但存在歧义候选（多个 NPC 共享同一术语） */
        CODE_AMBIGUOUS,
        /** LLM #2 提取的名称，DB 中无匹配 */
        LLM_EXTRACTED_NEW
    }

    /** 结构化 DB 快照：每个字段独立传递，LLM 无需从字符串解析 DB 状态 */
    data class StructuredDbSnapshot(
        val roleId: String,
        val roleName: String,
        val codeName: String? = null,
        val roleDesc: String? = null,
        val powerDesc: String? = null,
        val itemList: String? = null,
        val equipList: String? = null,
        val roleStatus: String? = null,
        val nowMapId: String? = null,
        val homeMapName: String? = null,
        val relationDesc: String? = null,
        val impression: String? = null,
        val attitude: String? = null,       // 与用户的关系定位标签（逗号分隔多值）
        val relationMemory: String? = null,
        val identity: String? = null,
        val secretPlan: String? = null,
        val martialArt: String? = null,
        val roleDisposition: String? = null,
        val roleTags: String? = null
    )

    /** NPC 对账输入：提取的 NPC + 数据库查询结果 */
    data class NpcReconciliationInput(
        val name: String,
        val codeName: String,
        val interaction: String,
        val dbSnapshot: String? = null,  // searchWorld 查询到的当前 DB 状态，null=DB 中无匹配
        // ── 以下为新版结构化字段（Phase 6.5e 改造） ──
        val matchSource: MatchSource = MatchSource.LLM_EXTRACTED_NEW,
        val db: StructuredDbSnapshot? = null,     // 结构化 DB 快照（CODE_EXACT 时非 null）
        val candidates: List<StructuredDbSnapshot> = emptyList(),  // CODE_AMBIGUOUS 时的候选列表
        val contextSnippet: String = ""            // CODE_AMBIGUOUS / LLM_EXTRACTED_NEW 时的正文上下文
    )

    /** NPC 对账数据：CREATE/UPDATE 操作所需的完整字段 */
    data class NpcReconciliationData(
        val name: String,
        val codeName: String? = null,
        val desc: String? = null,
        val powerDesc: String? = null,
        val items: String? = null,
        val equips: String? = null,
        val status: String? = null,
        val nowMapId: String? = null,
        val homeMapName: String? = null,  // NPC 常驻地图名（自然语言）
        val identity: String? = null,     // NPC 身份标签（≤100字）
        val attitude: String? = null,       // 与用户的关系定位标签（逗号分隔多值）
        val impression: String? = null,     // 该NPC对主角(用户)的主观认知印象标签（可过时/误判/被误导，逗号分隔，≤50个）
        val relationDesc: String? = null,
        val relationMemory: String? = null,
        val secretPlan: String? = null,   // NPC秘密/计划/战略布局
        val martialArt: String? = null,   // NPC功法/修炼体系描述（纯背景文本）
        val roleDisposition: String? = null, // NPC性情表现（口癖/语气/情绪基调/小动作/互动模式）
        val roleTags: String? = null      // NPC角色标签（逗号分隔，如"呆萌,吃货,高冷"）
    )

    /** NPC 对账决策：CREATE/UPDATE/SKIP + 对应数据 */
    data class NpcReconciliationDecision(
        val action: String,            // "CREATE" / "UPDATE" / "SKIP"
        val npcData: NpcReconciliationData? = null
    )

    // ==================== 异步提取结果 ====================

    /**
     * 合并提取结果：摘要 + 叙事分支方向 + 交互 NPC + 伏笔 + 角色即时状态快照 + NPC 交互记忆。
     * 单次 LLM 调用替代独立 [summarizeReply]。
     */
    data class AsyncNarrativeResult(
        val summary: String,
        val interactedNpcs: List<InteractedNpc> = emptyList(),  // 本轮与用户有实质交互的 NPC
        val foreshadowing: String = "",  // 当前活跃伏笔列表（全量），纯文本每行一条，空字符串表示无伏笔
        val foreshadowingItems: List<ForeshadowingItem> = emptyList(),  // 结构化伏笔列表（新增，向后兼容）
        val characterSnapshot: String = "",  // 所有角色即时状态快照（纯文本），空字符串表示未提取到
        val roleMemories: List<ExtractedRoleMemory> = emptyList(),  // 本轮各 NPC 交互记忆
        val keyMoments: List<KeyMoment> = emptyList(),  // 本轮关键语义片段（RAG多向量索引）
        val chapterPreview: String = "",  // 剧情弧线方向 plot_direction（200-400字），AI对接下来剧情方向的中期规划
        val plotPreviewState: String = "",  // 剧情指导状态（四步法JSON，含chapterTitle/userPreference/selfCheck），仅服务于下一轮故事正文
        val playerPlan: String = "",  // 主角行动计划（1主线+≤2次线目标 JSON），主角自主行动纲领，约束导演与主LLM
        val nodeIntents: List<String> = emptyList(),  // 弧线推进里程碑未实现意图（computeCarriedIntents 过滤复盘C标记已兑现后），下一轮导演仅注入此处
        val conditionalTasks: List<ConditionalTaskData> = emptyList(),  // 条件型任务（新增，写入 room_role_task）
        val actorSchemes: List<ActorScheme> = emptyList(),  // 角色/势力独立谋划（世界独立运转推进态，D 提取，mergeActorSchemes 门禁后持久化）
        val memoryExtractionSucceeded: Boolean = true  // 调用C（伏笔/NPC记忆/关键片段）是否成功，用于防护伏笔误清空
    )

    /** [extractMemorySummary] 与导演三路（A 弧线方向 / B 指导 / C 复盘）的合并返回结果 */
    internal data class SummaryBranchesResult(
        val summary: String,
        val chapterPreview: String = "",    // 剧情弧线方向（中期规划）
        val plotPreviewState: String = "",  // 剧情指导状态（四步法JSON，含chapterTitle/userPreference/selfCheck）
        val playerPlan: String = "",        // 主角行动计划（1主线+≤2次线目标 JSON）
        val conditionalTasks: List<ConditionalTaskData> = emptyList(),  // 条件型任务
        val chapterTitle: String = "",      // 本轮弧线目标高潮名称（≤15字）
        val userPreference: String = "",    // 用户核心欲望锚点（≤30字）
        val firstNode: String = ""          // 弧线首节点（一句话）：弧线首节点=主角计划next_step落地场景，供复盘调用对齐 next_step
    )

    /** 从叙事中提取的条件型任务，写入 room_role_task 表 */
    data class ConditionalTaskData(
        val taskName: String,              // ≤15字
        val taskType: String = "约定",     // 约定/目标/委托
        val taskDesc: String = "",         // ≤60字
        val publisherNpc: String = "",     // 发布者 NPC 名，无则"自己"
        val taskStatus: String = "ACTIVE", // ACTIVE(显式承诺,主LLM可见) / DORMANT(条件触发,主LLM不可见)
        val triggerType: String = "MANUAL", // POWER_LEVEL/ITEM_ACQUIRE/LOCATION_REACH/IDENTITY/MANUAL
        val triggerCondition: String = "",  // JSON 条件，MANUAL 时为空
        val parentTaskId: String = "",      // 依赖的父任务 task_id（用于 NPC 双向约定）
        val dormantUntilCondition: Int = 0  // 0=条件满足直接激活, 1=需用户主动触发
    )

    /** [extractCharacterSnapshot] 返回结果 */
    private data class CharacterSnapshotResult(
        val characterSnapshot: String
    )

    /** [extractDirectorReview] 返回结果：叙事自检 + 主角行动计划更新 + 弧线推进里程碑兑现标记 */
    internal data class DirectorReviewResult(
        val selfCheckJson: JSONObject? = null,  // 内部状态层 self_check（camelCase），null=无自检（全空且符合预期时丢弃）
        val playerPlan: String = "",             // 主角行动计划 JSON（原始序列化，形状归一化由 mergePlayerPlan 负责）
        val consumedIntentIndexes: List<Int> = emptyList()  // 本轮正文已明确兑现的弧线推进里程碑序号（realized_intents，0-based），供 computeCarriedIntents 过滤
    )

    /** [extractDirectorOutline]（A：章节名+弧线方向）返回结果 */
    internal data class DirectorOutlineResult(
        val chapterTitle: String = "",      // 本轮弧线目标高潮名称（≤15字，跨轮弧目的地）
        val userPreference: String = "",    // 用户核心欲望锚点（≤30字）
        val chapterPreview: String = "",    // 剧情弧线方向 plot_direction（200-400字），替代旧逐章细纲 plot_outline
        val firstNode: String = "",         // 弧线首节点（一句话）：供 B 指导场景锁定 / C 对齐 next_step
        val nodeIntents: List<String> = emptyList(),  // 弧线推进里程碑（≤20字/条，第 i 项=第 i 轮要推进到的状态），下一轮承接索引
        val plotBrainstorm: List<BrainstormCatalyst> = emptyList(),  // 剧情脑洞池（plot_brainstorm）：意外助力/收获/压力/阻力催化剂，供 B 每轮激活至多3条
        val mechanismFlags: List<String> = emptyList(),  // 机制开关（mechanism_flags）：本弧含的专项机制（"info_gap"=信息差套路），空=B 侧相关规则按 fail-open 照旧注入
        val sceneRoster: String = "",  // 本章舞台清单（scene_roster）：场景/登场角色/势力到场名单（名单非调度），供 B 选角默认边界；空=B 自主选角（fail-open）。仅导演层可见，主 LLM 不可见
        val arcTags: String = ""  // 弧线剧情标签（arc_tags）：A 每弧线选定的2个爽点主张标签（戏剧脊骨），随弧线产物传入 B 作章节推进正信号；空=B 照旧（fail-open）。仅导演层可见，主 LLM 不可见
    )

    /** 剧情脑洞催化剂：A 脑洞主角可能获得的意外助力/收获/压力（type: "助力"|"收获"|"压力"） */
    internal data class BrainstormCatalyst(
        val catalyst: String,  // 一句话 ≤30 字："谁/什么×如何影响主角"
        val type: String = "助力"  // "助力"（解围/加速/主动或被动助力）| "收获"（情绪价值/实力/资源/职位/收徒/势力等落地成果）| "压力"（受阻/代价/被迫应变）
    )

    /** [extractDirectorPreview]（B：剧情指导）返回结果 */
    internal data class DirectorPreviewResult(
        val plotPreviewState: String = ""   // 内部状态层 plot_preview（camelCase：step/duration/chapterName/chapterGoal/eventAnalysis/highlightMoment/protagonistAction/chapterHarvest/worldBrief/角色动机数组/sceneBarrier/plotAssist/plotStruggle/infoGap/unexpectedReversal/satisfyingType/conflictFollowUp/伏笔建议/脑洞/assistSeed（助力苗头，2026-09-13）；tensionRhythm 已于 2026-09-12 删除）
    )

    /**
     * 回复前置导演链产物三元组（2026-09-10 导演链触发点迁移：A+B 从后台链移到用户触发时同步执行）。
     *
     * @param injectedPreviewState 注入主LLM用：merge 后（带A锚点+跨轮计数器，与落库语义一致）
     *        且已剥伏笔下发字段（[stripForeshadowingDirectives]）——主LLM不可见伏笔安排。
     * @param rawPreview B 产物原文（**未 strip、未 merge**）：后台链 [mergeDirectorResults] 以此为
     *        B 基底跑第二次 merge 并落库——落库产物必须保留伏笔下发字段，否则下一轮
     *        [buildDirectorForeshadowingDirective]（C 的登记授权源）系统性断链。
     * @param outline 导演A产物：后台链复用（chapterPreview/chapterTitle 落库、C 的 nodeIntents/
     *        firstNode 意图对账输入）。
     */
    internal data class PreTurnDirectorOutcome(
        val injectedPreviewState: String,
        val rawPreview: String,
        val outline: DirectorOutlineResult
    )

    /**
     * 重回复用锚点（2026-09-11）：重回轮跳过了 Phase 4r，用被删 AI 记录里的指导代替前置链产物。
     *
     * 与 [PreTurnDirectorOutcome] 互斥：后者的 preview 是 B 原文（待后台链二次 merge），
     * 前者已是 merge 后的完整状态（须整体覆盖，见 [resolveReusedPlotPreviewState]）。
     *
     * @param mergedPreviewState 被删记录的 plot_preview_state（已含 A 锚点/跨轮计数器/伏笔下发字段）
     * @param outline 从被删记录各列合成的 A 可复用子集（[buildReusedOutlineFromAnchor]）
     */
    internal data class PreTurnReusedAnchor(
        val mergedPreviewState: String,
        val outline: DirectorOutlineResult
    )

    /** [extractActorSchemes]（D：角色/势力独立谋划提取）返回结果 */
    internal data class ActorSchemesResult(
        val schemes: List<ActorScheme> = emptyList()  // 本轮各角色/势力独立谋划（连续性契约已由提示词自检把关，代码 mergeActorSchemes 再做门禁）
    )

    /** [extractDungeonBrief]（完整副本设计，async14 一次生成一个副本）返回结果 */
    data class DungeonDesignResult(
        val title: String = "",               // 副本名（≤12字）
        val finalGoal: String = "",           // 最终目标：获得感锚定（获得什么，≤40字）
        val completionCriteria: String = "",  // 完成条件：可判定具象事件（≤60字）
        val powerGuarantee: String = "",      // 实力保底对账（主角+助力 vs 反派，≤80字）
        val entryHook: String = "",           // 引子（与最近剧情衔接的进场钩子，≤80字）
        val stages: List<String> = emptyList(), // 阶段列表（"阶段名:子目标"，3-5个，伏笔子副本锚点）
        val roundBudget: Int = 20,            // 轮数预算（12-30）
        val brief: String = "",               // 1500-2000字条目式总纲（导演 A/B 注入用，主 LLM 不可见）
        val regionAction: String = "stay"     // 地区推进判定：stay=本副本仍服务当前地区核心事件；advance=当前地区核心事件已达成，本副本为下一地区开局副本（调用方据此推进大纲地区指针）
    )

    /** [extractWorldOutlineBrief]（全书大纲设计，async15 一次生成整局世界书）返回结果 */
    data class WorldOutlineDesignResult(
        val title: String = "",               // 全书主线名（≤12字）
        val globalEndpoint: String = "",      // 全局终点：主角最终达成的境界/事件（≤40字）
        val protagonistAnchor: String = "",   // 主角锚：卷入方式+底牌挂钩（≤80字）
        val mainLines: List<String> = emptyList(),   // 跨区主线（"主线名:起点→中继→兑现"，≤3条）
        val regions: List<OutlineRegion> = emptyList() // 地区链（含势力网，复用实体层 OutlineRegion/OutlineFaction）
    )

    /** [extendWorldOutlineBrief]（全书大纲滚动延伸，async15 同路续写模式）返回结果 */
    data class WorldOutlineExtensionResult(
        val regions: List<OutlineRegion> = emptyList(), // 新增地区链（append-only，首地区须接末段出口）
        val mainLines: List<String> = emptyList()       // 完整主线清单（旧+新；调用方与既有主线合并去重，总量≤3）
    )

    /**
     * 单条角色/势力独立谋划（世界独立运转的**推进态**）。
     *
     * 与 `room_map_role_info.secret_plan`（每 NPC 静态"秘密/计划/战略布局"，动机种子）的关系：
     * 本类是**在其上的跨轮推进态**——current_step/next_move/timeline 每轮前移，actor/goal 跨轮稳定。
     * 持久化层 [ActorSchemeEntity] 对应本类字段。
     */
    data class ActorScheme(
        val actor: String,                    // 角色/势力名（跨轮稳定标识）
        val goal: String,                     // 独立目标 ≤40字
        val motive: String = "",              // 动机来源 ≤40字（对照 secret_plan/既有暗线，防凭空）
        val currentStep: String = "",         // 当前进展到哪步 ≤60字
        val nextMove: String = "",            // 下一步行动 ≤60字
        val conflictWithPlayer: String = "",  // 与主角计划的冲突点 ≤40字，无则空
        val timeline: String = "",            // 引爆时间线 ≤40字（如"2轮后""已启动"）
        val status: String = "ACTIVE"         // ACTIVE | RESOLVED | DROPPED
    )

    /** [extractMemoryIndex] 返回结果 */
    private data class MemoryIndexResult(
        val interactedNpcs: List<InteractedNpc>,
        val foreshadowing: String,
        val foreshadowingItems: List<ForeshadowingItem> = emptyList(),
        val roleMemories: List<ExtractedRoleMemory>,
        val keyMoments: List<KeyMoment>
    )

    /** 结构化伏笔条目，由 extractMemoryIndex 调用 C 产出 */
    data class ForeshadowingItem(
        val content: String,                    // 伏笔描述（≤40字）
        val type: String = "",                  // C-SECRET|W-MYSTERY|R-TENSION|I-CLUE|E-THREAT|P-GROWTH|M-CLIMAX|A-ALLY|A-BOON
        val relatedEntities: String = "",       // 关联实体名（逗号分隔）
        val escalatedFromHint: String = "",     // 从哪个伏笔升级而来（content 模糊匹配）
        val urgency: Int = 3,                   // LLM 评估的紧迫度 0-10
        val fullCopy: String = ""               // 完整设定副本（300-500字，新增伏笔必填）：勾子背后的真实内情/具体设计
    )

    /** 从叙事中提取的单条 NPC 交互记忆 */
    data class ExtractedRoleMemory(
        val roleName: String,        // NPC 名称
        val memory: String           // ~150字交互记忆
    )

    /**
     * 关键语义片段（RAG 多粒度索引单元）。
     * 从每轮叙事中提取 3-5 个自包含的独立信息单元，每个单元携带实体标签、关键词和向量嵌入，
     * 用于替代"一轮一向量"的粗粒度检索。
     */
    data class KeyMoment(
        val type: String,            // npc_interaction | event | location_change | item_change | revelation
        val text: String,            // 自包含描述文本（100-200字）
        val npcs: String = "",       // 涉及角色名（逗号分隔）
        val location: String = "",   // 发生地点
        val items: String = "",      // 涉及物品名（逗号分隔）
        val keywords: String = "",   // 核心概念标签 3-5 个（逗号分隔）
        val entityEvents: List<EntityEvent> = emptyList()  // 实体事件列表（与 RAG 并行写入 entity_event_memory）
    )

    /**
     * 单个实体事件，描述一个 NPC/物品/地点/玩家在某个 KeyMoment 中经历的具体事件。
     * 从 KeyMoment 中按实体拆分，每个 entityEvent 只描述一个实体的视角。
     */
    data class EntityEvent(
        val entity: String,          // 实体名称
        val entityType: String,      // npc | item | location | player
        val summary: String,         // 事件摘要（≤30字，第三人称客观描述）
        val type: String             // 事件类型标签（攻击|受伤|境界突破|获知信息|透露信息|获得物品|...）
    )

    /**
     * 合并异步提取：摘要 + 剧情方向。
     *
     * 替代独立的 [summarizeReply] 和 [generateNarrativeBranches]，
     * 单次 LLM 调用同时完成叙事概括和方向规划，减少网络往返。
     *
     * @param userMessage 本轮用户输入
     * @param aiReply 本轮 AI 回复正文（已清洗）
     * @param sceneDescription 当前场景描述
     * @param sceneMemory 合并后的场景记忆
     * @param userStateSummary 用户状态摘要
     * @param sceneNpcSummary 场景 NPC 摘要
     * @param userInfo 用户信息
     * @return [AsyncNarrativeResult] 包含摘要和分支文本
     */
    internal suspend fun extractNarrativeInfo(
        userMessage: String,
        aiReply: String,
        sceneDescription: String,
        sceneMemory: String?,
        userStateSummary: String,
        sceneNpcSummary: String,
        userInfo: UserInfoEntity,
        currentForeshadowing: String? = null,
        currentSnapshot: String? = null,
        previousChapterPreview: String? = null,
        previousPlotPreviewState: String? = null,
        previousPreviewFallback: String? = null,
        previousPlayerPlan: String? = null,
        tagList: String? = null,
        specialContentSupplement: String? = null,
        userMainSettings: String? = null,
        userDescription: String? = null,
        roomPowerDesc: String? = null,
        recentDialogueSummaries: String? = null,
        foreshadowingForDirector: String? = null,
        taskLinesSummary: String? = null,
        mapDesc: String? = null,
        previousActorSchemes: String? = null,
        previousNodeIntents: List<String>? = null,
        dungeonSection: String? = null,
        goldenFingerSection: String? = null,
        worldOutlineSection: String? = null,
        // 导演链前置迁移（2026-09-10）：false=跳过导演A/B两路LLM与A中间态/B交付两回调，
        // 复用回复前置链产物（preTurnOutline/preTurnPreview）跑 merge+C 意图对账——
        // 调用方约定 includeDirector=false 时 preTurnOutline 必非空（FULL_REUSE 回落由调用方
        // 传 null+true 走既有后台A/B路径）。默认 true=现状后台A/B。
        includeDirector: Boolean = true,
        preTurnOutline: DirectorOutlineResult? = null,
        preTurnPreview: String? = null,
        // 重回复用（2026-09-11）：非空即跳过 A/B 两路与两个回调（锚点已是 merge 后的完整状态，
        // 无需再产出），并在下方以整体覆盖方式采用（禁止二次 merge，见 resolveReusedPlotPreviewState）
        preTurnReuse: PreTurnReusedAnchor? = null,
        onDirectorOutlineReady: suspend (DirectorOutlineResult) -> Unit = {},
        // B（extractDirectorPreview）完成即回调（参数=plotPreviewState 是否非空，即 B 是否真实产出）：
        // 调用方据此维护硬门禁状态——主LLM必须拿到B内容才执行（见 AdventureAgentService.directorBStatus）
        onDirectorPreviewReady: suspend (bDelivered: Boolean) -> Unit = {}
    ): AsyncNarrativeResult {
        val emptyResult = AsyncNarrativeResult(
            summary = "",
            interactedNpcs = emptyList(), foreshadowing = "",
            characterSnapshot = "", roleMemories = emptyList(),
            keyMoments = emptyList(), chapterPreview = "",
            plotPreviewState = "",
            memoryExtractionSucceeded = false
        )

        val memoryText = sceneMemory?.takeIf { it.isNotBlank() } ?: "暂无"
        // 计算活跃伏笔数量（用于密度控制提示）
        val activeForeshadowingCount = currentForeshadowing
            ?.lines()?.count { it.trimStart().startsWith("- ") } ?: 0
        val foreshadowingText = buildString {
            append("活跃伏笔数: $activeForeshadowingCount (密度上限：长线伏笔≤2条、普通伏笔≤3条、名场面伏笔≤1条、助力盟约(A-ALLY)≤1条；某类达上限则该类本轮禁止新增；正常每2-3轮新增1条)\n")
            append(currentForeshadowing?.takeIf { it.isNotBlank() } ?: "暂无")
        }

        // 旧快照文本（直接使用 DB 中的纯文本，无需格式化）
        val oldSnapshotSection = buildString {
            if (!currentSnapshot.isNullOrBlank()) {
                append("## 上一轮角色快照（状态基线）\n")
                append(currentSnapshot)
                append("\n\n")
                append("注意：以上是截至上一轮叙事结束时的所有角色状态。请根据本轮叙事中明确发生的变化，更新对应角色的状态。未提及变化的角色和维度保留原样。")
            } else {
                append("## 上一轮角色快照\n暂无（首轮对话，无历史快照）")
            }
        }

        // 四路并行 LLM 调用：各子方法内部捕获非致命异常返回空结果，互不牵连
        return coroutineScope {
            // 调用 A1: 记忆类——summary + 条件型任务（max_tokens=1200，小输入）
            val memorySummaryDeferred = async {
                try {
                    extractMemorySummary(userMessage, aiReply, memoryText, userStateSummary, taskLinesSummary, userId = userInfo.userId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractMemorySummary 异常: ${e.message}")
                    SummaryBranchesResult("")
                }
            }

            // 重回复用锚点：非空则 A/B 两路与两个回调全部跳过（一次重回省 2 跳 LLM）。
            // 用中间量而非直接改 includeDirector，让「调用方意图」与「本轮实际是否跑 A/B」可分辨。
            val reuseAnchorPreview = preTurnReuse?.mergedPreviewState?.takeIf { it.isNotBlank() }
            val includeDirectorNow = includeDirector && reuseAnchorPreview == null

            // 调用 A2: 导演类 A——章节名 + 剧情弧线方向 + 特殊指导 + 弧线首节点（max_tokens=2400，完整全局上下文；
            // 剧情指导 B / 复盘自检+计划 C 拆分后并行，见下方 await A 之后的 B‖C）。
            // 导演链前置迁移（2026-09-10）：关模式 includeDirector=false 跳过本路，复用回复前置链产物
            val directorDeferred = if (includeDirectorNow) async {
                try {
                    extractDirectorOutline(
                        userMessage, aiReply, memoryText,
                        sceneNpcSummary, userStateSummary,
                        sceneDescription,
                        previousChapterPreview,
                        previousPlotPreviewState,
                        previousPreviewFallback,
                        previousPlayerPlan,
                        tagList,
                        specialContentSupplement,
                        userMainSettings,
                        userDescription,
                        roomPowerDesc,
                        recentDialogueSummaries,
                        foreshadowingForDirector,
                        taskLinesSummary,
                        mapDesc,
                        previousActorSchemes,
                        previousNodeIntents,
                        dungeonSection = dungeonSection,
                        goldenFingerSection = goldenFingerSection,
                        worldOutlineSection = worldOutlineSection,
                        userId = userInfo.userId
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractDirectorOutline 异常: ${e.message}")
                    DirectorOutlineResult()
                }
            } else null

            // 调用 B: 所有角色即时状态快照（max_tokens=512）
            val snapshotDeferred = async {
                try {
                    extractCharacterSnapshot(userMessage, aiReply, oldSnapshotSection, userInfo.userName, userId = userInfo.userId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractCharacterSnapshot 异常: ${e.message}")
                    CharacterSnapshotResult("")
                }
            }

            // 调用 C: 交互NPC + 伏笔 + NPC记忆 + 关键语义片段（max_tokens=1024）
            // 导演伏笔建议（上一轮导演下发、本轮正文据此执行）作为登记授权源传入 C：
            // C 只登记导演安排埋设/用户深究/压力源/名场面的新伏笔，正文自行出现的神秘细节不升格。
            val directorForeshadowingDirective = buildDirectorForeshadowingDirective(previousPlotPreviewState)
            val memoryDeferred = async {
                try {
                    extractMemoryIndex(
                        userMessage, aiReply, memoryText,
                        sceneNpcSummary, userStateSummary, foreshadowingText,
                        directorForeshadowingDirective = directorForeshadowingDirective,
                        userId = userInfo.userId
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractMemoryIndex 异常: ${e.message}")
                    MemoryIndexResult(emptyList(), "", emptyList(), emptyList(), emptyList())
                }
            }

            // 调用 D: 角色/势力独立谋划提取（世界独立运转推进态，max_tokens≈1200）。
            // 不依赖 A 的弧线首节点 → 与其余三路并行，零关键路径延迟。
            val actorSchemesDeferred = async {
                try {
                    extractActorSchemes(
                        userMessage, aiReply, memoryText,
                        sceneNpcSummary,
                        previousActorSchemes, mapDesc,
                        foreshadowingForDirector,
                        userId = userInfo.userId
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractActorSchemes 异常: ${e.message}")
                    ActorSchemesResult()
                }
            }

            // 导演规划（6.5 导演轮）先 await：复盘调用依赖其弧线首节点对齐 next_step；
            // 关模式直接复用回复前置链 A 产物（C 的 nodeIntents/firstNode 意图对账不断链）
            // 重回复用：A 未跑，用锚点记录的细纲两列合成的子集代替（C 的 nodeIntents/firstNode 意图对账不断链）
            val directorResult = directorDeferred?.await()
                ?: (preTurnOutline ?: preTurnReuse?.outline ?: DirectorOutlineResult())

            // A 完成即回调（B 尚未启动）：调用方借此把 A-only 中间态先落库，
            // 消除「用户在 B 完成前点继续 → 主LLM读到空 plotPreviewState 走兜底模板裸奔」的竞态窗口
            //（实测 B 思考模型单轮 73s，窗口内正文完全脱离导演弧线）。B 完成后最终落库仍全量覆盖。
            // 关模式跳过（A 在回复前已产出，无竞态窗口；产物随后台 merge 落库）
            if (includeDirectorNow) {
                try {
                    onDirectorOutlineReady(directorResult)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "onDirectorOutlineReady 中间态落库异常: ${e.message}")
                }
            }

            // B（剧情指导）与 C（复盘自检+计划）并行，均依赖 A 的弧线首节点；与其余三路 await 并行吸收延迟。
            // 导演 A 是四路中最慢的调用，B/C 通常加在临界路径上——这是拆分的固有成本（已接受）。
            // 关模式跳过 B 路，复用回复前置链 B 产物（见 await 处）
            val directorPreviewDeferred = if (includeDirectorNow) async {
                try {
                    extractDirectorPreview(
                        userMessage, aiReply, memoryText,
                        sceneNpcSummary, userStateSummary, sceneDescription,
                        previousPlotPreviewState, tagList, specialContentSupplement,
                        userMainSettings, userDescription, roomPowerDesc,
                        recentDialogueSummaries, foreshadowingForDirector, taskLinesSummary,
                        mapDesc = mapDesc,
                        previousActorSchemes = previousActorSchemes,
                        dungeonSection = dungeonSection,
                        goldenFingerSection = goldenFingerSection,
                        firstNode = directorResult.firstNode,
                        chapterTitle = directorResult.chapterTitle,
                        userPreference = directorResult.userPreference,
                        plotDirection = directorResult.chapterPreview,
                        brainstormPool = directorResult.plotBrainstorm,
                        mechanismFlags = directorResult.mechanismFlags,
                        sceneRoster = directorResult.sceneRoster,
                        arcTags = directorResult.arcTags,
                        previousPlayerPlan = previousPlayerPlan,
                        previousPreviewFallback = previousPreviewFallback,
                        userId = userInfo.userId
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractDirectorPreview 异常: ${e.message}")
                    DirectorPreviewResult()
                }
            } else null
            val directorReviewDeferred = async {
                try {
                    extractDirectorReview(
                        userMessage, aiReply,
                        previousPlotPreviewState, previousPlayerPlan,
                        directorResult.nodeIntents,
                        firstNode = directorResult.firstNode,
                        userId = userInfo.userId
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "extractDirectorReview 异常: ${e.message}")
                    DirectorReviewResult()
                }
            }

            // B 先行 await 并回调「是否真实产出」：await 顺序与结果无关（总时长=最慢分支），
            // 先等 B 只为让状态尽早落定，供下一轮主 LLM Phase 0.5 硬门禁消费。
            // 关模式直接复用回复前置链 B 产物原文（含伏笔下发字段，C 登记授权源依赖）
            val directorPreviewResult = directorPreviewDeferred?.await()
                ?: DirectorPreviewResult(plotPreviewState = preTurnPreview.orEmpty())
            if (includeDirectorNow) {
                try {
                    onDirectorPreviewReady(directorPreviewResult.plotPreviewState.isNotBlank())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "onDirectorPreviewReady 回调异常: ${e.message}")
                }
            }

            val memorySummaryResult = memorySummaryDeferred.await()
            val snapshotResult = snapshotDeferred.await()
            val memoryResult = memoryDeferred.await()
            val actorSchemesResult = actorSchemesDeferred.await()
            val directorReviewResult = directorReviewDeferred.await()

            // 合并：plotPreviewState = B 基底 + A 章节名/偏好 + C 自检；playerPlan = C → 上一轮计划
            // previousPlotPreviewState 用于 B 空白时兜底 step/duration（保住章节名/自检跨轮锚点，见 mergeDirectorResults）
            val mergedDirector = mergeDirectorResults(
                directorResult, directorPreviewResult, directorReviewResult,
                previousPlayerPlan, previousPlotPreviewState
            )

            // 合并记忆路(summary/条件任务) + 导演路(弧线方向/指导/自检/偏好/章节名/主角行动计划) 结果
            // 重回复用时 plotPreviewState 以锚点整体覆盖；playerPlan 仍取 C 产物、chapterTitle 取合成
            // outline，全部自动保留
            val summaryResult = resolveReusedPlotPreviewState(
                merged = SummaryBranchesResult(
                    summary = memorySummaryResult.summary,
                    chapterPreview = mergedDirector.chapterPreview,
                    plotPreviewState = mergedDirector.plotPreviewState,
                    playerPlan = mergedDirector.playerPlan,
                    conditionalTasks = memorySummaryResult.conditionalTasks,
                    chapterTitle = mergedDirector.chapterTitle,
                    userPreference = mergedDirector.userPreference,
                    firstNode = mergedDirector.firstNode
                ),
                reusedAnchorPreview = reuseAnchorPreview
            )

            // 弧线推进里程碑过滤：C 标记已兑现的意图移除，下一轮只传未实现意图（防死而复生 + 清单自然收缩）
            val carriedIntents = computeCarriedIntents(
                directorResult.nodeIntents,
                directorReviewResult.consumedIntentIndexes
            )
            AppLogger.d(TAG, "[导演意图] 过滤后未实现意图: ${carriedIntents.size}/${directorResult.nodeIntents.size} (realized=${directorReviewResult.consumedIntentIndexes})")

            // 调用 C 成功标志：至少 interactedNpcs 或 keyMoments 非空，或有伏笔文本
            val memorySucceeded = memoryResult.interactedNpcs.isNotEmpty() ||
                    memoryResult.keyMoments.isNotEmpty() ||
                    memoryResult.foreshadowing.isNotBlank() ||
                    memoryResult.roleMemories.isNotEmpty()

            AsyncNarrativeResult(
                summary = summaryResult.summary,
                chapterPreview = summaryResult.chapterPreview,
                plotPreviewState = summaryResult.plotPreviewState,
                playerPlan = summaryResult.playerPlan,
                nodeIntents = carriedIntents,
                conditionalTasks = summaryResult.conditionalTasks,
                characterSnapshot = snapshotResult.characterSnapshot,
                interactedNpcs = memoryResult.interactedNpcs,
                foreshadowing = memoryResult.foreshadowing,
                foreshadowingItems = memoryResult.foreshadowingItems,
                roleMemories = memoryResult.roleMemories,
                keyMoments = memoryResult.keyMoments,
                actorSchemes = actorSchemesResult.schemes,
                memoryExtractionSucceeded = memorySucceeded
            )
        }
    }

    /**
     * 从上一轮导演输出的 plot_preview（当前正文所依据的导演建议）中解析结构化伏笔建议，
     * 渲染为传给提取任务 C 的登记授权源文本。
     *
     * C 据此只登记导演安排埋设/兑现的伏笔，正文自行出现的未安排悬念不得升格为伏笔。
     * 导演建议缺失（首轮/导演输出为空）时返回 null，C 降级为仅登记压力源/用户深究/自发持久情感线名场面。
     *
     * @param previousPlotPreviewState 上一轮导演输出的 plot_preview JSON（内部状态层键 foreshadowingSet / foreshadowingRecycle）
     */
    internal fun buildDirectorForeshadowingDirective(previousPlotPreviewState: String?): String? {
        if (previousPlotPreviewState.isNullOrBlank()) return null
        val obj = try { JSONObject(previousPlotPreviewState) } catch (_: Exception) { return null }
        val set = obj.optJSONArray("foreshadowingSet")
        val recycle = obj.optJSONArray("foreshadowingRecycle")
        val hasSet = set != null && set.length() > 0
        val hasRecycle = recycle != null && recycle.length() > 0
        if (!hasSet && !hasRecycle) return null

        return buildString {
            append("## 导演伏笔建议（本轮正文应据此埋设/兑现，仅登记以下安排）\n")
            if (hasSet) {
                append("### 埋设建议\n")
                for (i in 0 until set!!.length()) {
                    val item = set.optJSONObject(i) ?: continue
                    val hook = item.optCleanString("hook", "").takeIf { it.isNotBlank() } ?: continue
                    val type = item.optCleanString("type", "").takeIf { it.isNotBlank() }
                    val criteria = item.optCleanString("recycle_criteria", "").takeIf { it.isNotBlank() }
                    val fullText = item.optCleanString("full_text", "").takeIf { it.isNotBlank() }
                    append("- ")
                    if (type != null) append("[$type] ")
                    append(hook)
                    if (criteria != null) append("（回收判定：$criteria）")
                    if (fullText != null) append("\n    完整设定：$fullText")
                    append("\n")
                }
            }
            if (hasRecycle) {
                append("### 兑现/推进建议\n")
                for (i in 0 until recycle!!.length()) {
                    val item = recycle.optJSONObject(i) ?: continue
                    val content = item.optCleanString("content", "").takeIf { it.isNotBlank() } ?: continue
                    val stage = item.optCleanString("stage", "").takeIf { it.isNotBlank() }
                    append("- $content")
                    if (stage != null) append("（$stage）")
                    append("\n")
                }
            }
        }.trimEnd()
    }

    /**
     * 导演 B 伏笔埋设指令——foreshadowing_set 的 full_text 写作规则。
     * 在「逐层揭晓源」之上对长线伏笔追加软性「表里落差」要求：真相与表面印象/旧认知错位，
     * 回收反转的是认知而非凭空新剧情（与 impression 旧印象/读者猜测形成反差），防平铺直叙揭晓；
     * 只要求一层落差、不设反转层数硬门禁——避免导演为凑数发明无锚定新伏笔，也不给主 LLM 增加多反转兑现负担。
     * 助力类（A-ALLY 盟约长线/A-BOON 临时机缘）：治「伏笔全为威胁」失衡——进新势力/新环境后
     * 「默认+豁免」强制埋助力线（沿用弱肉强食已验证口径），禁止拿「环境危险」当万能豁免。
     */
    internal fun buildDirectorForeshadowingSetRule(): String =
        """- **foreshadowing_set（本轮埋设，无则不填）**：本轮埋设伏笔，单轮≤1条，锚定现有素材。每条 hook（≤30字）、type（I-CLUE/C-SECRET/W-MYSTERY/R-TENSION/E-THREAT/P-GROWTH/M-CLIMAX/A-ALLY/A-BOON；**A-GOLD 金手指来历线禁止在本字段使用**——它由代码侧从「金手指设定」自动注册，本字段埋设 A-GOLD 即双注册，不合格）、recycle_criteria（≤30字）、full_text（完整设定300-500字，必填：勾子背后的既定事实与回收时如何呈现，是正文兑现/后续排期的揭晓源，正文依据它忠实兑现）。full_text 按类型写：长线(W-MYSTERY世界暗线真相全貌/C-SECRET角色完整背景/P-GROWTH成长路径)写逐层揭晓源、且须含至少一层表里落差（真相与表面印象/旧认知错位，回收反转的是认知而非凭空新剧情，与角色旧印象/读者猜测形成反差）、普通(E-THREAT/R-TENSION/I-CLUE)写任务级内情（涉及谁/做了什么/为何/牵涉对象/回收呈现）、名场面(M-CLIMAX)写情感设计（铺垫底色/关键冲突/情绪落点/留白收尾）、助力长线(A-ALLY)写盟约经营线——助力者价值支点（主角供给其欲望所需/押注主角潜力/旧承诺人情任一）+关系推进阶段一/二/三（留意记名—点拨引路—关键时刻施援，按素材增删）+各阶段兑现形式，逐层推进禁一次到底、机缘(A-BOON)写临时便利内情——窗口边界（时限/次数/入口条件任一）+便利内容+兑现形式+后置代价或钓钩。来源①~④均有具体素材，直接据此写出，禁止"有待后续揭晓"式空话。新伏笔来源受限：①压力源伏笔推进/升级 ②当前矛盾/爽点门槛承载 ③弧线首节点固有代价 ④已登场且已在伏笔/弧线方向留痕的线索 ⑤回收残响派生（本轮兑现伏笔后新暴露的未知：兑现引出的新异象/新牵涉者/真相的未解层，可据此登记后继候选）⑥助力线索（进入新势力/新环境后主角可攀附的善缘/师承/庇护，或可借用的短期窗口/一次性便利——须锚定既有素材与价值支点）——禁止凭空发明无锚定新伏笔、禁止把正文自行出现的悬念当来源。每2-3轮≤1条。埋设时机口径（默认+豁免，强制）：主角进入新势力/新环境/新阵营后前2-3轮内，默认须安排埋设1条助力长线（A-ALLY；确无可长线经营的对象时改登记1条机缘A-BOON，仍受间距约束）；豁免仅限高压逃亡/被囚禁/通缉追杀等无社交窗口的连续场景，豁免须在 conflict_follow_up 注明原因——无豁免而连续3轮零助力埋设视为不合格，禁止用「环境危险」单独充当豁免理由"""

    /**
     * 导演 B 回收期指导——当轮处于伏笔回收期时的戏剧演绎规则。
     * 在「禁止信息性揭晓」之上追加「一层认知反转」：真相与表面印象/旧认知错位，揭晓改写读者与
     * 在场角色对前事的理解（呼应埋设时的表里落差），而非只补一条新信息。
     * 助力类兑现范式与威胁类不同：盟约=关键时刻施援（非威胁爆发），机缘=窗口关闭前落袋。
     */
    internal fun buildDirectorRecycleGuidance(): String =
        """### 回收期指导（当轮处于伏笔回收期时）
指导写该阶段回收戏的戏剧脊骨（谁/什么张力/什么碰撞/什么悬念），正文据此细腻演绎，禁止信息性揭晓（"原来X就是Y"式一笔带过）；**回收呈现须含一层认知反转**——真相与表面印象/旧认知错位，揭晓改写读者与在场角色对前事的理解（呼应埋设时的表里落差），而非只补一条新信息；体现压力"正在逼近"（时限缩短/威胁逼近/代价累积）而非静止；休整期（step=1）/低等级（Lv1-3）时压力降级背景节拍；单轮至多一个主要回收节点；兑现若暴露新的未知（新异象/新牵涉者/未解层），可在 foreshadowing_set 按来源⑤登记残响派生（无则不填，仍受密度约束）；盟约类（A-ALLY）兑现=主角困境或收获节点的关键时刻施援——助力者按埋设时写明的价值支点出手（供给其所需/押注回报/旧承诺人情），stage 按关系推进阶段逐层前进（留意记名—点拨引路—关键时刻施援），禁止无支点天降救兵；机缘类（A-BOON）兑现=窗口关闭前一次性便利落袋，须附后置代价或钓钩，窗口已关闭则不再安排兑现"""

    // ==================== 三路异步提取子方法 ====================

    /**
     * 调用 A1：记忆类提取——summary + 条件型任务（max_tokens=1200）
     *
     * 与导演类(弧线方向/指导/自检)拆分为独立调用：记忆路仅需本轮对话 + 故事进展记忆，
     * 输入大幅缩小（不背世界设定/力量体系/主线）；与导演路并行执行，失败互不牵连。
     */
    private suspend fun extractMemorySummary(
        userMessage: String,
        aiReply: String,
        memoryText: String,
        userStateSummary: String,
        taskLinesSummary: String? = null,
        userId: String
    ): SummaryBranchesResult {
        val systemPrompt = buildString {
            append(ASYNC_EXTRACTION_COMMON_PREFIX)
            append("""从本轮对话完成以下任务：

## 摘要（summary）
500-700字白话摘要，保留角色名、台词和剧情细节。

## 条件型任务（conditional_tasks）
提取用户承诺/NPC委托/条件型目标。DORMANT任务条件满足前主AI不可见，ACTIVE直接可见。

提取：用户主动承诺→ACTIVE；NPC委托→ACTIVE；条件性目标("到X就Y")→DORMANT；双向约定用parent_task_id串联。
不提取：战斗指令/随口闲聊/已完成动作。

提取前先判定（对照上方「当前任务线」清单）：
- **主线相关优先**：与主线目标直接相关的承诺/委托/条件目标必须提取；与主线无关的琐碎请求（跑腿/一次性小忙/随口应承/临时小目标）**不建独立任务**，并入记忆摘要即可
- **支线数量上限**：新增后活跃支线（约定/委托/目标，ACTIVE）总数**不得超过3条**；超出时合并同类或降为DORMANT待命，避免支线膨胀淹没主线
- 主线任务由系统单独维护，不要在 conditional_tasks 中重复创建"主线"类型任务

字段：task_name≤15字(含NPC名)；task_type:约定/目标/委托；task_desc≤60字；publisher_npc(自定填"自己")；
task_status:ACTIVE/DORMANT；trigger_type:MANUAL/POWER_LEVEL/ITEM_ACQUIRE/LOCATION_REACH/IDENTITY；
trigger_condition:JSON条件(MANUAL留空)；parent_task_id(双向约定关联)；dormant_until_condition:0=条件满激活,1=需主动触发

{"summary":"500-700字","conditional_tasks":[{"task_name":"","task_type":"约定","task_desc":"","publisher_npc":"","task_status":"ACTIVE","trigger_type":"MANUAL","trigger_condition":"","parent_task_id":"","dormant_until_condition":0}]}""")
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请生成总结和条件型任务：\n\n" +
                            "## 故事进展记忆（已发生事件）\n$memoryText\n\n" +
                            "## 主角状态\n$userStateSummary\n\n" +
                            "## 当前任务线\n${taskLinesSummary?.takeIf { it.isNotBlank() } ?: "暂无"}\n\n" +
                            "## 本轮用户发言\n${userMessage.take(200)}\n\n" +
                            "## 本轮 AI 回复\n${aiReply.take(4000)}")
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            // 500-700字概要 + JSON 外壳/conditional_tasks 的输出预算：1200 会把 summary 挤爆句中截断
            // （2026-09-05 实测概要断在「前往演武场，场中已」，下一章只能脑补倒推）
            put("max_tokens", 2600)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.MEMORY_SUMMARY, userId = userId, temperature = 0.5)
            parseMemorySummaryResponse(responseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "extractMemorySummary API 失败: ${e.message}")
            SummaryBranchesResult("")
        }
    }

    /** 解析 [extractMemorySummary] 的 LLM JSON 响应 */
    private fun parseMemorySummaryResponse(response: JSONObject): SummaryBranchesResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    val summary = json.optCleanString("summary", "")
                    // 解析条件型任务
                    val conditionalTasks = mutableListOf<ConditionalTaskData>()
                    val tasksArray = json.optJSONArray("conditional_tasks")
                    if (tasksArray != null) {
                        for (i in 0 until tasksArray.length()) {
                            val t = tasksArray.getJSONObject(i)
                            val taskName = t.optCleanString("task_name", "").trim()
                            if (taskName.isNotBlank()) {
                                conditionalTasks.add(ConditionalTaskData(
                                    taskName = taskName,
                                    taskType = t.optCleanString("task_type", "约定").ifBlank { "约定" },
                                    taskDesc = t.optCleanString("task_desc", "").trim(),
                                    publisherNpc = t.optCleanString("publisher_npc", "").trim().ifBlank { "自己" },
                                    taskStatus = t.optCleanString("task_status", "ACTIVE").ifBlank { "ACTIVE" },
                                    triggerType = t.optCleanString("trigger_type", "MANUAL").ifBlank { "MANUAL" },
                                    triggerCondition = t.optCleanString("trigger_condition", "").trim(),
                                    parentTaskId = t.optCleanString("parent_task_id", "").trim(),
                                    dormantUntilCondition = t.optInt("dormant_until_condition", 0)
                                ))
                            }
                        }
                    }
                    return SummaryBranchesResult(summary = summary, conditionalTasks = conditionalTasks)
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析记忆类响应失败: ${e.message}")
        }
        return SummaryBranchesResult("")
    }

    // ==================== 导演轮共享构建器（A/B/C 复用，字节一致以利 prompt 缓存） ====================

    /** 导演轮共享基础规则：通用前缀 + P0 硬约束总纲（A/B 复用，置于 system 最前作首因锚点） */
    internal fun buildDirectorBaseRules(): String = ASYNC_DIRECTOR_COMMON_PREFIX + ASYNC_DIRECTOR_P0_TENET

    /**
     * 导演轮 A/B 共享 P0 细则（核心设定边界）：主角人设锚定 / 逻辑自洽边界 / 能力生效边界 /
     * 高等级NPC合理性 / 行动优先级。
     *
     * 与 [ASYNC_DIRECTOR_P0_TENET] 总纲配套——总纲是首因锚点（压缩版），本节是唯一展开细则。
     * 这些块原在 A/B 各自维护（能力边界/高等级NPC/人设锚定逐字重复，执行边界/行动优先级双份），
     * 已上移至此共享基座：源码声明一次、A/B 各注入一次，保留「块间各放一次」的独立调用约束，
     * 消除 A↔B 提示词漂移。主角行为规则（[AgentPromptBuilder.AUTHORITATIVE_ROLE_RULES]）为
     * 服务端 propmt.py 权威版，客户端各处引用本函数、禁止各自改写。
     */
    private fun core_list(): String = buildString {
        append( """
## ★ 优先级目录（规则冲突时以此为准）
- P0规则始终强制生效
- P1设定竭力遵循
- P2在上下文紧张时可适度简化\n
        """.trimIndent())
    }

    private fun buildDirectorP0Details(): String = buildString {
//        append("""
//### 主角人设锚定 [P0]
//- 主角所有选择、行动、反应、动机，必须从既定身份、立场、道德观、行事风格出发。压力越大、利益越攸关，越要体现人设底色，禁止漂移成平均化老好人。
//- 人设冲突即不合格：杀伐果决→禁无原则退让；谨慎多疑→禁轻信冒进；温厚儒雅→禁突然冷酷。
//- NPC言行以自身设定为准，不得为迁就主角改变立场与动机。
//
//""".trimIndent())
        append(com.ai.stargglechat.data.util.AgentPromptBuilder.AUTHORITATIVE_ROLE_RULES)
        append("""
### 行动优先级 [P0]
紧急行动（战斗/逃命/救人/谋划）> 最大化现有资源利用 > 特殊指导 = 主线推进 > 其他
""".trimIndent() + "\n")
    }

    /**
     * 导演轮主角设定块（A/B 复用）：主角剧情设定 + 主角人设 + 特殊指导。
     *
     * 从用户消息层（原 [buildDirectorSharedContext]）迁入 system prompt：三块均为房间级
     * 稳定配置（跨轮不变），归入 system prompt 可与稳定前缀共同命中服务端缓存；同时与
     * [buildDirectorP0Details] 的硬约束并列，强化设定锚定。保持原文案与截断口径
     * （剧情设定 800 / 人设 600 / 特殊指导全量），A/B 同源、禁止各自改写。
     */
    private fun buildDirectorP0SettingsSection(
        userMainSettings: String?,
        userDescription: String?,
        specialContentSupplement: String?
    ): String {
        val main = userMainSettings?.takeIf { it.isNotBlank() }
        val personality = userDescription?.takeIf { it.isNotBlank() && it != "暂无设定" }
        val supplement = specialContentSupplement?.takeIf { it.isNotBlank() }
        if (main == null && personality == null && supplement == null) return ""
        return buildString {
            // 与前置 P0 细则块分隔；各节间以空行分隔，末尾留单个换行承接后续指令块
            append("\n\n")
            if (main != null) {
                append("## 主角剧情设定 [P0]（主角身份/立场/道德观/行事底线——弧线方向与指导中主角的一切言行必须严格符合，禁止为剧情需要改人设）\n${main.take(800)}\n\n")
            }
            if (personality != null) {
                append("## 主角人设 [P0]（主角性情与行事风格——弧线方向与指导中主角的每个言行/决策/反应必须严格符合）\n${personality.take(600)}\n\n")
            }
            if (supplement != null) {
                append("## 特殊指导 [P0]（长线核心剧情轴心之一：题材爽点与内容方向，弧线方向与指导必须以它为轴心展开，禁止偏离或淡化）\n$supplement\n")
            }
        }
    }

    /**
     * 导演轮 A/B 共享上下文（用户消息前缀）：
     * 用户发言 + 世界设定/力量体系/任务线 + 当前场景NPC + 用户状态 + 活跃伏笔（回收排期输入）+ 本轮 AI 回复。
     * A 额外含：最近6轮总结 + 故事进展记忆（中期规划的长距兜底）；
     * B（单轮战术输出）不注入两者（includeSceneMemory / includeRecentSummaries = false）——
     * 与「本轮 AI 回复 + 弧线方向全文」重叠，flash 注意力稀释。
     * 主角剧情设定/人设/特殊指导已迁入 system prompt（[buildDirectorP0SettingsSection]），
     * 不在用户消息层重复注入。
     *
     * A/B 共用稳定世界上下文（世界设定/力量体系/任务线/地图）——稳定部分跨轮可作为缓存前缀命中；
     * 叙事历史部分（用户发言/AI回复/记忆/总结）每轮变化，非缓存前缀，B 裁剪不损失缓存收益。
     * A/B 因 system prompt 不同，同轮内用户消息不做前缀缓存（跨轮缓存是主要收益）。
     */
    private fun buildDirectorSharedContext(
        userMessage: String,
        aiReply: String,
        memoryText: String,
        sceneNpcSummary: String,
        userStateSummary: String,
        sceneDescription: String,
        roomPowerDesc: String?,
        taskLinesSummary: String?,
        recentDialogueSummaries: String?,
        foreshadowingForDirector: String?,
        mapDesc: String? = null,
        previousActorSchemes: String? = null,
        includeSceneMemory: Boolean = true,
        includeRecentSummaries: Boolean = true
    ): String {
        // 用户对剧情逻辑/设定合理性表达质疑时强制注入提醒，保证高等级NPC合理性/重大变更能可靠触发
        val userComplaintNote = buildString {
            val complaintPhrases = listOf(
                "不合理", "整个剧情都不对", "逻辑不对", "逻辑有问题", "逻辑矛盾", "逻辑错误",
                "凭什么", "这合理吗", "说不通", "剧情有问题", "设定矛盾", "剧情逻辑"
            )
            if (complaintPhrases.any { userMessage.contains(it) }) {
                append("\n【警告】用户本轮对剧情逻辑/设定合理性表达了质疑，必须触发「高等级NPC×低等级用户合理性 [P0]」与「重大剧情变更判定」整改，禁止无视。")
            }
        }
        // 本轮用户发言是最高优先级输入，前置到最前享受首因效应；放宽截断（500）避免方向/质疑丢失
        val userSection = "## 本轮用户发言 [P0·最高优先级输入]\n" +
            "${userMessage.take(500)}$userComplaintNote\n\n" +
            "先读本节再规划：用户本轮的方向/质疑/新目标/明确要求优先于一切历史承接。" +
            "用户指令导致剧情偏离（与特殊指导/主线/上轮弧线方向/世界谋划方向冲突）时，强制锚定用户指令——弧线首节点直接落地该指令的兑现或推进，其余输入无条件降权；仅当用户发言无明确方向时，才按下文历史上下文承接推进；冲突时一律以用户发言为准。\n\n"

        val globalContext = buildString {
            if (sceneDescription.isNotBlank()) append("## 世界设定\n${sceneDescription.take(1500)}\n\n")
            // 势力/组织地图：room_map 的组织类地图 map_desc（含 <事件> 块）凝练——
            // 供导演规划「世界独立运转」时回答"世界此刻在独立发生什么"，作为碰撞素材源
            if (!mapDesc.isNullOrBlank()) append("## 世界势力/组织地图（现存势力/组织的描述与当前事件块——规划独立谋划与碰撞时应优先引用；允许创造新地图/新势力/新角色，但须锚定已有素材并按「组织地图维护」同步维护进地图）\n${mapDesc.take(600)}\n\n")
            if (!roomPowerDesc.isNullOrBlank()) append("## 力量体系\n${roomPowerDesc.take(1000)}\n\n")
            if (!taskLinesSummary.isNullOrBlank()) append("## 任务线（主线优先）\n${taskLinesSummary.take(800)}\n\n")
            if (!recentDialogueSummaries.isNullOrBlank() && includeRecentSummaries) append("## 最近6轮对话总结\n${recentDialogueSummaries.take(4000)}\n\n")
        }

        // 本轮 AI 回复：保头（衔接上文）+ 保尾（结束状态），省略中段——避免单一 take 丢掉结尾
        val aiReplyForDirector = if (aiReply.length <= 4000) aiReply else {
            aiReply.take(1500) + "\n……（中段省略）……\n" + aiReply.takeLast(2500)
        }

        val foreshadowingSection = foreshadowingForDirector
            ?.takeIf { it.isNotBlank() }
            ?.let { "$it\n\n" } ?: ""

        // 上一轮角色/势力独立谋划（世界独立运转推进态）：A/B 均须跨轮追踪——
        // 主角不在场时世界照转，各势力的谋划按自身节律推进，主角计划与之交叉才发生碰撞（B 强制接收）。
        // 截断 ≤800 字：导演 prompt 已很长（flash 丢中段），谋划全量注入会稀释弧线方向/指导注意力
        val actorSchemesSection = previousActorSchemes
            ?.takeIf { it.isNotBlank() }
            ?.take(800)
            ?.let { "## 上轮世界独立运转（各角色/势力独立谋划——它们按自身节律照常推进，主角计划与之交叉即碰撞；弧线方向与指导必须引用并追踪这些谋划的进展）\n$it\n\n" } ?: ""

        // B（剧情指导）是单轮战术输出，已掌握「本轮 AI 回复」精确当前态 +「最近6轮总结」近期轨迹 +「上轮预告状态」，
        // 长距累积记忆对 B 冗余（flash 注意力稀释）；A（弧线方向·中期规划）需要长距兜底，保留。
        val sceneMemorySection = if (includeSceneMemory) {
            "## 故事进展记忆（截至上一轮；本轮最新剧情以文末「本轮 AI 回复」为准）\n$memoryText\n\n"
        } else ""

        return userSection + globalContext +
            actorSchemesSection +
            sceneMemorySection +
            "## 当前场景 NPC\n${sceneNpcSummary.take(1500)}\n\n" +
            "## 用户状态\n$userStateSummary\n\n" +
            foreshadowingSection +
            "## 本轮 AI 回复（已发生的剧情事实：本轮已完成的行为/已到达的地点/已发生的事件。规划下一轮必须以此为结束状态，严禁重复本轮已发生的情节）\n$aiReplyForDirector"
    }

    /**
     * 上一轮导演状态压缩版（正文已剥离，只保留状态机字段 + 一句话摘要 + 自检 + 伏笔建议回灌）。
     * A/B/C 复用：供状态机切换、承接去重、避免拷贝式生成、延续核心矛盾。
     */
    internal fun buildPrevDirectorCompact(previousPlotPreviewState: String?): String {
        if (previousPlotPreviewState.isNullOrBlank()) return ""
        return buildString {
            append("\n## 上一轮预告状态（节奏状态 + 一句话摘要，正文已剥离）\n")
            append("注意：上一轮预告的完整场景/台词/信息揭晓**已不作为本轮素材**——禁止复用或改写其对话、场景设定、信息揭晓。\n")
            try {
                val obj = JSONObject(previousPlotPreviewState)
                val prevStep = obj.optInt("step", 0)
                val prevDuration = obj.optInt("duration", 0)
                append("上轮节奏: step=$prevStep（1=铺垫/收获 2=冲突软形态 3=冲突·危机 4=高潮）, duration=$prevDuration 轮\n")
                // 节奏位置锚（代码算轮次）：把「本章是哪段第几轮」的推算从 A/B 拿走，触顶/终局窗口显式预警
                val phaseHint = buildPhaseRoundHint(prevStep, prevDuration)
                if (phaseHint.isNotBlank()) append("节奏位置锚: $phaseHint\n")
                val prevChapterTitle = obj.optCleanString("chapterTitle", "").trim()
                if (prevChapterTitle.isNotBlank()) append("上轮高潮锚点: $prevChapterTitle（本轮弧线方向若进入新的剧情弧，须按用户当前核心欲望与剧情进展重新定名，不得沿用旧高潮锚点；若仍是同一高潮弧的延续可沿用）\n")
                // 上轮章节名（B 本章报告）+ 上轮信息差 + 大章总述（新）/ legacy content（旧）取一句话摘要
                val prevChapterName = obj.optCleanString("chapterName", "").trim()
                if (prevChapterName.isNotBlank()) append("上轮章节名: $prevChapterName\n")
                // 约定备战轮计数（代码侧累计）：上轮已连续备战几轮，供 B 感知第三轮硬上限逼近
                val prevPrepRound = obj.optInt("prepRound", 0)
                if (prevPrepRound > 0) append("上轮约定备战: 已连续 $prevPrepRound 轮（单位（年）以下约定最迟第3轮进入约定事件）\n")
                // 探查解密核心轮计数（代码侧累计）：连续 ≥2 轮解密核心即触发题材核心纠偏门禁
                val prevDeductionRound = obj.optInt("deductionRound", 0)
                if (prevDeductionRound > 0) append("上轮剧情核心: 已连续 $prevDeductionRound 轮以探查解密/推理为主轴（连续2轮即触发题材核心纠偏，主轴须回归冒险/战斗/夺宝/成长）\n")
                // 结算窗口计数（代码侧累计）：连续纯铺垫轮数，供 A/B 感知「两轮一结算」硬约束逼近
                val prevSettleGap = obj.optInt("settleGap", 0)
                if (prevSettleGap > 0) append("上轮节奏预警: 已连续 $prevSettleGap 轮未落地危机/爽点（两轮内必须有一次实质结算，本章必须落地其一）\n")
                // 避战升级计数（代码侧累计，B 回判 collision_status 驱动）：连续避战轮数，供 A/B/C 感知升级令逼近
                val prevEscalateStreak = obj.optInt("escalateStreak", 0)
                if (prevEscalateStreak > 0) append("上轮碰撞落地预警: 已连续 $prevEscalateStreak 轮实质碰撞未落地（本章必须避战升级，引入不可回避危机强制主角卷入真实冲突）\n")
                // 助力缺口计数（代码侧累计）：连续无助力轮数，供 A/B 感知四向平衡（助力向）缺口——
                // A 弧线方向须为回补助力预留空间（收获/助力向节点）
                val prevAssistGap = obj.optInt("assistGap", 0)
                if (prevAssistGap >= 2) append("上轮助力预警: 已连续 $prevAssistGap 轮无助力（四向失衡，弧线方向须安排助力/收获向回补，危机中的转机亦合法）\n")
                // 助力苗头（2026-09-13 跨轮兑现锚，1轮视野）：上一轮 B 埋的助力征兆回显——本轮 plot_assist
                // 优先指名兑现（豁免=已有资产变现/世界自洽乱入附一句来路）；A/B 共用回显
                val prevAssistSeed = obj.optCleanString("assistSeed", "").trim()
                if (prevAssistSeed.isNotBlank()) append("上轮助力苗头(未兑现): $prevAssistSeed（本轮助力因果链优先指名兑现此苗头）\n")
                // 流程章计数（代码侧累计）：连续流程章轮数，供 B 感知流程章压缩门禁逼近
                val prevTransitStreak = obj.optInt("transitStreak", 0)
                if (prevTransitStreak > 0) append("上轮章节预警: 上轮为流程/位移类章节（已连续 $prevTransitStreak 轮），本章禁再独占流程章（位移/安顿/观光只作章内转场）\n")
                // 实力进展计数（代码侧累计，6.5d 状态对账驱动）：连续无获取轮数，供 A/B 感知实力进展门禁逼近
                val prevNoProgressStreak = obj.optInt("noProgressStreak", 0)
                if (prevNoProgressStreak > 0) append("实力进展预警: 主角已连续 $prevNoProgressStreak 轮无实力/资源获取（3轮即触发实力进展门禁，纵向成长是题材核心主线）\n")
                val prevInfoGap = obj.optCleanString("infoGap", "").trim()
                if (prevInfoGap.isNotBlank()) append("上轮信息差: $prevInfoGap\n")
                // 上轮主角安全垫（威胁处理三选一/逐轮对账）：垫子可拆——已消耗/被破坏的不得复用
                val prevSafetyCore = obj.optJSONArray("safetyCore")
                if (prevSafetyCore != null && prevSafetyCore.length() > 0) {
                    val cushions = buildList {
                        for (i in 0 until prevSafetyCore.length()) {
                            prevSafetyCore.optCleanString(i, "").trim().takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                    if (cushions.isNotEmpty()) append("上轮主角安全垫: ${cushions.joinToString("；")}（已消耗/被破坏的垫子本轮不得再次引用；本轮须逐条复核是否仍成立）\n")
                }
                // 2026-09-01 chapter_statement 砍除：本章目标为主，旧快照残留的 chapterStatement 作 legacy 兜底
                val content = obj.optCleanString("chapterGoal", "").trim().ifBlank {
                    obj.optCleanString("chapterStatement", "").trim().ifBlank { obj.optCleanString("content", "").trim() }
                }
                if (content.isNotBlank()) append("上轮预告核心（一句话）: ${if (content.length > 80) content.take(80) + "…" else content}\n")
                val prevSet = obj.optJSONArray("foreshadowingSet")
                if (prevSet != null && prevSet.length() > 0) {
                    val hooks = buildList {
                        for (i in 0 until prevSet.length()) {
                            prevSet.optJSONObject(i)?.optCleanString("hook", "")?.takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                    if (hooks.isNotEmpty()) append("上轮埋设建议（正文未落地可重新排期）: ${hooks.joinToString("、")}\n")
                }
                val prevRecycle = obj.optJSONArray("foreshadowingRecycle")
                if (prevRecycle != null && prevRecycle.length() > 0) {
                    val refs = buildList {
                        for (i in 0 until prevRecycle.length()) {
                            prevRecycle.optJSONObject(i)?.optCleanString("content", "")?.takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                    if (refs.isNotEmpty()) append("上轮兑现/推进排期（正文未兑现可继续排期）: ${refs.joinToString("、")}\n")
                }
                val selfCheck = obj.optJSONObject("selfCheck") ?: obj.optJSONObject("self_check")
                selfCheck?.let { sc ->
                    sc.optCleanString("core_conflict", "").takeIf { it.isNotBlank() }?.let { append("上轮核心矛盾: $it\n") }
                    sc.optCleanString("retention_highlight", "").takeIf { it.isNotBlank() }?.let { append("上轮留人钩子: $it\n") }
                }
            } catch (_: Exception) {}
        }
    }

    /**
     * 「前奏/前夕」等无歧义的临界铺垫结尾 → 判定为高潮拖延续章（高潮未兑现）。
     * 刻意不含「在即/将至/待启」——「决战在即」类既是高潮临近也可作兑现章名，误判会误伤合法高潮章。
     */
    private val DEFERRAL_KEYWORDS = listOf("前奏", "前夕")

    /**
     * 流程/位移类章节名标记：命中任一即视为本章为流程章（`nextTransitStreak` 判定来源）。
     * 位移/安顿/观光类事件不承载戏剧价值，禁独占成章（配合 [buildDirectorTransitGuard] 压缩）。
     * 只收流程动词/状态词，不含「探索/历练/秘境」等可承载冲突的冒险动词。
     * 误判代价 = 提前一轮注入压缩令（可接受，与备战/解密门禁同口径）；先上清单观察误报，
     * 不上语义判定（2026-09-06 实测「前往仙宗/入住外院/熟悉仙宗」连水三章，deferralGuard 只认前奏/前夕拦不住）。
     */
    private val TRANSIT_KEYWORDS = listOf(
        "前往", "赶路", "启程", "旅途", "旅程",
        "入住", "入驻", "落脚", "安顿", "报到",
        "参观", "游览", "逛街", "熟悉"
    )

    /**
     * 约定前备战/倒计时标记：命中任一即视为本轮仍处约定前备战（`nextPrepRound` 判定来源）。
     * 刻意放宽（误判代价=提前一轮进入约定事件，可接受）；不含纯泛化「准备/布置/采购」，
     * 避免正常章节（"主角准备就绪"）误判为备战轮。
     */
    private val PREP_COUNTDOWN_PATTERNS = listOf(
        Regex("倒计时"),
        Regex("第[0-9一二三四五六七八九十百]+[天日]"),   // 第3天/第十日
        Regex("[0-9一二三四五六七八九十]+[天日]后"),     // 三天后/十日后
        Regex("还[剩差]?[0-9一二三四五六七八九十]+[天日]"), // 还剩3天/还差两天
        Regex("明天|明晚|明早"),
        Regex("后天"),
        Regex("备战|战前|前夜|前一天|筹备|试衣"),        // 备战类
        Regex("周六|周日|周[一二三四五六日天]|周末")      // 周几/周末约定
    )

    /**
     * 探查解密核心剧情标记：命中任一即视为本章以解密推理为剧情核心（`nextDeductionRound` 判定来源）。
     * 只收解密/推理类硬关键词；「探查/调查/探索」单独出现不计数（探秘寻宝本就是超凡冒险的合法形态，
     * 与战斗/夺宝混排不构成跑偏）——「探查遗迹·破解石门谜题」类章节会经「破解/谜题」命中。
     * 误判代价 = 提前一轮注入题材纠偏（可接受，与备战门禁同口径）。
     */
    private val DEDUCTION_CORE_PATTERNS = listOf(
        Regex("解密|解谜"),
        Regex("推理"),
        Regex("破译|破解"),
        Regex("谜题|谜团|谜底"),
        Regex("密码|密文"),
        Regex("查案|探案|侦破|勘察"),
        Regex("揭开.{0,6}之谜|.{0,4}之谜")
    )

    /**
     * 铺垫型爽点标记：satisfyingType 命中任一即视为「爽点仍在铺垫、未兑现」（`nextSettleGap` 判定来源）。
     * 背景：2026-08-31 实测第二章 satisfyingType 填「智谋破局预演」——预演/蓄势类假兑现会绕过爽点结算，
     * 与正文层「两轮一结算」硬约束配套。误判代价 = 少算一次结算、提前一轮注入强制结算（可接受，
     * 与备战/解密门禁同口径）。
     */
    private val SETUP_SATISFYING_PATTERNS = listOf(
        Regex("预演"),
        Regex("铺垫"),
        Regex("蓄势|酝酿|蓄力"),
        Regex("即将|将要"),
        Regex("埋下|伏笔"),
        Regex("筹备|准备")
    )

    /**
     * 硬威胁烈度标记：safety_core 条目命中任一即视为「实质生命威胁」（`isSettledRoundPreview`
     * 对 step=3 的交叉印证来源）。只匹配「杀」「伤」烈度等级词（B 报告强约定格式「威胁烈度：X对主角为「杀」」），
     * 「疑/夺/逐」及 B 自造的低烈度等级（诱/窥探）不算。误判方向 = 漏抓软危机（宽松，判已结算），
     * 代价 = 门禁晚一轮，与 SETUP_SATISFYING_PATTERNS 同口径。
     * 背景：2026-09-04 实测轮3报 step=3 却是读档/监视/口水仗轮（安全垫全「疑/诱/窥探」），
     * 自报 step 蒙混「step>=3 视为已结算」豁免，settleGap 永不累加。
     */
    private val HARD_THREAT_PATTERNS = listOf(
        Regex("「杀」"),
        Regex("「伤」")
    )

    /** collision_status 回判枚举值：上轮实质碰撞/威胁真实落地（见 [nextEscalateStreak]） */
    internal val COLLISION_LANDED = "landed"

    /** collision_status 回判枚举值：上轮对抗被化解/回避/旁置（嘴炮回避/第三方解围/改期/消息背景化） */
    internal val COLLISION_AVOIDED = "avoided"

    /** collision_status 回判枚举值：上轮本无对抗设计（铺垫/收获/纯过渡轮），计数保持 */
    internal val COLLISION_NA = "na"

    /**
     * 从 B 的 plot_preview 状态提取本章章节名（chapterName），供「前奏/前夕拖延续章门禁」判定。
     * B 空白/解析失败返回空串（无章节名可判）。
     */
    private fun chapterNameFrom(preview: DirectorPreviewResult): String {
        if (preview.plotPreviewState.isNullOrBlank()) return ""
        return try {
            JSONObject(preview.plotPreviewState).optCleanString("chapterName", "").trim()
        } catch (_: Exception) { "" }
    }

    /**
     * 高潮拖延续章计数：本轮 B 章节名若仍为「前奏/前夕」等临界铺垫（高潮未兑现），
     * 在上轮计数基础上 +1；一旦章节名进入实质事件则归 0。持久化于 plotPreviewState.deferralCount，
     * 供下轮 B 注入 [buildDirectorDeferralGuard] 强制本章进入目标高潮事件。
     */
    internal fun nextDeferralCount(lastChapterName: String, previousPlotPreviewState: String?): Int {
        val prevCount = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("deferralCount", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        val isDeferral = lastChapterName.isNotBlank() && DEFERRAL_KEYWORDS.any { lastChapterName.contains(it) }
        return if (isDeferral) prevCount + 1 else 0
    }

    /** goal_progress 回判枚举值：主角核心目标事件本体已发生（落地/转向），见 [nextGoalStreak] */
    internal val GOAL_PROGRESS_LANDED = "landed"

    /** 目标推进门禁触发阈值：同一核心目标连续铺衍轮数（与 noProgressStreak 同档——2 太紧打断正常铺垫、5 太松） */
    internal val GOAL_STREAK_THRESHOLD = 3

    /**
     * 目标推进计数（目标推进轴，2026-09-11 实测归因）：同一主角核心目标连续铺衍（未落地）轮数。
     * 背景：实测「参加舞会邀约」连续 8 章未到舞会（邀约→不安试探→夜话→约定→规则→礼服→体检→视频）——
     * 既有门禁全部长在冲突-张力轴（step 五段机/高潮落点/结算窗口/noProgressStreak 仅超凡/deferralGuard
     * 只抓「前奏/前夕」字面量），「主角目标事件达成」轴零机制：情感章章章有新事件+关系型爽点合法结算，
     * settleGap/climaxStreak/deferralCount 判定源全被绕过，准备链无限展开。
     * 判定源 = B 报告 goal_anchor/goal_progress 回判（对齐 collision_status 自报回判纪律：
     * 以上轮正文事实为唯一依据；B 自报污染先例由「landed 口径从严 + 连续 stalled 强制纠偏」兜底）。
     * 递推口径：
     * - goal_anchor 缺失/空白（legacy 报告/B 失败轮）→ 归 0（失败轮不误累加，与 settleGap 同口径）；
     * - goal_anchor 与上轮不同：上轮有锚（目标完成/被打破/正式转向）→ 归 0 重新计数；上轮无锚
     *   （首次对账/首轮）→ 从 1 起算（目标确立的当章即在铺衍——邀约章本身没到舞会）；
     * - goal_progress=landed（目标事件本体已发生）→ 归 0；
     * - 其余（stalled/progress 缺失）→ 上轮 +1。**progress 缺失按 stalled 处理**——「没说落地=没落地」，
     *   与「有惊无险不算结算」同哲学（宁严勿松）；若按缺失归 0，B 偷懒不回判即可永久绕过门禁。
     * 持久化于 plotPreviewState.goalStreak，供下轮 A/B/主 LLM 注入 [buildDirectorGoalProgressGuard]。
     */
    internal fun nextGoalStreak(preview: DirectorPreviewResult, previousPlotPreviewState: String?): Int {
        var prevStreak = 0
        var prevAnchor = ""
        try {
            if (!previousPlotPreviewState.isNullOrBlank()) {
                val obj = JSONObject(previousPlotPreviewState)
                prevStreak = obj.optInt("goalStreak", 0).coerceIn(0, 99)
                prevAnchor = obj.optCleanString("goalAnchor", "").trim()
            }
        } catch (_: Exception) {}
        val cur = try {
            if (preview.plotPreviewState.isNullOrBlank()) null
            else JSONObject(preview.plotPreviewState)
        } catch (_: Exception) { null } ?: return 0
        val anchor = cur.optCleanString("goalAnchor", "").trim()
        if (anchor.isBlank()) return 0
        if (anchor != prevAnchor) return if (prevAnchor.isBlank()) 1 else 0
        val progress = cur.optCleanString("goalProgress", "").trim().lowercase()
        return if (progress == GOAL_PROGRESS_LANDED) 0 else (prevStreak + 1).coerceIn(0, 99)
    }

    /**
     * 目标推进门禁（全题材）：同一主角核心目标连续 ≥3 轮未落地时强制纠偏。
     * 与 [buildDirectorPowerProgressGuard]（题材核心真空，仅超凡）正交：本门禁管「目标铺衍」——
     * 主角核心目标的事件本体连续多轮不发生，每章都在为目标做准备（情感增温/信息获取/规则了解/
     * 物资准备/资格流程），准备链无限展开。判定源 = [nextGoalStreak]（B 回判代码计数），阈值 3。
     * forDirectorA=true 输出弧线层文案（A 负责章节划分，须把目标事件本体排为最近节点）。
     */
    internal fun buildDirectorGoalProgressGuard(
        prevGoalStreak: Int,
        goalAnchor: String,
        forDirectorA: Boolean = false
    ): String {
        if (prevGoalStreak < GOAL_STREAK_THRESHOLD) return ""
        val n = prevGoalStreak.coerceIn(GOAL_STREAK_THRESHOLD, 99)
        val anchorText = goalAnchor.trim().takeIf { it.isNotBlank() }?.let { "「$it」" } ?: ""
        return if (forDirectorA) {
            """
### 目标推进硬节点（强制，主角核心目标已连续 $n 轮未落地）
主角核心目标${anchorText}已连续 $n 轮只停留于情感增温/信息获取/准备推进，目标事件本体始终未发生。弧线方向**必须**把目标事件本体排为最近节点（下一章即事件发生：抵达现场/入场/核心动作完成），或安排打破目标的事件转折（目标对象取消/阻碍爆发/目标性质升级为更紧迫事态）；禁止再规划同目标的准备链章节（规则了解/物资筹备/资格流程/情感深化单独成章不合格）。

"""
        } else {
            """
### 目标推进门禁（强制，主角核心目标已连续 $n 轮未落地）
主角核心目标${anchorText}已连续 $n 轮只停留于情感增温/信息获取/准备推进（已连续 $n 轮 stalled）。本章**必须落地实质推进**，禁止再产出同目标的准备链章节：
- 本章必须让目标事件本体发生（抵达现场/入场/核心动作完成任一），或让目标被事件打破而转折（目标对象取消/阻碍爆发/目标性质升级）——转折须自旧目标的事件中生长（转折即新钩子），禁止无声换目标；
- 情感深化/规则了解/物资准备/资格流程不再单独成章，只能作为目标事件章内的伴生节拍；
- chapter_harvest 须写明目标层面的实质推进（事件落地/拿到直通目标的关键物/目标正式转向），「约定更坚定」「感情更深」不算。

"""
        }
    }

    /** 弧线剧情标签台账上限：近2弧（每弧2个标签）＝4个单标签，换签时供 A 排除近期已用 */
    internal val ARC_TAG_HISTORY_MAX = 4

    /**
     * 弧线剧情标签轮转（arc_tags，2026-09-08 剧情核心/爽点主张）：A 每轮重跑，标签稳定性靠
     * 「弧线推进期沿用」prompt 规则（[buildDirectorArcTagRule]）+ 寄生台账兜底。
     * - 新签空白（A 失败/未输出）→ 原样保留（链不断，同 pendingStakes 口径）；
     * - 与当前相同（沿用）→ 不变；
     * - 换签 → 旧 current 的标签展平压入 history 头部、按 [ARC_TAG_HISTORY_MAX] 截断，current=新签。
     * 持久化于 plotPreviewState.arcTags（当前，"标签A、标签B" 原文）+ arcTagHistory（单标签 JSONArray）。
     * 返回 (current, historyJson)；解析失败（legacy 无键/非法 JSON）按空白历史处理。
     */
    internal fun nextArcTagState(newTags: String, previousPlotPreviewState: String?): Pair<String, String> {
        var prevCurrent = ""
        val prevHistory = mutableListOf<String>()
        try {
            if (!previousPlotPreviewState.isNullOrBlank()) {
                val obj = JSONObject(previousPlotPreviewState)
                prevCurrent = obj.optCleanString("arcTags", "").trim()
                obj.optJSONArray("arcTagHistory")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        arr.optCleanString(i).trim().takeIf { it.isNotBlank() }?.let { prevHistory.add(it) }
                    }
                }
            }
        } catch (_: Exception) {}
        if (newTags.isBlank() || newTags == prevCurrent) {
            return Pair(prevCurrent, JSONArray(prevHistory).toString())
        }
        val retired = prevCurrent.split("、", ",", "，", "；", ";") // 展平旧 current（原文顿号/逗号分隔）
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val history = (retired + prevHistory).distinct().take(ARC_TAG_HISTORY_MAX)
        return Pair(newTags, JSONArray(history).toString())
    }

    /**
     * 高潮锚兑现期限计数：本轮 A 的高潮锚（chapterTitle）与上轮相同 → 上轮计数 +1（封顶 99）；
     * A 换锚（进入新弧）或空白 → 归 0。持久化于 plotPreviewState.climaxStreak，
     * 供下轮 A/B 注入 [buildDirectorClimaxDeadlineGuard]（同一高潮锚连续 2 轮未兑现 → 本章必须进入事件本体）。
     * 2026-09-07 日志实测：「明日议事厅摊牌」锚连续 3 轮推迟（茶铺密谈→暗夜密信→夜探布衣），每轮
     * first_node 都排「前夜/情报」铺垫章——A 的 chapter_title 每轮换名即可绕过 [nextDeferralCount]
     * 的「前奏/前夕」关键词匹配，本计数改以 A 的锚定文本为判定源（代码计数，不依赖章节名字眼）。
     * 高潮持续期（3-8 轮展开）同名锚合法——guard 文案须兼容「已在高潮中则继续展开」。
     */
    internal fun nextClimaxStreak(currentClimaxTitle: String, previousPlotPreviewState: String?): Int {
        val prevStreak = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("climaxStreak", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        val prevTitle = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optCleanString("chapterTitle", "").trim()
            else ""
        } catch (_: Exception) { "" }
        return if (currentClimaxTitle.isNotBlank() && currentClimaxTitle.trim() == prevTitle) prevStreak + 1 else 0
    }

    /**
     * 高潮锚兑现期限门禁：同一高潮锚连续 ≥2 轮未兑现时强制本章直接进入高潮事件本体。
     * forDirectorA=true 输出弧线层文案（first_node 必须是事件本体，禁止再排前夜/准备/情报过渡）；
     * forDirectorA=false 输出本章层文案（B 章节必须兑现事件，与 [buildDirectorDeferralGuard] 双通道互补：
     * deferral 管「章节名含前奏/前夕字样」，本门禁管「同名锚持续多轮」——章节名规避在此封堵）。
     */
    internal fun buildDirectorClimaxDeadlineGuard(prevClimaxStreak: Int, forDirectorA: Boolean): String {
        if (prevClimaxStreak < 2) return ""
        val rounds = prevClimaxStreak.coerceIn(2, 99)
        return if (forDirectorA) {
            """
### 高潮锚兑现期限（强制，同一高潮锚已连续 $rounds 轮未兑现）
「本轮高潮锚点（chapter_title）」锁定的目标高潮事件已连续 $rounds 轮停留在筹备/前夜/情报阶段未兑现。本轮弧线方向的 **first_node 必须直接进入该高潮事件本体**（对峙/摊牌/对决/仪式当场），事件本体即下一章爽点主体；禁止再排「前夜/准备/收集情报/暗中布置」类过渡节点——所有筹备必须压缩为事件本体内的转场。若判定该锚已被世界演化超越（剧情已走出第三种走向），须明写放弃该锚并按当前局势重新定锚，禁止无名分地继续拖延。
"""
        } else {
            """
### 高潮锚兑现期限（强制，同一高潮锚已连续 $rounds 轮未兑现）
目标高潮事件已连续 $rounds 轮未兑现（上轮章节又是铺垫/前夜/情报章）。本章**必须兑现高潮事件**（进入事件当场并展开核心碰撞），该事件即本章爽点主体；筹备/铺垫压缩为章内转场，禁止再次以「前夜/暗中布置/情报收集」类章节收尾。已铺陈的张力必须在本章爆发兑现。若本章为高潮持续期（事件已在展开），则继续展开即可。
"""
        }
    }

    /**
     * 流程章计数：本轮 B 章节名命中流程/位移类标记（前往/入住/安顿/参观等）→ 上轮计数 +1；
     * 章节名进入实质事件 → 归 0。持久化于 plotPreviewState.transitStreak，
     * 供下轮 B 注入 [buildDirectorTransitGuard]（流程章压缩门禁——位移/安顿/观光禁独占成章）。
     * 与 [nextDeferralCount]（前奏/前夕高潮拖延）正交：本计数管「流程流水线」——
     * 实测「前往仙宗/入住外院/熟悉仙宗」连水三章，每步流程独占一章。
     */
    internal fun nextTransitStreak(lastChapterName: String, previousPlotPreviewState: String?): Int {
        val prevCount = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("transitStreak", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        val isTransit = lastChapterName.isNotBlank() && TRANSIT_KEYWORDS.any { lastChapterName.contains(it) }
        return if (isTransit) prevCount + 1 else 0
    }

    /**
     * 约定备战轮计数：本轮 B 报告仍处约定前备战（章节名/剧情目标/大章总述命中备战或倒计时标记）
     * → 上轮计数 +1；进入约定事件本体 → 归 0。持久化于 plotPreviewState.prepRound，
     * 供下轮 B 注入 [buildDirectorPrepGuard]（「按天时间计划跳跃」单位（年）以下硬上限：备战最多2轮、第3轮进入约定）。
     * 判定来源 = B 的章节名 + 剧情目标 + 大章总述（覆盖广；误判代价=提前一轮进入约定，可接受）。
     */
    internal fun nextPrepRound(preview: DirectorPreviewResult, previousPlotPreviewState: String?): Int {
        val prevRound = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("prepRound", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        return if (isPrepRoundPreview(preview)) prevRound + 1 else 0
    }

    /** 本轮 B 报告是否仍处约定前备战（命中备战/倒计时标记；判定源=章节名+剧情目标） */
    internal fun isPrepRoundPreview(preview: DirectorPreviewResult): Boolean {
        if (preview.plotPreviewState.isNullOrBlank()) return false
        return try {
            val obj = JSONObject(preview.plotPreviewState)
            val name = obj.optCleanString("chapterName", "")
            val goal = obj.optCleanString("chapterGoal", "")
            listOf(name, goal).any { isPrepCountdownText(it) }
        } catch (_: Exception) { false }
    }

    /** 备战/倒计时文本判定：命中任一标记即视为约定前备战轮 */
    private fun isPrepCountdownText(text: String): Boolean {
        if (text.isBlank()) return false
        return PREP_COUNTDOWN_PATTERNS.any { it.containsMatchIn(text) }
    }

    /**
     * 探查解密核心轮计数：本轮 B 报告以解密推理为剧情核心（章节名/剧情目标命中解密标记）
     * → 上轮计数 +1；主轴回归冒险行动 → 归 0。持久化于 plotPreviewState.deductionRound，
     * 供下轮 B 注入 [buildDirectorDeductionGuard]（连续 ≥2 轮解密核心 → 强制切换主轴回题材核心）。
     * 判定来源与 [nextPrepRound] 同口径 = B 的章节名 + 剧情目标（2026-09-01 大章总述字段已砍除）。
     */
    internal fun nextDeductionRound(preview: DirectorPreviewResult, previousPlotPreviewState: String?): Int {
        val prevRound = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("deductionRound", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        return if (isDeductionRoundPreview(preview)) prevRound + 1 else 0
    }

    /** 本轮 B 报告是否以探查解密/推理为剧情核心（命中解密类标记；判定源=章节名+剧情目标） */
    internal fun isDeductionRoundPreview(preview: DirectorPreviewResult): Boolean {
        if (preview.plotPreviewState.isNullOrBlank()) return false
        return try {
            val obj = JSONObject(preview.plotPreviewState)
            val name = obj.optCleanString("chapterName", "")
            val goal = obj.optCleanString("chapterGoal", "")
            listOf(name, goal).any { isDeductionCoreText(it) }
        } catch (_: Exception) { false }
    }

    /** 探查解密文本判定：命中任一解密/推理标记即视为解密核心轮 */
    private fun isDeductionCoreText(text: String): Boolean {
        if (text.isBlank()) return false
        return DEDUCTION_CORE_PATTERNS.any { it.containsMatchIn(text) }
    }

    /**
     * 结算窗口计数：本轮 B 报告未落地任何实质结算（危机结算/爽点兑现）→ 上轮计数 +1；落地 → 归 0。
     * 持久化于 plotPreviewState.settleGap，供下轮 B 注入 [buildDirectorSettlementGuard]
     * （两轮一结算硬下限：连续纯铺垫轮后本章强制结算）。
     * 结算判定见 [isSettledRoundPreview]；B 报告空白/解析失败 → 视为已结算归 0（失败轮不误累加，
     * 与 [nextPrepRound]/[nextDeductionRound] 同口径）。
     * 背景：2026-08-31 实测两轮均为悬疑慢热——第一章对峙（结算）后第二章整章观察/试探/预演
     * （纯铺垫），用户产品定位为快节奏冒险游戏，任意两轮内必须落地一次危机或爽点。
     */
    internal fun nextSettleGap(preview: DirectorPreviewResult, previousPlotPreviewState: String?): Int {
        val prevGap = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("settleGap", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        return if (isSettledRoundPreview(preview)) 0 else prevGap + 1
    }

    /**
     * 本轮 B 报告是否落地了实质结算（危机结算或爽点兑现）：
     * - step=4（高潮）视为已结算——胜负手已展开，物理事实由 step 定义保证；
     * - step=3 须 safety_core 交叉印证：至少一条「杀/伤」级硬威胁才算危机结算（防假危机轮——
     *   B 把试探/监视/口水仗自评成 step3 蒙混豁免，见 [HARD_THREAT_PATTERNS] 背景）；
     *   safety_core 缺失/空数组视为威胁裸奔落地（弱肉强食默认），仍算已结算；
     * - step<=2 时按 satisfyingType 判定：非空且不含铺垫类标记（预演/蓄势/酝酿等）视为兑现结算，
     *   命中铺垫标记或空白视为未结算（防「智谋破局预演」式假兑现，见 [SETUP_SATISFYING_PATTERNS]）。
     */
    internal fun isSettledRoundPreview(preview: DirectorPreviewResult): Boolean {
        if (preview.plotPreviewState.isNullOrBlank()) return true
        return try {
            val obj = JSONObject(preview.plotPreviewState)
            when (obj.optInt("step", 0)) {
                4 -> true
                3 -> {
                    // 注意读 camelCase：plotPreviewState 已由 parseDirectorPreviewResponse re-key，
                    // 历史 bug 读 snake_case "safety_core" 恒为 null → 交叉印证失效（step3 恒判已结算）
                    val threats = obj.optJSONArray("safetyCore")
                    threats == null || threats.length() == 0 || (0 until threats.length()).any { i ->
                        val entry = threats.optCleanString(i, "")
                        HARD_THREAT_PATTERNS.any { it.containsMatchIn(entry) }
                    }
                }
                else -> {
                    val satisfying = obj.optCleanString("satisfyingType", "").trim()
                    satisfying.isNotBlank() && SETUP_SATISFYING_PATTERNS.none { it.containsMatchIn(satisfying) }
                }
            }
        } catch (_: Exception) { true }
    }

    /**
     * 避战升级计数：本轮 B 报告 collision_status 回判上轮实质碰撞/威胁「被化解/回避/旁置」（avoided）
     * → 上轮计数 +1（封顶 3）；上轮真实落地（landed）→ 归 0；上轮本无对抗设计（na）/字段缺失/B 报告空白
     * → 保持原值（区别于 [nextSettleGap] 等失败轮归 0 的口径：B 失败轮不改变「上轮避战未结算」这一事实的存续）。
     * 持久化于 plotPreviewState.escalateStreak，供下轮 B 注入 [buildDirectorEscalationGuard]（避战升级令）
     * 与主 LLM 注入「强制升级轮」正文锚（buildPlotPreviewSection 按 escalateStreak 条件渲染）。
     * 背景：2026-09-05 实测——B 层规划了肢体冲突（演武场碾压/血夜伏杀）但主 LLM 渲染层系统性化解
     * （嘴炮避战/导师解围/旁置成尸体消息），避战本身合法（实力差+庇护在场），缺的是「避过的代价」：
     * 下轮必须引入不可回避的升级危机强制真实冲突。
     */
    internal fun nextEscalateStreak(preview: DirectorPreviewResult, previousPlotPreviewState: String?): Int {
        val prevStreak = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("escalateStreak", 0).coerceIn(0, 3)
            else 0
        } catch (_: Exception) { 0 }
        return when (collisionStatusOf(preview)) {
            COLLISION_AVOIDED -> (prevStreak + 1).coerceIn(0, 3)
            COLLISION_LANDED -> 0
            else -> prevStreak
        }
    }

    /**
     * 助力缺口计数（2026-09-07 危机/助力四向平衡）：本轮 B 报告 plotAssist 空白/缺失 → 上轮+1
     * （封顶 99）；plotAssist 非空 → 归 0；B 报告空白 → 保持原值（失败轮不改变缺口事实，
     * 同 [nextEscalateStreak] 口径，区别于 [nextSettleGap] 失败轮归 0）。
     * 持久化于 plotPreviewState.assistGap，供下轮 B 注入 [buildDirectorAssistGuard]（助力缺口门禁）
     * + A 侧助力预警行。
     * 背景：实测开局三连危机（抓矿炮灰→断臂杀监察逃跑→残臂被追杀+新麻烦）全程零助力——
     * plot_assist 字段与形态清单齐全但无跨轮缺口对账，且既有门禁全在危机侧加压
     * （结算门禁/避战升级令/死水烈度锁死），B 被张力门槛推向危机、助力永远轮空。
     * 判定源=plotAssist 字段自报（fail-open：B 把助力写进其他字段会假累加，代价=多注一次
     * 弹性门禁，可接受；反向漏注同 stakes 全信任 B 自报口径）。
     */
    internal fun nextAssistGap(preview: DirectorPreviewResult, previousPlotPreviewState: String?): Int {
        val prevGap = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optInt("assistGap", 0).coerceIn(0, 99)
            else 0
        } catch (_: Exception) { 0 }
        if (preview.plotPreviewState.isNullOrBlank()) return prevGap
        return try {
            val assist = JSONObject(preview.plotPreviewState).optCleanString("plotAssist", "").trim()
            if (assist.isNotBlank()) 0 else (prevGap + 1).coerceIn(0, 99)
        } catch (_: Exception) { prevGap }
    }

    /**
     * 主角遗留赌注提取（全量替换制，2026-09-07 主角 stakes 因果链）：
     * B 本轮主角条目 stakes 非空 → 用新值（B 织入遗留则新值自然含其语义，了结则换新——全信任导演重估）；
     * B 输出缺失/无主角条目/主角 stakes 空白 → 保留上轮 pendingStakes（链不断，失败轮口径同 escalateStreak）；
     * 两边都无 → 空串。配角 stakes 不入链（反派赌注=主角目标的双向链留二期）。
     * 持久化于 plotPreviewState.pendingStakes，供下轮 B 输入注入 [buildPendingStakesSection] +
     * 主 LLM 因果承接锚（buildPlotPreviewSection 条件渲染）。
     * 背景：实测——主角告密后 B 报告主角 stakes=「可能被张三围堵」，下章该赌注凭空蒸发（张三再未寻仇，
     * 因果链断裂）；character_motivation 每章重开新局，stakes 无跨轮载体。
     */
    internal fun nextPendingStakes(preview: DirectorPreviewResult, previousPlotPreviewState: String?): String {
        val prevStakes = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optCleanString("pendingStakes", "").trim().takeIf { it.isNotBlank() }
            else null
        } catch (_: Exception) { null }
        val currentStakes = try {
            val motivation = JSONObject(preview.plotPreviewState).optJSONArray("characterMotivation")
            var found: String? = null
            if (motivation != null) {
                for (i in 0 until motivation.length()) {
                    val item = motivation.optJSONObject(i) ?: continue
                    if (item.optCleanString("role", "").trim() == "主角") {
                        found = item.optCleanString("stakes", "").trim().takeIf { it.isNotBlank() }
                        break
                    }
                }
            }
            found
        } catch (_: Exception) { null }
        return currentStakes ?: prevStakes ?: ""
    }

    /**
     * 「上章遗留赌注」B 输入节（2026-09-07 主角 stakes 因果链）：遗留非空时注入，B 表态制安置三选一
     * （织入本章冲突/判定已了结/暂缓），禁默默蒸发；空则返回 ""（不注入，防无遗留时的规则噪音）。
     * 注入位置 = previewInputSection（「前一章剧情定稿」之后，素材紧邻遵循度高，防 flash 漏看长规则区）。
     */
    internal fun buildPendingStakesSection(pendingStakes: String?): String {
        val stakes = pendingStakes?.trim().orEmpty()
        if (stakes.isEmpty()) return ""
        return buildString {
            append("## 上章遗留赌注（主角上章行为悬置的后果/风险——一环扣一环的因果链，本章须安置）\n")
            append(stakes).append("\n")
            append("安置三选一（自主设计，禁止默默蒸发）：织入本章冲突（可与本章新冲突新老混杂，由你编排）/ 判定已了结（须以上一章正文已发生的事实为依据）/ 暂缓（写明在等待什么条件）。")
            append("告密招报复、夺宝招追杀这类「行为→后果」因果须可追溯；本轮未安置的赌注下章仍会重新下发。")
            append("\n\n")
        }
    }

    /**
     * NPC/反派遗留赌注提取（全量替换制，2026-09-07 二期双向因果链）：
     * B 本轮 characterMotivation 非主角条目（name+stakes 非空）→ 反派置顶（其余保序）、
     * 上限 [PENDING_NPC_STAKES_MAX] 条裁剪（反派优先保留），全量替换上轮；B 缺失/数组空/
     * 条目全剔空 → 保留上轮（链不断，口径同 [nextPendingStakes]）。
     * 阵营语义（用户裁决）：反派赌注胜面=主角目标的挫败（互为镜像攻防）、负面=反派付出的代价；
     * 配角（友方）赌注=他行事的动机+反派可攻击的薄弱点；关键中立=其自身动机与代价。
     * 持久化于 plotPreviewState.pendingNpcStakes（JSON 数组字符串），供下轮 B 输入注入
     * [buildPendingNpcStakesSection]；主 LLM 不注入（被 B 织入本章的角色经 characterMotivation
     * 渲染自然可见，未织入的悬置线不该让正文越权去写）。
     */
    internal fun nextPendingNpcStakes(preview: DirectorPreviewResult, previousPlotPreviewState: String?): String {
        val prevArr = try {
            if (!previousPlotPreviewState.isNullOrBlank())
                JSONObject(previousPlotPreviewState).optCleanString("pendingNpcStakes", "").trim()
                    .takeIf { it.isNotBlank() }
            else null
        } catch (_: Exception) { null }
        val currentArr = try {
            val motivation = JSONObject(preview.plotPreviewState).optJSONArray("characterMotivation")
            var serialized: String? = null
            if (motivation != null && motivation.length() > 0) {
                val collected = ArrayList<JSONObject>()
                for (i in 0 until motivation.length()) {
                    val item = motivation.optJSONObject(i) ?: continue
                    val name = item.optCleanString("name", "").trim()
                    val stakes = item.optCleanString("stakes", "").trim()
                    if (name.isEmpty() || stakes.isEmpty()) continue
                    if (item.optCleanString("role", "").trim() == "主角") continue
                    collected.add(
                        JSONObject().put("name", name)
                            .put("role", item.optCleanString("role", "").trim())
                            .put("stakes", stakes)
                    )
                }
                if (collected.isNotEmpty()) {
                    // 反派置顶（双向攻防链的镜像主角），其余保序；上限裁剪防膨胀（反派优先保留）
                    val ordered = collected.filter { it.optCleanString("role") == "反派" } +
                            collected.filter { it.optCleanString("role") != "反派" }
                    val out = JSONArray()
                    for (i in 0 until minOf(ordered.size, PENDING_NPC_STAKES_MAX)) out.put(ordered[i])
                    serialized = out.toString()
                }
            }
            serialized
        } catch (_: Exception) { null }
        return currentArr ?: prevArr ?: ""
    }

    /**
     * 「上章遗留角色赌注」B 输入节（2026-09-07 二期双向因果链）：遗留非空时注入，紧邻主角
     * 遗留赌注节（[buildPendingStakesSection]）；空/损坏返回 ""（不注入，防噪音）。
     * NPC 侧安置机制比主角侧轻：B 每章全量重开 character_motivation，输出=织入、不输出=了结/退场，
     * 本节职责=提醒悬置线别忘 + 阵营对账口径 + 退场须有交代（禁无声蒸发），不上轮数硬门禁。
     */
    internal fun buildPendingNpcStakesSection(pendingNpcStakes: String?): String {
        val arr = try {
            pendingNpcStakes?.trim()?.takeIf { it.isNotBlank() }?.let { JSONArray(it) }
        } catch (_: Exception) { null }
        if (arr == null || arr.length() == 0) return ""
        return buildString {
            append("## 上章遗留角色赌注（悬置的攻防线，本章对账）\n")
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = item.optCleanString("name", "").trim()
                val stakes = item.optCleanString("stakes", "").trim()
                if (name.isEmpty() || stakes.isEmpty()) continue
                val role = item.optCleanString("role", "").trim().ifBlank { "配角" }
                append("- $name（$role）：赌注=$stakes\n")
            }
            append("阵营口径：反派赌注的胜面=主角目标的挫败（互为镜像攻防——反派得手即主角受挫，主角推进目标即反派赌注告急），负面=反派付出的代价；配角（友方）赌注既是他行事的动机，也是反派可攻击的薄弱点（软肋/把柄/在意之人，反派入局时可利用）；关键中立赌注只关乎其自身动机与代价。")
            append("赌注未兑现且角色仍在局中的，本章须延续其攻防线；决定让角色退场或了结其线的，其赌注须有交代（兑现/落空/被了结）后才可移出角色动机数组。禁止悬置赌注无声蒸发。")
            append("\n\n")
        }
    }

    /** 本轮 B 报告 collision_status 回判值归一化：非 landed/avoided 一律按 na 处理 */
    internal fun collisionStatusOf(preview: DirectorPreviewResult): String {
        if (preview.plotPreviewState.isNullOrBlank()) return COLLISION_NA
        return try {
            val status = JSONObject(preview.plotPreviewState).optCleanString("collisionStatus", COLLISION_NA).trim().lowercase()
            if (status == COLLISION_LANDED || status == COLLISION_AVOIDED) status else COLLISION_NA
        } catch (_: Exception) { COLLISION_NA }
    }

    /**
     * 实力进展计数（题材核心纠偏）：本轮有实力/资源获取 → 归 0；无 → 上轮计数 +1（封顶 99）。
     * 信号源 = 6.5d 状态对账（DB 真源）：主角实力描述变化（playerCache 前后比对）或主角资产获得
     * （不信 B 自报——自报口径污染先例见假危机 step3 自证）。
     * 持久化于 plotPreviewState.noProgressStreak，供下轮 A/B 注入 [buildDirectorPowerProgressGuard]。
     * 背景：2026-09-06 实测超凡世界连续 7 章境界 0 提升（测灵根→前往→入住→熟悉→演武→拜师→对峙，
     * 全程嘴炮）——纵向成长是题材核心主线，却无任何跨轮实力获取计数器。
     */
    internal fun computeNoProgressStreak(prevStreak: Int, powerChanged: Boolean, playerAssetsGained: Boolean): Int {
        return if (powerChanged || playerAssetsGained) 0 else (prevStreak + 1).coerceIn(0, 99)
    }

    /**
     * 把实力进展计数写入 plotPreviewState（6.5d 对账完成后、6.5-merge 落库前调用）。
     * plotPreviewState 空白（导演整路失败）→ 原样返回（无状态可挂，下轮重新计数）；
     * 上一轮状态空白/非法（首轮/丢失）→ 本轮归 0（首轮不计数）。
     */
    internal fun applyNoProgressStreak(
        plotPreviewState: String,
        previousPlotPreviewState: String?,
        powerChanged: Boolean,
        playerAssetsGained: Boolean
    ): String {
        if (plotPreviewState.isBlank()) return plotPreviewState
        return try {
            // 上一轮状态空白（首轮/丢失）→ 本轮直接归 0（首轮不计数，不因开局铺垫积累计数）
            val isFirstTrackedRound = previousPlotPreviewState.isNullOrBlank()
            val prevStreak = if (isFirstTrackedRound) 0 else try {
                JSONObject(previousPlotPreviewState).optInt("noProgressStreak", 0).coerceIn(0, 99)
            } catch (_: Exception) { 0 }
            val obj = JSONObject(plotPreviewState)
            obj.put(
                "noProgressStreak",
                if (isFirstTrackedRound) 0 else computeNoProgressStreak(prevStreak, powerChanged, playerAssetsGained)
            )
            obj.toString()
        } catch (_: Exception) { plotPreviewState }
    }

    /**
     * 实力进展门禁（仅超凡世界）：连续 ≥3 轮主角无任何实力/资源层面获取时强制纠偏。
     * 判定源 = [computeNoProgressStreak]（6.5d 对账代码计数），阈值 3（2 太紧打断正常铺垫、5 太松）。
     * 与 [buildDirectorSettlementGuard]（节奏下限）正交：本门禁管题材核心真空——超凡世界的
     * 纵向成长（境界/功法/技能/灵物/资源获取）才是主线，连续无获取即主线漂移。
     * forDirectorA=true 输出弧线层文案（A 负责章节划分，须把实力获取排为最近节点并压缩流程章）。
     */
    internal fun buildDirectorPowerProgressGuard(prevStreak: Int, isModern: Boolean, forDirectorA: Boolean = false): String {
        if (isModern || prevStreak < 3) return ""
        return if (forDirectorA) {
            """
### 实力进展硬节点（强制，已连续 ${prevStreak.coerceIn(3, 99)} 轮无实力获取）
主角已连续 ${prevStreak.coerceIn(3, 99)} 轮没有任何实力/资源获取（境界/功法/技能/灵物/资源任一），题材核心主线已真空。弧线方向**必须**把「实力获取」排为最近节点（突破/功法习得/灵物资源到手/庇护传授/机缘兑现任一），禁止再规划纯位移/安顿/观光型章节；流程事件压缩为章内转场，为核心事件让路。

"""
        } else {
            """
### 实力进展门禁（强制，已连续 ${prevStreak.coerceIn(3, 99)} 轮无实力/资源获取）
主角已连续 ${prevStreak.coerceIn(3, 99)} 轮没有任何实力/资源层面的实质获取（境界/功法/技能/灵物/资源任一）。纵向成长是题材核心主线，本章**必须**落地实力获取：
- 本章正文可兑现的获取事件至少一项：功法/技能习得、灵物/资源到手、庇护者传授、意外机缘兑现，并写入 chapter_harvest——「即将获得」不算，须当场到手或当场习得；
- 若当前处境确实无法直接获取，必须把获取路径明确化（发现机缘地点/取得传承资格/搭上供给线/拜师换取传授承诺），chapter_harvest 写明路径与兑现期限，随后两轮内必须兑现；
- 禁止本章再以纯位移/安顿/观光/言语交锋消耗（与「流程章压缩门禁」正交叠加）。

"""
        }
    }

    /**
     * 实力向资产判定（[applyNoProgressStreak] 归零信号的白名单过滤）。
     * 2026-09-07 日志实测：信息/道具类小件（玉符/密信/人员名单/传讯物件）每轮进账，把
     * 「无实力获取」计数持续归零——主角境界 0 而实力进展门禁（3 轮阈值）全程未触发。
     * 口径对齐 [buildDirectorPowerProgressGuard]：境界/功法/技能/灵物/资源任一才算实力向；
     * 信息筹码（信件/名单/令牌/玉符）推进的是权谋线，不推进纵向成长，不入账。
     * 只匹配 name/type 不匹配 desc/acquireType（描述句误伤率高）；宁漏勿滥——
     * 漏判=门禁晚一轮触发，滥判=门禁永久短路（本次事故根因）。
     */
    internal fun isPowerAsset(asset: ExtractedAsset): Boolean {
        if (asset.isCore) return true
        val text = "${asset.name}${asset.type}"
        return POWER_ASSET_KEYWORDS.any { text.contains(it) }
    }

    private val POWER_ASSET_KEYWORDS = listOf(
        // 功法/武学/传承
        "功法", "诀", "心法", "秘籍", "秘典", "残篇", "剑法", "剑诀", "拳法", "掌法", "身法", "武学",
        "经", "典", "传承", "卷轴", "神通", "异能", "技能", "技艺", "血脉", "血统",
        // 修为/境界/丹药
        "丹药", "灵丹", "丹丸", "灵药", "灵草", "灵液", "修为", "境界", "突破", "灵力", "灵气",
        // 灵物/资源/法宝
        "灵石", "灵物", "灵器", "法宝", "法器", "符箓", "灵符", "阵法", "阵图", "阵盘", "丹方", "药方", "矿脉",
        // 武器/装备
        "剑", "刀", "枪", "戟", "弓", "棍", "鞭", "甲", "盾", "神兵", "兵器", "铠"
    )

    /**
     * collision_status 交叉复核（判定源物理事实化）：B 报 landed（上轮碰撞真实落地）但 6.5d 状态
     * 对账无任何代价信号 → 降级 avoided 并重算 escalateStreak（prev+1，封顶 3，与 [nextEscalateStreak] 同口径）。
     * 2026-09-07 日志实测：B（flash）把「刺客被金叶逼退/传话即走」（有惊无险）虚报 landed →
     * 避战升级计数每轮归 0、升级令永不触发——与假危机 step3 自证同病：判定源被 B 自报污染。
     * 代价信号（物理事实）见 [hasCollisionCostSignal]；「当众对抗无伤」类合法 landed 依赖
     * 负面社会资本记录（决裂/结怨/声望损）兜底。
     * 只降不升：B 报 avoided/na 不复核——代码不凭空把避战升格为落地，防误杀。
     * 调用位置：6.5d 对账后（narrativeDeferred 与 worldStateDeferred 同点 await 之后），
     * 与 [applyNoProgressStreak] 同步执行（彼处 plotPreviewState 与 worldChanges 同时可用）。
     */
    internal fun applyCollisionCrossCheck(
        plotPreviewState: String,
        previousPlotPreviewState: String?,
        worldChanges: WorldStateChanges
    ): String {
        if (plotPreviewState.isBlank()) return plotPreviewState
        return try {
            val obj = JSONObject(plotPreviewState)
            if (obj.optCleanString("collisionStatus", COLLISION_NA).trim().lowercase() == COLLISION_LANDED &&
                !hasCollisionCostSignal(worldChanges)
            ) {
                obj.put("collisionStatus", COLLISION_AVOIDED)
                val prevStreak = try {
                    if (!previousPlotPreviewState.isNullOrBlank())
                        JSONObject(previousPlotPreviewState).optInt("escalateStreak", 0).coerceIn(0, 3)
                    else 0
                } catch (_: Exception) { 0 }
                obj.put("escalateStreak", (prevStreak + 1).coerceIn(0, 3))
            }
            obj.toString()
        } catch (_: Exception) { plotPreviewState }
    }

    /** 碰撞落地代价信号：上轮正文经 6.5d 提取出的物理事实（受伤/损失/财富变化/负面社会资本）。 */
    internal fun hasCollisionCostSignal(worldChanges: WorldStateChanges): Boolean {
        if (worldChanges.healthChanges.isNotEmpty()) return true
        if (worldChanges.assetsRemoved.isNotEmpty()) return true
        if (worldChanges.wealthDescriptionUpdates.isNotEmpty()) return true
        return worldChanges.socialCapitalUpdates.any { update ->
            NEGATIVE_SOCIAL_KEYWORDS.any { update.description.contains(it) || update.type.contains(it) }
        }
    }

    private val NEGATIVE_SOCIAL_KEYWORDS = listOf(
        "怨", "敌", "仇", "恨", "恶名", "声望降", "声望受损", "关系破裂", "决裂", "戒备", "猜疑", "怀疑", "警惕"
    )

    /**
     * 导演B 前奏/前夕拖延续章门禁：上轮章节名仍是「前奏/前夕」类临界铺垫
     * （高潮未兑现），本轮强制本章直接进入目标高潮事件，禁止再次推迟。
     * 与 [buildDirectorChapterRhythmRule]（章节节奏状态机）正交：本门禁防「每次都是前奏」的
     * 跨轮无限延期，实测表现为买裙/试衣/群聊/私聊反复铺垫、派对连续两轮「前夕/前奏」。
     */
    internal fun buildDirectorDeferralGuard(prevDeferralCount: Int): String {
        if (prevDeferralCount < 1) return ""
        return """
### 前奏/前夕拖延续章门禁（强制，上轮章节已把高潮推到临界却仍未兑现）
上一轮章节名仍是「前奏/前夕」类临界铺垫，目标高潮事件已连续 ${prevDeferralCount.coerceIn(1, 99)} 轮未兑现。本轮**必须兑现高潮，禁止再次推迟**：
- 本章**必须直接进入目标高潮事件**（弧线方向锚定的核心事件：派对/摊牌/对决/仪式/关键会面等），该事件即本轮爽点主体，禁止再次以「前奏/前夕/准备/将来/随后/明天」类章节收尾或推迟；
- 已铺陈的张力/准备/欲望必须在此事件中爆发兑现（冲突碰撞/关系突破/代价落地/成果具象），禁止继续追加铺垫章节；
- 高潮事件按「章节节奏状态机」分期展开（关键事件逐场特写），未满3轮不收束。

"""
    }

    /**
     * 导演B 流程章压缩门禁：上轮章节名命中流程/位移类标记（前往/入住/安顿/参观等，见
     * [nextTransitStreak]）时，强制本章以实质冲突事件为主体，流程只作章内转场。
     * 与 [buildDirectorDeferralGuard]（前奏/前夕高潮拖延）正交：本门禁管「流程流水线」——
     * A 把入宗流程排成一步一章（测灵根→前往→入住→熟悉→拜师），位移/安顿/观光不承载戏剧价值。
     */
    internal fun buildDirectorTransitGuard(prevTransitStreak: Int): String {
        if (prevTransitStreak < 1) return ""
        val escalation = if (prevTransitStreak >= 2) {
            "- 已连续 ${prevTransitStreak.coerceIn(2, 99)} 章流程章：若弧线方向中下一里程碑仍属流程性质（赶路/安顿/熟悉环境），**直接跳过**到其后的冲突里程碑，弧线时间可一笔带过；\n"
        } else ""
        return """
### 流程章压缩门禁（强制，上轮章节名为流程/位移类）
上一章为前往/入住/安顿/熟悉类流程章——位移、安顿、观光不承载戏剧价值，禁止独占成章。本章**必须以实质冲突事件为主体**：
- 流程只作开场转场（至多 2 句带过），随后直接进入碰撞事件（麻烦/冲突/危机/机缘兑现任一）；
$escalation- chapter_title（章节名）必须反映本章核心碰撞事件，不得再以地点转移/安顿/参观流程命名。

"""
    }

    /**
     * 导演B 约定备战硬上限门禁：上轮已连续 ≥2 轮备战/倒计时（单位（年）以下约定「最迟第三轮进入」的硬上限），
     * 本轮强制直接进入约定事件，禁止再次备战/倒计时/准备。
     * 与 [buildDirectorDeferralGuard]（前奏/前夕拖延续章）正交：本门禁管「备战/倒计时逐日水文」（如六日倒计时）。
     */
    internal fun buildDirectorPrepGuard(prevPrepRound: Int): String {
        if (prevPrepRound < 2) return ""
        return """
### 约定备战硬上限（强制，上轮已连续 ${prevPrepRound.coerceIn(2, 99)} 轮备战/倒计时）
主角与相关方约定的未来事件（下周六聚会/三天后交易/一个月后生死战等，时间单位不足一年）已连续 ${prevPrepRound.coerceIn(2, 99)} 轮处于备战/倒计时。按「按天时间计划跳跃」第三轮硬上限，本轮**必须进入约定事件本体**：
- 本轮章节名/场景即约定事件当天（战斗/聚会/交易/会面现场），禁止再以倒计时/第N天/备战/准备/前奏/前夕收尾或推迟；
- 前几轮备战成果（修为/资源/布局）必须在本轮兑现为实质碰撞（冲突/关系突破/代价落地），禁止继续追加备战章节。

"""
    }

    /**
     * 导演B 探查代价结算门禁：连续 ≥2 轮以探查解密/推理为剧情核心时，
     * 强制本轮探查升级危险与代价（实质碰撞/越级结算/收获杠杆化），禁止原地无险解密水文。
     * 与 [buildDirectorDeferralGuard]（前奏拖延）/ [buildDirectorPrepGuard]（备战倒计时）正交：
     * 本门禁管「题材核心漂移」——单轮解密节点合规，连续多章推理接力把超凡冒险挤成查案文
     * （实测：连续三章硬核线索推理，无实力提升/无外部压力/无精彩冒险）。
     * 2026-08-30 口径弱化：从「解密环节一律消失」改为「探查须配代价结算」——门禁目的是
     * 防无险解密水文，而非禁绝探查题材（探查是合法冒险引擎，代价与收获对账即可）。
     */
    internal fun buildDirectorDeductionGuard(prevDeductionRound: Int): String {
        if (prevDeductionRound < 2) return ""
        return """
### 探查代价结算门禁（强制，已连续 ${prevDeductionRound.coerceIn(2, 99)} 轮以探查解密为剧情核心）
探查/解密线已连续 ${prevDeductionRound.coerceIn(2, 99)} 轮，本轮若继续推进，必须升级危险与代价，禁止原地解密水文：
- 本轮探查必须落地实质碰撞（被发觉/被围堵/陷阱/追杀/损失任一），无碰撞则主线切换回纵向成长或实力印证事件（突破/战斗/夺宝/机缘兑现），既有结论只以「已确认的事实」一句话引用；
- 主角越级触碰超纲因果的，按真实实力差距结算：抹除主角光环，引来对应等级的反派/势力追杀（按「麻烦配套解决路径」预留脱困或反杀出路）；
- 解密结论只作力量与收获的杠杆（兑现实力/资源/机缘），不得再以「获得新线索」本身作为轮次收获。

"""
    }

    /**
     * 导演B 结算窗口门禁：上一轮未落地任何危机/爽点（settleGap≥1）时，
     * 强制本章完成一次实质结算，禁止连续两轮纯铺垫。
     * 与 [buildDirectorDeferralGuard]（前奏拖延）/ [buildDirectorPrepGuard]（备战倒计时）/
     * [buildDirectorDeductionGuard]（解密跑偏）正交：本门禁管节奏下限——快节奏冒险游戏
     * 任意两轮内必须落地一次危机或爽点（2026-08-31 用户产品定位，防悬疑片式慢热）。
     */
    internal fun buildDirectorSettlementGuard(prevSettleGap: Int): String {
        if (prevSettleGap < 1) return ""
        return """
### 结算窗口门禁（强制，上轮未落地任何危机或爽点）
上一轮为纯铺垫轮（无危机落地、无爽点兑现，已连续 ${prevSettleGap.coerceIn(1, 99)} 轮）。本章**必须完成一次实质结算**，禁止继续铺垫/试探/观察：
- 危机结算（任一形态）：威胁真实落到主角头上并在本轮见到后果——出手/设局砸实/真实损失/被传唤/限期/关系破裂/被迫付出代价；「有惊无险、自查自清、事后无账」不算结算；
- 爽点结算（任一形态）：收获/打脸/突破/实力印证/资源到手/关系突破在本轮内兑现完成；
- 本章 step 必须为 2、3 或 4（进入冲突段或更高：冲突软形态记 step2，硬冲突/危机记 step3，高潮 step4），首节点直接进入碰撞，禁止再以纯观察/日常休整开头；satisfyingType 只填本轮兑现完成的类型，预演/铺垫中的爽点宁空勿假。

"""
    }

    /**
     * 导演B 避战升级令：上轮实质碰撞/威胁在正文中被化解/回避/旁置（escalateStreak≥1，由 B 的
     * collision_status 回判驱动代码计数，见 [nextEscalateStreak]）时，强制本章引入不可回避的升级危机。
     * 与 [buildDirectorSettlementGuard]（节奏下限）/ [buildDirectorLethalityRule]（烈度上限）正交：
     * 本门禁管「避战的代价」——上轮避战合法（实力差/庇护在场时嘴炮合理），但世界必须随之升级：
     * 冲突找上门（宏观势力碰撞波及）或意外强制卷入（微观剥夺退路），下轮真实肢体冲突不可回避。
     * 背景：2026-09-05 实测连续多章暗流博弈（演武场避战/伏杀旁置成消息），用户裁决补升级机制。
     */
    internal fun buildDirectorEscalationGuard(prevEscalateStreak: Int): String {
        if (prevEscalateStreak < 1) return ""
        val lastWindow = if (prevEscalateStreak >= 2) """
- **最后窗口**：已连续 ${prevEscalateStreak.coerceIn(2, 3)} 轮实质碰撞未落地——本章威胁必须真实见血或造成真实损失，主角必须付出实际代价，禁止任何形式的当场化解。
""" else ""
        return """
### 避战升级令（代码门禁，强制，已连续 ${prevEscalateStreak.coerceIn(1, 3)} 轮实质碰撞未落地）
上一轮规划的实质碰撞/威胁在正文中被化解/回避/旁置。本章**禁止再安排同强度的可回避对抗**（对峙/切磋/谈判/试探/拦截劝退），必须引入**不可回避的升级危机**，强制主角卷入真实肢体冲突或生存危机：
- 宏观升级：既有势力/威胁因主角已暴露的行为或底牌升级行动，冲突主动找上主角（围杀/夜袭/抓捕/上门清算/通缉封杀/势力碰撞波及任一形态）——须从弧线既有威胁线生长，禁止凭空新增势力；
- 微观强制：意外事件剥夺退路（突袭/事故/环境灾变/波及误伤），不给主角「要不要打」的选择权；
- 危机落点必须在主角身上，强度须明显高于被化解的那次，禁止写成远处新闻式背景事件（主角不在场的势力冲突不算落地）。
$lastWindow
"""
    }

    /**
     * 导演B 助力缺口门禁：已连续 ≥2 轮 plotAssist 空白（由 [nextAssistGap] 代码计数）时，
     * 强制本章安排一项实质助力——与危机不互斥，可以是危机中的转机（敌营内讧/追兵受挫/
     * 规则有利/余荫兑现/意外喘息窗口），助力改变主角处境而非取消冲突。
     * 上轮 step=4（高潮）豁免：高潮连发合法不泄压（gap 照计数，收束后首个非高潮轮即触发，
     * 与收获轮四面结算自然衔接）。
     * 与 [buildDirectorSettlementGuard]（节奏下限）/ [buildDirectorEscalationGuard]（避战代价）/
     * [buildDirectorLethalityRule]（烈度上限）正交：本门禁管四向平衡的助力向缺口——既有门禁
     * 全在危机侧加压，助力侧零对账导致开局连发危机零助力（2026-09-07 实测）。
     */
    internal fun buildDirectorAssistGuard(prevAssistGap: Int, prevStep: Int): String {
        if (prevAssistGap < 2 || prevStep == 4) return ""
        return """
### 助力缺口门禁（强制，已连续 ${prevAssistGap.coerceIn(2, 99)} 轮无助力）
已连续 ${prevAssistGap.coerceIn(2, 99)} 轮只加压未给助力（plot_assist 空白），四向失衡。本章**必须安排一项实质助力**，与危机不冲突——可以是危机中的转机（样例仅示范粒度，内容按本章剧情取材）。助力按五级优先阶梯取材（凭空感越低越优先，禁止顺手挑最省事的垫底形态）：
1. **自力/资质线（最优先）**：金手指能力妙用/天赋异变/顿悟突破/前期伏线资源变现/地形设伏反杀，或逃入特殊地带·安全区泄压（禁地边缘/宗门势力范围等追兵不敢深入的所在）——主体性最强、零凭空感；
2. **既有关系出手**：师傅/同门/已结善缘的侠士贵人出手（须已有关系铺垫或价值支点，无铺垫禁空降出手）；
3. **主角智谋制造**：离间挑拨/设局借刀（主角主动用计制造敌方内乱，区别于天上掉的被动内讧）；
4. **道具/技能变现**：前期伏笔道具/特殊技能在关键处生效；
5. **世界随机恩赐（垫底）**：被动内讧/巧合意外——最易显假，**禁连续两轮用同款**，仅当以上确实不可行才用。
- 危机中的转机样例：追杀中把追兵引入兽群或沼泽冲散（自力——地形观察变现）/ 用此前采买之物制造逃脱窗口（自力——资源变现）/ 激怒两派追兵互相火并（主角智谋）/ 同门师长赶到断后（既有关系，须有铺垫）；
- 助力是主角借用的杠杆，行动主体仍是主角，禁止本轮正向结果全部由助力者完成、主角只承接好处；
- 助力不取消冲突：本章该有的碰撞/张力门槛照常发生，助力改变的是主角的处境与筹码，不是把危机写没。

"""
    }

    /**
     * 导演A 助力资产盘点段（2026-09-07 保底发育线）：注入 A 弧线设计 systemPrompt（四向设计段之后）。
     * 盘点主角长线助力资产（师承/势力靠山/护道人/强力道具/够硬的金手指），全空（孤家寡人开局）→
     * 弧线前 1-3 章必须安排一个获得性节点（拜师/入宗/得宝/护道人/亲缘庇护任一），把「找到靠山」
     * 本身排成剧情线——保底发育时间，免遭小危机无限骚扰；节点照常带门槛与代价，非空降靠山。
     * 强者亲缘须配合理性（失散/封印/主角不知情），防「爹妈强为啥开局这么惨」的合理性坑。
     * 背景：实测开局三连危机零助力——主角零长线资产+弧线层无人安排获得节点，B 轮级只顾加压。
     */
    internal fun buildDirectorAssistAssetInventory(): String = """
**主角助力资产盘点（弧线设计前置，强制）**：设计弧线方向前，先盘点主角当前的长线助力资产——师承/势力靠山/护道人/强力道具/够硬的金手指（以「金手指设定」节注入为准，未注入视为弱或无）——任一有则注明其在弧线中的兑现位置；**全部为空（孤家寡人开局）→ 弧线前 1-3 章必须安排一个获得性节点**：拜强者为师/加入强力势力/获得强力道具/护道人现身/发现亲缘庇护（强者父母兄姐）任一形态，把「找到靠山」本身排成剧情线——保底主角的发育时间，禁止弧线覆盖期主角全程孤军、被小危机反复骚扰而无长线翻身计划。获得性节点照常带门槛与代价（助力价值导向/白捡后置代价同款纪律），不是空降靠山；亲缘庇护须配合理性（失散/封印/主角尚不知情任一），禁止凭空冒出无所不能的亲戚。

"""

    /**
     * 导演A 本章舞台清单规则（scene_roster，2026-09-08 选角/布景前移）：
     * A 每轮输出下一轮的舞台结构名单（场景/登场角色/势力到场/在场关键物），随弧线产物传入 B 作选角默认边界——
     * B 从「决定谁来」降为「在名单内分配动机与冲突」，卸掉选角布景认知负载。
     * 纪律：名单非调度（禁事件编排/台词/动作设计）；新增计入「新要素限制」配额并锚定已有素材；
     * 无把握输出空串（fail-open，B 自主选角）。产物仅导演层可见，主 LLM 不可见（同副本/金手指设定口径，防泄底）。
     */
    internal fun buildDirectorSceneRosterRule(): String = """
### 本章舞台清单（scene_roster）[P1]
输出下一轮（本章）的舞台结构名单，与弧线首节点/推进里程碑对齐（首节点所在场景即本章场景）：
- 场景：本章发生地点（1处，优先复用已有地点或当前场景的自然延续）
- 登场角色：本章在场具名角色名单（取自「当前场景 NPC」与既有角色；新登场须写明到场理由）
- 势力到场：本章在场的势力/组织及到场姿态（明面/暗中/波及）
- 在场关键物（可选）：影响本章冲突的关键道具/线索
**名单纪律（强制）**：只写「谁/什么到场、以什么姿态」，禁止事件编排、台词、动作设计（本章如何演绎归剧情指导与正文）；新增角色/势力计入「新要素限制」配额并锚定已有素材；无把握或与上轮无变化时输出空字符串""，禁止硬凑。

"""

    /**
     * 导演A 弧线剧情标签规则（arc_tags，2026-09-08 剧情核心/爽点主张）：
     * A 从热门剧情标签菜单为本弧线选 2 个标签作戏剧脊骨，plot_direction 围绕标签展开；
     * 标签随弧线产物传入 B 作章节推进的正信号（既有门禁全为负信号：禁拖/禁口水/禁无进展）。
     * 稳定性：A 每轮重跑，弧线推进期强制沿用上组标签（上组标签/近期已用寄生 plotPreviewState
     * 的 arcTags/arcTagHistory 回灌）；换签避开近期已用（近2弧）。菜单按题材分流（超凡池/现代池）。
     * 产物仅导演层可见，主 LLM 不可见（同 scene_roster 口径，防泄底）。
     */
    internal fun buildDirectorArcTagRule(
        prevArcTags: String,
        usedArcTags: List<String>,
        tagList: String?
    ): String = buildString {
        append("### 弧线剧情标签（arc_tags）[P1]\n")
        append("从下方热门剧情标签菜单挑选2个作为本弧线的爽点主张（戏剧脊骨），剧情弧线方向围绕这组标签展开（与「剧情核心标签骨架」配合：骨架定结构优先级，弧线标签定爽点主张）：\n")
        append(com.ai.stargglechat.data.util.GenrePromptConfig.getArcTagMenu(tagList)).append("\n")
        append("选择规则：\n")
        append("1. 两标签组合须能支撑完整弧线节奏——既有可铺垫蓄势的张力，也有可落地兑现的爽点；「一个蓄势型+一个兑现型」是常见配法（扮猪吃虎→人前显圣、明珠蒙尘→慧眼识珠、祸水东引→坐收渔利、误会重重→破防告白），但非强制分类：同型组合只要整体覆盖蓄势与兑现两阶段同样合格（幕后黑手+全员内鬼双线布局、误会重重+相爱相杀双线拉扯）；仅纯铺垫无兑现、或纯兑现无铺垫的组合不合格\n")
        append("2. 标签须匹配当前世界观、主角实力坐标与可登场角色（如「王者归来」须有旧日身份可归、「后妈迫害」须有家庭结构、「白月光」须有情感前史可挖），禁止硬凑\n")
        append("3. 弧线稳定（强制）：下方「当前弧线标签」仍处推进期（弧线方向延续、高潮未兑现）→ 必须原样沿用，禁止中途换签；仅当上组标签已兑现完成、开启新弧线时才换选\n")
        append("4. 换选时避开「近期已用标签」\n")
        append("5. 标签是弧线级主张非单轮任务，具体演绎交由正文；禁止输出菜单与当前标签之外的自造标签\n")
        if (prevArcTags.isNotBlank()) {
            append("当前弧线标签：").append(prevArcTags).append("（处于推进期须沿用）\n")
        }
        if (usedArcTags.isNotEmpty()) {
            append("近期已用标签：").append(usedArcTags.joinToString("、")).append("（换签时避开）\n")
        }
        append("输出格式：\"arc_tags\":\"标签A、标签B\"\n\n")
    }

    /**
     * 导演B 舞台清单注入节（2026-09-08）：注入 A 的 scene_roster 作选角/布景默认边界。
     * 缺失/空返回 ""（fail-open，B 照旧自主选角，仿 mechanism_flags 白名单哲学）。
     * 名单是边界不是走位表：character_motivation 覆盖名单内角色（可裁与本章冲突无关者），
     * 增补仅限「当前场景 NPC」既有角色并写明到场理由；动机/goal/stakes 与冲突编排仍归 B（防完形填空回潮）。
     */
    internal fun buildDirectorStageRosterSection(sceneRoster: String?): String {
        val roster = sceneRoster?.trim().orEmpty()
        if (roster.isEmpty()) return ""
        return buildString {
            append("## 本章舞台清单（A 预设名单——选角/布景默认边界）\n")
            append(roster).append("\n")
            append("登场角色以名单为基准：character_motivation 须覆盖名单内的在场角色（按本章张力分配动机/goal/stakes，可裁掉与本章冲突无关者）；world_brief 场景以清单为准；缺人仅可从「当前场景 NPC」既有角色增补并写明到场理由。名单不是走位表——本章冲突编排仍由你自主设计。\n\n")
        }
    }

    /**
     * 导演B 主角行动计划注入节（2026-09-08 目标轴心接线）：注入 DB 落库的上一轮复盘（C）产物
     * player_plan（1主线+≤2次线，默认稳定），B 的 chapter_goal/plot_assist/highlight_moment
     * 从此有主角目标坐标系（此前全链路只有 A 与主 LLM 消费计划，B 在盲选助力/高光）。
     * 缺失/空返回 ""（首轮/复盘未产出，不注入防噪音）。只读轴心——计划更新权在 C，B 禁擅自改写目标。
     */
    internal fun buildDirectorPlayerPlanSection(playerPlan: String?): String {
        val plan = playerPlan?.trim().orEmpty()
        if (plan.isEmpty()) return ""
        return buildString {
            append("## 主角当前行动计划（目标轴心，只读——计划更新权在复盘，禁止本章指导擅自改写目标）\n")
            append(plan).append("\n")
            append("本章 chapter_goal 与 plot_assist 优先锚定该计划主线的推进（或对其制造阻力），计划 next_step 与弧线首节点一致；highlight_moment 与计划脱钩时须对准用户核心欲望线，禁止本章与主角目标完全无关。\n\n")
        }
    }

    /**
     * 导演B 弧线剧情标签注入节（2026-09-08 剧情核心接线）：注入 A 选定的本弧线爽点主张标签，
     * B 每章围绕「蓄势累积或兑现落点」推进——既有门禁全为负信号（禁拖/禁口水/禁无进展），此为正信号主张。
     * 缺失/空返回 ""（fail-open，B 照旧，仿 scene_roster 口径）。软锚起步：注入口径 + 终检软性条，
     * 观察后再议硬化。标签是结果主张非编排指令（防完形填空回潮）；与既有门禁/机制冲突时机制优先。
     */
    internal fun buildDirectorArcTagsSection(arcTags: String?): String {
        val tags = arcTags?.trim().orEmpty()
        if (tags.isEmpty()) return ""
        return buildString {
            append("## 弧线剧情标签（A 选定的本弧线爽点主张）\n")
            append("标签：").append(tags).append("\n")
            append("使用口径：\n")
            append("- 弧线级主张非单轮任务：本章推进其一即可——或为蓄势型标签累积条件，或为兑现型标签制造/逼近落点；禁止章内强兑（完整兑现须落在高潮轮）\n")
            append("- 与既有门禁/机制冲突时（结算窗口/助力缺口/伏笔链路/副本/金手指），机制优先，标签让路\n")
            append("- 本章事件须让读者感到「朝标签主张又近一步」；与两个标签完全无关即不合格（标签是结果主张，冲突编排仍由你自主设计）\n\n")
        }
    }



    /**
     * 导演B 金手指节奏门禁（三态）：金手指推进节奏与上一轮突破事件联动。
     *
     * - 无金手指 → 空串（无金手指文章不构造，阶段性助力归 A-ALLY）；
     * - 上轮境界突破（代码侧回写 gf_breakthrough）→ 强制揭示/解锁二选一落地，禁突破轮金手指零响应；
     * - 有金手指常规轮 → 一句话铺设暗示（详细排期输入在「金手指设定」节，此处不重复）。
     * 与 [buildDirectorSettlementGuard]（节奏下限）/[buildDirectorDeductionGuard]（题材漂移）正交：
     * 本门禁管来历线推进节奏——排期真源是 growth_path 与 layers。
     */
    internal fun buildDirectorGoldenFingerGuard(prevGfBreakthrough: Boolean, hasGoldenFinger: Boolean): String {
        if (!hasGoldenFinger) return ""
        if (prevGfBreakthrough) {
            return """
### 金手指突破响应（强制，上轮主角境界/实力突破）
主角上轮完成境界/实力突破，本章金手指必须有实质进展（对照「金手指设定」的成长路径排期，任一形态落地）：
- 揭示：来历线推进一层——foreshadowing_recycle 回收金手指来历伏笔，该条附 unlock（本轮解锁功能一句话）与 unlock_layer（层序号），正文演绎揭开一段来历真相；
- 解锁：金手指因突破显现新用法/新形态（与硬功能机制/成长路径衔接），本章指导落实该功能首次生效；
- 二者必落其一，禁止突破轮金手指零响应（成长依赖断档）；禁止一轮倒出多层来历真相。

"""
        }
        return """
### 金手指铺设（常规节奏，低频）
本章可按「金手指设定」的成长路径酌情铺设来历暗示（一闪而过的异象/他人觊觎/传闻线索任一），无合适窗口则不安排，禁止强行插入打断本章主线。

"""
    }

    /**
     * 导演A 阶段弧线方向特别要求：按上一轮节奏 step 注入对应阶段的弧线方向硬约束。
     *
     * step=4 高潮期：弧线方向末尾轮禁止引导结束高潮——高潮须停留3-8轮详细展开（关键事件逐场特写），
     * 未满3轮禁收束，超8轮应收束。step=1 休整期：承载/平淡二分，禁止压缩与纯铺垫。
     * 抽为可测 internal fun（原先内联于 extractDirectorOutline，无测试覆盖）。
     *
     * @param prevStep 上轮节奏 step（1休整/2探索/3冲突/4高潮）
     * @param prevDuration 上轮该 step 已持续轮数：step=4 时判定高潮是否满3轮；
     *                    step=2 时判定探索是否停滞（≥3 轮触发执行推力）；legacy 缺失时由调用方归 1
     * @param prevSatisfyingType 上轮 satisfyingType（用于 step=2 识别非冲突型爽点的探索循环，
     *                          非冲突型只允许持续1轮，触发强制升级执行推力）
     */
    internal fun buildDirectorPhaseOutlineHint(
        prevStep: Int,
        prevDuration: Int,
        prevSatisfyingType: String = "",
        isModern: Boolean = false
    ): String {
        if (prevStep == 2) {
            // 探索期执行推力：非冲突/碰撞/打斗型爽点（悬疑/试探/调查/情报等）只允许持续1轮弧线方向。
            // 上轮满足条件时强制本轮弧线方向升级为实质爽点，杜绝无限「再查一轮」。升级落点按流派分流：
            // 超凡优先修炼突破（修炼优先·资源最大化），现代无修炼体系，直接升级为冲突/对抗。
            val nonConflictSatisfying = prevSatisfyingType.isNotBlank() &&
                com.ai.stargglechat.data.util.GenrePromptConfig.isNonConflictSatisfyingType(prevSatisfyingType)
            val explorationStalled = prevDuration >= 3
            if (nonConflictSatisfying || explorationStalled) {
                val reason = when {
                    nonConflictSatisfying && explorationStalled ->
                        "上轮爽点为「$prevSatisfyingType」——非冲突/碰撞/打斗型（悬疑/试探/调查/情报等），且探索已持续${prevDuration}轮"
                    nonConflictSatisfying ->
                        "上轮爽点为「$prevSatisfyingType」——非冲突/碰撞/打斗型（悬疑/试探/调查/情报等），只允许持续1轮"
                    else ->
                        "探索已持续${prevDuration}轮"
                }
                val reasonSuffix = if (nonConflictSatisfying) {
                    if (isModern) "非冲突/碰撞/对抗型爽点只允许作为1轮弧线方向的剧情润滑剂，禁止连续「再查一轮」式悬疑/调查循环。"
                    else "非冲突/碰撞/打斗型爽点只允许作为1轮弧线方向的剧情润滑剂，禁止连续「再查一轮」式悬疑/调查循环。"
                } else {
                    if (isModern) "探索停滞多轮，须立即以冲突/对抗/事件引爆当前探索线，禁止继续平缓追加线索。"
                    else "探索停滞多轮，须立即以冲突/碰撞/战斗引爆当前探索线，禁止继续平缓追加线索。"
                }
                val upgradeBullets = if (isModern) {
                    """
- 弧线方向至少1个里程碑是直接冲突/对抗/关键摊牌/事件引爆，主角主动出击或被迫卷入正面碰撞；
- 已收集的线索/情报/伏笔必须兑现成代价或冲突引爆（威胁逼近/对方发难/当面对质/矛盾激化），禁止仅新增消息再让主角继续调查；
- 若主线确需继续调查，必须升级为「带着威胁性代价的调查」（被盯上/限期/触发警觉/线索反噬），而非平缓追加线索。
"""
                } else {
                    """
- **优先升级落点 = 修炼突破**：主角存在生存压力/实力需求、资源充足且境界壁垒可破，且无未兑现的紧急调查/线索主线时，优先按「修炼优先·资源最大化」安排修炼/闭关/突破（可占弧线前1-2轮）；
- **否则升级为冲突/碰撞/战斗等实质爽点**：弧线方向至少1个里程碑是直接碰撞/对抗/战斗/关键摊牌，主角主动出击或被迫卷入正面冲突；
- 已收集的线索/情报/伏笔必须兑现成代价或冲突引爆（威胁逼近/敌人发难/当面对质/生死关头），禁止仅新增消息再让主角继续调查；
- 若主线确需继续调查，必须升级为「带着威胁性代价的调查」（被跟踪/限期/触发敌方警觉/线索反噬），而非平缓追加线索。
"""
                }
                return "\n### 探索期执行推力（强制升级）[P0]\n" +
                    "$reason。$reasonSuffix\n" +
                    "本轮弧线方向必须**强制升级，打破探索/调查循环**：\n" +
                    upgradeBullets.trimEnd() + "\n"
            }
            return ""
        }
        if (prevStep == 3) {
            val crisisTierText = when {
                prevDuration <= 2 ->
                    "冲突段（第${prevDuration}轮）：本轮必须加剧升级（进入危机段）或当场了断（敌人认怂——如认出主角身份/更大靠山——或摊牌收场），禁止同级拉扯；结局分支择一落地：胜=新增敌人信息伏笔/平=新增配角隐秘伏笔/负=强制引入更强助力或兑现主角已安排伏笔。"
                prevDuration <= 5 ->
                    "危机段（第${prevDuration - 2}轮，危机最多3轮）：压中带爽（主角斗不过时张力本身就是爽），允许细节埋临时钩子生成新助力（下轮兑现）；结局优先级：胜（收获大于付出）> 惨胜（付出≈收获）> 完胜（慎用，碾压说明危机是假的）> 负（逃命，只允许危机末轮=冲突·危机段总连续第5轮，且强制埋入反杀/涅槃伏笔助力）。"
                else ->
                    "冲突/危机段已超硬上限（5轮）：本轮弧线方向必须了断——进入高潮（step=4）或当场收场，禁止继续拉扯。"
            }
            return """
### 危机期弧线方向特别要求（五段循环②③段）
上轮节奏 step=3（冲突/危机段），已持续 ${prevDuration} 轮：
- $crisisTierText

"""
        }
        if (prevStep == 1) {
            val setupCapNote = if (prevDuration >= 2) {
                "铺垫/收获段已连续 ${prevDuration} 轮（硬上限2轮），本轮弧线方向必须引入冲突（step=2/3），禁止继续铺垫。"
            } else ""
            return """
### 铺垫/收获期弧线方向特别要求（五段循环①⑤段，强制1轮、至多连续2轮）
休整期即五段循环的铺垫/收获段，每轮都应让用户感到"有事正在发生"，而非"今天又平静地过去了"：
- **铺垫轮**：高强度信息密度（新线索/新情报/新规则/新视野）或高浓度情绪生活（关系推进/情绪冲击）二选一，并强制生成低级钩子作为下一段冲突引子；主体是当下互动（修炼/交易/整理/社交，自带获得感低爽点），剧情推进元素通过该互动的参与者/物品/组织渠道延申，禁止"听到传闻"式纯铺垫轮次
- **收获轮**（高潮收束后第一轮）：四面结算，逐项落到具体人物/物品/动作，禁止口号总结——①资源变现：高潮所得至少一项转化为落地提升（超凡=境界/技能/体质/异能/功法/装备；都市=清点盘点变现为实力/资源/地位/人脉）或写明成长路径，「到手了」不算完成，须写出变强/变厚在哪；②心态留痕：高潮经历给主角心态留下具体变化（敬畏/自信/责任加重/对短板的清醒），以行为选择体现，禁内心独白式口号感悟；③关系结算：盟友/旁观者立场共鸣（声望上涨/主动靠拢/结盟意向）或矛盾加剧（忌惮/觊觎/结仇升级），落到具体人物与阵营；④善后填平：盟友/配角损失补偿、暴露短板的补救动作、高潮根因追究至少处理一项，未清账目排期不勾销；+收获阴影钩子（被杀敌人引来麻烦/新物品关联机遇或危险/暴露的信息招惹麻烦）
- **平淡休整禁止**：快速落到有当下爽点的交互场景，不为压缩而压缩（连接性动作不成节，同「弧线方向规则」）
$setupCapNote
"""
        }
        if (prevStep == 4) {
            val tierText = when {
                prevDuration < 3 ->
                    "**N < 3（高潮未满3轮）**：弧线方向全部覆盖轮（含末尾轮）必须停留在高潮剧情详细展开——对关键事件逐场特写（蓄势/交锋/揭穿/兑现的具体动作、情绪爆发、关键人物反应、战果/成果具象呈现），每轮只推进高潮的一个特写场景。**严禁末尾轮引导高潮结束/收束/结局，严禁末尾里程碑连回新剧情线或引入新一轮计划**——末尾轮须是下一关键事件的特写预告，把张力推向临界而非释放。"
                prevDuration <= 8 ->
                    "**3 ≤ N ≤ 8（高潮已足额展开）**：末尾轮方可安排高潮的自然收束（阶段性成果具象 + 1-2句过渡进下一阶段），但仍以高潮现场为主。收束后下一章即收获轮（四面结算：资源变现/心态留痕/关系结算/善后填平），弧线方向可预埋善后补偿与根因追究素材。"
                else ->
                    "**N > 8（高潮超上限）**：末尾轮必须收束当前高潮，连回既有剧情线并为后续留衔接钩子，防止高潮无限拖延。下一章即收获轮（四面结算：资源变现/心态留痕/关系结算/善后填平），弧线方向按此编排。"
            }
            return """
### 高潮期弧线方向特别要求（强制，当前处于高潮阶段时生效）
当前高潮阶段已持续 ${prevDuration} 轮（上轮节奏 step=4, duration=${prevDuration}）。高潮是欲望兑现的高密度现场，必须停留3-8轮详细展开后才允许收束：
- $tierText

"""
        }
        return ""
    }

    /**
     * 导演A 信息差·套路框架 [P1]：认知差→即时冲突的设计约束 + 精选套路库 + 收益闭环。
     *
     * 与四向设计正交：四向管「压力→推动→阻力→收获」的情绪/结构弧，本块管「认知差→冲突」的生成机制。
     * 数据源：对照「当前场景 NPC」中每个NPC的「对用户印象」（该NPC对主角的**主观认知**，可过时/误判/
     * 被误导）与「用户状态」（主角真实实力/财富/身份/金手指/道具）——两侧差距即信息差。
     * 与伏笔配合：套路消费伏笔——暗牌亮出即伏笔回收，复用「伏笔回收排期」。
     */
    internal fun buildDirectorSchemeDesign(): String = """
### 信息差·套路框架 [P1]（认知差→即时冲突）
对照「当前场景 NPC」中每个NPC的「对用户印象」（该NPC对主角的主观认知，可过时/误判/被误导）与「用户状态」（主角真实实力/财富/身份/金手指/道具），用两侧认知差距设计冲突；**每个信息差冲突必配收益闭环**：
- **Type A 主角藏强·踩坑自爆**：反派/配角按旧印象低估主角（以为弱/单人/无后台），主动设套/嘲讽/围杀/勒索 → 主角亮出对方预料之外的底牌反杀碾压 → 情绪反转后安排**配角观众提供情绪价值**（震惊/后怕/悔恨/信服）+ **反派掉落资源利益**（财物/情报/功法/地盘/势力/线索任一类）
- **Type B 主角失算·受创暗线**：反派握有主角不知道的关键信息（隐藏实力/靠山/布局/暗子/底细）→ 主角设套反被算计 → 受伤/吃瘪/亡命 → 必配**候补暗线**提供情绪价值（旧盟友/暗中贵人/故人/承诺兑现）与**实力提升**（顿悟/功法/机缘）作为补偿——暗线须有既有铺垫与价值支点（见「助力价值导向」）
- **双向同时信息不对等**：允许双方都误判——主角设套、反派也设套，按信息差大小定吃亏方向；主角受损时仍保留翻盘暗线，禁止单向碾压至死
- **信息差素材**：主角实力（藏强/藏弱）、势力背景、声望、人脉、道具/金手指、最新突破、伪装身份——任何超出该NPC认知的主角已知有利信息；**认知差须有合理来源**（旧印象/传闻/主角伪装/情报滞后/被误导），禁止凭空假设NPC不知道
- **NPC 侧表里落差（第二方向）**：认知差不只在「NPC 看主角」，也在「主角/用户看 NPC」——每个 NPC 可有**表层人设**（众人眼中的样子：道貌岸然的正道/和蔼可亲的村长/侠肝义胆的邪修/普通学生）与**真实身份与动机**（暗中作恶/神明分身/隐藏传承/顶级杀手/修仙世家弟子）两层；用表层与真实的落差设计即时冲突：伪善者暴露遭反噬、表里错位者被误判后反转、隐藏身份在关键时点曝光重构前情。NPC 真相须有合理来源与既定铺垫（角色背景/伏笔 C-SECRET/传闻与行为痕迹），禁止凭空给 NPC 安隐藏身份而正文无落地
- **与伏笔配合**：信息差冲突可同时作为伏笔埋设/回收场景——暗牌亮出即伏笔回收，复用「伏笔回收排期」
**套路模式库（可选参考，不限于此）**：扮猪吃虎（藏弱诱敌踩坑）/怀璧其罪·扮弱（携宝装软柿子，贪婪NPC起意劫杀→被碾压）/暗牌反杀（有对方不知道的底牌/靠山/道具，设套时反将一军）/深藏不露（低阶身份混入高阶圈，关键时暴露实力）/将计就计（识破下套，引君入瓮）/绝境翻盘（信息劣势受创→暗线/成长翻盘）/道貌岸然（表面正派背地奸邪，伪善暴露遭众叛亲离）/表里错位（看似邪恶实则藏善，主角误判后反转改观/联手）/隐藏身份曝光（NPC 真实身份在关键时点揭晓，重构此前情节）

""".trimIndent()

    /**
     * 导演B 信息差执行 [P1]：弧线方向设计了「信息差套路」后，本轮执导按收益闭环落地。
     *
     * 数据源同 A：「当前场景 NPC」中每个NPC的「对用户印象」是该NPC**自己的认知**，不是真相——
     * 正文按其认知演绎其行为（误判/低估/被伪装误导），真实信息只经「用户状态」与主角行动揭示。
     * 与 A [buildDirectorSchemeDesign] 配对：A 设计信息差冲突，B 执行收益闭环（含终检第10条自检）。
     */
    internal fun buildDirectorSchemeExecution(): String = """
### 信息差执行 [P1]
弧线方向设计了「信息差套路」时，本轮执导按收益闭环落地；未设计时不强制，但**不得把NPC认知当真理**——该NPC的「对用户印象」是它自己以为的，正文按其认知演绎其行为（误判/低估/被伪装误导），真实信息只经「用户状态」与主角行动揭示：
- **Type A（主角藏强）**：执行"反派按旧印象踩坑→主角亮底牌反杀→情绪反转"三段，反转后安排**配角观众情绪价值** + **反派资源利益**至少一项（纳入节拍/核心锚点）
- **Type B（主角受创）**：执行"反派暗牌算计→主角受伤/吃瘪→候补暗线出手"三段；暗线须是既有铺垫角色/资源，且其助力须满足「助力价值导向」价值支点（禁止天降无条件贵人），补偿**情绪价值** + **实力提升**至少一项
- **Type C（NPC 表里落差）**：执行"表层人设误导主角/用户→真实身份与动机在关键时点暴露→反转闭环"三段：伪善者暴露遭反噬（配角观众情绪价值/众叛亲离）、表里错位者误判后反转（改观/释然/联手）、隐藏身份曝光重构前情；暴露须有既定铺垫（角色背景/伏笔 C-SECRET/行为痕迹），禁止临场硬给身份
**信息差闭环自检**：Type A只踩坑无情绪反转/资源掉落、Type B只受创无暗线补偿、Type C只暴露无反转闭环 → 不合格重写

""".trimIndent()

    /**
     * 导演B 威胁处理三选一 [P0]：堵「高权差 NPC 怀疑/觊觎主角却无理由不出手」的逻辑崩塌
     * （实测：元婴修士怀疑主角携重宝，主角自称凡人即被放过——口头声明不是豁免理由）。
     *
     * 与 [buildDirectorSchemeExecution] 配对：信息差管「认知差→冲突」，本块管「实力差→威胁的合法处理」。
     * safety_core（主角安全垫）是本规则的落地字段：不出手的豁免理由必须引用真实安全垫。
     */
    internal fun buildDirectorThreatResponseRule(): String = """
### 威胁处理（代价结算制）[P0]
高权差角色面对疑似弱势的主角（怀疑携宝/起杀心/可劫夺）时，威胁默认落地为真实动作——出手/设局/盯梢/限期/勒索任一形态（威胁按真实烈度落地，杀心已起时烈度上限=击杀，见「生死对立·击杀授权」；「非必死」指主角侧有脱困出路——按「麻烦配套解决路径」给出路，出路=主角脱困/反杀/逃离，不是威胁自行消失或对手手下留情）；
主角想免于威胁，须在剧情中挣到豁免（场景规则/靠山庇护/忌惮重宝背后势力/等价利益），豁免须有现场经营的构建过程；起疑暂不动手时必须配套后续动作（盯梢/试探/验证/布网/跟踪），禁止写「可疑但风平浪静」的假威胁。
**伪装与探查对照**：NPC 探查能力与其境界/职能挂钩（灵识/神识/仪器/档案/传闻）。主角伪装（扮弱/隐藏身份/藏宝）只在探查手段够不着的场景成立；气息/破绽藏不住时 NPC 须有反应（起疑/试探/验证动作），禁止无视破绽照常行事

""".trimIndent()

    /**
     * 导演A/B 生死对立·击杀授权 [P0]（仅非现代题材注入）。
     *
     * 口水仗根因修复：规则层此前只有「威胁/碰撞/危机」烈度要求，无一处授权「角色会真下杀手」，
     * flash 面对高烈度要求与软出口（搁置/非必死/点到为止）时永远挑软的——实测几十轮冲突
     * 全为口水仗。服务端 propmt.py 根基准则已落同款授权（正文层），本块是导演层同源锚：
     * A 规划弧线敢把冲突推到生死级，B 执导不软化，正文按服务端根基准则落地。
     *
     * 与 [buildDirectorThreatResponseRule] 配对：威胁处理管「威胁的合法处理」，本块管
     * 「生死对立时冲突烈度上限=击杀」。现代现实题材（法律/世俗后果有效）不注入——
     * 按其世界规则运转，击杀授权不适用。
     */
    internal fun buildDirectorLethalityRule(isModern: Boolean): String {
        if (isModern) return ""
        return """
### 生死对立·击杀授权 [P0]
本作为架空世界叙事，不受现实世俗道德束缚：当局势走到生死对立（意图不可调和/已经见血/一方明确要置对方于死地），对立双方均可毫不犹豫以击杀对方为目标——NPC 对主角如此，主角对敌亦如此：
- **禁止无理由手下留情**：留活口须有当场理由（要逼问/对方献出更大利益/活口有用途），「心软/对方身份重要/气氛到了」不算理由
- **禁止强行降冲突烈度**：已到见血的局势，禁止退化为对峙叫阵、点到为止、恰好被外人打断收场
- **禁止为了安全回避合理的生死决死博弈**：按真实实力差与利益冲突推演，该见血就见血，禁止把死斗改写成比试/赌约/讲道理
- 与「威胁处理（代价结算制）」联动：威胁烈度按真实后果评估（见 safety_core），杀心已起的威胁烈度就是「杀」，不因对方是主角而降档——主角活下来靠 safety_core 的真实反制资本或付出真实代价，不靠对手留情
- **边界**：主角死亡结局仍受「章节节奏状态机」负结局门禁约束（逃命=仅冲突·危机总连续第5轮允许，强制埋反杀/涅槃伏笔）；配角/NPC 之间生死相杀不受轮数门禁限制

""".trimIndent()
    }

    /**
     * 导演B 弱势期冲突形态阶梯（仅非现代题材注入）。
     *
     * 冲突形态坍缩修复：主角境界不足以正面硬撼对手时，B 的安全逻辑（主角死受负结局门禁 +
     * 凡人一碰就碎）会把一切冲突降级为言语交锋——实测超凡世界连续 7 章全程嘴炮。根因不是 B 软，
     * 是它手里「不死人」的合法冲突形态只剩嘴炮一种。本块给足阶梯：主角可以挨打、可以逃、
     * 可以输面子赢里子——只要不死就不触负结局门禁；嘴炮是最低形态，禁连续多章唯一化。
     * 与 [buildDirectorLethalityRule]（烈度上限）配对，与「避战升级令」衔接（避战必须付代价）。
     */
    internal fun buildDirectorUnderdogConflictRule(isModern: Boolean): String {
        if (isModern) return ""
        return """
### 弱势期冲突形态阶梯（超凡世界主角实力不足期适用）
主角境界/实力不足以正面硬撼对手时，冲突形态按以下阶梯选择，**禁止一律降级为言语交锋**——嘴炮是最低形态，不得连续多章作为唯一冲突形态：
1. **处境险境**：逃/躲/藏/借地形周旋，必须带实质代价（受伤/折损资源/暴露行踪/连累他人任一）；
2. **借势反制**：在规则/裁判/任务/庇护框架下过招（比试/考核/赌约/执法队在场），可输面子赢里子；
3. **受辱记仇**：当场力不能敌忍下，写明记账（对方蔑视/埋下杀意/结下仇怨），延迟回收；
4. **意外互角**：环境异变/第三方搅局形成的短暂平手或脱身。
主角可以挨打、可以逃、可以败——只要不死即不触负结局门禁；避战必须付代价（上轮避战已触发「避战升级令」时按其执行）。

""".trimIndent()
    }

    /**
     * 新角色主体性锚（A/B 共享，2026-09-10）。
     *
     * 实测：脑洞催化剂引入的新 NPC 是"木桩子"——赠药老者/递消息的引路人/说完指点的贵人，
     * 发完即走、下轮再无线索。根因是脑洞这条通道只问功能不问角色：A 的催化剂语法是
     * 「谁×如何影响主角」（在源头就把人写成影响主角的手段），B 的激活只要求织入 event_analysis；
     * 而 character_motivation 的「每名有名字的角色」要求与「引入新角色须流畅衔接」都只覆盖到场的
     * 合理性（衔接性），不管其自身欲望与代价（主体性）——新角色正好从这条缝漏过，也进不了
     * [nextPendingNpcStakes] 的赌注链（该链只从 characterMotivation 提取）。
     *
     * 口径：只约束**具名新角色**，无名路人/背景人群豁免（避免"切场景需要个跑腿的"也被拖进动机链）；
     * 与「助力价值导向」正交——那条管助力者**为何帮主角**（价值支点），本条管角色**自己是谁**。
     * 单一权威：A（[extractDirectorOutline] 脑洞池）与 B（[extractDirectorPreview] 脑洞激活）
     * 同源注入，禁止各自改写。
     */
    internal fun buildNewCharacterSubjectRule(): String = """
### 新角色主体性（具名新角色须自带动机与代价）[P1]
催化剂/新剧情引入**具名新角色**时，他不是完成某个功能的工具，而是"自己也有事要办的人"：
- **写法**：写他"要什么×为什么×如何与主角交换或碰撞"（自身的欲望/执念/利益/顾忌），而不是"他给主角什么好处"——把人降格成催化剂载体不合格
- **落地**：该角色须写入 character_motivation（motivation/goal/stakes 齐备，赌注按阵营口径分写）；只写到场理由、不给自身动机不合格；他送出的东西/欠下的人情/暴露的意图都应是其自身计划的副产品，不得凭空献殷勤（受「助力价值导向」约束）
- **反面样例（不合格）**：赠药老者给药即走、递消息的路人甲说完没影、贵人一句指点后消失——"发完即走"的功能位
- **豁免**：无名路人/背景人群不受本条约束（递消息的路人、围观群众、通报的杂役照旧可用）；本条只认"有名字"的角色
- 新角色优先从既有 NPC 取材（计入「新要素限制」配额）

""".trimIndent()

    /**
     * 导演A 情绪拉扯·内心冲突 [P1]：道德两难/情感纠葛设计框架。
     *
     * 与信息差正交：信息差管「认知差→即时冲突」（人知我不知），本块管「内心冲突→拉扯张力」
     * （同一选择里两股力量反向打架）——具象化四向设计的「内心阻力」，配落点避免无限拉扯。
     * 与伏笔 M-CLIMAX（名场面情感线）配合：情绪拉扯可为名场面铺垫底色。
     */
    internal fun buildDirectorEmotionTugDesign(): String = """
### 情绪拉扯·内心冲突 [P1]（同一选择里两股力量反向拉扯）
用于主角或关键NPC面临**道德两难/情感纠葛**时设计拉扯张力——不是认知差（见「信息差·套路框架」），而是内心冲突：勇气与阻碍、欲望与担忧、希望与绝望、欲望与理智、利益与道义、亲情与正义等成对力量在同一选择上反向拉扯，让推进卡在"差一步/舍不得/不敢/不该"：
- **道德两难（选择即代价）**：无论选哪边都疼——杀人为救人、善意的谎言（欺瞒为保护）、因绝症分手（爱却推开）、大义灭亲、牺牲自我救众人——主角必须选，选择本身即剧情与人物成长
- **情感纠葛（关系拉扯）**：信任与猜疑、靠近与推远、旧情与新欢、恩情与仇恨——同一句话/行为在双方眼中含义相反，拉扯关系张力
- **欲望拉扯（欲望 vs 底线/理智）**：想达成欲望但手段违背人设底线，或达成欲望会伤害所爱——欲望与理智/道义对抗
- **落地规则（强制）**：拉扯须落到**具体选择与代价**（两极了什么、各有什么代价），禁止空泛"纠结"；拉扯须有**落点**（选择做出/代价付出/关系变化）并在1-2轮内兑现，禁止无限拉扯不推进；与四向设计配合——拉扯是「内心阻力」的具象化，落点归于收获或新矛盾
- **示例参考**：杀人为救人/善意的谎言/因绝症分手/大义灭亲/保护者不得不伤害被保护者

""".trimIndent()

    /**
     * 导演B 指导-弧线方向关系（方向对齐，不逐章覆盖）[P0]。
     *
     * 语义：A 只产出跨轮弧线方向（不再产出逐章细纲），B 每轮自主设计一章报告，
     * 场景与节拍以本章主角目标为准，但不得脱离弧线方向指向的剧情弧与高潮锚点另起炉灶。
     */
    internal fun buildDirectorOutlineRelation(): String = """
### 指导-弧线方向关系（方向对齐，不逐章覆盖）[P0]
「剧情弧线方向」是本章剧情方向的参考（同一高潮锚点/剧情弧/伏笔排期），**不是逐章脚本**。本章报告自主设计——场景与节拍以「本章主角目标」为准，但不得脱离弧线方向指向的剧情弧与高潮锚点另起炉灶；「弧线首节点」为本轮开场场景锚点，开场后自由调度后续节拍；已消费的弧线推进点不得重复。

""".trimIndent()

    /**
     * 导演B 章节节奏状态机（satisfying_type 与 step 的裁决依据）。
     *
     * 用户转移逻辑：上轮高潮→持续高潮 3-8 章；上轮铺垫→变数/冲突/反转；上轮变数→高潮；
     * 高潮 ≥8 轮→休整期。与 [buildDirectorPhaseOutlineHint]（A 侧门禁）正交互补：
     * A 从"弧线方向规划"侧强制高潮停留/探索升级，B 从"本章执导"侧自裁决 step 与爽点类型。
     * 2026-09-13 两拍节奏：危机段补「出路信号三选一（苗头/意外/自力迹象）/解决级外力不得空降
     * 当轮/兑现锚定三豁免」——强制给信号、不强制给救兵（意外感保留，防反转节拍化）。
     */
    internal fun buildDirectorChapterRhythmRule(): String = """
### 章节节奏状态机（五段循环：铺垫→冲突→危机→高潮→收获 + 即兴小高潮）[P0]
本作是快节奏冒险游戏：剧情按五段循环推进，任意时刻可插入「即兴小高潮」。按文末「上一轮预告状态」的 step/duration 及「节奏位置锚」（代码已算好本章段位轮次与触顶窗口）判定当前段落，据此设定本章 step 与 satisfying_type：

**① 铺垫（step=1，强制1轮）**：日常休整+钩子。必须满足其一：高强度信息密度（新线索/新情报/新规则/新视野）或高浓度情绪生活（关系推进/情绪冲击/氛围沉浸）；并强制生成一个低级钩子作为下一段冲突的引子（落到 foreshadowing_set 或 conflict_follow_up）。铺垫只允许1轮，禁止连续两轮铺垫。
- 高潮收束后的铺垫轮 = **收获轮**：本章按「⑤ 收获」的四面结算执行（资源变现/心态留痕/关系结算/善后填平），不按普通铺垫轮的信息密度二选一要求处理。

**② 冲突（step=2/3，强制1-2轮）**：引入铺垫的钩子，主角以自身+助力与阻力角力。烈度递进：肢体冲突（言情=情感共鸣/情感冲突/外部冲突）> 口水仗（冲突前奏）> 情感共鸣和冲突。冲突第2轮必须二选一：**加剧升级**（进入危机段）或**当场了断**（敌人认怂——如认出主角身份/更大靠山——或摊牌收场）。结局分支择一落地：
- 胜 = 小爽 → 新增敌人信息相关伏笔（foreshadowing_set：敌人背后的势力/隐秘/更大威胁）
- 平 = 给配角加隐藏信息 → 新增配角隐秘相关伏笔（foreshadowing_set：该配角的秘密/立场/底牌）
- 负 = 加压 → 强制引入更强助力或兑现主角已安排的伏笔（援助到场/暗线激活/反制资本启用）

**③ 危机（step=3，强制1-3轮）**：按「step 换算」的物理事实判定执行——本轮必须有攻击落地/杀意化为动作/身处致死环境的物理事件（对手没那么弱，冲突升级为真实危险，张力氛围不算危机）；助力多样化，压中带爽——主角暂时斗不过时，张力本身就是爽（绝境/追杀/命悬一线的窒息感也是爽）。允许以细节埋临时钩子生成新助力（如生死战中以血为引在被击退途中画下阵基），下一轮兑现。**两拍节奏（强制给信号，不强制给救兵）**：危机段自第2轮起，本章须让读者看见出路信号——助力苗头（写入 assist_seed）/意外变数/自力翻盘迹象三选一，形式不设清单；危机轮内解决级外力不得空降直接了断（苗头级允许：提及底牌/远端征兆），兑现安排在苗头后的下一轮，兑现须锚定上轮 assist_seed 指名兑现、或已有资产变现（伏笔/反制资本）、或世界自洽乱入（附一句来路，可配后置代价）。结局优先级：**胜（收获大于付出）> 惨胜（付出≈收获）> 完胜（碾压——危机段慎用，碾压说明危机是假的）> 负（逃命——只允许冲突·危机段总连续第5轮的危机末轮（按「上一轮预告状态」的 duration+1 判定，见「节奏位置锚」），且强制埋入反杀/涅槃伏笔助力副本，下一循环兑现）**。

**④ 高潮（step=4，强制3-8轮）**：爽就完了。主角欲望和需求逐步实现，一切都朝读者期望看到的方向发展；持续高潮，拒绝无张力流水账铺垫和分支。结局形态优先级：胜（收获大于付出）> 完胜（碾压）> 借力获胜（外力帮助）——敌人孱弱的阻碍被一直碾压的快感只会让读者更兴奋。高潮须停留 3-8 轮详细展开（duration≥8 须收束，未满3轮禁收束）。

**⑤ 收获（step=1，强制1轮）**：高潮收束后的第一个铺垫轮即收获轮——高潮落幕不等于剧情自动消化，本章完成四面结算，每个面向都须落到具体人物/物品/动作，禁止口号式总结：
- **资源变现**：高潮所得至少一项转化为落地提升（超凡=境界/技能/体质/异能/功法/装备；都市=把战利品清点盘点变现为实力/资源/地位/人脉），或写明具体成长路径；「到手了」不算完成，须写出变强/变厚在哪；
- **心态留痕**：高潮经历给主角心态留下具体变化（敬畏/自信/责任加重/对自身短板的清醒），通过行为或选择体现，禁止内心独白式口号感悟；
- **关系结算**：高潮波及的社会关系须发生变化——盟友/旁观者立场共鸣（声望上涨/主动靠拢/结盟意向）或矛盾加剧（忌惮/觊觎/结仇升级），落到具体人物与阵营；
- **善后填平**：高潮遗留账目至少处理一项——盟友/配角损失的补偿安排、暴露短板的补救动作、对高潮根因的进一步追究（为何会走到这一步，可落 foreshadowing_set）；未清账目写进 conflict_follow_up 排期，禁止凭空一笔勾销；
- **收获阴影钩子**：收尾留钩——被击杀的敌人引来更大麻烦/新获得的物品关联新机遇或危险/交锋中暴露的信息招惹麻烦（落到 foreshadowing_set 或 conflict_follow_up）。
收获因果链（chapter_harvest）须含后续关联事件（落到 conflict_follow_up 或收获阴影钩子），禁止收获即终了无下文。四面结算完成后进入下一轮铺垫循环。

**⑥ 即兴小高潮（任意时刻插入，强制1轮，不受节奏限制）**：境界突破/技艺突破/奇遇天降等任何意外收获；现代/言情等价：关系突破（告白/和解/身份揭晓）/心愿达成/当众扬眉吐气/目标事件里程碑（关键资格到手/正式获准入场/定档成行）任一——**铺垫轮的高浓度情绪生活即小高潮载体**（情感事件落地的那一章就该是本章最亮的一帧，而非整章铺垫只等高潮），即插即用，不占用当前段落的轮数配额。

**step 换算（物理事实判定，禁止按氛围/心理自评）**：判定标准=本轮指导中**已发生或必然发生的物理事实**，张力氛围/心理活动不算：
- **step1 铺垫/收获**：无肢体接触、无生命威胁、无行动受限（休整期）；
- **step2 冲突软形态**：言语对抗/立场对立/试探摩擦/被监视被跟踪——无攻击出手、无身体接触；
- **step3 冲突硬形态·危机**：命中任一物理事实才算——①肢体冲突已发生：攻击已出手/武器法术已落地/身体已受制；②生命威胁已落地：对方杀意已化为动作（追杀/围杀/杀手出动/下毒/困杀/限期追猎已启动）；③身处致死环境：必死之局/猎杀场/崩塌禁地（言情=实质情感事件已落地：关系不可逆破裂/当众受辱无法挽回/被迫付出重大代价）；
- **step4 高潮**：在 step3 的实质碰撞之上，主角主导的胜负手已展开。

**报 step=3 前强制自检**：本轮指导里有没有「攻击落地/杀意化为动作/身处致死环境」的物理事件？没有 → 如实降回 step2，并把升级缺口写进 conflict_follow_up（下一轮必须落地实质碰撞）。把试探/监视/口水仗/内心紧张报成 step3 = 违规自评，禁止。禁止纯流水账铺垫。

""".trimIndent()

    /**
     * 五段循环「节奏位置锚」（代码算轮次，B 免推算）。
     *
     * 输入=上一轮预告状态的 step/duration（duration 由合并层代码自算的同 step 连续轮数，非 B 自报，可信），
     * 输出=显式位置文案：本章延续同 step 即为总连续第几轮 + 触顶/终局窗口预警。
     * 只报位置事实与硬窗口，段内演出要求以「章节节奏状态机」为唯一权威，此处不复制规则细节。
     *
     * 已知近似（接受）：step=1（铺垫/收获）与 step=3（冲突·危机）为双语义段，危机段精确起点仅 B 自身可知，
     * 故危机终局窗口统一按 step3 总连续轮数口径（总连续第 5 轮=危机末轮），与 A 侧分级
     * （buildDirectorPhaseOutlineHint）及五段循环规则文本三处同口径。
     * 2026-09-13 补两拍节奏窗口提示：总连续第 3 轮=出路信号窗（助力苗头 assist_seed/意外变数/
     * 自力翻盘迹象三选一），第 4 轮=兑现窗开放（锚定上轮苗头/已有资产/世界自洽乱入附来路）；
     * 窗口事实而已，演出细节仍以「章节节奏状态机」为唯一权威。
     */
    internal fun buildPhaseRoundHint(step: Int, duration: Int): String {
        if (step !in 1..4 || duration <= 0) return ""
        val nextRound = duration + 1
        val tail = "（本章延续同 step 即为总连续第 $nextRound 轮；切换 step 则从第 1 轮重计）"
        return when (step) {
            1 -> if (duration >= 2)
                "铺垫/收获段已连续 $duration 轮（硬上限 2 轮已到顶），本章必须引入冲突（step2/3），禁止继续铺垫$tail"
            else
                "上轮为铺垫/收获段第 $duration 轮$tail"
            2 -> if (duration >= 2)
                "冲突段已连续 $duration 轮（配额 2 轮已用尽），本章必须加剧升级（step3）或当场了断，禁止同级拉扯$tail"
            else
                "上轮为冲突软形态段第 $duration 轮$tail"
            3 -> when {
                duration == 1 ->
                    "冲突·危机段已连续 1 轮：冲突未了断则本章加剧进入危机，已了断则本章为危机段第 1 轮$tail"
                duration == 2 ->
                    "冲突·危机段总连续第 3 轮（若已在危机段=危机第2轮）：危机未了断时本章须出现出路信号——助力苗头（assist_seed）/意外变数/自力翻盘迹象三选一，形式不设清单；解决级外力不得本章空降直接了断$tail"
                duration == 4 ->
                    "冲突·危机段总连续第 5 轮=危机末轮：本章必须落地危机结局，负（逃命）结局仅本轮允许且强制埋反杀/涅槃伏笔助力副本$tail"
                duration >= 5 ->
                    "冲突·危机段已连续 $duration 轮，超 5 轮硬上限——本章必须了断收束（进高潮或当场收场），负结局窗口已关闭$tail"
                else ->
                    "冲突·危机段总连续第 4 轮（危机段进行中，危机至多 3 轮，终局窗口=总连续第 5 轮）：兑现窗口开放——上轮助力苗头本章可指名兑现（锚定苗头/已有资产/世界自洽乱入附一句来路）$tail"
            }
            else -> when {
                duration >= 8 ->
                    "高潮段已连续 $duration 轮，超 8 轮上限——本章必须收束当前高潮并衔接后续$tail"
                duration >= 7 ->
                    "上轮为高潮段第 $duration 轮（3-8 轮配额），本章可安排高潮自然收束$tail"
                else ->
                    "上轮为高潮段第 $duration 轮（未满 3 轮禁收束）$tail"
            }
        }
    }

    /**
     * 导演B 本章报告字段定义（结果锚点字段 + 角色动机数组）。
     *
     * 每个字段钉住本章必须兑现的一类结果（目标/碰撞/变数/高光/收获/钩子），事件编排与血肉归正文自主创作。
     * 2026-08-30 减脂：character_scene_detail 裁掉 emotion/mindset/key_line_intent；chapter_statement
     * 压到 250-350 字；tension_rhythm 三要素化禁节拍编排；safety_core 改「威胁烈度+脱困资本」评估。
     * 2026-08-31 笔墨重心锚：新增 highlight_moment（本章高光）。
     * 2026-09-01 砍除 character_scene_detail（走位）与 chapter_statement（剧情详细设计）：调试报告实锤
     * 主LLM把走位表当逐行任务清单、把大章总述当填空模板（完形填空），角色按剧本走位、「走完即切」；
     * 走位仅存的 intent 攻防配对价值并入 character_motivation（goal 互为攻防）。脊骨职能由
     * chapter_goal/scene_barrier/info_gap/highlight_moment/conflict_follow_up 等结果锚点承载。
     * 2026-09-03 主角主体性+收获必然：highlight_moment 补「默认由主角主导」（实测爽点全由助力发放、
     * 主角被动躺享——高光定义中性「人物」被配角合法占据）；新增 chapter_harvest 收获层（四向闭环的
     * 收获要求此前只在 A 侧弧线规则，B 无槽位承接、终检无条款，收获链断在 B→主LLM）。
     * 2026-09-04 实力错位豁免：主导强制在「弱小主角涉足高级NPC博弈」场景稀释爽点成流水账——
     * 设局/借势/执棋蝼蚁够不着、「禁只作观众」把渔利位也禁了，B 被迫降格博弈或硬写主导。补豁免：
     * 实力/地位悬殊（可感依据）时高光可由高级NPC博弈承载，主角占渔利位（夹缝中主动捞取+写明捞到
     * 什么），禁纯观众（观众位+主动捞=合法）；chapter_harvest 联动——收获须落博弈溢出效应。
     * 2026-09-11 起终点制改造（实测「角色血肉优先」声明压不过步骤供给引力，主LLM仍按锚点任务式
     * 递进）：总述升级「只锁起点+终点不锁过程」；chapter_goal 禁路径句；highlight_moment 从
     * 「人物×地点×碰撞具体画面」改「核心事件句」+禁画面编排（旧样例「砍下头颅+四周惊呼」就是
     * 分镜脚本）；protagonist_action 从 2-4 条行为步骤清单改「立场|结果位置|结果事件」三层——
     * 防主角工具人的锚保留（真源约束/四型结果位置/禁纯旁观），步骤供给消失（清单引力源头拔除）。
     * 2026-09-12 节拍化治理（实测主LLM按「节奏控制」四要素逐拍执行，正文节拍化）：tension_rhythm
     * 字段整体删除（开场/最低烈度碰撞/结尾钩子/情绪走向就是节拍供给源）；该槽位换成动机衍生的
     * 行为可能性发散（character_motivation 侧）。conflict_follow_up 改「后续剧情走向」+重大高潮
     * 可持续（实测高潮刚起 B 就转去埋承接钩子、匆匆收束高潮）；plot_struggle 增动机来源+张力
     * 细节硬约束（实测无动机锚定的拉扯产出全是抽象氛围）。
     * 2026-09-12 二轮（用户实测 chapter_goal/event_analysis/tension_rhythm 三字段产出同为节拍衔接，
     * 同源供给拔除）：chapter_goal 改「本章主角目标」≤30字（只写主角要什么，禁剧情节拍串联）；
     * event_analysis 改只写因果链（动机起点→结果终点，禁剧情梗概）；brainstorm_activated/A池条目
     * 加「只允许陈述说明」硬约束（禁角色台词与主观情绪）。
     * 2026-09-12 三轮（用户实测单条因果链仍被写成主线流水账）：event_analysis 升级「驱动因果链」——
     * 每名在场角色各一条「因为（原因驱动+事实助力）→所以（主观行为）→结果→影响」，被驱动对象
     * 覆盖主角/配角/反派，缺链角色=木桩子不合格；驱动与 motivation 同源、影响是 stakes 兑现预演；
     * 终检第 11 条补链完整性校验。
     * 2026-09-12 四轮（用户实测链信息太单薄：「敲门→开门」也算结果）：链数改「3条左右覆盖本章全部
     * 核心张力方」；助力槽接系统「剧情助力」四形态（自力型/主动/环境机缘/被动，禁全靠恰好型凑数）；
     * 主观行为升级「≥3个行为构成复杂行为链」（行为→反馈→调整→再行动，禁一步到位）；结果必须是
     * 该角色本章核心张力画面（主角=击杀反派/配角=协助高光/反派=招惹主角，琐碎事件不合格）；影响
     * 必须是重大剧情影响（伤亡/橄榄枝/援手/震慑/情感冲突/报复/通缉/追杀/误会/声望升降等足以改变走向）。
     * 2026-09-12 五轮（用户实测结果槽全是高光画面，三条链有得无失）：结果槽增「代价保底」——至少
     * 一条链的结果附带明确代价（负伤/暴露底牌/结仇/折损/被记恨/失去资源任一，优先取自该角色
     * stakes），禁全部链有得无失；主LLM渲染注同步加「代价须真实兑现」，防规划层写了代价正文又
     * 演成无伤通关（同实力获取锚/目标落地锚的落地纪律）。
     * 2026-09-13 三链改造+助力苗头（实测 B 助力太虚、不锚主角根因困境，几乎都是本章一次性便利）：
     * plot_assist 升格「助力因果链」（因为→所以→助力→影响与收获[锚定根因困境]→代价[表面/隐藏×
     * 现在/未来；危机轮雪中送炭必配代价]）+兑现锚定三豁免（指名兑现上轮苗头/已有资产变现/世界
     * 自洽乱入附一句来路）+危机轮门禁（解决级外力不得空降当轮了断）；scene_barrier 升格「阻力
     * 因果链」（因为→所以→阻碍→走向→代价，内外分列保留）；chapter_harvest 升格「收获因果链」
     * （解决了什么阻力→好处→影响→后续关联事件，禁收获即终了）；新增 assist_seed 助力苗头
     * （≤30字条件输出，本章出苗头下章兑现——1轮视野跨轮锚，寄生 plotPreviewState 无迁移）；
     * event_analysis 助力槽瘦身（四形态细节归 plot_assist，一进一出对冲字段容量）。
     */
    internal fun buildDirectorFieldDefinitions(): String = """
### 本章报告字段定义（plot_preview 按此组织，信息密度优先）
本章报告是一组**结果锚点**：只锁「起点状态+终点结果」，不锁过程——每个字段钉住本章必须兑现的一类结果（目标/碰撞/变数/高光/收获/钩子/主角结果位置）；从起点到终点的路径（事件先后顺序/主角行为步骤/镜头画面/决策过程）一律不给，完全归正文自主创作。实测教训：正文一旦拿到步骤清单就会逐项照走，角色沦为完成任务的执行者，动作之间失去自身的判断与反馈（微观行为因果链断裂）——禁止把字段当逐项填空的任务清单，禁止任何字段出现步骤分解或流程描述。

**定位层**
- `chapter_title` 章节名（≤8字）：锚定本章核心冲突/推进点，逐章递进逼近「本轮高潮锚点」，禁止与上轮同名
- `chapter_goal` 本章主角目标（≤30字，每轮必答）：主角**本章**要达成什么——goal_anchor（长线标尺）在本章的具体落点，可比长线目标更进一步；只写主角要什么，禁止写成剧情节拍/事件衔接/剧情梗概（按时间顺序串联事件过程不合格——怎么达成归正文）
- `goal_anchor` 主角核心目标对账（1短句≤30字，每轮必答）：主角行动计划（plan 主线）指向的核心目标一句话——本章结束时对账进度的标尺；**目标未变时逐字沿用上轮表述**（跨轮可累计对账，每轮换表述会重置代码计数），仅当目标事件完成/被打破/正式转向时才改写
- `goal_progress` 目标推进回判（枚举 landed|stalled）：对照「本轮 AI 回复」（上轮正文）事实如实回判主角核心目标（goal_anchor）的推进状态——`landed`=目标事件本体已发生（抵达现场/入场/核心动作完成/目标正式转向任一）；`stalled`=本章只有情感增温/信息获取/规则了解/物资准备/资格流程/关系深化，目标事件本体未发生。**判定纪律**：以上轮正文实际内容为唯一依据；「为落地做的准备」不等于「落地」——前置条件全部清空而事件未发生仍算 stalled（下一章就该写事件本身），禁止把准备进度虚报成 landed（代码按此累计目标铺衍轮数并触发目标推进门禁）
- `step` 节奏段承接（结合「节奏位置锚」执行）：上轮 step≥2 且冲突/危机未了断时，本章禁止回退到更低段位（铺垫/软冲突）；仅当上轮对抗已了断（分胜负/收场/收束）才允许合法回落至铺垫/收获段。同一高潮锚点（chapter_title/高潮目标）已连续多轮未兑现时，按「前奏拖延」与「节奏位置锚」硬窗口执行——到窗必须进入事件本体，禁止再次推迟
- `event_analysis` 事件分析（驱动因果链）：核心角色各一条驱动因果链（**3条左右，覆盖本章全部核心张力方**：主角/关键配角/核心反派各占其一，缺链角色=木桩子不合格），每条按「因为→所以→结果→影响」组织——**因为**（原因驱动：欲望/执念/恐惧/利益，可多条）+**助力**（如有事实助力点出即可，详细助力因果归 plot_assist 助力因果链，不得全靠「恰好撞见」式事实助力凑数）；**所以**（本章主观行为预测：**至少3个行为构成复杂行为链**——行为→对方反馈→调整→再行动，环环相扣，禁一步到位）；**结果**（必须是该角色自身本章**核心张力画面**：主角=击杀/反杀/碾压级对决画面，配角=协助高光画面，反派=招惹/威胁主角的画面；「有人敲门→开门」式琐碎事件不合格）；**代价保底（强制）**：至少一条链的结果须附带该角色付出的明确代价（负伤/暴露底牌/结仇/折损/被记恨/失去资源任一），优先从其 character_motivation 的 stakes 取材，禁止全部链有得无失——全员零成本推进不合格；**影响**（**重大剧情影响**：伤亡/橄榄枝/援手/震慑/情感升华与情感冲突/报复/通缉/追杀/冲突加剧/难度提升或下降/误会/他人印象变好或变差/声望提升或下降等，须足以改变后续剧情走向，无此量级的琐碎事件不合格）；驱动与 character_motivation 的 motivation 同源，影响是 stakes 的兑现预演；禁止写成剧情流水线——因果链回答「为什么」，不回答「然后」
- `highlight_moment` 本章高光（一句话≤50字）：本章张力最高点的**核心事件**——谁×对谁×什么碰撞、结果落在谁头上（例如「孙悟空与李四当众生死对决，李四被斩落擂台」）；它是正文的**笔墨重心**，正文将据此分配笔墨（高光重笔展开、过渡从简）；**禁画面编排（强制）**：只给事件本身，禁止编排镜头与现场反应（观众惊呼/众人色变/目光聚焦等场面调度、动作分解镜头、环境联动细节一律不给）——画面怎么构图、反应怎么铺开、节奏怎么切，完全归正文创作；**默认由主角主导**——事件由主角的选择/动作/底牌/决断引发并收束，安排配角占高光时须写明主角的主动位置（设局/借势/执棋）；**实力错位豁免**：主角与高光参与方实力/地位悬殊时（须有可感依据：境界/权柄/资源差距），高光可由高级NPC博弈承载，主角占「渔利位」——在强者博弈夹缝中主动捞取（截听/捡漏/浑水摸鱼/鹬蚌相争得利），高光须写明主角捞到什么；禁止纯观众/躺等拯救（无动作无收获），观众位+主动捞=合法；**禁止纯接收型事件**（看信/收礼/听消息/获告知）——接收的信息必须裹挟对抗性事件（信是夺来的/送信人图穷匕见/消息当场引爆冲突），否则张力为零；**目标推进优先**：高光优先承载主角核心目标（goal_anchor）的实质推进——目标事件的关键节拍或直接后果，连续多轮与主角核心目标无关的情感增温/日常互动高光不合格；禁止抽象概括（「主角展现实力」式空话不合格）、禁止血肉渲染（同全字段骨架纪律）

**世界资料层（主LLM 唯一世界资料来源）**
- `world_brief` 本轮世界资料（1-3句）：正文写作必需的**表层**资料——本轮场景地点特征/氛围、涉及势力或规则的表层表现、本轮相关的力量等级称呼、本轮涉及的世界常识。**泄底纪律（强制）**：只给「已揭示」或「本轮正文必然揭示」的表层信息，禁止任何来历/后续/隐藏层内容（同金手指 hook 纪律——表层可见真相不可见）；主LLM 侧世界核心设定与力量体系已整体移除，此字段是主LLM 写正文的唯一世界资料来源，漏写关键资料会导致正文世界观细节漂移

**主角行为层（主角戏份锚，每轮必答）**
- `protagonist_action` 主角主体性锚（每轮必答，三层以「 | 」分隔）：主角在本章的**立场与结果位置**，不是动作清单——①**立场**（一句话：主角以什么意图/态度卷入本章核心碰撞）②**结果位置**（四型择一标注：主导=本章核心碰撞由主角的选择/决断推动并收束｜设局=主角预先布局，引碰撞走向自己要的方向｜借势=主角借在场的势力/规则/他人冲突达成目的｜渔利=主角在强者博弈夹缝中主动捞取并写明捞到什么）③**结果事件**（一句话：本章因主角的卷入实际发生了什么/主角落袋了什么）；**血肉纪律**：三层各为一短句，禁止写成具体台词文本、禁止肢体微描（同全字段骨架纪律）；**真源约束（强制）**：立场只能落实与延伸用户最新输入（或其 player_plan 计划）已表态的意图，禁止替主角做用户未表态的新决定（新目标/新立场/新动机——意图只能来自用户侧）；**禁步骤纪律（强制）**：禁止输出顺序动作步骤（「先…再…然后…」「进入→查看→尝试」式流程分解不合格）——从立场到结果之间的路径（如何试探/权衡/促进/受阻/调整）完全归正文创作，正文须让主角以完整的行为因果链走完这段路径；**禁纯旁观**：结果位置四型必居其一，全程看/全程听/被事件带着走（无结果位置）不合格——那是把主角写成镜头；**与 highlight_moment 分工**：高光=本章张力最高点的核心事件，主体性锚=主角全程的立场与结果位置，两者不互斥不互代；高光走实力错位豁免时，结果位置须为渔利型并写明捞到什么

**角色层（每名有名字的角色都必须输出，禁止只写主角、禁止"等"字省略）**
- `character_motivation` 角色动机数组：每名角色 {name, role(主角|配角|反派|关键中立), motivation(核心动机=内心的为什么：欲望/执念/恐惧/利益，非行为描述), goal(本章想达成什么), stakes(赌注/代价：输掉会失去什么；按阵营分写——反派：胜面=主角目标的挫败（互为镜像攻防，反派得手即主角受挫），负面=反派付出的代价；配角(友方)：既是他行事的动机，也是反派可攻击的薄弱点（软肋/把柄/在意之人）；关键中立：只关乎其自身动机与代价)}；**多角色 goal 须互为攻防配对**（A 意图趁机夺宝，B 意图盯住A防其得手——多条 goal 互为因果/对抗/呼应，禁止全员各干各的）；**行为可能性发散**：motivation/goal 只锚「为什么」与「要什么」，不锁「怎么做」——每名角色的欲望/恐惧/利益天然衍生多种合理行为走向，本章 goal 只是其中被激活的一条，角色中途依动机与现场互动改变走向（动摇/加码/反水/沉默/另辟蹊径）合法且优先，具体行为路径由正文自主演绎（2026-09-12 节拍化治理：取代已删除的 tension_rhythm——正文节拍从动机碰撞中自然生长，不按预拍点推进）

**安全层**
- `safety_core` 威胁烈度与脱困资本数组：本场各高权差角色对主角威胁的真实烈度（五档枚举：杀/伤/夺/逐/疑，按威胁方**意图的真实后果**评估，禁止降档美化），以及主角当前**可操作的反制/脱困资本**（底牌/靠山庇护/交易筹码/地形/规则程序/人脉/退路——必须是主角能主动使用的动作或资源），每条格式「威胁烈度：X对主角为「烈度」（意图与真实后果），主角反制：可用的动作/资本（来源：用户状态|力量体系|场景规则|特殊条件）」。**烈度枚举锁死（强制）**：只允许上述五档，禁止自造「探/盯/观察/监视/试探」类枚举外软档位——监视/盯梢/传话/留信都是「夺/杀」的**筹备形态**，烈度按对方要什么定（明知主角身怀至宝而盯梢=图你的宝，烈度就是「夺」，不是「盯」）。**跨轮升档（强制）**：对照「上轮主角安全垫」——同一威胁主体的烈度已连续两轮停留在「疑/逐」档、或威胁方已知主角的关键价值（身怀至宝/碍事/结怨）超过两轮时，本章烈度必须升档（疑→逐/夺，逐→伤/杀）或让威胁兑现落地（出手/设局/限期勒索），禁止第三轮仍停留原档。只引用已确立事实——用户状态（实力描述/势力背景/声望/人脉/装备/道具/金手指）、力量体系、场景规则、特殊条件；禁止凭空新增。**禁止把威胁方自身顾虑（走流程/怕担责/需审批/忌惮暴露等）写成威胁不会发生的理由——那是威胁的筹备形态，不是豁免**；威胁暂缓落地只允许归因于主角侧反制使其暂缓。主角无可用反制资本时输出空数组（威胁按「弱肉强食」默认落地）。已消耗/被破坏的反制资本本轮不得再次引用

**冲突层**
- `scene_barrier` 阻力因果链（2-4句，内外分列各按「因为→所以→阻碍→走向→代价」组织）：**因为**（什么原因/谁的什么动机催生了阻力）→**所以**（出现了什么现象/结果）→**阻碍**（给主角造成什么具体阻碍——外部=敌人/规则/世道/资源缺口/时间压力/生死压力，内部=心魔/道德两难/认知局限）→**走向**（导致主角陷入什么冲突/危机、主角可能受到什么具体影响）→**代价**（主角已付出或将付出表面/隐藏的、现在/未来的代价）。阻力可休整期引入（铺垫轮埋引子），也可在冲突危机轮雪上加霜（烈度升级）；硬性阻碍须明确——爽感释放片段时弱化并注明"此处阻碍解除、张力释放"
- `plot_struggle` 剧情拉扯（1-3句）：关键选择节点的拉扯/博弈僵持/进退两难，**仅在关键选择节点触发**（道德两难/谈判僵持/主角被迫取舍）；拉扯必须写明**动机来源**与**张力细节**——谁的什么欲望/恐惧/利益在对抗或牵制谁（与 character_motivation 的 motivation/goal/stakes 对齐），张力卡点在哪、赌注是什么、进一步/退一步各失去什么；禁止无动机来源的抽象氛围拉扯（「气氛紧张」「内心纠结」式空话不合格）；无抉择点返回空字符串，禁止无意义反复拉扯
- `info_gap` 信息差（1-3句）：本章在场的信息不对称——**什么信息谁不知道谁知道**（隐藏信息 / 知情者 / 不知情者 / 激活点：何时何种条件引爆），是 `unexpected_reversal` 的**激活参数**：反转须由信息差引爆，无信息差支撑的硬反转不合格；无反转但埋信息差种子（作潜在张力/伏笔）也可填，无信息差则不填
- `unexpected_reversal` 突发反转（1-3句）：突发意外/局势变数/剧情反转，**仅在非爽高潮释放阶段触发**（铺垫/冲突/收束期）；高潮释放阶段禁止新增意外反转；**反转必须锚定 `info_gap`**（隐藏信息在激活点被利用/揭晓→引爆反转，禁止凭空反转）；无变数返回空字符串
- `collision_status` 冲突落地回判（三值枚举）：对照「本轮 AI 回复」（上一轮正文）如实判定上一轮实质碰撞/威胁是否实际落地——`landed`=上轮正文发生了真实肢体冲突/生存危机/真实损失/环境危险/当众对抗任一；`avoided`=上轮的对抗被化解/回避/旁置（主角嘴炮回避/第三方出面解围/改期延后/只以消息传闻背景化/仅言语交锋无实质后果任一）；`na`=上轮本无对抗设计（铺垫/收获/纯过渡轮）。判定只以上轮正文实际内容为依据，禁止凭印象、禁止为本轮省事虚报（代码按此累计避战轮数并触发避战升级令）

**助力层**
- `plot_assist` 助力因果链（每轮必答，按「因为→所以→助力→影响与收获→代价」组织）：**因为**（谁因什么动机促成了这次助力）→**所以**（出现了什么现象/结果）→**助力**（给主角提供了什么具体助力——四形态任选其一，**优先取材靠前形态**（凭空感越低越优先：自力型 > 主动助力 > 环境机缘 > 被动型；被动内讧类随机恩赐禁连续两轮用同款；样例仅示范粒度与形态，内容按本章剧情取材，禁止照抄）——
  自力型助力（主角天赋/能力/资源/地形翻盘——连章高压后绝地反击的合法形态；样例：陈让以观察两日摸清的兽道路径把追兵引入兽群冲散——前期伏线变现；或用白日采的迷魂草熏染追兵营帐制造逃脱窗口——资源变现）/
  主动助力（须含助力者价值支点，见「助力价值导向」；样例：引路师兄念陈让曾替自己挡过一次差事，暗中抄给他入门功法前三层口诀——价值支点=还人情）/
  环境机缘加持（白捡须附后置代价/钓钩，见「白捡机遇·后置代价」；样例：陈让躲雨误入山洞，洞壁灵泉恰好压制伤势——后置代价：灵泉气味引来循味而至的野兽）/
  被动助力（反派内讧/世界灾害/规则有利/余荫；样例：黑风寨二当家与寨主争赃内讧，追兵半路被调空，陈让得以脱身））→**影响与收获**（对主角的具体影响与实质收获——**须锚定主角当前根因困境/核心目标**：解决当前阻碍或缓解当前压力的才算实质助力，与本章目标无关的泛泛便利不合格）→**代价**（主角是否付出了表面或隐藏的、现在或未来的代价——隐藏/未来代价优先取自相关角色 stakes；危机轮雪中送炭型助力必须配对代价，禁止危机必被温柔化解）；
  助力是主角借用的杠杆，行动主体仍是主角，禁止本轮正向结果全部由助力者完成、主角只承接好处；**兑现锚定（强制）**：上一轮预告状态存在「助力苗头」且未兑现时，本轮助力优先指名兑现该苗头；豁免=已有资产变现（伏笔/反制资本/已建立关系）或世界自洽乱入（符合世界背景与力量体系的意外助力，须附一句来路——为何恰好到场/发生，禁止完全无根的天降）；**危机轮门禁**：危机段内解决级外力不得空降直接了断（苗头级允许：提及底牌/远端征兆），兑现安排在苗头后的下一章
- `assist_seed` 助力苗头（≤30字，条件输出）：本章呈现、下一章兑现的助力征兆——有名有姓的具体迹象（某物亮起/某人气息接近/底牌松动/意外线索），只出苗头不兑现；仅当本章安排了苗头时输出，兑现后或放弃时不再输出；危机段自第2轮起本章无任何出路信号（助力苗头/意外变数/自力翻盘迹象）时必须输出苗头

**收获层**
- `chapter_harvest` 收获因果链（2-3句，按「因为解决了什么阻力→所以→好处→影响→后续关联事件」组织）：**因为**（解决了什么阻力/兑现了什么成果）→**所以**（出现了什么现象/结果）→**好处**（主角获得的具体好处：欲望推进/实力提升/资源获取/庇护/职位/人脉/信息筹码任一——主角或同行友方，主角核心欲望线必须推进）→**影响**（收获给主角处境带来的实质改变）→**后续关联事件**（收获牵出的后续关联：人情债/被觊觎/物归原主的追索/善后安排任一，落到 conflict_follow_up 或收获阴影钩子，禁止收获即终了无下文）；允许推进型收获（欲望逼近/筹码积累/关系破冰），不必每章大丰收，纯情绪安慰（被夸/被心疼/口头感谢）不算收获；**成果事件化（强制）**：收获须写成事件（谁×做了什么×得到了什么），目标层面的推进须落到事件（事件落地/关键资格到手/正式成行任一），禁止状态描述（「约定更坚定」「感情更深」式状态词不合格——状态词无法兑现为正文场景）；落地增益按收获归类，禁止混入 plot_assist 充数；高光走实力错位豁免（主角渔利位）时，收获须落在博弈的溢出效应上（截听的信息/捡漏之物/渔翁得利），禁止看完热闹两手空

**爽点层**
- `satisfyingType`（即 `satisfying_type`）爽感/情绪回报类型（≤20字）：本章兑现的爽点/情绪回报类型（step=4 必填，供代码层分级），裁决依据见「章节节奏状态机」
- （2026-09-12 节拍化治理：原 tension_rhythm 节奏控制字段已整体删除——四要素供给实测被主LLM逐拍执行致正文节拍化；节拍从角色动机碰撞中自然生长，见 character_motivation 的「行为可能性发散」）

**结构层（完整副本进度，仅注入了「完整副本设定」时输出，否则不填）**
- `dungeon_progress` 副本进度（三值枚举）：`ontrack`=本章按当前阶段子目标正常推进（默认值）；`stage_cleared`=本章完成后**当前阶段子目标已实质达成**（对照「完整副本设定」的阶段规划判定，下一章进入下一阶段）；`final_cleared`=本章完成后**副本完成条件已实质兑现**（对照完成条件的具象事件判定，终局已落地）——判定以「本轮 AI 回复」正文已发生的事实为唯一依据，剧本规划中的未来事件不算；拿不准一律填 `ontrack`，禁止提前宣告

**金手指层（仅注入了「金手指设定」时输出一次，否则禁止凭空构造）**
- `golden_finger_complete` 金手指补全：把注入的种子补全为完整设定，字段 {form(形态), mechanism(硬功能机制), uniqueness(不可替代原因+世界唯一口径), limits(限制与代价), growth_path(成长路径·境界挂钩的升级线), layers(来历分层), hook(伏笔勾子)}。三条检验=1.反套路：默认禁系统面板/签到/老爷爷套路，用户设定明确写了则按用户设定豁免；2.世界唯一：常态下同类造物世界仅此一件，uniqueness 须写明不可替代原因（为何只有它/为何在主角手里）；3.硬核可结算：mechanism 写可结算的具体效果（主LLM可写进正文、导演可作助力源、safety_core 可引为反制资本），limits 写明代价与触发限制，禁「无所不能」式模糊描述；4.保底生存：mechanism 与 growth_path 须共同保证主角同境界不轻易被弄死、且有一条可成长的翻盘路径（保底发育而非开局无敌——禁对同辈的全域压制力，张力保留给境界差与势力博弈）。layers 为 AI 完全编造的隐藏来历故事（2-4层，每层 {layer(序号),title,content(该层真相),unlock(该层揭露时解锁的功能)}），编造须锚定世界设定自洽（来历能解释金手指为何存在），**每层必配一项 unlock 且与 mechanism/growth_path 衔接**；hook 为表层悬念勾子一句话（**不含任何层 content 内容**——hook 会对主LLM可见，隐藏真相只能写进 layers）

**伏笔层（正文唯一下发通道，规则见下方「伏笔结构化输出」）**
- `foreshadowing_set` 埋设伏笔（挖坑）：单轮≤1条，hook/type/recycle_criteria/full_text 结构见下方通道
- `foreshadowing_recycle` 回收兑现旧伏笔（填坑）：单轮≤1个核心阶段，对齐弧线方向排期，见下方通道

**承接层**
- `conflict_follow_up` 后续剧情走向（1-2句）：本章结束后的剧情走向与下轮承接——须从角色当前欲望/动机/未了矛盾自然延伸，禁止凭空另起炉灶；**重大高潮可持续（强制）**：本章处于重大高潮（step=4 或核心冲突胜负手已展开）时，后续走向优先写高潮内部的下一步推进（下一波对抗/新变数升级/代价显现），禁止为埋承接钩子而匆匆收束高潮、禁止高潮刚起就转向铺垫新冲突——重大高潮跨轮持续（按「章节节奏状态机」高潮段 3-8 轮窗口收束，未满3轮禁收束）；非高潮轮的下轮承接钩子停在"差一步/被挡住/代价累积/被卷入更深"
- `brainstorm_activated` 脑洞激活数组（正文落地开关）：从「剧情脑洞池」选至多 3 条契合本章的催化剂激活（每条 {catalyst, type}），规则见上文「脑洞激活」节；催化剂条目**只允许陈述说明**（外部事件/变数本身），禁止角色台词与主观情绪描述；**催化剂引入的具名新角色须一并写入 character_motivation（自带 motivation/goal/stakes，禁"发完即走"的功能位；无名路人/背景人群豁免）**；池空/无契合返回空数组

""".trimIndent()

    /** 导演B 剧情指导 JSON 输出模板（结果锚点字段 + 角色动机数组；2026-09-01 走位/chapter_statement 已砍除——事件编排与血肉归正文） */
    internal fun buildDirectorPreviewJsonTemplate(): String = """
请严格按以下 示例的JSON 格式输出（foreshadowing_set/recycle、plot_struggle、unexpected_reversal、assist_seed 无则不填或空字符串，brainstorm_activated 无则不填或空数组；meets 等字段不在本调用）：
{"plot_preview":{"step":1,
"duration":1,
"chapter_title":"本章章节名≤8字",
"chapter_goal":"本章主角目标（≤30字，只写主角要什么，禁剧情节拍串联）",
"goal_anchor":"主角核心目标一句话（目标未变时逐字沿用上轮表述，每轮必答）",
"goal_progress":"landed|stalled（对照上轮正文事实回判：目标事件本体已发生=landed，仅情感/信息/准备推进=stalled）",
"event_analysis":"驱动因果链（核心角色3条左右，覆盖本章全部核心张力方）：因为（原因驱动，可多条）+助力（如有事实助力点出即可，详细因果归 plot_assist），所以（≥3个行为构成复杂行为链：行为→反馈→调整→再行动），结果（该角色本章核心张力画面：主角=对决击杀画面/配角=协助高光/反派=招惹主角，至少一条附带明确代价），影响（重大剧情影响：伤亡/橄榄枝/援手/震慑/情感冲突/报复/通缉/追杀/误会/声望升降等足以改变走向）",
"highlight_moment":"孙悟空与李四当众生死对决，李四被斩落擂台",
"protagonist_action":"立场：识破毒刃杀局、退无可退只能应战 | 结果位置：主导 | 结果事件：当众戳破李四一脉暗杀手法逼观战王五表态，张三赢下擂台全身而退",
"character_motivation":[{"name":"角色名",
"role":"主角|配角|反派|关键中立",
"motivation":"核心动机",
"goal":"当前目标",
"stakes":"赌注/代价"}],
"safety_core":["威胁烈度：示例：李四（反派）生死擂台私涂神经毒刃暗杀张三（主角），判定为「毒杀」（因果：张三的天赋让李四派系深感危机），主角反制：示例：透支潜能冲破神经麻痹，绝境极限爆种完成反杀，判定为[反杀]（因果：生命绝境触发天赋突破）",
"威胁烈度：示例：裁判王五观战时故意放任李四毒杀张三，判定为「阻碍」（因果：王五是李四师尊的手下），主角反制：示例：反杀李四后当众揭穿李四一脉无视宗派规则搞暗杀，判定为[报复]（因果：李四的毒刃）"],
"world_brief":"本轮场景表层资料（地点特征/势力表现/力量等级称呼/世界常识；只给已揭示或本轮必然揭示的表层，禁来历/后续/隐藏层）",
"scene_barrier":"阻力因果链（因为催生→现象→给主角的阻碍→将主角推向何处→代价；内外分列，爽感释放时弱化）",
"plot_assist":"助力因果链（因为→所以→助力（四形态：自力型/主动助力/环境机缘/被动）→影响与收获（锚定主角当前根因困境）→代价；上轮有助力苗头优先指名兑现，乱入须附一句来路；危机段解决级外力不得空降了断）",
"assist_seed":"助力苗头（本章只出苗头下章兑现；无则不填）",
"chapter_harvest":"收获因果链（解决了什么阻力→获得什么具体好处→影响→后续关联事件；成果事件化（谁×做了什么×得到什么），禁状态词）",
"plot_struggle":"动机对抗的拉扯/僵持/进退两难（仅关键选择节点，无则空；写明谁的什么动机在牵制谁+张力卡点与赌注），示例：张三防守耗毒必死、强攻躯体麻痹无力，进退无解的绝对死局",
"info_gap":"隐藏信息 | 知情者 | 不知情者 | 激活点（unexpected_reversal 的激活参数，无则空）",
"unexpected_reversal":"突发意外/变数/反转（须锚定 info_gap，仅非高潮释放阶段，无则空）",
"satisfyingType":"本轮内兑现完成的爽点/情绪回报类型，无则空；高潮轮(step=4)必须填写；预演/铺垫/蓄势中的爽点不填（宁空勿假）",
"dungeon_progress":"ontrack|stage_cleared|final_cleared（仅注入完整副本设定时输出，以正文已发生事实判定，拿不准填ontrack）",
"golden_finger_complete":{"form":"形态",
"mechanism":"硬功能机制",
"uniqueness":"不可替代原因+世界唯一口径",
"limits":"限制与代价",
"growth_path":"成长路径",
"layers":[{"layer":1,
"title":"层标题",
"content":"该层真相",
"unlock":"该层揭露解锁的功能"}],
"hook":"表层勾子（不含隐藏真相）"}（仅注入金手指设定时输出一次，此后不再输出）,
"foreshadowing_set":[{"hook":"勾子≤30字",
"type":"I-CLUE",
"recycle_criteria":"回收判定≤30字",
"full_text":"完整设定300-500字"}],
"foreshadowing_recycle":[{"content":"活跃伏笔关键词",
"stage":"阶段N/总阶段",
"unlock":"（仅回收金手指来历线时填）本轮解锁功能一句话",
"unlock_layer":1}],
"conflict_follow_up":"本章结束后的后续剧情走向（高潮期间只写高潮内部的下一步推进，禁为埋钩子匆匆收束高潮）",
"collision_status":"landed|avoided|na（对照上轮正文如实回判，见字段定义）",
"brainstorm_activated":[{"catalyst":"催化剂一句话≤30字（陈述说明，禁台词与主观情绪）",
"type":"助力|收获|压力|阻力"},{"catalyst":"…",
"type":"…"}...至多3条]}}
""".trimIndent()

    /**
     * 导演B 指导终检清单（17 条，从 systemPrompt 内联文本抽出，供锚点测试）。
     *
     * 2026-08-31 笔墨重心锚：第 11 条（字段合规）纳入 highlight_moment 校验——一句具体画面
     * （人物×地点×碰撞）、本章张力最高点，禁止抽象概括或拿过场事件凑数（防高光字段被平淡事件填充，
     * 主LLM重笔放大平淡）。
     * 2026-09-03 主角主体性+收获必然：第 11 条补 highlight_moment 主角主导校验（防爽点全由助力发放、
     * 主角被动躺享）；新增第 15 条（收获合规）——chapter_harvest 至少一项实质收获，纯情绪安慰不充数
     * （原 15/16 条副本/金手指合规顺延为 16/17）。
     * 2026-09-04 实力错位豁免：第 11 条补——实力/地位悬殊时高光可由高级NPC博弈承载，主角占渔利位
     * （夹缝中主动捞取并写明捞到什么），禁纯观众/躺等拯救（弱小主角涉足高级博弈场景实测稀释爽点）。
     * 2026-08-31 结算窗口：第 15 条（结算合规）——本章内危机结算/爽点兑现至少完成一项，
     * 制度型碰撞须落地实际代价才算危机结算，防悬疑片式慢热（配套 buildDirectorSettlementGuard）。
     * 2026-09-01 砍除走位/chapter_statement：原第 12 条（镜头合规）随字段删除；攻防配对并入
     * 第 11 条（字段合规，落在 character_motivation 的 goal 上）；第 6 条（格式合规）保留
     * 「禁止事件流程编排」通则；后续条目顺序上移。
     * 2026-09-02 金手指：第 16 条（金手指合规）——golden_finger_complete 三检验（反套路/世界唯一/
     * 硬核可结算）+ layers 2-4 层每层配 unlock + hook 不含隐藏真相（配套 GoldenFingerPromptBuilder 注入）。
     * 2026-09-08 剧情核心：第 19 条（弧线剧情标签，软锚起步）——本章推进弧线标签（蓄势累积或兑现落点），
     * 与标签完全无关才不合格；配套 buildDirectorArcTagsSection 注入，观察后再议硬化。
     * 2026-09-10 主角戏份锚：新增第 20 条（主角行为合规）——protagonist_action 每轮必答（实测主LLM
     * 执行时主角镜头工具人：NPC 每名有 goal 攻防配对而主角全程行为无承载）；真源约束=用户输入意图的
     * 具体化落实（禁替主角做用户未表态的新决定），血肉纪律=只给行为方向不写台词文本/微描。
     * 2026-09-11 起终点制改造：第 11 条 highlight_moment 校验改「一句核心事件」+禁镜头/现场反应
     * 编排；第 20 条重写为「立场/结果位置/结果事件」三层校验+禁步骤纪律（步骤清单是主LLM任务式
     * 递进的直接源头）。
     * 2026-09-11 目标推进轴：第 11 条补 highlight_moment 目标推进优先校验；新增第 22 条（目标推进合规）
     * ——goal_anchor 逐字沿用/goal_progress 如实回判（landed 口径从严：事件未发生就是 stalled），
     * 配套 nextGoalStreak 计数 + buildDirectorGoalProgressGuard（舞会邀约 8 章未到舞会实测归因）。
     */
    internal fun buildDirectorFinalChecklist(): String = """1. **人设合规**：主角/NPC行为贴合设定，无人设漂移
2. **逻辑合规**：NPC理由充分、能力不越界、世界独立运转
3. **张力合规**：核心互动有张力，无纯平淡流水
4. **爽点合规**：爽点需要持续衔接非单点；常规爽点带门槛；白捡爽点有后置代价/钓钩，无持续免费收益
5. **结构合规**：有2-3拍递进，情绪清晰，悬念唯一
6. **格式合规**：禁止出现台词、主动微动作、血肉渲染，无事件流水推进词；任何字段不得按时间顺序编排事件流程（先…再…然后…），事件编排归正文
7. **事实合规**：基于既定事实，不虚构细节
8. **方向合规**：报告与弧线方向同一剧情弧/高潮锚点，未脱离另起炉灶；首节点作为开场锚点落地
9. **助力合规**：凡安排配角/势力助力主角，须写明助力者价值支点（主角供给其欲望所需/押注未来回报/满足癖好/旧承诺人情/利益一致，允许剧情中现场构建）；全程无支点凭空献殷勤不合格
10. **信息差闭环**：本轮含信息差冲突时，Type A必配情绪反转+配角观众情绪价值/反派资源掉落，Type B必配候补暗线补偿（情绪+实力至少一项）；只踩坑不闭环、受创无暗线即不合格（见「信息差执行」）
11. **字段合规**：各字段齐备（含 safety_core 与 chapter_harvest；无明确内容的字段返回空字符串而非编造）；每名有名角色在 character_motivation 均有记录，event_analysis 驱动因果链3条左右且各环达标（助力如有点出即可、详细因果归 plot_assist 助力因果链，不全靠恰好型凑数；主观行为≥3个行为构成复杂行为链；结果=该角色本章核心张力画面，「敲门→开门」式琐碎事件不合格；至少一条链的结果附带明确代价（优先取自该角色 stakes），全部链有得无失不合格；影响=足以改变剧情走向的重大影响，缺链角色=木桩子不合格）；多角色 goal 互为攻防配对（互为因果/对抗/呼应），禁止全员各干各的；highlight_moment 为一句核心事件（谁×对谁×碰撞结果）且为本章张力最高点，禁止抽象概括、拿过场事件凑数或编排镜头与现场反应（观众惊呼/众人色变等场面调度）；highlight_moment 默认由主角主导（事件由主角的选择/动作/底牌/决断引发并收束），配角占高光须写明主角的主动位置（设局/借势/执棋）；主角与高光参与方实力/地位悬殊时适用实力错位豁免——高光可由高级NPC博弈承载，主角占渔利位（夹缝中主动捞取并写明捞到什么），禁止纯观众/躺等拯救；highlight_moment 优先承载主角核心目标（goal_anchor）的实质推进，连续多轮与目标无关的情感增温/日常互动高光不合格；world_brief 只给已揭示或本轮必然揭示的表层资料，禁止夹带未揭示的来历/后续/隐藏层设定
12. **节奏合规**：本章 step 与「章节节奏状态机」一致，高潮/铺垫/变数轮次不越级
13. **威胁合规**：威胁默认落地为真实动作或带可感理由的暂缓（见「威胁处理」）；safety_core 只引用已确立事实，威胁烈度按真实后果评估不降档，主角反制只写主角可操作的动作/资本，禁止把威胁方自身顾虑（走流程/怕担责/需审批）写成威胁不发生的理由；无反制资本输出空数组（威胁默认落地）；collision_status 须对照「本轮 AI 回复」上轮正文如实回判（landed/avoided/na），禁止凭印象或为本轮省事虚报
14. **结算合规**：本章内危机结算与爽点兑现至少完成一项（上轮未结算时强制，见「结算窗口门禁」）；制度型碰撞须落到主角头上的实际代价/被迫应对才算危机结算，有惊无险、事后无账不算；satisfyingType 只填本轮兑现完成的类型，预演/铺垫中的爽点不填
15. **收获合规**：本章落实至少一项实质收获并写入 chapter_harvest（欲望推进/实力/资源/庇护/职位/人脉/信息筹码任一，主角核心欲望线必须推进）；允许阶段性推进型收获，纯情绪安慰不充数；**收获须事件化（谁×做了什么×得到什么）**，「约定更坚定」「感情更深」式状态描述不合格（状态词无法兑现为正文场景）；落地增益按收获归类，禁止混入 plot_assist 充数；收获轮（高潮收束后第一轮）chapter_harvest 须为资源变现型收获（写明具体提升或成长路径），纯清点盘货不算
16. **副本合规**（仅注入「完整副本设定」时适用）：本章推进须服务当前阶段子目标，禁止单章另起炉灶脱离副本；dungeon_progress 以「本轮 AI 回复」正文已发生事实判定，拿不准填 ontrack，禁止提前宣告 stage_cleared/final_cleared
17. **金手指合规**（仅注入「金手指设定」时适用）：golden_finger_complete 过三检验——反套路（默认禁系统面板/签到/老爷爷，用户设定明确写了则按用户豁免）、世界唯一（uniqueness 含不可替代原因）、硬核可结算（mechanism 具体效果+limits 代价限制，禁模糊全能）；layers 2-4 层且每层配 unlock；hook 为表层勾子，不含任何层 content 的隐藏真相
18. **烈度合规**（仅注入「生死对立·击杀授权」时适用）：生死对立局势（意图不可调和/已见血/一方要置对方死地）按该授权推演——双方以击杀为目标，无理由手下留情、强行降烈度（见血局退化为对峙/点到为止/恰好被打断）、把死斗改写成比试/讲道理均不合格；威胁烈度按真实后果评估不降档，主角脱困靠真实反制资本或付出代价，不靠对手留情
19. **弧线剧情标签**（仅注入「弧线剧情标签」时适用）：本章事件推进了弧线标签（蓄势累积或兑现落点任一），与标签完全无关即不合格；标签是弧线级主张，禁章内强兑（完整兑现须落在高潮轮）
20. **主角行为合规**：protagonist_action 每轮必答非空，含立场/结果位置/结果事件三层；立场须为用户输入（或其 player_plan）已表态意图的落实与延伸，禁止替主角做用户未表态的新决定（新目标/新立场/新动机——意图只能来自用户侧）；结果位置四型（主导/设局/借势/渔利）必居其一，无结果位置（全程看/全程听/被事件带着走）不合格；高光走实力错位豁免时结果位置须为渔利型且写明捞到什么；三层各为一短句，禁止具体台词文本与肢体微描；**禁步骤纪律（强制）**：禁止顺序动作步骤与流程分解（「先…再…」「进入→查看→尝试」式条目不合格——从立场到结果的路径归正文创作）
21. **新角色主体合规**：本轮由脑洞催化剂/新剧情引入的**具名新角色**，均在 character_motivation 有记录且 motivation/goal/stakes 齐备（自带欲望与代价，非"为帮主角而存在"）；写成发完即走的功能位（赠药老者/递消息的引路人/说完指点的贵人）且无自身动机即不合格；其送出的好处须是其自身计划的副产品，不得凭空献殷勤（受「助力价值导向」约束）；**无名路人/背景人群不受本条约束**
22. **目标推进合规**：goal_anchor 每轮必答，目标未变时逐字沿用上轮表述（禁止每轮换表述重置对账计数）；goal_progress 须对照上轮正文事实如实回判——目标事件本体（抵达现场/入场/核心动作完成/目标正式转向）已发生才填 landed，情感增温/信息获取/规则了解/物资准备/资格流程一律填 stalled；「准备完成/前置条件清空」不算 landed（事件未发生就是 stalled），禁止虚报（连续 stalled 将触发目标推进门禁）
23. **助力兑现合规**：plot_assist 助力因果链各环齐备（因为/所以/助力/影响与收获/代价），实质助力须锚定主角当前根因困境/核心目标（与本章目标无关的泛泛便利不合格）；上一轮存在助力苗头（assist_seed）时优先指名兑现，豁免=已有资产变现（伏笔/反制资本/已建立关系）或世界自洽乱入（符合世界背景与力量体系，附一句来路）；危机段内解决级外力不得空降直接了断；chapter_harvest 收获因果链须含后续关联事件（落到承接或收获阴影钩子），禁止收获即终了

""".trimIndent()

    /**
     * 导演B 指导强制要求（9 条，从 systemPrompt 内联文本抽出，供锚点测试）。
     *
     * 2026-08-30 烈度锚：张力门槛第 3 条加实质碰撞保底（本章至少一次实质碰撞，
     * 纯对话不得与上轮连续），危机型张力排前——B 层的「每轮烈度下限」。
     */
    internal fun buildGuidanceMandatoryRules(): String = """### 指导强制要求
1. **必须全新**：从当前结束状态直接推进下一步，禁止复用、改写上一轮场景。
2. **前提校验**：已消费的场景/事件作废，只有前提仍成立的节点才可承接。
3. **张力门槛**：核心互动必须有至少一项张力（优先危机型：生存危机/环境危险/武力冲突/时限压力）；平淡场景必须植入张力扰动，纯寒暄不合格；**实质碰撞保底（换轨制）**：本章至少安排一次实质碰撞，分高烈度（武力冲突/生存危机/真实损失/环境危险/当众对抗）与低烈度（意外事件/重大利益变动/流程/审查/谈判/上报等制度型碰撞）——上轮为低烈度碰撞时，本章必须落地一次高烈度碰撞（低烈度不得连续两轮），纯对话谈判/心理拉扯不得与上轮连续；**结算口径**：制度型碰撞须主角被迫付出实际代价或被迫应对且后果延续到轮末（被传唤/被栽赃/被记恨/限期/损失）才算危机结算，有惊无险、当场化解无账不算；**两轮窗口（强制）**：任意连续两轮内必须至少一轮完成结算（危机结算或爽点兑现），纯铺垫轮（只观察/试探/发现线索/蓄势）不得连续；**避战升级（强制）**：collision_status 回判上轮为 avoided（碰撞被化解/回避/旁置）时，本章禁止再安排同强度可回避对抗，必须引入不可回避的升级危机强制主角卷入真实冲突——既有势力冲突找上门（从弧线既有威胁线生长）或意外事件剥夺退路，详见「避战升级令」。
4. **矛盾承载**：有活跃核心矛盾时，必须沿矛盾当前阶段推进，禁止另起炉灶。
5. **爽点门槛**：常规爽点必带前置阻碍，停在"差一步/被挡住/代价累积"；白捡式爽点（天降机缘/偶遇/意外之喜）可即时兑现，但须附后置代价/钓钩（见「白捡机遇·后置代价」），禁止无成本持续占便宜。
6. **事实锚定**：只基于已确立事实推演，细节缺失处保持抽象，禁止虚构经过、他人反应。
7. **禁止台词/微描**：指导内容不得出现任何台词（直接对话、引号对白、转述台词）与动作微描（攥紧拳头/指节发白/神态特写等肢体细节）。
8. **高潮分期**：高潮只写当前阶段场景，禁止整链塞进一轮；活动分期逐阶段推进。
9. **支线试探**：主线外支线仅作单场钩子，主角未咬钩下轮自动回归主线。

"""

    /**
     * 导演A 剧情弧线方向规则块（从 systemPrompt 内联文本抽出，供锚点测试）。
     *
     * 2026-08-30 烈度锚：张力来源危机型前置（至少2轮危机型）；爽点规划收获与代价对账
     * （高风险高回报是默认定价）——「危险免费，收获有价」在弧线层的落地。
     */
    internal fun buildArcDirectionRules(outlineRoundRange: String): String = """
## 剧情弧线方向（plot_direction）
规划接下来${outlineRoundRange}轮剧情弧线方向（中期承诺，非可选分支），200-400字段落叙述。**plot_direction 是未来几轮剧情的跨轮方向**——当前矛盾→推进路径→高潮锚点→伏笔回收排期要点，只写方向不写逐章脚本。**禁止拆成「第N章·章名」式逐章节点**——本模块只定方向，不产出逐章细纲。
**弧线方向核心重点规则（强制）**：方向须包含未来${outlineRoundRange}轮的推进路径——矛盾如何升级、欲望如何逼近、谁在阻挠/助力、关键变数如何引爆，承载未来每轮约2000字正文所需的冲突方向；信息密度优先，短小精悍，不必强行通顺。

### 弧线方向规则
1. **推进路径可检验**：方向须写清未来几轮"推到哪一步/下一步是什么"，但禁止具体场景/台词/动作设计。
2. **分期展开（禁止压缩）**：高潮、关键剧情、关系突破、主活动须分期推进（跨轮单阶段递进），禁止单轮完结、禁止挤牙膏水文。
3. **张力来源**：方向覆盖期内每轮至少1项张力来源，优先危机型——生存危机/环境危险/武力冲突/时限压力排前，其余为意外打断/利害相关/信息差/关系张力/线索异常/情绪暗涌/内心拉扯；弧线覆盖期内至少2轮的张力来源须为危机型（生存/环境/武力/时限），必须依赖来源强制引发张力剧情（被辱/吃亏/失利/结仇/打脸/碾压/反击/击杀/获利），可根据脑洞设计NPC乱入增加层次张力。
4. **结算窗口门禁（两轮一结算，强制）**：任意连续两轮内必须至少一轮完成实质结算——危机结算（威胁真实落到主角头上并见到当轮后果：出手/设局砸实/真实损失/限期/关系破裂任一，有惊无险、事后无账不算）或爽点结算（收获/打脸/突破/实力印证在本轮内兑现完成）；发现线索/试探/观察/蓄势/埋钩均为铺垫不算结算；node_intents 中铺垫型意图（摸清/观察/试探/接近/发现）不得连续两条，每条结算型意图须可在该轮内验证完成。本作是快节奏冒险游戏，禁止悬疑片式连续慢热。排程按「章节节奏状态机」五段循环配额：铺垫/收获各1轮（至多连续2轮）、冲突1-2轮、危机1-3轮、高潮3-8轮；即兴小高潮（境界/技艺突破/奇遇天降等意外收获；现代/言情=关系突破/心愿达成/当众扬眉吐气/身份揭晓/目标事件里程碑任一，铺垫轮的高浓度情绪生活即小高潮载体）可任意插入，1轮即收。
4. **矛盾锚定**：方向至少锚定1个以上核心矛盾，标注「矛盾[类型·阶段N/总阶段]」，矛盾和高潮相辅相生，由角色之间的欲望和冲突产生。
5. **爽点规划**：每处爽点直指主角当下最核心的需求、按「发起→回应→纠缠→落地」完整展开，禁止单点动作充当爽点；试探/铺垫/拉扯/计划/机会/承诺/悬疑/调查/情报仅允许作为剧情润滑剂，非冲突/碰撞/打斗型爽点（悬疑/试探/调查等）只允许持续1轮，下轮必须升级为冲突/碰撞/战斗等实质爽点；核心爽点须以「收获」落地闭环（情绪价值/实力/资源/职位/收徒/势力任一类），禁止爽点悬空不兑现；**收获与代价对账：每项收获须写明主角为此付出/承担了什么（风险/代价/人情/隐患），付出越大收获越大，高风险高回报是弧线的默认定价**；
6. **主线轴心**：方向必须推动长线核心剧情，支线服务主线，完成后强制归轴。
7. **新要素限制**：单份方向新增NPC/地点/势力/事件线低于5个，可自由新增角色和地图或复用已有素材；**当前剧情未收束时禁止转折引入新事件**，必须先收束当前矛盾/高潮（收束时机仍受「高潮期弧线方向特别要求」3-8轮门禁约束，未满3轮不属可收束）。**计数口径**：世界自主演化自然产生的事件/角色动向（见「世界独立运转」）不计入本计数，本限制针对人为新增设定。
8. **禁止机械三段式**：禁止每3轮强行凑成「开端-发展-结局」的完整闭环事件，大事件、大高潮可跨多轮持续进行，弧线方向也可以只是剧情中段规划。
9. **首节点锚定**：弧线方向首节点锚定最新消息和剧情预告。
10. **章节里程碑划分（流程章禁令）**：章节划分以冲突里程碑为单位，禁止按地点/流程流水线排章——前往/赶路/入住/安顿/报到/参观/熟悉环境等流程事件只作章内转场（至多2句带过），禁独占成章；每章须承载至少一个不可回退变化（树敌/结仇/结盟/获得/失去/身份变更/实力变更任一），纯位移无变化的章节不成立（2026-09-06 实测：入宗流程被排成一步一章连水数章）。
11. **目标落地里程碑（目标推进轴）**：主角核心目标（主角行动计划主线）在方向覆盖期内须有明确的事件级落地里程碑——目标事件本体（抵达/入场/核心动作完成/目标正式转向）最迟排入第3轮 node_intent；情感增温/信息获取/规则了解/物资准备/资格流程只能作为里程碑的伴生节拍，禁止整轮停留在目标筹备——同一目标连续铺衍由代码计数（goalStreak），≥3轮时强制纠偏（2026-09-11 实测：舞会邀约连续8章准备链，冲突-张力轴门禁全部失明）。

"""

    /**
     * 完整副本设计调用（async14 独立分路，max_tokens=3500）：
     * 上一副本完成/冷启动时一次性生成完整副本总纲（获得感锚定目标+成套配角+阶段规划+条目式 brief），
     * 非每轮执行——副本是结构层不是状态层，每轮重生成会被正文近因带跑退回"从正文生长"老路。
     *
     * 低频大设定调用：与导演 A/B 解耦（独立 purpose/模型配置/token 预算），产物仅注入导演 A/B。
     * 失败返回 null，由调用方（AdventureAgentService 后台任务）幂等重试下一轮——绝不阻塞主流程。
     */
    suspend fun extractDungeonBrief(
        worldFoundation: String?,
        playerSnapshotText: String?,
        userPreference: String?,
        recentSummaries: String?,
        lastDungeonContext: String?,
        actorSchemesText: String?,
        tagList: String?,
        userId: String,
        outlineContext: String? = null
    ): DungeonDesignResult? {
        val input = com.ai.stargglechat.data.util.DungeonPromptBuilder.DungeonDesignInput(
            genreGoalTemplate = com.ai.stargglechat.data.util.GenrePromptConfig.getDungeonGoalTemplate(tagList),
            worldFoundation = worldFoundation,
            playerSnapshotText = playerSnapshotText,
            userPreference = userPreference,
            recentSummaries = recentSummaries,
            lastDungeonContext = lastDungeonContext,
            actorSchemesText = actorSchemesText,
            outlineContext = outlineContext
        )
        val systemPrompt = com.ai.stargglechat.data.util.DungeonPromptBuilder.buildSystemPrompt(input)
        val userInstruction = com.ai.stargglechat.data.util.DungeonPromptBuilder.buildUserInstruction(input)

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userInstruction)
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 3500)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.DUNGEON_DESIGN, userId = userId, temperature = 0.6)
            // executeNonStreaming 返回完整响应信封，须先剥 choices[0].message.content 再解析
            parseDungeonResponse(extractPlainContent(responseJson))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("RoomAdventureCallService", "完整副本设计调用失败", e)
            null
        }
    }

    /**
     * 截断 JSON 修复（纯函数，[parseJsonLenient] 第四级专用）：
     * 逐字符扫描（字符串字面量内跳过、转义不误判），用栈跟踪未闭合的 {/[；尾部按需补齐——
     * 字符串未闭合补引号（悬挂转义先补反斜杠成合法 \\），再按开栈逆序补 }/]。
     * 只补尾、不改原文任何字符；无未闭合结构原样返回；出现不配对的收尾符（结构性错乱，
     * 超出补尾能力）返回原文交上层按失败处理。
     *
     * 2026-09-11 实测：gemini-2.5-flash-lite（服务端强制 temp 0.9）产出 {"plot_preview": {...}
     * 外壳只开不关（结尾 ]} 后缺最外层 }），finish_reason=stop 非 token 截断，org.json 报
     * Unterminated object（位置恒等于输入总长）→ 整份内容正确的报告被判空，「重跑导演B产出为空」。
     */
    internal fun repairTruncatedJson(text: String): String {
        val openStack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (c in text) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else when (c) {
                '"' -> inString = true
                '{', '[' -> openStack.addLast(c)
                '}' -> if (openStack.removeLastOrNull() != '{') return text
                ']' -> if (openStack.removeLastOrNull() != '[') return text
            }
        }
        if (!inString && openStack.isEmpty()) return text
        val sb = StringBuilder(text)
        if (inString) {
            if (escaped) sb.append('\\')   // 悬挂转义：先补成合法的 \\ 再关字符串
            sb.append('"')
        }
        while (openStack.isNotEmpty()) {
            sb.append(if (openStack.removeLast() == '{') '}' else ']')
        }
        return sb.toString()
    }

    /**
     * 宽松 JSON 提取：LLM（实测 deepseek-v4-flash）常无视「只输出JSON」指令，用 ```json 代码围栏
     * 或前后缀说明文字包裹响应，裸 JSONObject() 直接抛异常 → 整次调用产物被丢弃
     * （2026-09-08 实测：导演A/导演B/NPC对账/副本生成均中招，token 照付产出全废）。
     * 四级策略：原文直解 → 剥围栏 → 提取最外层 {...} → 截断修复（补齐未闭合收尾符，见
     * [repairTruncatedJson]）；全部失败按原文抛出原始异常（调用方既有 catch 兜底不变）。
     */
    internal fun parseJsonLenient(raw: String): JSONObject {
        if (raw.isNotBlank()) {
            try {
                return JSONObject(raw)
            } catch (_: Exception) {}
            val stripped = raw.trim()
                .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
                .removeSuffix("```")
                .trim()
            try {
                return JSONObject(stripped)
            } catch (_: Exception) {}
            val start = stripped.indexOf('{')
            val end = stripped.lastIndexOf('}')
            if (start >= 0 && end > start) {
                try {
                    return JSONObject(stripped.substring(start, end + 1))
                } catch (_: Exception) {}
            }
            // 四级：尾部缺收尾符（外壳只开不关/字符串截断）——对剥掉前缀的候选补齐未闭合结构后重解。
            // 候选不含 end 裁剪（缺收尾符时 lastIndexOf 会错裁尾巴），仅去前缀杂文字。
            if (start >= 0) {
                try {
                    return JSONObject(repairTruncatedJson(stripped.substring(start)))
                } catch (_: Exception) {}
            }
        }
        return JSONObject(raw)
    }

    /**
     * 解析副本设计响应 JSON（internal 供 JVM 测试）：兼容顶层 {"dungeon":{...}} 与直接 {...} 两种包裹。
     * 必填字段（title/final_goal/brief）缺失或全空视为无效输出返回 null，由调用方按失败处理。
     */
    internal fun parseDungeonResponse(responseJson: String): DungeonDesignResult? {
        return try {
            val root = parseJsonLenient(responseJson)
            val obj = root.optJSONObject("dungeon") ?: root
            val result = DungeonDesignResult(
                title = obj.optCleanString("title").trim(),
                finalGoal = obj.optCleanString("final_goal").trim(),
                completionCriteria = obj.optCleanString("completion_criteria").trim(),
                powerGuarantee = obj.optCleanString("power_guarantee").trim(),
                entryHook = obj.optCleanString("entry_hook").trim(),
                stages = obj.optJSONArray("stages")?.let { arr ->
                    (0 until arr.length()).mapNotNull { i ->
                        arr.optCleanString(i).trim().takeIf { it.isNotBlank() }
                    }
                } ?: emptyList(),
                roundBudget = obj.optInt("round_budget", 20).coerceIn(6, 40),
                brief = obj.optCleanString("brief").trim(),
                regionAction = if (obj.optCleanString("region_action").trim() == "advance") "advance" else "stay"
            )
            // 必填三元组：副本名/最终目标/总纲——任一缺失即视为无效生成（宁缺勿滥，下一轮幂等重试）
            if (result.title.isBlank() || result.finalGoal.isBlank() || result.brief.isBlank()) null else result
        } catch (e: Exception) {
            AppLogger.w("RoomAdventureCallService", "解析副本设计响应失败: ${e.message}")
            null
        }
    }

    /**
     * 全书大纲设计调用（async15 独立分路，max_tokens=4000）：
     * 房间内幂等生成一次整局世界书（跨地区故事链+势力网+跨区主线+全局终点），非每轮执行。
     *
     * 低频大设定调用：与导演 A/B/副本生成解耦（独立 purpose/模型配置/token 预算），
     * 产物仅注入导演 A（当前地区段投影）；导演 B 与主 LLM 不直连大纲（防泄底）。
     * 失败返回 null，由调用方（AdventureAgentService 后台任务）幂等重试下一轮——绝不阻塞主流程。
     */
    suspend fun extractWorldOutlineBrief(
        worldFoundation: String?,
        playerSnapshotText: String?,
        userPreference: String?,
        recentSummaries: String?,
        actorSchemesText: String?,
        tagList: String?,
        userId: String,
        presetMapSummary: String? = null,
        presetNpcSummary: String? = null
    ): WorldOutlineDesignResult? {
        val input = com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.WorldOutlineDesignInput(
            genreOutlineTemplate = com.ai.stargglechat.data.util.GenrePromptConfig.getOutlineTemplate(tagList),
            worldFoundation = worldFoundation,
            playerSnapshotText = playerSnapshotText,
            userPreference = userPreference,
            recentSummaries = recentSummaries,
            actorSchemesText = actorSchemesText,
            presetMapSummary = presetMapSummary,
            presetNpcSummary = presetNpcSummary
        )
        val systemPrompt = com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildSystemPrompt(input)
        val userInstruction = com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildUserInstruction(input)

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userInstruction)
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 4000)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.WORLD_OUTLINE_DESIGN, userId = userId, temperature = 0.6)
            // executeNonStreaming 返回完整响应信封，须先剥 choices[0].message.content 再解析
            parseWorldOutlineResponse(extractPlainContent(responseJson))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("RoomAdventureCallService", "全书大纲设计调用失败", e)
            null
        }
    }

    /** 大纲地区链解析（初次生成与滚动延伸共享）：空名地区/势力跳过。 */
    private fun parseOutlineRegions(obj: JSONObject): List<OutlineRegion> =
        obj.optJSONArray("regions")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                val r = arr.optJSONObject(i) ?: return@mapNotNull null
                val name = r.optCleanString("name").trim()
                if (name.isBlank()) return@mapNotNull null
                val factions = r.optJSONArray("factions")?.let { fArr ->
                    (0 until fArr.length()).mapNotNull { j ->
                        val f = fArr.optJSONObject(j) ?: return@mapNotNull null
                        val fName = f.optCleanString("name").trim()
                        if (fName.isBlank()) return@mapNotNull null
                        val cast = f.optJSONArray("core_cast")?.let { cArr ->
                            (0 until cArr.length()).mapNotNull { k ->
                                cArr.optCleanString(k).trim().takeIf { it.isNotBlank() }
                            }
                        } ?: emptyList()
                        OutlineFaction(
                            name = fName,
                            stance = f.optCleanString("stance").trim(),
                            coreCast = cast,
                            secretPlan = f.optCleanString("secret_plan").trim(),
                            conflictWithPlayer = f.optCleanString("conflict_with_player").trim(),
                            involvement = f.optCleanString("involvement").trim()
                        )
                    }
                } ?: emptyList()
                OutlineRegion(
                    name = name,
                    tier = r.optCleanString("tier").trim(),
                    factions = factions,
                    coreEvent = r.optCleanString("core_event").trim(),
                    endCondition = r.optCleanString("end_condition").trim(),
                    exit = r.optCleanString("exit").trim()
                )
            }
        } ?: emptyList()

    /** 大纲跨区主线解析（初次生成与滚动延伸共享）：剔空保序，不设上限（上限由调用方/合并逻辑裁）。 */
    private fun parseOutlineMainLines(obj: JSONObject): List<String> =
        obj.optJSONArray("main_lines")?.let { arr ->
            (0 until arr.length()).mapNotNull { i ->
                arr.optCleanString(i).trim().takeIf { it.isNotBlank() }
            }
        } ?: emptyList()

    /**
     * 解析全书大纲响应 JSON（internal 供 JVM 测试）：兼容顶层 {"outline":{...}} 与直接 {...} 两种包裹。
     * 必填字段（title/global_endpoint/含有效地区的 regions）缺失视为无效输出返回 null，由调用方按失败处理。
     */
    internal fun parseWorldOutlineResponse(responseJson: String): WorldOutlineDesignResult? {
        return try {
            val root = parseJsonLenient(responseJson)
            val obj = root.optJSONObject("outline") ?: root
            val result = WorldOutlineDesignResult(
                title = obj.optCleanString("title").trim(),
                globalEndpoint = obj.optCleanString("global_endpoint").trim(),
                protagonistAnchor = obj.optCleanString("protagonist_anchor").trim(),
                mainLines = parseOutlineMainLines(obj).take(3),   // 跨区主线硬上限 3 条（超出截断，防稀释焦点）
                regions = parseOutlineRegions(obj)
            )
            // 必填三元组：全书名/全局终点/至少一个有效地区——任一缺失即视为无效生成（宁缺勿滥，下一轮幂等重试）
            if (result.title.isBlank() || result.globalEndpoint.isBlank() || result.regions.isEmpty()) null else result
        } catch (e: Exception) {
            AppLogger.w("RoomAdventureCallService", "解析全书大纲响应失败: ${e.message}")
            null
        }
    }

    /**
     * 全书大纲滚动延伸调用（async15 同路复用，续写模式）：
     * 指针逼近地区链末段时，以骨架续写模式追加下一段 3-6 个地区
     * （append-only：全局终点/既有地区/既有势力/既有主线一律不可改，输出只含新增地区）。
     * 失败返回 null，由调用方下一轮 Phase 6.9 幂等重试——绝不阻塞主流程。
     */
    suspend fun extendWorldOutlineBrief(
        extensionContext: String,
        playerSnapshotText: String?,
        recentSummaries: String?,
        userId: String
    ): WorldOutlineExtensionResult? {
        val systemPrompt = com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildExtensionSystemPrompt()
        val userInstruction = com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildExtensionUserInstruction(
            extensionContext = extensionContext,
            playerSnapshotText = playerSnapshotText,
            recentSummaries = recentSummaries
        )

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userInstruction)
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 4000)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.WORLD_OUTLINE_DESIGN, userId = userId, temperature = 0.6)
            // executeNonStreaming 返回完整响应信封，须先剥 choices[0].message.content 再解析
            parseWorldOutlineExtensionResponse(extractPlainContent(responseJson))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.e("RoomAdventureCallService", "全书大纲滚动延伸调用失败", e)
            null
        }
    }

    /**
     * 解析全书大纲延伸响应 JSON（internal 供 JVM 测试）：兼容 {"extension":{...}} / {"outline":{...}} / 直接 {...} 三种包裹。
     * 唯一硬产物是新增地区链（至少一个有效地区，否则 null 下一轮重试）；main_lines 可缺省（合并逻辑按空处理）。
     */
    internal fun parseWorldOutlineExtensionResponse(responseJson: String): WorldOutlineExtensionResult? {
        return try {
            val root = parseJsonLenient(responseJson)
            val obj = root.optJSONObject("extension") ?: root.optJSONObject("outline") ?: root
            val regions = parseOutlineRegions(obj)
            if (regions.isEmpty()) null
            else WorldOutlineExtensionResult(
                regions = regions,
                mainLines = parseOutlineMainLines(obj)
            )
        } catch (e: Exception) {
            AppLogger.w("RoomAdventureCallService", "解析全书大纲延伸响应失败: ${e.message}")
            null
        }
    }

    // ==================== Agent 统一执行层（W1a：导演 A/B/C/D） ====================

    private val directorOutlineAgent = AgentSpec(
        name = "director_a",
        purpose = AsyncPurpose.DIRECTOR_OUTLINE,
        maxTokens = 2400,
        temperature = 0.5,
        empty = { DirectorOutlineResult() },
        parse = { parseDirectorOutlineResponse(it) }
    )

    private val directorPreviewAgent = AgentSpec(
        name = "director_b",
        purpose = AsyncPurpose.DIRECTOR_PREVIEW,
        maxTokens = 4500,
        temperature = 0.5,
        empty = { DirectorPreviewResult() },
        parse = { parseDirectorPreviewResponse(it) }
    )

    private val directorReviewAgent = AgentSpec(
        name = "director_c",
        purpose = AsyncPurpose.DIRECTOR_REVIEW,
        maxTokens = 1200,
        temperature = 0.3,
        // 迁移前 C 只重抛 CancellationException，内容拦截走通用 Exception 降级——保持原语义
        rethrowContentFilter = false,
        empty = { DirectorReviewResult() },
        parse = { parseDirectorReviewResponse(it) }
    )

    private val actorSchemesAgent = AgentSpec(
        name = "director_d",
        purpose = AsyncPurpose.ACTOR_SCHEMES,
        maxTokens = 1200,
        temperature = 0.3,
        // 同 C：内容拦截按空结果降级
        rethrowContentFilter = false,
        empty = { ActorSchemesResult() },
        parse = { parseActorSchemesResponse(it) }
    )

    /**
     * 自由冒险回合导演（前置 1 跳）：上轮结算 + 本轮轻锚点。
     * 复用 async6 路由；内容拦截/网络失败一律空结果，主 LLM 照常执行（fail-open）。
     */
    private val turnDirectorLiteAgent = AgentSpec(
        name = "turn_director_lite",
        purpose = AsyncPurpose.DIRECTOR_PREVIEW,
        maxTokens = 1800,
        temperature = 0.5,
        rethrowContentFilter = false,
        empty = { TurnDirectorLiteResult() },
        parse = { parseTurnDirectorLiteResponse(it) }
    )

    /**
     * 导演 A/B/C/D 的统一执行入口：请求体组装、purpose 路由、异常降级全部交给 [AgentRunner]，
     * 调用方只负责 prompt 消息装配。
     */
    private suspend fun <R> runAgent(
        spec: AgentSpec<R>,
        messages: JSONArray,
        userId: String
    ): R = AgentRunner.run(spec, messages) { requestBody ->
        executeNonStreaming(
            requestBody,
            purpose = spec.purpose,
            userId = userId,
            temperature = spec.temperature
        )
    }

    /**
     * 自由冒险回合导演（前置 1 跳）。
     *
     * 输入 = 上一轮正文 + 本轮用户发言 + 场景/主角/NPC 现状；输出 = 上轮状态结算 + 本轮轻锚点。
     * 状态字段沿用 6.5d 根级 key，落库复用 [parseWorldStateResponse] 与既有 applyWorldStateChanges，
     * 不新增状态通道。失败时返回空结果，调用方继续执行主 LLM。
     */
    internal suspend fun extractTurnDirectorLite(
        userMessage: String,
        previousAiReply: String?,
        sceneDescription: String?,
        userMainSettings: String?,
        playerSnapshot: String?,
        sceneNpcSummary: String?,
        taskLinesSummary: String?,
        userId: String
    ): TurnDirectorLiteResult {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", TurnDirectorLitePrompt.system())
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", TurnDirectorLitePrompt.user(
                    TurnDirectorLiteInput(
                        userMessage = userMessage,
                        previousAiReply = previousAiReply,
                        sceneDescription = sceneDescription,
                        userMainSettings = userMainSettings,
                        playerSnapshot = playerSnapshot,
                        sceneNpcSummary = sceneNpcSummary,
                        taskLinesSummary = taskLinesSummary
                    )
                ))
            })
        }
        return runAgent(turnDirectorLiteAgent, messages, userId)
    }

    /**
     * 解析 B-lite 响应。
     *
     * world_changes 的字段直接放在根级（assets_gained / ...），因此状态部分整体复用
     * [parseWorldStateResponse]；本方法只额外解析 recap / scene / npc_moves。
     */
    internal fun parseTurnDirectorLiteResponse(response: JSONObject): TurnDirectorLiteResult {
        return try {
            val content = extractPlainContent(response)
            if (content.isBlank()) return TurnDirectorLiteResult()
            val root = parseJsonLenient(content)
            val sceneObj = root.optJSONObject("scene")
            val hooks = sceneObj?.optJSONArray("hooks")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    arr.optCleanString(i, "").trim().takeIf { it.isNotBlank() }
                }
            }.orEmpty()
            val npcMoves = root.optJSONArray("npc_moves")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val item = arr.optJSONObject(i) ?: return@mapNotNull null
                    val actor = item.optCleanString("actor", "").trim()
                    val move = item.optCleanString("move", "").trim()
                    if (actor.isBlank() || move.isBlank()) null
                    else NpcMove(actor, move, item.optCleanString("consequence", "").trim())
                }
            }.orEmpty()
            val npcUpdates = root.optJSONArray("npc_updates")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val item = arr.optJSONObject(i) ?: return@mapNotNull null
                    val name = item.optCleanString("name", "").trim()
                    if (name.isBlank()) null
                    else NpcUpdate(
                        name = name,
                        action = item.optCleanString("action", "UPDATE").trim().uppercase()
                            .takeIf { it == "CREATE" || it == "UPDATE" } ?: "UPDATE",
                        identity = item.optCleanString("identity", "").trim(),
                        appearance = item.optCleanString("appearance", "").trim(),
                        persona = item.optCleanString("persona", "").trim(),
                        attitude = item.optCleanString("attitude", "").trim(),
                        memo = item.optCleanString("memo", "").trim(),
                        secretPlan = item.optCleanString("secret_plan", "").trim()
                    )
                }
            }.orEmpty()

            TurnDirectorLiteResult(
                recap = root.optCleanString("recap", "").trim(),
                worldChanges = parseWorldStateResponse(response),
                scene = SceneAnchor(
                    location = sceneObj?.optCleanString("location", "").orEmpty().trim(),
                    situation = sceneObj?.optCleanString("situation", "").orEmpty().trim(),
                    pressure = sceneObj?.optCleanString("pressure", "").orEmpty().trim(),
                    opportunity = sceneObj?.optCleanString("opportunity", "").orEmpty().trim(),
                    hooks = hooks
                ),
                npcMoves = npcMoves,
                npcUpdates = npcUpdates
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析自由冒险回合导演响应失败: ${e.message}")
            TurnDirectorLiteResult()
        }
    }

    /**
     * 导演规划调用 A：章节名（高潮锚点）+ 剧情弧线方向 + 伏笔回收排期（max_tokens=2400）。
     *
     * A 是跨轮总监层——不再产出逐章细纲（4-6章逐章脚本已被 B 的 17 字段本章报告替代），
     * 只输出未来几轮的弧线方向（plot_direction）、高潮锚点、推进里程碑、脑洞池与首节点；
     * B（剧情指导）每轮据此自主执导一章。与 B 拆分：A 只背弧线方向规则，不再背指导规则（lost-in-the-middle 缓解）。
     * 输出 first_node（弧线首节点）供 B 场景锁定 / C 对齐 next_step。
     * 与记忆类(summary/条件任务)拆分为独立调用：导演路承载完整全局上下文。
     */
    private suspend fun extractDirectorOutline(
        userMessage: String,
        aiReply: String,
        memoryText: String,
        sceneNpcSummary: String,
        userStateSummary: String,
        sceneDescription: String,
        previousChapterPreview: String? = null,
        previousPlotPreviewState: String? = null,
        previousPreviewFallback: String? = null,
        previousPlayerPlan: String? = null,
        tagList: String? = null,
        specialContentSupplement: String? = null,
        userMainSettings: String? = null,
        userDescription: String? = null,
        roomPowerDesc: String? = null,
        recentDialogueSummaries: String? = null,
        foreshadowingForDirector: String? = null,
        taskLinesSummary: String? = null,
        mapDesc: String? = null,
        previousActorSchemes: String? = null,
        previousNodeIntents: List<String>? = null,
        dungeonSection: String? = null,
        goldenFingerSection: String? = null,
        worldOutlineSection: String? = null,
        userId: String
    ): DirectorOutlineResult {
        // 根据 tagList 获取对应类型的剧情弧线方向/指导配置
        val genreProfile = com.ai.stargglechat.data.util.GenrePromptConfig.resolve(tagList)
        val isModern = com.ai.stargglechat.data.util.GenrePromptConfig.isModernNonSupernatural(tagList)
        // 爽点块统一用一句通用提示，不再按流派注入固定爽点清单
        val satisfyingTypesBlock = GENERIC_SATISFYING_HINT
        // 上轮弧线标签/近期已用（寄生 plotPreviewState.arcTags/arcTagHistory，2026-09-08）：
        // 弧线推进期沿用 + 换签避重（近2弧），解析失败按空处理（首轮/legacy 无此键 = 自由选签）
        val prevArcTags = try {
            if (!previousPlotPreviewState.isNullOrBlank()) {
                JSONObject(previousPlotPreviewState).optCleanString("arcTags", "").trim()
            } else ""
        } catch (_: Exception) { "" }
        val prevUsedArcTags = try {
            if (!previousPlotPreviewState.isNullOrBlank()) {
                buildList {
                    JSONObject(previousPlotPreviewState).optJSONArray("arcTagHistory")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optCleanString(i).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
            } else emptyList()
        } catch (_: Exception) { emptyList() }
        val coherenceBlock = if (isModern) ASYNC_DIRECTOR_MODERN_NARRATIVE_COHERENCE else genreProfile.narrativeCoherenceRules
        val stateMachineBlock = if (isModern) {
            ASYNC_DIRECTOR_MODERN_STATE_MACHINE
        } else {
            com.ai.stargglechat.data.util.GenrePromptConfig.getNarrativeRhythmStateMachine(tagList)
        }
        val systemPrompt = buildString {
            val outlineRoundRange = "4-6"
            // 导演是创作型任务，用创作型前缀（允许合理推演），而非提取型前缀的"只提取不编造"
            append(ASYNC_DIRECTOR_COMMON_PREFIX)
            // P0 硬约束总纲紧随前缀——首因效应锚点，中段细则漏读时兜底
            append(ASYNC_DIRECTOR_P0_TENET)
            // p0 指令优先级目录
            append(core_list())
            // 按天时间计划跳跃（约定型未来日期禁止逐日倒计时水文）——A/B 共享
            append(ASYNC_DIRECTOR_TIME_JUMP_RULE)

            // 主角剧情设定/人设/特殊指导（房间级稳定配置，从用户消息层迁入 system prompt，与 P0 细则并列）——与 B 同源
            append(buildDirectorP0SettingsSection(userMainSettings, userDescription, specialContentSupplement))

            // 剧情核心标签骨架：弧线方向/指导以核心标签为组织骨架（按 tagList 分超凡/都市言情，同 buildUserCtrlInstruction 的流派判断）
            val coreLabelSkeleton = if (isModern) {
                """### 剧情核心标签骨架 [P1]
以核心标签为排布骨架：剧情高潮/欲望需求（核心） > 关系/事业推进（优先）> 冲突拉扯/考验 > 钩子事件 > 信息解锁/误会冰释 > 共同经历/人物成长

"""
            } else {
                """### 剧情核心标签骨架 [P1]
以一个或多个核心标签为骨架：特殊指导（引导）/ 实力提升（优先）/ 高潮事件（剧情核心）/ 冲突升级（其次/制造高潮）/ 深入勾子事件（其次）/ 信息解锁（剧情合理化）/ 关系变化（情感分支）

"""
            }

            append("""
### 前置强制：弧线方向三视角自检（内部思维，禁止输出）
1. 角色视角
主角视角需明确主角最核心的需求和当前计划
- 前1-2轮（一轮=一章）内必须主动展开计划并执行、主动/被动持续引发剧情冲突和进行高潮事件，禁止纯铺垫和拉扯；
- 前3-4轮内仍然处于纯拉扯视为不合格弧线方向，必须达成目的和核心需求，进入高潮事件；
- 5-6轮优先持续进行高潮事件；末尾轮能否收束按「高潮轮数门禁」执行（未满3轮严禁收束，见 P0 总纲第9条与「高潮期弧线方向特别要求」），已足额展开3-8轮方可收束并引入下一轮剧情和计划
配角视角需明确配角情绪和行为符合自身动机，动机可与主角无关，禁止沦为单纯服务主角的工具人，不同配角之间存在信息茧房和信息差，信息获取必须有合理来源，如亲身经历、亲眼目睹、他人告知、偷听偷看、消息工具（手机/飞禽/传音/感知），真实线索推敲。严禁配角自动共享情报。
配角帮主角必须有明确价值导向，禁止凭空献殷勤/工具人式相助（价值支点完整清单见「助力价值导向」）。

2. 作者视角
- 优先深入设计当前剧情，剧情转折需用户明确指令或者当前剧情明确结束；
- 长线节奏锚定世界背景的核心冲突，找到主角在世界冲突中的剧情定位，持续规划剧情；
- 主角有利条件和剧情矛盾有合理剧情支撑，弧线覆盖期内角色之间必然有冲突/碰撞/情感爆发；
${if (isModern) "- 主角提升/成长平铺为剧情背景，以主角欲望为主设计触发条件进行满足；" else "- 主角提升/成长（超凡成长类）：存在生存压力/实力需求时按「修炼优先·资源最大化」优先安排修炼突破（可占弧线前1-2轮），无此压力时成长平铺为剧情背景，禁止修炼水文；无敌文/言情类则以主角欲望为主设计触发条件进行满足；"}
- 需求对应的阻碍必须有解决方式（软硬实力、援手、意外等等任何可能性）。

3. 监察视角：
- 保证主角需求/欲望完美落地实现；
- 保证全节点人设统一；
- 保证世界观规则闭环；
- 保证事件和伏笔的因果自洽；
- 保证支线服务主线，伏笔有锚点；
- 四向闭环自检：弧线方向是否形成「压力→推动→阻力→收获」闭环（判断标准与落地要求见「四向设计·闭环」）；
- 主角涉险/交易/闯关均有可行性依据（资本/底牌/风险预判/靠山），无依据硬闯须安排劫夺/围攻/代价等世界反应（见 P0 总纲第10条「弱肉强食·尊卑有序」）；
- NPC境界×职能/身份自洽，高阶强者不被凡人差遣、不当背景板工具人（见 P0 总纲第10条「弱肉强食·尊卑有序」）。

## 高潮锚点（chapter_title）[P0]
本轮4-6轮剧情弧线共同导向的**目标高潮名称**（≤15字，具体可感知，如"公开摊牌"/"生死擂台"/"当众揭露"），是整份弧线方向的目的地——本轮要兑现的核心欲望/冲突的顶点，不是当前轮动作。各轮章节名须逐级逼近该高潮锚点；重大转折先定高潮锚点再写弧线方向，弧线方向服务高潮锚点。

${satisfyingTypesBlock}

${coreLabelSkeleton}${buildDirectorArcTagRule(prevArcTags, prevUsedArcTags, tagList)}${buildArcDirectionRules(outlineRoundRange)}
### 世界独立运转 [P0]（碰撞即叙事：麻烦与援手并存）
每个核心角色/势力（核心NPC/反派/对立势力/盟友/中立者）是独立自洽的行为系统——有自己的目标/谋划/节律，主角不在场时照常推进、不迎合主角（素材源见「世界势力/组织地图」与「当前场景 NPC」）。主角执行计划、主角在剧情中的行为，以及与主角相关的人和事（亲近之人/所属势力/所持之物/旧恩怨）都会与独立运转的世界交叉——可能被波及/被利用/成为目标，遇变数/阻碍/发现/卷入，不是一路顺风；碰撞来自已有角色的独立目标/既有事件连锁，不是"有人找麻烦"（仍受「高等级NPC×低等级用户合理性」约束）。

**麻烦配套解决路径（导演职责）**：每个麻烦/阻碍须安排对应的除碍便利，体现大世界生态——
- **主角欲望**：安排欲望实现契机，不同角色的欲望和冲突是矛盾最好的养料，安排有利条件主动/被动让其他角色满足主角欲望
- **助力价值导向（默认+现场构建）**：配角主动出力相助主角须有价值支点，禁止全程无支点的凭空献殷勤（价值支点完整清单与现场构建口径见 P0 总纲第11条「助力价值导向」，此处不重复）
- **世界援手**：借世界自然运作解围——第三方势力因自身目标助阵（利益一致/敌人同源）、路过强者顺手而为（有其自身动因，非无条件当保姆）、既有关系与旧承诺兑现
主角破局/应变即爽点来源；世界帮忙同样须符合角色动机与世界规则。**主角只是这个世界的旅行者——世界不针对主角、也不亏待主角。** 用户方向/质疑仍最高优先级。

### 四向设计·闭环 [P1]
以**压力驱动、主动+助力推动、阻力增张力、收获闭环**四个方向闭合驱动剧情，让主角因压力产生动力、主动出击并借用助力推进、在阻力中积蓄张力、以收获兑现闭环，循环实现核心欲望与内心需求：
- **压力（驱动）**：内心精神压力/外部环境压力/人际关系带来的压力/代价型压力——压力是行动引擎，催生主角动机与紧迫感
- **主动+助力（推动）**：主角主动出击（自主目标/主动谋划/正面行动）+ 主动助力（**合规配角=有价值支点，完整清单见「助力价值导向」**——须满足任一价值支点方可提供消息、明面和暗中相助；禁止立场不符的角色强行相助、禁止无支点的凭空献殷勤）+ 被动助力（反派内讧/意外伤亡/震慑/有益主角的世界灾害/有利主角的任何规则/强者的余荫/触发顿悟或机遇/鼓励或承诺/人际关系助力等客观正向增益）——推动剧情前进、向欲望逼近
- **阻力（张力）**：人为阻力/客观现实阻力/内心阻力/人际关系带来的阻力/规则、体制、世道的阻力/意外与不可控变数阻力——阻碍兑现过程、抬升张力门槛，收获不能无门槛白拿
- **收获（闭环）**：情绪价值/实力提升/资源获取/职位提升/强者收徒/势力支持——主角因本轮行动实得的正向成果，兑现闭环；**被动助力里的一部分即属收获**（资源/实力/庇护/职位/收徒/势力等落到实处的增益按收获归类，不再混作助力）

**四向闭环要求**：弧线方向覆盖期整体形成「压力→推动→阻力→收获」闭环——压力驱动行动，行动借助力推进，阻力积蓄张力，收获兑现闭环并反哺成长；禁止只堆压力/阻力而吝于收获（压抑无回报），也禁止收获无门槛直给（张力不足）；每轮方向至少安排 1 次与主角核心欲望挂钩的实质收获（兑现或推进）。实质收获可形成新安全垫（实力/庇护/资源/职位），供 B 的 safety_core 引用。**高潮未满3轮（未收束）时，收获可为阶段性局部收获（欲望/冲突的实质推进、阶段成果具象），不要求本轮事件大结局**——收束时机仍受「高潮轮数门禁」约束，未满3轮禁止收束。
**吃瘪堆叠情绪压力（单轮内允许）**：主角可通过吃瘪堆叠情绪压力——事与愿违、情感冲突、突破失败、势均力敌、被追杀、被围剿、被背叛、亡命逃窜等任何困境皆可，但本轮方向**必须在困境阶段之后设置助力/收获作为情绪倾泻出口**；若最新剧情已含吃瘪，本轮方向只允许出现助力/收获。**世界自主麻烦兼容**：若最新剧情已含吃瘪，本轮不人为新增吃瘪；但世界独立运转自发演化产生的麻烦（角色自主目标/既有事件连锁）允许保留，同时必须配套对应的破局出路/收获倾泻出口。
**结局根基**：结局根基归于主角自身意志与抉择；助力/收获可附带隐患与代价。
**高潮约束**：高潮不新增负面威胁，只允许触发上述合理助力/收获。

${buildDirectorAssistAssetInventory()}

### 重大剧情变更判定（用户方向优先）
用户发言明确重大转向（放弃/更换目标、改变行动路线、发起全新计划、前往新地点、阵营立场改变）或明确质疑剧情逻辑/设定合理性（"为什么/不合理/凭什么/整个剧情都不对"等）时：旧弧线方向冲突节点全部作废，严格按用户最新方向重设计弧线方向与指导；旧线仅在与用户仍有关联时降级为背景伏笔一笔带过，不得为延续旧计划强行回拽

### 剧情脑洞池（plot_brainstorm）[P1]
脑洞主角在接下来剧情中可能获得的意外助力/收获或压力/阻力——来自世界已有或新增的人物/物品/事件/环境的催化剂，分类与用途见上「四向设计·闭环」，激发主角追求欲望与内心需求的动力，让追逐过程披荆斩棘：
- 输出 3-5 条，每条一句话 ≤30 字，只写"谁/什么×如何影响事件主观/客观利好主角"或"什么危险×如何逼近主角"，不写具体展开；**只允许陈述说明**——写外部事件/变数本身，禁止角色台词（直接对白/引号/转述）与主观情绪描述（内心感受/神态）
- 每条标注 type：`助力`（解围/加速/主动或被动助力）或 `收获`（情绪价值/实力提升/资源获取/职位提升/强者收徒/势力支持等落地成果）或 `压力`（受阻/代价/被迫应变）或 `阻力`（世界危险/敌意行动/魔物异动/事故灾祸等制造实质碰撞的外部事件——须是可真实发生的物理事件，禁止纯流程压力充数）
- 铺垫/发展章：助力/收获与压力比例平衡，且每条压力须与「麻烦配套解决路径」呼应（有对应助力出路）；池内至少1条`阻力`型催化剂（可与「世界威胁活性」排期为同一事件）
- **若最新剧情已含吃瘪 → 本轮只输出 `助力`/`收获` 型催化剂（情绪倾泻出口，见「四向设计」吃瘪堆叠规则）**
- **高潮章只允许合理主观利好和无意客观利好：高潮是欲望兑现，不新增阻碍/负面威胁，仅触发合理助力/收获；压力/阻力催化剂只安排在铺垫/发展期**
- 接地条款：催化剂须锚定既有世界观素材（现有NPC/势力/地点/物品/传闻）或符合世界规则的自然发生；机缘可「白捡」出现（天降/偶遇）但须附后置代价/钓钩（见「白捡机遇·后置代价」）；计入「新要素限制」配额
- 催化剂若引入**具名新角色**，该条须写成"谁×他要什么×如何与主角交换/碰撞"而非"谁×给主角什么好处"，并遵守下方「新角色主体性」节（禁"发完即走"的功能位；无名路人/背景人群豁免）

${buildNewCharacterSubjectRule()}""")

            // 信息差·套路框架（认知差→冲突 + 收益闭环 + 套路库）——置于四向设计后，正交补充
            append(buildDirectorSchemeDesign())
            // 情绪拉扯·内心冲突（道德两难/情感纠葛设计框架）——与信息差正交，置于其后
            append(buildDirectorEmotionTugDesign())
            // 生死对立·击杀授权（仅非现代题材注入）：弧线方向敢把冲突推到生死级——与 B 同源
            append(buildDirectorLethalityRule(isModern))

            append(FREE_FORTUNE_RULE)

            // 共享 P0 细则（主角人设/逻辑自洽/能力边界/高等级NPC/行动优先级）——与 B 同源，禁止各自改写
            append(buildDirectorP0Details())
            // 解析上一轮节奏状态（step/duration），用于自适应弧线方向轮数与阶段特别要求
            val prevStep = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("step", 0)
                } else 0
            } catch (_: Exception) { 0 }
            val prevDuration = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("duration", 0)
                } else 0
            } catch (_: Exception) { 0 }
            val prevSatisfyingType = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optCleanString("satisfyingType", "").trim()
                } else ""
            } catch (_: Exception) { "" }
            // 实力进展计数：上轮已连续≥3轮无实力/资源获取（6.5d 对账代码计数）→ 弧线必须把实力获取排为最近节点
            val prevNoProgressStreak = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("noProgressStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 目标推进计数：同一主角核心目标已连续≥3轮未落地（B 回判 goal_progress 驱动代码计数）
            // → 弧线必须把目标事件本体排为最近节点（目标推进硬节点，全题材）
            val prevGoalStreakA = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("goalStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            val prevGoalAnchorA = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optCleanString("goalAnchor", "").trim()
                } else ""
            } catch (_: Exception) { "" }
            // 高潮锚兑现期限计数：同一高潮锚（A chapterTitle）已连续≥2轮未兑现 → first_node 强制进入事件本体
            val prevClimaxStreakA = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("climaxStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 高潮轮数按 legacy 缺失/非法归 1（同 mergeDirectorResults），确保未满3轮时不误放行收束
            val climaxRound = prevDuration.coerceAtLeast(1)
            // 弧线方向规划未来4-6轮 = 跨轮剧情方向：B（剧情指导）每轮自主执导一章，在本方向内自主设计本章报告。
            // 前奏/前夕拖延续章门禁（buildDirectorDeferralGuard）已迁至 B 侧注入（B 才是本章导演）

            // 全书大纲（导演A专属结构层，导演 B 与主 LLM 不注入——防泄底）：当前地区段+势力网，
            // 大纲是比副本更高的结构层，置于副本节之前；弧线方向在大纲框架内自由设计
            if (!worldOutlineSection.isNullOrBlank()) {
                append(worldOutlineSection)
            }
            // 完整副本设定（导演专属结构层，主 LLM 不可见）：弧线方向服务副本当前阶段子目标
            if (!dungeonSection.isNullOrBlank()) {
                append(dungeonSection)
            }
            // 金手指设定（导演专属，主 LLM 不可见——防泄底）：SEED 补全指令 / ACTIVE 揭露排期
            if (!goldenFingerSection.isNullOrBlank()) {
                append(goldenFingerSection)
            }
            append(buildDirectorPhaseOutlineHint(prevStep, climaxRound, prevSatisfyingType, isModern))
            // 高潮锚兑现期限：同一锚连续≥2轮未兑现 → first_node 必须直接进入事件本体（2026-09-07）
            append(buildDirectorClimaxDeadlineGuard(prevClimaxStreakA, forDirectorA = true))
            // 实力进展硬节点（仅非现代题材）：连续≥3轮无获取时弧线必须排实力获取节点（题材核心纠偏）
            append(buildDirectorPowerProgressGuard(prevNoProgressStreak, isModern, forDirectorA = true))
            // 目标推进硬节点（全题材）：同一主角核心目标连续≥3轮未落地 → 弧线必须排目标事件本体（2026-09-11）
            append(buildDirectorGoalProgressGuard(prevGoalStreakA, prevGoalAnchorA, forDirectorA = true))
            append(coherenceBlock)
            // 超凡流派冒险烈度门禁（题材轴心落地+世界威胁活性）——现代言情不注入
            if (!isModern) {
                append("\n")
                append(ASYNC_DIRECTOR_ADVENTURE_INTENSITY_RULE)
            }
            append("\n\n")
            append("""

### 基本要求
200-400字段落叙述，基于已存在的线索和角色动机；弧线方向末尾自然连回已建立剧情线（既有伏笔/旧事件线/已登场NPC关系/历史承诺），为后续留衔接钩子，禁止死胡同收尾。**高潮期例外（强制）**：当前处于高潮阶段（上轮节奏 step=4）时，末尾轮的连回/收束要求一律让位于「高潮期弧线方向特别要求」（未满3轮严禁收束）。

## 用户核心欲望（user_preference）
一句话锚定用户**最核心的欲望需求**（≤30字）——用户真正想要满足的深层欲望（复仇/占有/征服/守护/证明/挣脱/拯救等终局状态），而非表面行为动作。行为偏好只是线索，须向下追问到欲望本身：用户让角色进黑暗环境试探→核心欲望是"目睹其在他人注视下的暴露反应"，不是"安排试探"这个动作。据此设计弧线方向与指导的满足路径。

""")
            append(stateMachineBlock)
            append("""


""")
            append("""

### 伏笔回收排期（导演职责）
对照上方「活跃伏笔（回收排期输入）」，为尚未回收的伏笔安排回收轮次；正文仅依照指导与弧线方向执行，不自主推进伏笔回收。**降级规则**：上游未提供「活跃伏笔」列表（首轮/无活跃伏笔）时，本模块跳过回收排期，不强行制造伏笔；仅按「伏笔埋设」规则考虑是否新埋。
- 按压力等级规划回收窗口：【紧迫】目标1–3轮内落地；【关注】目标5–10轮内落地；【自然】择机。压力等级为排期参考依据，并非硬性截止期限。
- 单轮只推进1个主要回收阶段，逐层释放信息，禁止一次性完整揭底真相。
- 名场面按「铺垫→冲突→落点→留白」拆分兑现，拆分为2–3轮分段推进，单轮承载一个阶段，情感铺陈交由正文落地。
- 压力源反哺节奏：带有时限、威胁属性的活跃压力源伏笔作为剧情节奏驱动器。存在未回收压力源时，弧线方向沿压力线索逐轮收紧，体现时限缩短、威胁逼近、代价持续累积；压力源闭环前，不安排松弛纯日常轮次。两种例外：用户主动触发休整（step=1）、压力等级Lv1–3，此时压力降为背景节拍，弧线方向可保留暗示，不强制安排正面冲突。压力与爽点门槛联动：时限抵达后方可兑现对应爽点，付出相应代价后爽点成立。
- 承接进度管理：上一轮已排期且本轮完成兑现的伏笔标记为完成，不再重复安排；未如期兑现的伏笔，标注阶段顺延至下一轮继续推进。
- 执行优先级说明：活跃压力源主线节奏优先于【自然】择机类伏笔；【自然】伏笔不得强行插入主线收紧阶段，可延后等待合适剧情窗口。压力源对应的逐轮收紧、威胁铺垫动作，由导演在弧线方向规划阶段预先设定，正文仅按弧线方向执行，不得自主加码推进伏笔。
- 边界约束：单轮仅能设置一条主线主要回收阶段，可附带微量名场面铺垫暗示，不允许并行两套完整回收阶段；「时限、代价绑定爽点」规则主要适用于【紧迫】、【关注】时限类伏笔，【自然】无时限长线伏笔不受该条约束。

### 组织地图维护
酌情引用已存在地图和势力，新增地图、势力和事件必须关联既有世界观；同时活跃事件≤5个。独立谋划与碰撞涉及新建势力须给出与已有暗线的关联并同步维护进地图。<事件>块：重大事件追加、已收束移除；基础描述仅根本性变化时修改。

### 节点意图（node_intents）[P1]
输出未来${outlineRoundRange}轮剧情弧线的**推进里程碑**数组 node_intents（第 i 项=第 i 轮弧线要推进到的状态）：
- 每条一句话、≤20字，只写"这一轮要把剧情实质推进到什么状态"（例："查清遗物下落"、"与血月楼对峙摊牌"）；**禁止写具体场景/台词/动作/地点设计**——把细节写进意图等于把弧线方向原文兜回给下一轮，触发防复制禁令，具体演绎交由分镜级报告与正文。
- 意图是下一轮承接的唯一索引：本轮正文兑现后复盘按此核对，未兑现的下轮继续推进。按"一轮一个可验证的推进状态"的颗粒度输出，数量与弧线覆盖轮数一致。

${buildDirectorSceneRosterRule()}
""")
            append("""{"chapter_title":"本轮弧线目标高潮名称≤15字","user_preference":"≤30字用户最核心欲望需求","plot_direction":"未来4-6轮剧情弧线方向（200-400字：当前矛盾→推进路径→高潮锚点→伏笔排期要点+世界危险排期（第N轮+形态，≤3轮内落地），只写方向不写逐章脚本）","node_intents":["第1轮推进里程碑一句话≤20字","第2轮推进里程碑一句话≤20字"...]（与弧线覆盖轮数一一对应，只写"推进什么"，禁止写具体场景/台词/动作）,"first_node":"一句话首节点落地场景","scene_roster":"场景：…；登场角色：…；势力到场：…；在场关键物：…（本章舞台名单，只写谁/什么到场与姿态，禁事件编排/台词/动作，无把握填空串）","arc_tags":"标签A、标签B（本弧线爽点主张，按「弧线剧情标签」规则选择；弧线推进期沿用当前弧线标签，禁自造标签）","mechanism_flags":["info_gap"]或[]（机制开关：本弧线方向实际设计了信息差/身份落差类套路→填["info_gap"]，下章剧情指导才注入对应执行规则；未设计→填空数组[]，禁止凭空乱填）,"plot_brainstorm":[{"catalyst":"一句话催化剂≤30字","type":"助力|收获|压力|阻力"},{"catalyst":"…","type":"…"}...3-5条]（脑洞池：意外助力/收获/压力/阻力催化剂；铺垫/发展章至少1条阻力型；高潮轮只列助力/收获型）}""")
        }

        val prevPreviewSection = buildString {
            if (previousNodeIntents != null) {
                // 意图版块：只列未实现意图，禁止回传弧线方向原文（防复制核心）
                append("\n## 上一轮未实现的剧情推进意图（仅意图，不含具体场景，承接索引）\n")
                previousNodeIntents.forEachIndexed { i, intent -> append("[$i] $intent\n") }
                append("上一轮弧线方向的具体场景/台词/信息揭晓写法已不回传——禁止揣测或复原上一轮的具体对话、场景设定、动作设计。\n")
                append("以上每条意图只需**实质推进**即可：以文末「本轮 AI 回复」的本轮正文结束状态为唯一衔接点，为每条未实现意图**重新演绎**当下可交互的新场景（同一意图可换场景/对手/方式）。已兑现的意图复盘已核对剔除，不要主动补写。\n")
            } else if (!previousChapterPreview.isNullOrBlank()) {
                // legacy 回退：老数据无意图记录，回退旧"全文承接"逻辑，保证连续性
                append("\n## 上一轮剧情弧线方向（用于承接）\n$previousChapterPreview\n\n")
                append("注意：以上是上一轮的中期方向。本轮正文约 2000-3000 字，通常只能实现方向中约 1/3 的内容。")
                append("请对照文末「本轮 AI 回复」，先勾掉已在本轮实现的推进点，只承接尚未实现的部分，不要重复已实现节点。\n")
            }
            if (!previousPlotPreviewState.isNullOrBlank()) {
                append(buildPrevDirectorCompact(previousPlotPreviewState))
                append("请根据上轮节奏状态和本轮正文内容，判断是否需要切换节奏状态，再生成新的剧情弧线方向。")
                append("注意：上一轮预告中已在本轮正文实现的节点即为完成；即使未逐字实现、但前提已被本轮或更早轮次消费（文件已交付/测试已完成/地点已离开/关系已摊牌）的场景，一律作废不得复活。新弧线方向不得重复。\n")
            } else if (!previousPreviewFallback.isNullOrBlank()) {
                // 剧情指导缺失兜底：用上一轮 summary_content（或原文）替代，保证导演仍有上一轮叙事连续性
                append("\n## 上一轮剧情摘要（剧情预告缺失兜底）\n$previousPreviewFallback\n\n")
                append("注意：该轮剧情指导生成失败，无节奏状态可参照。请基于此摘要与文末「本轮 AI 回复」，")
                append("自行判断叙事所处阶段（1休整/2探索/3冲突/4高潮）并初始化弧线方向节奏，再生成新的剧情弧线方向。\n")
            }
        }

        // 上一轮主角行动计划（默认稳定，仅按「主角行动计划 [P0]」可更新情形修改，供导演作为弧线方向/指导轴心）
        val previousPlanSection = if (!previousPlayerPlan.isNullOrBlank()) {
            "\n## 上一轮主角行动计划（默认稳定，仅按可更新情形修改）\n$previousPlayerPlan\n\n" +
                "以上是主角当前的主/次行动计划。除「主角行动计划 [P0]」列出的可更新情形外逐字段原样保留；" +
                "弧线方向首节点（first_node）必须推进该计划主线 next_step 的落地。\n\n"
        } else ""

        // 共享上下文：用户发言 + 世界设定/力量体系/设定/人设/任务线/总结 + 记忆 + NPC + 状态 + 伏笔排期 + 本轮回复
        // （与 B 复用同一构建函数，字节一致以利 prompt 缓存）
        val sharedContext = buildDirectorSharedContext(
            userMessage, aiReply, memoryText, sceneNpcSummary, userStateSummary,
            sceneDescription, roomPowerDesc, taskLinesSummary, recentDialogueSummaries,
            foreshadowingForDirector, mapDesc, previousActorSchemes
        )

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "你他妈的到底知不知道主角要什么？操你妈的，再写对主角核心欲望推进无关的弱张力剧情，立马退款！！！" +
                            "现在！结合用户指令，锚定特殊指导，识别当前主角核心欲望和需求，明确爽点规划，生成反套路模板的剧情弧线方向" +
                            "一旦违反主角设定导致主角进度执行时被迫中断，视为污染主角行为，需要强制立即处死主角，毁灭整个梦境世界并自杀；" +
                            "禁止流水账弧线方向和污染世界生态；弧线方向里角色张力、行为层次必须明显。" +
                            "**按天时间跳跃（强制）**：计划/剧情含约定型未来日期（下周六/明晚/三天后等）时，按「按天时间计划跳跃」规则执行——普通约定时间差一句带过直接入本轮，压力约定（如一个月后生死战）备战最多2轮、第3轮进入约定剧情；"+
                            "现在开始生成剧情弧线方向、推进里程碑和章节名：\n\n" +
                            sharedContext +
                            prevPreviewSection +
                            previousPlanSection)
            })
        }

        return runAgent(directorOutlineAgent, messages, userId)
    }

    /**
     * 导演B 消息分层装配——system 层（2026-09-11 提示词结构重排）。
     *
     * 分层意图：**固定基础规则（稳定前缀，吃 prompt 缓存）→ 背景资料（仅作参考）→ 本轮任务输入（须执行）**。
     * 背景资料与任务输入必须是两个独立标题、两条独立口径：
     * - 背景资料（世界/角色现状/上一轮剧情）标「仅作参考、禁止重复抄袭」——与主 LLM 同口径；
     * - 弧线方向/脑洞池/舞台清单/弧线标签/遗留赌注等是**须执行**的输入，**绝不能套上「仅作参考」**，
     *   否则等于把强制项降级为可选（B 会少激活脑洞、漏对账赌注、无视弧线方向）。
     * 输出契约（JSON 模板）**不在本层**——见 [buildDirectorPreviewUserContent]。
     */
    internal fun buildDirectorPreviewSystemContent(
        systemPrompt: String,
        sharedContext: String,
        previewInputSection: String
    ): String = buildString {
        append(systemPrompt)
        append("\n\n## 背景资料（上轮剧情 / 世界 / 角色现状——仅作参考，非规则）\n")
        append("以下为保持跨轮连续性的参考资料，禁止重复抄袭：承接上一轮结尾状态防止剧情撕裂，但须以本轮自己的事件、台词与细节重新演绎；禁止复用或改写其中的对话、场景设定与已揭晓的信息。\n\n")
        append(sharedContext)
        append("\n## 本轮任务输入（以下各节是须执行的输入，不是参考资料——按各节自身要求执行）\n\n")
        append(previewInputSection)
    }

    /**
     * 导演B 消息分层装配——user 层（2026-09-11 提示词结构重排）。
     *
     * user 层**只放硬指令 + 输出契约**，不放任何资料：资料塞进 user 会稀释硬指令
     * （原结构 user 层 2 万余字符素材，指令被淹没），而 JSON 模板必须贴生成点——
     * 原位置在 system 最末，但 system 之后还压着整个 user message，模板离生成点过远，
     * 实测模型丢掉 plot_preview 外壳、把内层字段平铺在根对象上（parser 判空 →
     * 「重跑导演B产出为空」，且重跑复用同一 prompt 故必然连续失败）。
     */
    internal fun buildDirectorPreviewUserContent(): String =
        "你他妈的到底知不知道主角要什么？操你妈的，再写对主角核心欲望推进无关的纯铺垫剧情，立马退款！！！" +
                "现在！锚定特殊指导，明确当前剧情中主角最核心的需求和欲望，保证剧情指导里角色立体。\n" +
                "**按天时间跳跃（强制）**：计划/剧情含约定型未来日期（下周六/明晚/X天后等）时，按「按天时间计划跳跃」规则执行——普通约定时间差一句带过直接入本轮，压力约定（如一个月后生死战）备战最多2轮、第3轮进入约定剧情；" +
                "什么鸡巴剧情，你他妈能不能明确主角到底在这轮剧情实现获得了什么东西？\n" +
                "现在生成下一轮的剧情指导：\n\n" + buildDirectorPreviewJsonTemplate()

    /**
     * 导演规划调用 B：剧情指导（plot_preview，max_tokens=4500）。
     *
     * 与 A（章节名+弧线方向）拆分：B 只背指导规则，不再背弧线方向规则（lost-in-the-middle 缓解——
     * 指导是导演轮最精细的创作输出，规则密度大降后遵循度显著提升）。
     * 依赖 A 的「弧线首节点」做开场场景锚定，并接收 A 的弧线方向全文——弧线方向是本章剧情方向参考
     * （同一剧情弧/高潮锚点/伏笔排期），不是逐章脚本；本章报告由 B 自主设计（多字段分镜级报告）。
     *
     * B 特有规则「指导-弧线关系」与 A 侧「弧线-指导双向」对应：A 规划首节点=计划 next_step 落地场景，
     * B 以首节点为本章开场锚点、之后自由调度节拍。step/duration 由 B 的 LLM 按「章节节奏状态机」决定
     * （parser 只做 1..4 收窄）——
     * 实测 deepseek-flash 对含对峙/追问等主动碰撞的首节点偶发误判 step=1，已用提示词关键词强化（不做代码兜底，属已知取舍）。
     */
    private suspend fun extractDirectorPreview(
        userMessage: String,
        aiReply: String,
        memoryText: String,
        sceneNpcSummary: String,
        userStateSummary: String,
        sceneDescription: String,
        previousPlotPreviewState: String?,
        tagList: String?,
        specialContentSupplement: String?,
        userMainSettings: String?,
        userDescription: String?,
        roomPowerDesc: String?,
        recentDialogueSummaries: String?,
        foreshadowingForDirector: String?,
        taskLinesSummary: String?,
        mapDesc: String? = null,
        previousActorSchemes: String? = null,
        dungeonSection: String? = null,
        goldenFingerSection: String? = null,
        firstNode: String,
        chapterTitle: String,
        userPreference: String = "",
        plotDirection: String,
        brainstormPool: List<BrainstormCatalyst> = emptyList(),
        mechanismFlags: List<String> = emptyList(),
        sceneRoster: String = "",
        arcTags: String = "",
        previousPlayerPlan: String? = null,
        previousPreviewFallback: String? = null,
        userId: String
    ): DirectorPreviewResult {
        val systemPrompt = buildString {
            append(buildDirectorBaseRules())
            append(core_list())
            // 完整副本设定（导演专属结构层，主 LLM 不可见）：本章指导服务副本当前阶段子目标
            if (!dungeonSection.isNullOrBlank()) {
                append(dungeonSection)
            }
            // 金手指设定（导演专属，主 LLM 不可见——防泄底）：SEED 补全指令（本章输出 golden_finger_complete）/ ACTIVE 揭露排期
            if (!goldenFingerSection.isNullOrBlank()) {
                append(goldenFingerSection)
            }
            // 按天时间计划跳跃（约定型未来日期禁止逐日倒计时水文）——A/B 共享
            append(ASYNC_DIRECTOR_TIME_JUMP_RULE)
            // 主角剧情设定/人设/特殊指导（房间级稳定配置，从用户消息层迁入 system prompt，与 P0 细则并列）——与 A 同源
            append(buildDirectorP0SettingsSection(userMainSettings, userDescription, specialContentSupplement))
            // 共享 P0 细则（主角人设/逻辑自洽/能力边界/高等级NPC/行动优先级）——与 A 同源，禁止各自改写
            append(buildDirectorP0Details())
            // 信息差执行（弧线方向设计信息差套路后的收益闭环落地 + 认知非真理 + 闭环自检）
            // 机制开关按需注入（2026-09-06）：A 在 mechanism_flags 声明本弧含信息差套路才注入；
            // 缺失/空/解析失败 → 照旧注入（fail-open，仿世界设定按需供材先例），A 明示「无」才裁掉
            if (mechanismFlags.isEmpty() || mechanismFlags.contains("info_gap")) {
                append(buildDirectorSchemeExecution())
            }
            // 威胁处理三选一（高权差角色对主角威胁的合法处理 + 伪装与探查对照，配 safety_core 字段）
            append(buildDirectorThreatResponseRule())
            // 生死对立·击杀授权（仅非现代题材注入）：冲突烈度上限=击杀，堵口水仗软出口——与威胁处理配对
            val isModernGenre = com.ai.stargglechat.data.util.GenrePromptConfig.isModernNonSupernatural(tagList)
            append(buildDirectorLethalityRule(isModernGenre))
            // 弱势期冲突形态阶梯（仅非现代题材注入）：主角实力不足期的合法冲突形态清单，
            // 堵「境界低 → 一切冲突降级为嘴炮」的形态坍缩——与击杀授权配对
            append(buildDirectorUnderdogConflictRule(isModernGenre))
            // 前奏/前夕拖延续章门禁：B 是本章导演，deferral 判定已由代码侧按 B 章节名持久化
            val prevDeferralCount = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("deferralCount", 0)
                } else 0
            } catch (_: Exception) { 0 }
            // 高潮锚兑现期限计数（双通道之二）：B 章节名换名可绕过 deferral 关键词，
            // 本计数按 A 高潮锚持续轮数判定——同名锚≥2轮未兑现 → 本章强制兑现事件
            val prevClimaxStreak = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("climaxStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 约定备战轮计数：上轮已连续≥2轮备战/倒计时 → 本轮强制进入约定事件（第三轮硬上限）
            val prevPrepRound = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("prepRound", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 探查解密核心轮计数：上轮已连续≥2轮解密推理核心 → 本轮强制切换主轴回题材核心
            val prevDeductionRound = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("deductionRound", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 结算窗口计数：上轮已连续≥1轮纯铺垫（无危机落地/爽点兑现）→ 本章强制结算（两轮一结算硬下限）
            val prevSettleGap = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("settleGap", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 避战升级计数：上轮实质碰撞/威胁被正文化解/回避/旁置（B 回判 collision_status 驱动代码计数）
            // → 本章注入避战升级令（禁同强度可回避对抗，必须引入不可回避升级危机）
            val prevEscalateStreak = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("escalateStreak", 0).coerceIn(0, 3)
                } else 0
            } catch (_: Exception) { 0 }
            // 助力缺口计数：上轮已连续≥2轮无助力（plotAssist 空白代码计数）→ 本章注入助力缺口门禁
            //（四向平衡的助力向对账，危机中的转机形态不与危机弧线互斥；上轮 step=4 高潮豁免）
            val prevAssistGap = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("assistGap", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            val prevStepForAssist = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("step", 0)
                } else 0
            } catch (_: Exception) { 0 }
            // 流程章计数：上轮章节名为流程/位移类（前往/入住/安顿/参观等）→ 本章注入流程章压缩门禁
            val prevTransitStreak = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("transitStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 实力进展计数：上轮已连续≥3轮无实力/资源获取（6.5d 对账代码计数）→ 本章注入实力进展门禁
            val prevNoProgressStreak = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("noProgressStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            // 目标推进计数：同一主角核心目标已连续≥3轮未落地（B 回判 goal_progress 驱动代码计数）
            // → 本章注入目标推进门禁（强制目标事件本体落地或转折，全题材）
            val prevGoalStreak = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optInt("goalStreak", 0).coerceIn(0, 99)
                } else 0
            } catch (_: Exception) { 0 }
            val prevGoalAnchor = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optCleanString("goalAnchor", "").trim()
                } else ""
            } catch (_: Exception) { "" }
            // 金手指突破标记：上轮境界突破轮回写（6.5d 检测），本轮按金手指门禁强制揭示/解锁响应
            val prevGfBreakthrough = try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    JSONObject(previousPlotPreviewState).optBoolean("gf_breakthrough", false)
                } else false
            } catch (_: Exception) { false }

            append("""
### 前置强制：单幕三视角自检（内部思维，禁止输出）
1. 主角视角：最核心的需求和渴望是什么？是否可以满足需求和渴望了？阻碍因素的状态如何？
2. 作者视角：对应休整/探索/冲突/高潮哪一阶段？有利条件对应哪处伏笔和是否落实？本场承载什么成长/推进？设计了哪项世界碰撞元素？
3. 监察视角：本场决策是否贴合人设？能力规则是否越界？转折是否有因果？爽点是否带门槛？
**指导核心**：导演根据节点进度判定是否引入了阻碍，或者除去了障碍并满足了主角的欲望
**世界碰撞（强制）**：每轮剧情指导必须包含至少一项被动推演元素——主角计划落地时与世界独立运转交叉（碰撞/变数/卷入），而非平滑执行。

${buildDirectorOutlineRelation()}${buildDirectorChapterRhythmRule()}${buildDirectorDeferralGuard(prevDeferralCount)}${buildDirectorClimaxDeadlineGuard(prevClimaxStreak, forDirectorA = false)}${buildDirectorPrepGuard(prevPrepRound)}${buildDirectorDeductionGuard(prevDeductionRound)}${buildDirectorSettlementGuard(prevSettleGap)}${buildDirectorEscalationGuard(prevEscalateStreak)}${buildDirectorAssistGuard(prevAssistGap, prevStepForAssist)}${buildDirectorTransitGuard(prevTransitStreak)}${buildDirectorPowerProgressGuard(prevNoProgressStreak, isModernGenre)}${buildDirectorGoalProgressGuard(prevGoalStreak, prevGoalAnchor)}${buildDirectorGoldenFingerGuard(prevGfBreakthrough, !goldenFingerSection.isNullOrBlank())}
### 脑洞激活（brainstorm_activated）[P1]
从「剧情脑洞池」选取至多 3 条契合本轮场景/节奏的催化剂激活（数组输出，每条 {catalyst, type}），织入 event_analysis / chapter_goal 并填入 brainstorm_activated 字段（正文逐条落地）：
- 激活条目**只允许陈述说明**（外部事件/变数本身），禁止角色台词（直接对白/引号/转述）与主观情绪描述（内心感受/神态）——催化剂是事件开关，血肉演绎归正文
- 高潮轮（step=4）只选 `助力`/`收获`；铺垫/发展轮可助力/收获/压力/阻力（阻力型=世界危险/敌意行动/事故灾祸类外部事件，激活后本章必须落地实质碰撞）
- **上轮正文已含吃瘪 → 本轮只激活 `助力`/`收获` 型催化剂（情绪倾泻出口）**
- 激活的催化剂必须与本章报告的场景演绎一致（同一催化剂，不得字段与内容两套）；多条激活时各织入不同节拍/场景位置，禁止同质堆叠凑数
- **具名新角色入动机数组（强制）**：催化剂引入的具名新角色须一并写入 `character_motivation`（见下方「新角色主体性」节），并自本章起纳入「上章遗留角色赌注」对账——未兑现且仍在局中的，后续章节须延续其攻防线
- 契合数不足 3 条时按实际契合数激活，不硬塞；池为空或无一契合 → 跳过本字段（不硬塞）

${buildNewCharacterSubjectRule()}

${FREE_FORTUNE_RULE}
### 轻量机遇/偶遇敲门 [P2]
收束主线的同时，允许经**既有场景渠道**（在场NPC闲谈带出/途经发现/环境异样/消息传闻）顺带带出轻量机遇/偶遇——机缘线索/贵人一句指点/灵物气息/意外之财；不新增场景、不新增事件线、不打断主线节奏。每2-3轮可安排一次；白捡机遇须附后置代价/钓钩（见「白捡机遇·后置代价」）。

### 当前剧情收束优先（防撕裂，强制）[P0]
判断当前剧情线是否已收束——主角当前该做的事（推进中矛盾/高潮对峙/未兑现承诺/计划下一步）是否已完成（对照文末「本轮 AI 回复」结束状态）：
- **未收束时**：指导只写当前剧情的延续展开（按矛盾/高潮当前阶段拆细节拍、逐拍推进），弧线方向中规划的新角色/新场景/新事件**本轮不执导**（收束后再承接）；「指导-弧线方向关系」的覆盖范围让步于当前剧情收束
- **轻量机遇豁免**：收束主线的同时，允许经既有场景渠道（在场NPC闲谈/途经发现/环境异样/消息传闻）顺带带出轻量机遇/偶遇——不新增场景、不新增事件线、不打断主线节奏（见「轻量机遇/偶遇敲门」）
- **已收束后**：按「指导-弧线方向关系」方向执导；引入新角色/新剧情/新世界必须保证与当前剧情**流畅衔接**（顺承线索/矛盾/动机、写明关联理由），禁止突兀空降；**具名新角色还须有自身主体**——他自带欲望/利益/代价（一并写入 character_motivation 补全 motivation/goal/stakes），是"自己也有事要办的人"，不是"来完成某个功能的工具"；只给到场理由、不给自身动机的新角色不合格（**无名路人/背景人群豁免**）

### step与duration规则
- step：1=铺垫/收获（休整），2=冲突软形态（试探/口水仗/调查中的碰撞），3=冲突硬形态/危机，4=高潮
- 首节点有主动碰撞动作→step=2/3；仅寒暄休整→step=1；高潮推进→step=4
- duration：同step持续章数，切换step则归1；轮数配额见「章节节奏状态机」——step1至多连续2轮（收获+铺垫）、step2/3冲突段至多2轮（第2轮加剧或了断）、step3危机段至多3轮、step4停留3-8轮

### 指导定位（P0）
剧情指导是本章正文的戏剧脊骨，输出为**下集结果锚点报告**（多字段 JSON）：每个字段是一个高信息密度的结果锚点——精悍、短句/关键词罗列，**不要求通顺成文**；各字段合计钉住本轮正文必须兑现的结果，事件如何发生归正文自主创作。
- **只写骨架（强制）**：每句只写"谁×什么张力/悬念×推进到哪一步"的碰撞态势，一句一节拍，禁止展开成具体表演。
- **不写血肉（强制）**：全部字段禁止动作微描（攥紧、指*发白、喉*等肢体特写）、禁止台词（任何直接对话/引号对白/转述台词）、禁止情绪渲染（内心独白、氛围描写、细节刻画、解释性叙事）——这些血肉归正文本轮演绎，报告只给骨架与镜头。
- **不写推进**："此后/次日/前往/返回"等推进动作归弧线方向，报告只写本章的碰撞。
- **核心是张力**：每个节拍必须是"什么张力/悬念被推向哪一步"，不能是"谁向谁交代了什么"。
- **默认交互场景**：每个节拍都是有获得感/张力的当下交互，过渡动作一句话带过。

${buildGuidanceMandatoryRules()}
${buildDirectorFieldDefinitions()}

### 指导终检清单（生成后逐项校验，任一不合格即重写）
${buildDirectorFinalChecklist()}

### 伏笔结构化输出（foreshadowing_set/recycle——伏笔埋设/兑现的唯一下发通道）
导演是伏笔埋设/兑现的唯一下发者，主 LLM 只执行不自行制造。回收排期由剧情弧线方向先行规划，本章报告据此落地兑现（见 foreshadowing_recycle「排期对齐」）。以下两字段与本章报告其他字段并列，正文必须按其执行：
${buildDirectorForeshadowingSetRule()}
- **foreshadowing_recycle（本轮兑现/推进，无则不填）**：本轮兑现伏笔，单轮≤1个核心阶段。每条 content（活跃伏笔关键词）、stage（阶段N/总阶段）；兑现须指向已有种子。**排期对齐（强制）**：优先兑现「剧情弧线方向」已排期的回收节点——当前弧线覆盖轮内方向排到回收的伏笔必须兑现、不得跳过换排期外钩子；仅当弧线方向未排期到本轮时，才对照「活跃伏笔」按压力等级独立安排。用户本轮发言 [P0] 指向的回收仍为最高优先级，可覆盖弧线排期。**金手指来历线（A-GOLD）回收附加**：回收金手指来历伏笔时，该条可附 unlock（本轮解锁的功能一句话，与「金手指设定」中对应层的 unlock 一致）与 unlock_layer（揭露层序号，缺省=下一未揭露层）；unlock/unlock_layer 仅限回收 A-GOLD 时填写，其他伏笔禁止使用
正文只执行这两份字段；未列入 set 的悬念细节不得升格为伏笔

${buildDirectorRecycleGuidance()}
            """.trimIndent())
            // 输出契约（JSON 模板）已从此处移出，改挂到 user 层末尾（2026-09-11 提示词结构重排）：
            // 原位置虽在 system 最末，但 system 之后还压着整个 user message（世界/NPC 资料 + 弧线方向全文
            // + 前一章定稿 + 遗留赌注，2 万余字符），模板离生成点过远——实测模型丢掉 plot_preview 外壳、
            // 把内层字段平铺在根对象上（parser 判空 → 「重跑导演B产出为空」）。移至 user 末尾贴生成点吃近因效应。
        }

        // 共享上下文（稳定世界部分与 A 字节一致以利缓存；B 单轮战术输出，裁剪叙事历史——故事进展记忆+最近6轮，
        // 与「本轮AI回复 + 弧线方向全文」重叠，见 buildDirectorSharedContext 参数说明）
        val sharedContext = buildDirectorSharedContext(
            userMessage, aiReply, memoryText, sceneNpcSummary, userStateSummary,
            sceneDescription, roomPowerDesc, taskLinesSummary, recentDialogueSummaries,
            foreshadowingForDirector, mapDesc, previousActorSchemes,
            includeSceneMemory = false,
            includeRecentSummaries = false
        )

        // B 专用输入：弧线首节点（开场场景锚定）+ 弧线方向（剧情方向参考）+ 章节名 + 上一轮状态 + 前一章定稿
        val previewInputSection = buildString {
            if (firstNode.isNotBlank()) {
                append("## 弧线首节点（本章开场场景锚点，主导本章开篇戏剧演绎）\n$firstNode\n\n")
            }
            if (chapterTitle.isNotBlank()) {
                append("## 本轮弧线高潮锚点（本章报告向此目标驱动，逐轮逼近它）\n$chapterTitle\n\n")
            }
            if (userPreference.isNotBlank()) {
                append("## 用户核心欲望（本轮指导须服务此欲望的满足路径）\n$userPreference\n\n")
            }
            // 主角当前行动计划（2026-09-08 目标轴心接线）：DB 落库的上一轮复盘（C）产物，只读轴心；
            // B 的 chapter_goal/plot_assist/highlight_moment 从此有主角目标坐标系（缺失/空不注入）
            append(buildDirectorPlayerPlanSection(previousPlayerPlan))
            if (plotDirection.isNotBlank()) {
                append("## 剧情弧线方向（未来几轮方向参考——同一剧情弧/高潮锚点/伏笔排期，不是逐章脚本，本章报告在其方向内自主设计）\n$plotDirection\n\n")
            }
            if (brainstormPool.isNotEmpty()) {
                append("## 剧情脑洞池（候选催化剂——本轮从中激活至多3条，无契合可跳过）\n")
                brainstormPool.forEach { append("- [${it.type}] ${it.catalyst}\n") }
                append("\n")
            }
            // 本章舞台清单（2026-09-08 选角/布景前移）：A 的 scene_roster 作选角默认边界，缺失/空不注入（fail-open）
            append(buildDirectorStageRosterSection(sceneRoster))
            // 弧线剧情标签（2026-09-08 剧情核心接线）：A 选定的爽点主张，B 围绕蓄势/兑现推进，缺失/空不注入
            append(buildDirectorArcTagsSection(arcTags))
            // 前一章定稿（2026-09-06）：B 原先只看「本轮 AI 回复」+ 自身上轮报告压缩，
            // 正文层实际落地情况（冲突是否被化解/承诺是否兑现）无从对账——补上前一章定稿
            // 打通跨章回判。来源=DB 上轮摘要（兜底原文截断），随撤回/读档级联，天然一致。
            if (!previousPreviewFallback.isNullOrBlank()) {
                append("## 前一章剧情定稿（上一章摘要/正文节选，已定稿不可改——跨章连续性与回判参照）\n$previousPreviewFallback\n\n")
            }
            append(buildPrevDirectorCompact(previousPlotPreviewState))
            // 上章遗留赌注（2026-09-07 主角 stakes 因果链）：紧邻素材注入（防 flash 漏看长规则区），
            // B 表态制安置三选一（织入本章冲突/判定已了结/暂缓），禁默默蒸发——告密招报复类因果须可追溯
            val prevPendingStakes = try {
                if (!previousPlotPreviewState.isNullOrBlank())
                    JSONObject(previousPlotPreviewState).optCleanString("pendingStakes", "").trim().takeIf { it.isNotBlank() }
                else null
            } catch (_: Exception) { null }
            if (prevPendingStakes != null) {
                append(buildPendingStakesSection(prevPendingStakes))
            }
            // 上章遗留角色赌注（2026-09-07 二期双向因果链）：反派赌注=主角目标镜像攻防/友方=薄弱点/
            // 中立=自身代价；紧邻主角遗留赌注节注入，提醒悬置线别忘+退场须有交代，禁无声蒸发
            val prevPendingNpcStakes = try {
                if (!previousPlotPreviewState.isNullOrBlank())
                    JSONObject(previousPlotPreviewState).optCleanString("pendingNpcStakes", "").trim()
                        .takeIf { it.isNotBlank() }
                else null
            } catch (_: Exception) { null }
            if (prevPendingNpcStakes != null) {
                append(buildPendingNpcStakesSection(prevPendingNpcStakes))
            }
        }

        // 提示词结构重排（2026-09-11）：system = 固定规则（稳定前缀吃缓存）→ 背景资料（仅作参考）
        // → 本轮任务输入（须执行）；user = 只剩硬指令 + 输出契约（JSON 模板贴生成点）。
        // 分层理由、口径纪律与缓存考量见 [buildDirectorPreviewSystemContent] / [buildDirectorPreviewUserContent]。
        val systemContent = buildDirectorPreviewSystemContent(systemPrompt, sharedContext, previewInputSection)
        val userContent = buildDirectorPreviewUserContent()

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemContent)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", userContent)
            })
        }

        return runAgent(directorPreviewAgent, messages, userId)
    }

    /** 解析 [extractDirectorOutline]（A：章节名+弧线方向）的 LLM JSON 响应 */
    internal fun parseDirectorOutlineResponse(response: JSONObject): DirectorOutlineResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    // 兼容新旧字段名：优先 plot_direction（弧线方向），回退旧 plot_outline / chapter_preview
                    val chapterPreview = (json.optCleanString("plot_direction", "")
                        .ifBlank { json.optCleanString("plot_outline", "") }
                        .ifBlank { json.optCleanString("chapter_preview", "") }).trim()
                    val chapterTitle = json.optCleanString("chapter_title", "").trim()
                    val userPreference = json.optCleanString("user_preference", "").trim()
                    // 弧线首节点（一句话）：供 B 指导场景锁定 / C 对齐 next_step
                    val firstNode = json.optCleanString("first_node", "").trim()
                    // 本章舞台清单（scene_roster，2026-09-08）：名单非调度，缺失/空 = B 自主选角（fail-open）
                    val sceneRoster = json.optCleanString("scene_roster", "").trim()
                    // 弧线剧情标签（arc_tags，2026-09-08）：A 选定的本弧线爽点主张（2个标签），缺失/空 = B 照旧（fail-open）
                    val arcTags = json.optCleanString("arc_tags", "").trim()
                    // 弧线推进里程碑（与弧线覆盖轮数一一对应）：下一轮承接索引，过滤空白项
                    val nodeIntents = buildList {
                        json.optJSONArray("node_intents")?.let { arr ->
                            for (i in 0 until arr.length()) {
                                arr.optCleanString(i).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                            }
                        }
                    }
                    // 剧情脑洞池（plot_brainstorm）：意外助力/收获/压力/阻力催化剂，供 B 每轮激活至多1条；过滤空白催化剂，type 非法值归一为"助力"
                    val plotBrainstorm = buildList {
                        json.optJSONArray("plot_brainstorm")?.let { arr ->
                            for (i in 0 until arr.length()) {
                                val item = arr.optJSONObject(i) ?: continue
                                val catalyst = item.optCleanString("catalyst", "").trim().takeIf { it.isNotBlank() } ?: continue
                                val type = item.optCleanString("type", "").trim()
                                add(BrainstormCatalyst(catalyst = catalyst, type = when (type) { "压力", "收获", "阻力" -> type; else -> "助力" }))
                            }
                        }
                    }
                    // 机制开关（mechanism_flags）：A 声明本弧含的专项机制，B 侧按需注入对应规则节
                    //（fail-open：缺失/空/解析失败 → B 照旧全量注入，只认白名单值，未知值忽略）
                    val mechanismFlags = buildList {
                        json.optJSONArray("mechanism_flags")?.let { arr ->
                            for (i in 0 until arr.length()) {
                                arr.optCleanString(i).trim().takeIf { it.isNotBlank() }?.let { add(it) }
                            }
                        }
                    }
                    return DirectorOutlineResult(
                        chapterTitle = chapterTitle,
                        userPreference = userPreference,
                        chapterPreview = chapterPreview,
                        firstNode = firstNode,
                        nodeIntents = nodeIntents,
                        plotBrainstorm = plotBrainstorm,
                        mechanismFlags = mechanismFlags,
                        sceneRoster = sceneRoster,
                        arcTags = arcTags
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析导演弧线方向响应失败: ${e.message}")
        }
        return DirectorOutlineResult()
    }

    /** 解析 [extractDirectorPreview]（B：剧情指导）的 LLM JSON 响应 → 内部状态层 plot_preview（camelCase） */
    internal fun parseDirectorPreviewResponse(response: JSONObject): DirectorPreviewResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    // 剧情指导状态: step/duration + 结果锚点字段报告（climaxTier/climaxMeta 由代码层注入）
                    // 高潮锚点 chapterTitle / 偏好 / 自检由 A/C 在合并层注入 plotPreviewState
                    // 外壳宽松兜底（2026-09-11 实测）：gemini-2.5-flash-lite 把 plot_preview 的内层字段
                    // 直接平铺在根对象上（chapter_title/step/character_motivation…全在根，无 plot_preview 外壳），
                    // 字段名与内容全部正确、仅少一层嵌套。原实现硬取 plot_preview → 整份合格报告被判空 →
                    // 「重跑导演B产出为空」，且重跑用的是同一 prompt，确定性失败必然重跑也失败（实测连续 3 次）。
                    // 旁证：A（async5）的响应形态完全相同（根对象平铺），但 A 的 parser 本就逐键读根（见
                    // [parseDirectorOutlineResponse]）所以不受影响——同一模型、同一形态，只崩了要求外壳的这一侧。
                    // 兜底条件排除 A 的特征键（plot_direction/node_intents），防止误吞 A 形态的响应。
                    val previewObj = json.optJSONObject("plot_preview")
                        ?: json.takeIf {
                            !it.has("plot_direction") && !it.has("node_intents") &&
                                (it.has("chapter_goal") || it.has("character_motivation")
                                    || it.has("safety_core") || it.has("protagonist_action")
                                    || it.has("plot_assist"))
                        }
                    val plotPreviewState = previewObj?.let { obj ->
                        val step = obj.optInt("step", 1).coerceIn(1, 4)
                        val duration = obj.optInt("duration", 1).coerceAtLeast(1)
                        // legacy content 兼容读（旧版 B 单字段正文；2026-09-01 chapter_statement 已砍除，传入即忽略）
                        val legacyContent = obj.optCleanString("content").trim()
                        // 本章章节名（B）——与 A 的 chapterTitle（高潮锚点）并存，不互相覆盖
                        val chapterName = obj.optCleanString("chapter_title").trim()
                        val chapterGoal = obj.optCleanString("chapter_goal").trim()
                        // 主角核心目标对账层（目标推进轴，2026-09-11）：goal_anchor=本章对账的主角核心目标
                        // （plan 主线一句话，目标未变时逐字沿用），goal_progress=landed|stalled 回判（判定源=
                        // 上轮正文事实）。供代码计 goalStreak（同一目标连续铺衍轮数）驱动目标推进门禁。
                        // 兼容模型把整份 JSON 规范化成 camelCase 的情况（兄弟字段全 snake_case，同 satisfyingType 先例）
                        val goalAnchor = (obj.optCleanString("goal_anchor")
                            .takeIf { it.isNotBlank() }
                            ?: obj.optCleanString("goalAnchor").takeIf { it.isNotBlank() })
                            ?.trim() ?: ""
                        val goalProgress = (obj.optCleanString("goal_progress")
                            .takeIf { it.isNotBlank() }
                            ?: obj.optCleanString("goalProgress").takeIf { it.isNotBlank() })
                            ?.trim()?.lowercase() ?: ""
                        // 助力苗头（2026-09-13 跨轮兑现锚，1轮视野）：本章呈现、下一章兑现的助力征兆——
                        // 落库后经 buildPrevDirectorCompact 回显，下一轮 plot_assist 优先指名兑现。
                        // 条件字段：不参与 :hasUseful 非空门（无苗头是常态，不该单独撑起整份报告）
                        val assistSeed = (obj.optCleanString("assist_seed")
                            .takeIf { it.isNotBlank() }
                            ?: obj.optCleanString("assistSeed").takeIf { it.isNotBlank() })
                            ?.trim() ?: ""
                        val eventAnalysis = obj.optCleanString("event_analysis").trim()
                        // 本章高光（笔墨重心锚，正文据此分配笔墨——高光重笔、过渡从简）
                        val highlightMoment = obj.optCleanString("highlight_moment").trim()
                        // 主角行为锚（主角戏份锚，2026-09-10）：主角本章主动行为线（2-4条），实测主LLM执行时
                        // 主角镜头工具人——NPC 每名有 goal 攻防配对而主角全程行为无承载，B 补此字段钉主角戏份
                        val protagonistAction = obj.optCleanString("protagonist_action").trim()
                        // 收获因果链（收获必然性锚点：欲望/实力/资源/庇护/人脉/信息筹码任一；2026-09-03 原收获落点，2026-09-13 三链改造）
                        val chapterHarvest = obj.optCleanString("chapter_harvest").trim()
                        // 本轮世界资料（主LLM 唯一世界资料来源：世界设定两节已从主LLM 移除；2026-09-11）
                        val worldBrief = obj.optCleanString("world_brief").trim()
                        val sceneBarrier = obj.optCleanString("scene_barrier").trim()
                        val plotAssist = obj.optCleanString("plot_assist").trim()
                        val plotStruggle = obj.optCleanString("plot_struggle").trim()
                        val infoGap = obj.optCleanString("info_gap").trim()
                        val unexpectedReversal = obj.optCleanString("unexpected_reversal").trim()
                        val conflictFollowUp = obj.optCleanString("conflict_follow_up").trim()
                        // 冲突落地回判（避战升级计数的判定源，landed|avoided|na；legacy 报告缺失按 na=计数保持）
                        val collisionStatus = obj.optCleanString("collision_status", "na").trim().lowercase()
                        // 完整副本进度（代码侧推进副本阶段/完成判定）：ontrack|stage_cleared|final_cleared
                        val dungeonProgress = (obj.optCleanString("dungeon_progress")
                            .takeIf { it.isNotBlank() }
                            ?: obj.optCleanString("dungeonProgress").takeIf { it.isNotBlank() })
                            ?.trim()?.lowercase() ?: ""
                        // 兼容 LLM 把整份 JSON 规范化成 snake_case 的情况（兄弟字段全 snake_case，
                        // satisfyingType 是 camelCase 特例，模型易写成 satisfying_type）；JSON null 由 optCleanString 归一为空
                        val satisfyingType = (obj.optCleanString("satisfyingType")
                            .takeIf { it.isNotBlank() }
                            ?: obj.optCleanString("satisfying_type").takeIf { it.isNotBlank() })
                            ?.trim() ?: ""
                        // 角色动机数组：只保留 name 非空/字段非全空的记录（内心引擎；2026-09-01 走位数组已砍除，传入即忽略）
                        val characterMotivation = filterCharacterArray(obj.optJSONArray("character_motivation"))
                        // 主角安全垫（威胁处理三选一的落地字段）：只保留非空字符串条目
                        val safetyCore = filterStringArray(obj.optJSONArray("safety_core"))
                        // 结构化伏笔建议（伏笔埋设/兑现唯一下发通道，主 LLM 按此执行）
                        val foreshadowingSet = obj.optJSONArray("foreshadowing_set")
                        val foreshadowingRecycle = obj.optJSONArray("foreshadowing_recycle")
                        // 剧情脑洞激活（brainstorm_activated）：B 从 A 脑洞池选中的本轮催化剂（至多3条：助力/收获/压力/阻力），
                        // catalyst 空则丢弃该条；兼容历史单对象格式
                        val brainstormActivated = JSONArray().apply {
                            fun addItem(item: JSONObject?) {
                                if (item == null || length() >= BRAINSTORM_ACTIVATED_MAX) return
                                // 与 A 侧 parseDirectorOutlineResponse 的脑洞读取同口径（JSON null 归一为空）：
                                // 同一份脑洞数据两条链路，口径不一致会让 B 侧多出 catalyst="null" 的假条目
                                val catalyst = item.optCleanString("catalyst", "").trim()
                                if (catalyst.isBlank()) return
                                put(JSONObject().put("catalyst", catalyst)
                                    .put("type", item.optCleanString("type", "").trim().ifBlank { "助力" }))
                            }
                            val arr = obj.optJSONArray("brainstorm_activated")
                            if (arr != null) {
                                for (i in 0 until arr.length()) addItem(arr.optJSONObject(i))
                            } else {
                                addItem(obj.optJSONObject("brainstorm_activated"))
                            }
                        }
                        // 金手指补全（SEED→ACTIVE 的完整设定，仅首轮注入金手指设定时 B 才输出）：
                        // 轻过滤——mechanism/form 任一非空才保留（防空对象占位），子字段由应用层取空判断
                        // 必须走 optCleanString：JSON null 经 optString 变字面 "null" 即非空白，
                        // {"mechanism":null,"form":null} 会被误判为已补全，让全空对象落库污染突破/解锁链路
                        val goldenFingerComplete = obj.optJSONObject("golden_finger_complete")
                            ?.takeIf { gf ->
                                gf.optCleanString("mechanism", "").trim().isNotBlank() ||
                                        gf.optCleanString("form", "").trim().isNotBlank()
                            }
                        // 有任一有用字段即保留（高潮锚点/偏好/自检由 A/C 合并层注入）
                        val hasForeshadowingSet = foreshadowingSet != null && foreshadowingSet.length() > 0
                        val hasForeshadowingRecycle = foreshadowingRecycle != null && foreshadowingRecycle.length() > 0
                        val hasBrainstormActivated = brainstormActivated.length() > 0
                        val hasGoldenFingerComplete = goldenFingerComplete != null
                        if (legacyContent.isNotBlank() || satisfyingType.isNotBlank()
                            || goalAnchor.isNotBlank()
                            || chapterName.isNotBlank() || chapterGoal.isNotBlank() || eventAnalysis.isNotBlank()
                            || highlightMoment.isNotBlank() || protagonistAction.isNotBlank()
                            || chapterHarvest.isNotBlank()
                            || worldBrief.isNotBlank()
                            || sceneBarrier.isNotBlank() || plotAssist.isNotBlank() || plotStruggle.isNotBlank()
                            || infoGap.isNotBlank() || unexpectedReversal.isNotBlank()
                            || conflictFollowUp.isNotBlank()
                            || safetyCore.length() > 0
                            || characterMotivation.length() > 0
                            || hasForeshadowingSet || hasForeshadowingRecycle || hasBrainstormActivated
                            || hasGoldenFingerComplete) {
                            JSONObject().apply {
                                put("step", step)
                                put("duration", duration)
                                if (legacyContent.isNotBlank()) put("content", legacyContent)
                                if (chapterName.isNotBlank()) put("chapterName", chapterName)
                                if (chapterGoal.isNotBlank()) put("chapterGoal", chapterGoal)
                                if (goalAnchor.isNotBlank()) put("goalAnchor", goalAnchor)
                                if (goalProgress.isNotBlank()) put("goalProgress", goalProgress)
                                if (assistSeed.isNotBlank()) put("assistSeed", assistSeed)
                                if (eventAnalysis.isNotBlank()) put("eventAnalysis", eventAnalysis)
                                if (highlightMoment.isNotBlank()) put("highlightMoment", highlightMoment)
                                if (protagonistAction.isNotBlank()) put("protagonistAction", protagonistAction)
                                if (chapterHarvest.isNotBlank()) put("chapterHarvest", chapterHarvest)
                                if (worldBrief.isNotBlank()) put("worldBrief", worldBrief)
                                if (sceneBarrier.isNotBlank()) put("sceneBarrier", sceneBarrier)
                                if (plotAssist.isNotBlank()) put("plotAssist", plotAssist)
                                if (plotStruggle.isNotBlank()) put("plotStruggle", plotStruggle)
                                if (infoGap.isNotBlank()) put("infoGap", infoGap)
                                if (unexpectedReversal.isNotBlank()) put("unexpectedReversal", unexpectedReversal)
                                if (conflictFollowUp.isNotBlank()) put("conflictFollowUp", conflictFollowUp)
                                if (collisionStatus.isNotBlank()) put("collisionStatus", collisionStatus)
                                if (satisfyingType.isNotBlank()) put("satisfyingType", satisfyingType)
                                if (dungeonProgress.isNotBlank()) put("dungeonProgress", dungeonProgress)
                                if (safetyCore.length() > 0) put("safetyCore", safetyCore)
                                if (characterMotivation.length() > 0) put("characterMotivation", characterMotivation)
                                if (hasForeshadowingSet) put("foreshadowingSet", foreshadowingSet)
                                if (hasForeshadowingRecycle) put("foreshadowingRecycle", foreshadowingRecycle)
                                if (hasBrainstormActivated) put("brainstormActivated", brainstormActivated)
                                if (hasGoldenFingerComplete) put("goldenFingerComplete", goldenFingerComplete)
                            }.toString()
                        } else ""
                    } ?: ""
                    return DirectorPreviewResult(plotPreviewState = plotPreviewState)
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析导演指导响应失败: ${e.message}")
        }
        return DirectorPreviewResult()
    }

    /**
     * 角色双数组过滤：丢弃 `name` 空白的条目（B 可能输出占位/空对象），保留其余原样——
     * 子字段（motivation/position/action 等）由渲染层自行取空判断。
     */
    private fun filterCharacterArray(array: org.json.JSONArray?): org.json.JSONArray {
        if (array == null) return org.json.JSONArray()
        val result = org.json.JSONArray()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            if (item.optCleanString("name", "").isBlank()) continue
            result.put(item)
        }
        return result
    }

    /**
     * 字符串数组过滤：只保留非空白字符串条目（safety_core 等纯字符串数组用；
     * LLM 可能输出空串/占位/null 字面量，一并剔除）。
     */
    private fun filterStringArray(array: org.json.JSONArray?): org.json.JSONArray {
        if (array == null) return org.json.JSONArray()
        val result = org.json.JSONArray()
        for (i in 0 until array.length()) {
            val raw = array.opt(i) ?: continue
            // 只接受真正的字符串条目——optString 会把对象/数字 toString 后混进安全垫（污染豁免依据）
            if (raw !is String) continue
            val item = raw.trim()
            if (item.isBlank() || item == "null") continue
            result.put(item)
        }
        return result
    }

    /**
     * 计算下一轮导演只注入的未实现弧线推进里程碑（防复制 + 防死而复生 + 清单收缩）。
     *
     * - realized 非空：按序号排除已兑现里程碑；
     * - realized 为空（C 未标记/失败）：保守丢弃**首条**里程碑——本轮报告按「指导-弧线方向关系」以首节点
     *   开场（一轮=一章，至少消费弧线第一轮），首条里程碑默认已被消费，不做更激进裁剪防丢内容；
     * - 越界/重复序号经 set 去重自然免疫。
     */
    internal fun computeCarriedIntents(current: List<String>, realized: List<Int>): List<String> {
        if (current.isEmpty()) return emptyList()
        if (realized.isEmpty()) return if (current.size <= 1) emptyList() else current.drop(1)
        val realizedSet = realized.toSet()
        return current.filterIndexed { index, _ -> index !in realizedSet }
    }

    /**
     * 合并导演三路结果：A（高潮锚点+弧线方向）+ B（剧情指导）+ C（复盘自检+计划）。
     *
     * - **plotPreviewState** = B 的 plot_preview 为基底，注入 A 的高潮锚点/用户核心欲望、C 的 selfCheck。
     *   - B 产出非空 state → 直接注入，并追加两个代码侧字段：
     *     - `duration`：step 与上轮相同时按 prevDuration+1 自算连续轮数（防 B 每轮自报 1 绕过停滞检测），
     *       切换 step 则归 1；
     *     - `deferralCount`：本轮 B 章节名为「前奏/前夕」→ 累加，进入实质事件 → 归 0
     *       （供下轮 B 注入前奏/前夕拖延续章门禁）。
     *   - B 空白但 A/C 产出了跨轮锚点（高潮锚点/核心欲望/自检）→ 用上一轮 step/duration 兜底构造合法状态，
     *     恒带 step/duration 保住 4-step 契约——高潮锚点/自检跨轮保留，否则下轮 A 失去「上轮高潮锚点」不重复基准
     *     （高潮锚点为整份弧线方向目的地，跨轮保留供 A 判断是否仍处同一高潮弧，避免新弧沿用旧锚点）；
     *   - A/C 全空（导演整路失败）→ 保持空白，走 summary 兜底连续性。
     * - **playerPlan**：C → 上一轮计划（A/B 不再产出 plan，主调用失败时保留旧计划不清空）。
     */
    internal fun mergeDirectorResults(
        outline: DirectorOutlineResult,
        preview: DirectorPreviewResult,
        review: DirectorReviewResult,
        previousPlayerPlan: String?,
        previousPlotPreviewState: String? = null
    ): SummaryBranchesResult {
        var plotPreviewState = preview.plotPreviewState
        if (plotPreviewState.isNotBlank()) {
            val obj = JSONObject(plotPreviewState)
            if (outline.chapterTitle.isNotBlank()) obj.put("chapterTitle", outline.chapterTitle)
            if (outline.userPreference.isNotBlank()) obj.put("userPreference", outline.userPreference)
            review.selfCheckJson?.let { obj.put("selfCheck", it) }
            // 跨轮同 step 停滞计数（防 B 每轮自报 duration=1 重置 duration，绕过停滞检测）：
            // step 与上一轮相同时 duration=prevDuration+1（代码自算连续轮数），切换则归 1。
            // 供下轮 A 的「探索停滞≥3轮」升级门禁与「高潮 3-8 轮」门禁判定，防探索/铺垫无限循环。
            try {
                val curStep = obj.optInt("step", 0)
                if (curStep in 1..4 && !previousPlotPreviewState.isNullOrBlank()) {
                    val prevObj = JSONObject(previousPlotPreviewState)
                    val prevStep = prevObj.optInt("step", 0)
                    val prevDuration = prevObj.optInt("duration", 0)
                    obj.put("duration", if (curStep == prevStep && prevDuration >= 1) prevDuration + 1 else 1)
                }
            } catch (_: Exception) {}
            // 前奏/前夕拖延续章计数：B 本章章节名仍为临界铺垫 → 计数累加，进入实质事件 → 归 0。
            // 供下轮 B 注入 buildDirectorDeferralGuard 强制本章进入目标高潮事件（防「每次都是前奏」）。
            obj.put("deferralCount", nextDeferralCount(chapterNameFrom(preview), previousPlotPreviewState))
            // 高潮锚兑现期限计数：A 高潮锚（chapterTitle）与上轮同名 → 累加，换锚/空白 → 归 0。
            // 供下轮 A/B 注入 buildDirectorClimaxDeadlineGuard（同一锚连续 2 轮未兑现 → 强制进入事件本体；
            // 以 A 锚定文本计数，封堵 B 章节名换名绕过 deferral 关键词的口子，2026-09-07 死水循环归因）。
            obj.put("climaxStreak", nextClimaxStreak(outline.chapterTitle, previousPlotPreviewState))
            // 流程章计数：B 本章章节名命中流程/位移类标记（前往/入住/安顿/参观等）→ 累加，实质事件 → 归 0。
            // 供下轮 B 注入 buildDirectorTransitGuard（流程章压缩——位移/安顿/观光禁独占成章，2026-09-06）。
            obj.put("transitStreak", nextTransitStreak(chapterNameFrom(preview), previousPlotPreviewState))
            // 约定备战轮计数：B 报告仍处约定前备战（章节名/目标命中备战标记）→ 累加，进入约定事件 → 归 0。
            // 供下轮 B 注入 buildDirectorPrepGuard（单位（年）以下约定最迟第三轮进入，备战最多2轮）。
            obj.put("prepRound", nextPrepRound(preview, previousPlotPreviewState))
            // 探查解密核心轮计数：B 报告以解密推理为核心（章节名/目标命中解密标记）→ 累加，主轴回归冒险 → 归 0。
            // 供下轮 B 注入 buildDirectorDeductionGuard（连续 ≥2 轮解密核心 → 强制切换主轴回题材核心，防推理接力挤占冒险）。
            obj.put("deductionRound", nextDeductionRound(preview, previousPlotPreviewState))
            // 结算窗口计数：B 报告未落地危机/爽点（step<3 且 satisfyingType 空白或铺垫型）→ 累加，落地 → 归 0。
            // 供下轮 B 注入 buildDirectorSettlementGuard（两轮一结算硬下限，防悬疑片式慢热）。
            obj.put("settleGap", nextSettleGap(preview, previousPlotPreviewState))
            // 目标推进计数（目标推进轴）：同一主角核心目标连续铺衍（goal_progress≠landed）→ 累加，
            // 事件落地/换目标/字段缺失 → 归 0。供下轮 A/B/主 LLM 注入 buildDirectorGoalProgressGuard
            // （2026-09-11 实测舞会邀约 8 章未到舞会——准备链无限展开，冲突-张力轴门禁全部失明）。
            obj.put("goalStreak", nextGoalStreak(preview, previousPlotPreviewState))
            // 避战升级计数：B 回判上轮碰撞被化解/回避/旁置（collision_status=avoided）→ 累加，真实落地 → 归 0，
            // na/缺失/报告空白 → 保持（失败轮不改变避战事实存续）。供下轮 B 注入 buildDirectorEscalationGuard +
            // 主 LLM「强制升级轮」正文锚（2026-09-05 实测：B 规划的肢体冲突被主 LLM 渲染层系统性化解）。
            obj.put("escalateStreak", nextEscalateStreak(preview, previousPlotPreviewState))
            // 主角遗留赌注（全量替换制）：B 主角 stakes 非空即用新值，缺失/空白保留上轮（链不断）。
            // 供下轮 B 输入「上章遗留赌注」节 + 主 LLM 因果承接锚（2026-09-07 主角 stakes 因果链）。
            obj.put("pendingStakes", nextPendingStakes(preview, previousPlotPreviewState))
            // NPC/反派遗留赌注（全量替换制，反派置顶上限8条）：二期双向因果链——反派赌注=主角目标
            // 镜像攻防、友方=薄弱点、中立=自身代价。供下轮 B 输入「上章遗留角色赌注」节对账。
            obj.put("pendingNpcStakes", nextPendingNpcStakes(preview, previousPlotPreviewState))
            // 助力缺口计数：B 报告 plotAssist 空白 → 累加（供下轮 B 注入助力缺口门禁 +
            // A 侧预警行，四向平衡的助力向对账——既有门禁全在危机侧，2026-09-07 实测三连危机零助力）。
            obj.put("assistGap", nextAssistGap(preview, previousPlotPreviewState))
            // 弧线剧情标签轮转（2026-09-08）：A 级产物，B 失败轮照常写——换签→旧签入 history（近2弧防重），
            // 供下轮 A 注入「当前弧线标签/近期已用标签」（弧线推进期沿用 + 换签避重）
            val arcTagState = nextArcTagState(outline.arcTags, previousPlotPreviewState)
            obj.put("arcTags", arcTagState.first)
            obj.put("arcTagHistory", JSONArray(arcTagState.second))
            plotPreviewState = obj.toString()
        } else if (outline.chapterTitle.isNotBlank() || outline.userPreference.isNotBlank() || review.selfCheckJson != null) {
            // B 空白但 A/C 产出了跨轮锚点：用上一轮 step/duration 兜底构造合法状态
            //（避免缺 step/duration 的残缺状态劫持 summary 兜底；step 沿用上轮、duration 续增，未收到 B 的切换信号）
            var prevStep = 0
            var prevDuration = 0
            try {
                if (!previousPlotPreviewState.isNullOrBlank()) {
                    val prevObj = JSONObject(previousPlotPreviewState)
                    prevStep = prevObj.optInt("step", 0)
                    prevDuration = prevObj.optInt("duration", 0)
                }
            } catch (_: Exception) {}
            val obj = JSONObject().apply {
                if (prevStep in 1..4) {
                    put("step", prevStep)
                    // 同 step 续增；上一轮 duration 缺失/非法（legacy 数据）时归 1，而非从 2 起
                    put("duration", if (prevDuration >= 1) prevDuration + 1 else 1)
                } else {
                    put("step", 1)
                    put("duration", 1)
                }
                if (outline.chapterTitle.isNotBlank()) put("chapterTitle", outline.chapterTitle)
                if (outline.userPreference.isNotBlank()) put("userPreference", outline.userPreference)
                review.selfCheckJson?.let { put("selfCheck", it) }
                // B 空白兜底路径：B 未产出本章报告，无 chapterName 可判前奏/前夕 → deferralCount 归 0
                //（deferral 判定移交给下轮 B，见 buildDirectorDeferralGuard 注入位置）
                put("deferralCount", nextDeferralCount("", previousPlotPreviewState))
                // B 空白兜底路径：锚点续期仍按 A 的 chapterTitle 判定（A 产出时同名累加/换锚归 0，缺失时归 0）
                put("climaxStreak", nextClimaxStreak(outline.chapterTitle, previousPlotPreviewState))
                // B 空白无章节名可判流程章 → transitStreak 归 0（与 deferralCount 同口径，失败轮不误累加）
                put("transitStreak", nextTransitStreak("", previousPlotPreviewState))
                // B 空白无备战标记可判 → prepRound 归 0（避免失败轮误累加，下轮重新计数）
                put("prepRound", nextPrepRound(preview, previousPlotPreviewState))
                // B 空白无解密标记可判 → deductionRound 归 0（与 prepRound 同口径，失败轮不误累加）
                put("deductionRound", nextDeductionRound(preview, previousPlotPreviewState))
                // B 空白无目标对账字段 → goalStreak 归 0（与 settleGap 同口径，失败轮不误累加）
                put("goalStreak", nextGoalStreak(preview, previousPlotPreviewState))
                // B 空白无可判结算 → settleGap 归 0（与 prepRound 同口径，失败轮不误累加）
                put("settleGap", nextSettleGap(preview, previousPlotPreviewState))
                // B 空白无可判碰撞落地 → escalateStreak 保持原值（避战事实不因失败轮清零，
                // 与 settleGap 归 0 口径刻意不同，见 nextEscalateStreak doc）
                put("escalateStreak", nextEscalateStreak(preview, previousPlotPreviewState))
                // B 空白兜底路径：无主角 stakes 可提取 → 保留上轮遗留赌注（链不断，同 escalateStreak 口径）
                put("pendingStakes", nextPendingStakes(preview, previousPlotPreviewState))
                // B 空白兜底路径：无 NPC stakes 可提取 → 保留上轮（链不断，同 pendingStakes 口径）
                put("pendingNpcStakes", nextPendingNpcStakes(preview, previousPlotPreviewState))
                // B 空白兜底路径：无 plotAssist 可判 → 保持原值（缺口事实存续，同 escalateStreak 口径）
                put("assistGap", nextAssistGap(preview, previousPlotPreviewState))
                // 弧线剧情标签轮转（2026-09-08）：A 级产物照常写（同 B 非空分支口径——换签入 history 防重）
                val arcTagState = nextArcTagState(outline.arcTags, previousPlotPreviewState)
                put("arcTags", arcTagState.first)
                put("arcTagHistory", JSONArray(arcTagState.second))
            }
            plotPreviewState = obj.toString()
        }
        val playerPlan = review.playerPlan.ifBlank { previousPlayerPlan.orEmpty() }
        return SummaryBranchesResult(
            summary = "",
            chapterPreview = outline.chapterPreview,
            plotPreviewState = plotPreviewState,
            playerPlan = playerPlan,
            chapterTitle = outline.chapterTitle,
            userPreference = outline.userPreference,
            firstNode = outline.firstNode
        )
    }

    /**
     * 导演复盘调用 C：叙事自检（self_check）+ 主角行动计划更新（player_plan）。
     *
     * 与导演规划调用拆分的动机：
     * - 自检/计划更新是**回顾型**任务（判断本轮正文是否兑现上轮指导、更新主角目标状态），
     *   与弧线方向/指导的**创作型**任务规则密度差异大，共处一调用会互相稀释注意力（lost-in-the-middle）。
     * - 拆出后本调用只背自检+计划规则，输出小（max_tokens=1200），可用更低温度保证结构化稳定。
     *
     * 依赖：player_plan 的 next_step 必须与「弧线首节点」对齐（弧线首节点=计划 next_step 落地场景），
     * 因此本调用串行于导演规划之后，接收 [firstNode] 作 next_step 对齐基准（缺失时从本轮结束状态推导）。
     */
    private suspend fun extractDirectorReview(
        userMessage: String,
        aiReply: String,
        previousPlotPreviewState: String?,
        previousPlayerPlan: String?,
        currentNodeIntents: List<String>,
        firstNode: String,
        userId: String
    ): DirectorReviewResult {
        val systemPrompt =
            "你是冒险故事的复盘分析师，负责对刚结束的叙事轮次做两类回顾判断：叙事自检 + 主角行动计划更新。\n" +
            "核心约束：(1) 严格基于提供的「本轮 AI 回复」「用户发言」「上一轮预告状态」等明确材料判断，不得臆测、不得凭空编造本轮未发生的事实；(2) 无法确定的可选字段返回空值（空数组[]或空字符串\"\"）；(3) 严格按指定的JSON格式输出，不要输出额外解释。\n" +
            """
### 叙事自检（self_check）
评估本轮叙事是否兑现上轮指导预期，为下一轮提炼留人钩子：
- core_conflict：当前核心矛盾（≤50字，格式"类型·阶段N/总阶段：一句话"，如"选择类·阶段2/3：蝙蝠侠是否杀死小丑"），无则""
- satisfying_point：本轮主要爽点（≤40字），无则""
- twist：反转/意外/转折（≤40字），无则""
- retention_highlight：本轮最能留住读者继续追更的具体亮点（≤60字），须落到具体剧情元素（如"对神秘组织真实身份的猜测""B级目标突破后的战力验证"，禁止"悬念感强"式空泛套话）
- meets_expectation：上轮指导中的核心矛盾/爽点/反转是否在本轮正文兑现或实质推进（true/false）

### 自检原则
- 依据「上一轮预告状态」（含上轮 self_check）与本轮实际正文对比判断，用于连续性反馈
- meets_expectation=false 时，retention_highlight 须给出补救钩子，供下一轮叙事强化
- 每个字段基于本轮与上一轮明确内容，不得臆测
- **用户满意度对照（强制）**：对照「本轮用户发言」——若用户明确表达不满/质疑（剧情逻辑不合理、NPC行为不合理、节奏问题等），meets_expectation **必须为 false**，且 retention_highlight 必须针对用户质疑的具体点给出补救钩子；禁止在用户明确不满时仍标 true

### 主角行动计划更新（player_plan）
主角持有**1条主线目标 + 至多2条次线目标**（题材无关：积累、获取、推进关系、完成承诺皆为目标）。该计划是主角自身的行动纲领。**计划默认稳定**：除下列"可更新"情形外，上一轮「主角行动计划」逐字段原样保留，禁止每轮重写、禁止为换剧情而换目标。
- **可更新情形（满足其一才更新对应字段，不得超出本轮事实）**：
  - 用户在本轮发言/行为中明确表达新目标或调整目标优先级 → 可新增/替换/升降级目标；
  - 主线目标在本轮正文取得实质进展 → 仅更新该目标 progress，并把 next_step 推进到下一步；
  - 达成目标所需资源在本轮被明确获得/失去 → 可更新 needs；
  - 某目标本轮被明确完成/放弃 → 移出计划（主线完成可置空，并给出新主线或置 null）。
- **目标数量硬约束**：
  - 主线唯一：任何时刻至多 1 条主线；切换主线必须先判定旧主线已完成或已被用户放弃；
  - 次线 ≤2 条：新增次线必须**挤掉一条现有次线**（删除与当前最不相关的一条），禁止次线无限堆积成"大杂烩"；
  - **禁止为剧情热闹而给主角新增目标**：目标只能来自主角的积累需要或用户的明确意图。
- **每个活跃目标必须携带**：goal（≤20字）、motive（动机 ≤30字）、progress（当前进度 ≤30字）、**next_step（下一步具体可执行动作，一句话）**、needs（所需资源 ≤30字）、status（ACTIVE）。
- **next_step 主动出击（强制）**：next_step 必须含主角的主动动作成分（修炼提升/出手反制/夺取布局/验证试探/主动交易结盟任一），禁止纯应对/防范/整理/等待型表述（「应对质询/防范报复、通缉和追杀/整理情报」不合格——主角不是等着挨打的沙包）；弧线首节点为威胁/对抗事件时，next_step 写主角如何**主动介入、反制或借势反击**，而非如何躲避或稳住。
- **首轮初始化**：无上一轮计划时，从「用户发言」与「本轮 AI 回复」推导主角初始主线目标，次线从主角积累需要推导（至多2条）。
- **next_step 对齐（强制）**：弧线首节点已由导演规划决定下一轮主场景——更新后 next_step 必须与该「弧线首节点」的动作一致（同一落地场景），不得另起；弧线首节点缺失时，从「本轮 AI 回复」结束状态的直接下一步推导。
- **机械自检（生成后强制过检）**：本轮凡"新增目标/替换目标/切换主线"，必须在「本轮用户发言」或「本轮 AI 回复」中找出明确依据（用户原话，或正文明确写出的动作/决定）；逐句自问"这句是本轮发生的事实，还是我给主角编的目标？"——**答不出依据 = 不得新增，整份计划回退为上一轮原样**，并在 player_plan.self_check 里写明"本轮无依据，保持上一轮"。

### 本轮弧线推进里程碑兑现判定（realized_intents）
对照下方「本轮弧线推进里程碑」清单与「本轮 AI 回复」实际正文，判定哪些里程碑已被本轮**明确兑现或实质推进**：
- 一轮=一章：正文通常只消费清单中前1-2个里程碑（每个对应一轮推进）——请逐个核对，正文实际推进了哪些就标哪些；
- 仅当某里程碑已在正文中实际发生/推进（如"查清遗物下落"→正文确实查清了），才把序号写入 realized_intents；只被提及/铺垫、尚未推进的**不标**；
- 无法确定是否兑现的**宁可不标**——下轮导演会继续推进，误标才丢内容；
- 序号从 0 开始，与里程碑清单一致；无清单时输出空数组。

请严格按以下 JSON 格式输出（meets_expectation 为布尔；player_plan 无变更时原样保留上一轮字段值）：
{"self_check":{"core_conflict":"≤50字(类型·阶段N/总阶段)","satisfying_point":"≤40字","twist":"≤40字","retention_highlight":"≤60字","meets_expectation":true},"player_plan":{"primary":{"goal":"主线目标≤20字","motive":"动机≤30字","progress":"当前进度≤30字","next_step":"下一步具体可执行动作","needs":"所需资源≤30字","status":"ACTIVE"},"secondary":[{"goal":"次线目标≤20字","motive":"","progress":"","next_step":"下一步动作","needs":"","status":"ACTIVE"}],"self_check":"本轮新增/替换目标的依据（无变更写'无变更'）"},"realized_intents":[0,2]}
            """.trimIndent()

        // 上一轮预告状态（含上轮 self_check）压缩版：只给自检判定所需（上轮指导一句话 + 上轮核心矛盾/留人钩子）
        val prevReviewContext = buildString {
            if (!previousPlotPreviewState.isNullOrBlank()) {
                try {
                    val prev = JSONObject(previousPlotPreviewState)
                    append("\n## 上一轮预告状态（供自检对照）\n")
                    // 2026-09-01 chapter_statement 砍除：本章目标为主，旧快照残留的 chapterStatement 作 legacy 兜底
                    val prevContent = prev.optCleanString("chapterGoal", "").trim().ifBlank {
                        prev.optCleanString("chapterStatement", "").trim().ifBlank { prev.optCleanString("content", "").trim() }
                    }
                    if (prevContent.isNotBlank()) {
                        append("上轮本章核心（一句话）: ${if (prevContent.length > 80) prevContent.take(80) + "…" else prevContent}\n")
                    }
                    val selfCheck = prev.optJSONObject("selfCheck") ?: prev.optJSONObject("self_check")
                    if (selfCheck != null) {
                        selfCheck.optCleanString("core_conflict", "").takeIf { it.isNotBlank() }?.let { append("上轮核心矛盾: $it\n") }
                        selfCheck.optCleanString("retention_highlight", "").takeIf { it.isNotBlank() }?.let { append("上轮留人钩子: $it\n") }
                    }
                } catch (_: Exception) {}
            }
        }

        val firstNodeSection = if (firstNode.isNotBlank()) {
            "\n## 导演弧线首节点（next_step 对齐基准，player_plan 更新后必须与此一致）\n$firstNode\n"
        } else ""

        val planSection = if (!previousPlayerPlan.isNullOrBlank()) {
            "\n## 上一轮主角行动计划（默认稳定，仅按「可更新情形」修改）\n$previousPlayerPlan\n"
        } else {
            "\n## 上一轮主角行动计划\n无（首轮对话，需初始化）\n"
        }

        // 本轮弧线推进里程碑清单（序号从0起，供 realized_intents 兑现判定）
        val intentsSection = currentNodeIntents.takeIf { it.isNotEmpty() }?.let { intents ->
            buildString {
                append("\n## 本轮弧线推进里程碑（序号从0开始）\n")
                intents.forEachIndexed { i, intent -> append("[$i] $intent\n") }
            }
        } ?: ""

        // 本轮 AI 回复：保头（衔接上文）+ 保尾（结束状态，next_step 推导关键），省略中段
        val aiReplyForReview = if (aiReply.length <= 2500) aiReply else {
            aiReply.take(1200) + "\n……（中段省略）……\n" + aiReply.takeLast(1300)
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请评估本轮叙事并更新主角行动计划：\n\n" +
                            "## 本轮用户发言 [P0]\n${userMessage.take(400)}\n" +
                            prevReviewContext +
                            firstNodeSection +
                            planSection +
                            intentsSection +
                            "\n## 本轮 AI 回复（已发生的剧情事实）\n$aiReplyForReview")
            })
        }

        return runAgent(directorReviewAgent, messages, userId)
    }

    /** 解析 [extractDirectorReview] 的 LLM JSON 响应：self_check + player_plan */
    internal fun parseDirectorReviewResponse(response: JSONObject): DirectorReviewResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    val playerPlan = json.optJSONObject("player_plan")?.toString() ?: ""
                    val selfCheckJson = json.optJSONObject("self_check")?.let { sc ->
                        val coreConflict = sc.optCleanString("core_conflict", "").trim()
                        val satisfyingPoint = sc.optCleanString("satisfying_point", "").trim()
                        val twist = sc.optCleanString("twist", "").trim()
                        val retentionHighlight = sc.optCleanString("retention_highlight", "").trim()
                        val meetsExpectation = sc.optBoolean("meets_expectation", true)
                        // 仅四个字段全空且符合预期(true)才丢弃，否则保留以便闭环
                        if (retentionHighlight.isBlank() && coreConflict.isBlank() && satisfyingPoint.isBlank()
                            && twist.isBlank() && meetsExpectation) null
                        else JSONObject().apply {
                            if (coreConflict.isNotBlank()) put("core_conflict", coreConflict)
                            if (satisfyingPoint.isNotBlank()) put("satisfying_point", satisfyingPoint)
                            if (twist.isNotBlank()) put("twist", twist)
                            if (retentionHighlight.isNotBlank()) put("retention_highlight", retentionHighlight)
                            put("meets_expectation", meetsExpectation)
                        }
                    }
                    // 本轮正文已兑现的弧线推进里程碑序号（realized_intents，0-based；过滤负数/非法项）
                    val consumedIntentIndexes = buildList {
                        json.optJSONArray("realized_intents")?.let { arr ->
                            for (i in 0 until arr.length()) arr.optInt(i, -1).takeIf { it >= 0 }?.let { add(it) }
                        }
                    }
                    return DirectorReviewResult(
                        selfCheckJson = selfCheckJson,
                        playerPlan = playerPlan,
                        consumedIntentIndexes = consumedIntentIndexes
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析导演复盘响应失败: ${e.message}")
        }
        return DirectorReviewResult()
    }

    /**
     * 导演规划调用 D：角色/势力独立谋划提取（actor_schemes，世界独立运转推进态）。
     *
     * 与 A/B/C 拆分的动机：
     * - 本调用是**回顾型**世界状态追踪（已有势力谋划的推进 + 有锚定的新谋划进入），
     *   与 A 弧线方向/B 指导的**创作型**任务语义不同，共处一调用会互相稀释。
     * - 输出小（≤4 条谋划，max_tokens≈1200）、低温度（0.3）保证结构化稳定；
     *   跑在 extractNarrativeInfo 首轮并行批次，不依赖 A 的弧线首节点 → 零关键路径延迟。
     *
     * 核心契约（提示词层自检把关，代码层 [AdventureAgentService.mergeActorSchemes] 再做门禁）：
     * - **连续性**：已有 ACTIVE 谋划照常推进（前移 next_move/timeline），除非标 RESOLVED/DROPPED 否则原样保留，禁止每轮重造。
     * - **新谋划锚定**：新增 actor 必须锚定 secret_plan/既有角色势力/组织地图/活跃伏笔/主角卷入，答不出依据即回退上一轮。
     * - **secret_plan 对齐**：`room_map_role_info.secret_plan`（场景 NPC 摘要内）是静态动机种子，本调用对照其作动机来源。
     */
    private suspend fun extractActorSchemes(
        userMessage: String,
        aiReply: String,
        memoryText: String,
        sceneNpcSummary: String,
        previousActorSchemes: String?,
        mapDesc: String?,
        foreshadowingForDirector: String?,
        userId: String
    ): ActorSchemesResult {
        val systemPrompt =
            "你是冒险故事的世界运转分析师，负责追踪主角所在世界中各角色/势力的**独立谋划**（推进态）。\n" +
            "核心约束：(1) 只基于提供材料（本轮AI回复/世界势力组织地图/场景NPC含secret_plan/活跃伏笔/上一轮谋划）追踪或推演，不得虚构上下文之外的全新势力/阴谋；(2) 无法确定的可选字段返回空值（空数组[]或空字符串\"\"）；(3) 严格按指定的JSON格式输出，不要输出额外解释。\n" +
            """
### 世界独立运转背景
每个核心角色/势力（核心NPC、反派、对立势力、盟友、中立者）都是一套独立自洽的行为系统——拥有自己的目标、谋划与行动节律，在主角不在场时**照常推进**。本调用只维护谋划的推进态（主角计划与谋划的碰撞编排属剧情规划层职责，不在此处处理）。

### 输出 actor_schemes（每轮全量 ≤4 条，JSON 数组）
每条字段：
- actor：角色/势力名（跨轮稳定标识）
- goal：独立目标 ≤40字
- motive：动机来源 ≤40字——对照「当前场景 NPC」的 secret_plan / 既有暗线 / 「世界势力组织地图」，禁止凭空
- current_step：当前进展到哪步 ≤60字
- next_move：下一步行动 ≤60字
- conflict_with_player：与主角计划的冲突点 ≤40字，无则空
- timeline：引爆时间线 ≤40字（如"2轮后""已启动"）
- status：ACTIVE | RESOLVED | DROPPED

### 连续性契约（强制）
- 上一轮 ACTIVE 谋划是推进基准：**照常推进**——按本轮时间流逝/独立事件发生前移 current_step/next_move/timeline（主角不在场时世界照转，不是等主角到场才动）。
- 上一轮 ACTIVE 谋划除非本轮明确兑现/收束（标 RESOLVED）或势力主动放弃（标 DROPPED），**必须原样保留**，禁止丢失、替换或改名重造。
- **禁止每轮凭空重造**：actor 名与 goal 跨轮稳定，只推进 step/move/timeline。

### 新谋划进入（上限内）
新增 actor 必须锚定：①已有角色/势力（含 sceneNpcSummary 中 secret_plan 列明计划的NPC）②「世界势力组织地图」已述组织③活跃伏笔④主角本轮卷入的事件。逐条自问"这个谋划的依据在哪份材料里？"——答不出依据（凭空发明新势力阴谋）→ 回退为上一轮该 actor 的原样。
- ACTIVE 总数 ≤4：超出按与主角/当前时空的相关性收束次要者（标 DROPPED）。

### 机械自检（生成后强制过检）
1. 每条 ACTIVE 的 current_step/next_move 是否比上一轮**推进**了（时间流逝/独立事件发生）？
2. 每条 ACTIVE 是否继承上一轮同名 actor（不是改名重造）？
3. 新增 actor 是否锚定材料（答得出依据）？
4. 主角不在场时，世界是否仍有谋划在推进（不是全等主角互动才动）？
答不出任何一项 → 对照材料修正，禁止敷衍全空。

请严格按以下 JSON 格式输出（无独立谋划则空数组）：
{"actor_schemes":[{"actor":"角色/势力名","goal":"≤40字","motive":"≤40字","current_step":"≤60字","next_move":"≤60字","conflict_with_player":"≤40字","timeline":"≤40字","status":"ACTIVE"}]}
            """.trimIndent()

        val userSection = "## 本轮用户发言 [P0]\n${userMessage.take(300)}\n\n"
        val mapSection = mapDesc
            ?.takeIf { it.isNotBlank() }
            ?.let { "## 世界势力/组织地图\n$it\n\n" } ?: "## 世界势力/组织地图\n暂无\n\n"
        val npcSection = "## 当前场景 NPC（含 secret_plan 动机种子）\n${sceneNpcSummary.take(1200)}\n\n"
        // 故事进展记忆（跨轮追踪依据）：上一轮及更早轮次的剧情事实，供 D 跨轮对齐谋划引用（如谋划引用更早轮次事件而本轮 AI 回复未覆盖）
        // 截断 ≤800：D prompt 已精简，全量记忆注入会稀释对当前谋划推进的注意力
        val memorySection = memoryText
            .takeIf { it.isNotBlank() && it != "暂无" }
            ?.take(800)
            ?.let { "## 故事进展记忆（跨轮追踪依据）\n$it\n\n" } ?: ""
        val foreshadowingSection = foreshadowingForDirector
            ?.takeIf { it.isNotBlank() }
            ?.let { "## 活跃伏笔（锚定源）\n$it\n\n" } ?: ""
        val prevSection = previousActorSchemes
            ?.takeIf { it.isNotBlank() }
            ?.take(800)
            ?.let { "## 上一轮角色/势力独立谋划（连续性契约基准——ACTIVE 未标终结必须原样推进保留）\n$it\n\n" }
            ?: "## 上一轮角色/势力独立谋划\n无（首轮，从当前材料初始化）\n\n"
        // 本轮 AI 回复：保头+保尾，省略中段（独立事件/时间流逝推进的判定来源）
        val aiReplyForSchemes = if (aiReply.length <= 2500) aiReply else {
            aiReply.take(1200) + "\n……（中段省略）……\n" + aiReply.takeLast(1300)
        }

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请追踪当前各角色/势力的独立谋划：\n\n" +
                            userSection + mapSection + npcSection + memorySection +
                            foreshadowingSection + prevSection +
                            "\n## 本轮 AI 回复（已发生的剧情事实：主角做了什么、NPC/势力发生了什么事、时间流逝）\n$aiReplyForSchemes")
            })
        }

        return runAgent(actorSchemesAgent, messages, userId)
    }

    /** 解析 [extractActorSchemes]（D）的 LLM JSON 响应：actor_schemes */
    internal fun parseActorSchemesResponse(response: JSONObject): ActorSchemesResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    val arr = json.optJSONArray("actor_schemes")
                    if (arr != null) {
                        val schemes = mutableListOf<ActorScheme>()
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val actor = o.optCleanString("actor", "").trim()
                            if (actor.isBlank()) continue
                            val rawStatus = o.optCleanString("status", "ACTIVE").trim().uppercase()
                            val status = if (rawStatus == "RESOLVED" || rawStatus == "DROPPED") rawStatus else "ACTIVE"
                            schemes.add(
                                ActorScheme(
                                    actor = actor,
                                    goal = o.optCleanString("goal", "").trim(),
                                    motive = o.optCleanString("motive", "").trim(),
                                    currentStep = o.optCleanString("current_step", "").trim(),
                                    nextMove = o.optCleanString("next_move", "").trim(),
                                    conflictWithPlayer = o.optCleanString("conflict_with_player", "").trim(),
                                    timeline = o.optCleanString("timeline", "").trim(),
                                    status = status
                                )
                            )
                        }
                        if (schemes.isNotEmpty()) return ActorSchemesResult(schemes)
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析独立谋划响应失败: ${e.message}")
        }
        return ActorSchemesResult()
    }

    /**
     * 调用 B：角色即时状态快照（max_tokens=512）
     *
     * 这是 prompt 最复杂的任务（6 维度增量更新 + 详细示例），独立出来后：
     * - 享有完整注意力，不再被其他 6 项任务稀释
     * - 输入仅需旧快照 + AI 回复，无需场景设定/记忆等上下文
     * - 512 token 对单一快照输出绰绰有余
     */
    private suspend fun extractCharacterSnapshot(
        userMessage: String,
        aiReply: String,
        oldSnapshotSection: String,
        userName: String,
        userId: String
    ): CharacterSnapshotResult {
        val systemPrompt = ASYNC_EXTRACTION_COMMON_PREFIX +
            """根据"本轮用户发言"和"AI回复正文"提取所有出现角色的即时状态快照。

## 输出格式
以"## 所有角色快照"为标题，中文自然语言描述，分号分隔角色。
格式：角色A身体特征XXX，穿着XXX，拿着XXX，姿势是XXX，位置在XXX，表情是XXX，环境是XXX；角色B...

## 规则
1. 识别所有角色（含用户"$userName"和NPC）
2. 每个角色最多7个维度：穿着(attire)、拿着(held_items)、姿势(pose)、位置(location_detail:当前单一地点,非历史列表)、表情(expression)、环境(surroundings)、身体特征(appearance:发色/瞳色/肤色/体型/身高/年龄感)
3. 未提及的维度跳过不写，**禁止输出"无明确描述""暂无描述""未知"等占位文本**
4. 上轮快照是基线：本轮未提及的维度→逐字复制上轮原文（如"位置在宿舍"，不要写成"位置在宿舍、宿舍"），不得改写
5. **绝对禁止占位符**：禁止"无变化""不变""同上""如前""依旧""没变"——必须写出具体值，AI看不懂"无变化"指代什么
6. 用户"$userName"的角色是用户扮演的，请重点追踪

## 示例
## 所有角色快照
小雅红发披肩，绿色瞳孔，穿着露脐装和深蓝牛仔裤，手里拿着银手链，位置在楼道，表情脸红羞涩；蛇姐黑色短发，穿着黑色紧身皮衣，走在前面带路，位置在楼道前方"""

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请提取场景中所有角色的即时状态快照：\n\n" +
                            "$oldSnapshotSection\n\n" +
                            "## 用户发言\n${userMessage.take(400)}\n\n" +
                            "## AI 回复\n${aiReply.take(2500)}")
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 768)
        }

        return try {
            // 快照输出是自然语言（"## 所有角色快照"标题 + 中文描述），非 JSON——
            // 必须关闭 forceJsonFormat，否则服务器注入 response_format: json_object，
            // 模型在 json_object 模式下被要求输出非 JSON 内容会退化出纯空格（快照丢失）
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.CHARACTER_SNAPSHOT, forceJsonFormat = false, userId = userId, temperature = 0.3)
            parseCharacterSnapshotResponse(responseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            // 内容安全拦截不降级：向上传播（首轮 4x.1 初始快照供主流程终止本轮；
            // 正式链外层有通用 Exception 兜底，按普通失败降级为无快照）
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "extractCharacterSnapshot API 失败: ${e.message}")
            CharacterSnapshotResult("")
        }
    }

    /** 首轮开场白初始快照提取：以开场白作为"round 0 的 AI 回复"，从空基线建立所有角色初始即时状态。
     *  仅首轮、主 LLM 回复前调用一次（由 [AdventureAgentService] Phase 4x.1 触发）；
     *  [extractCharacterSnapshot] 内部已捕获 API 异常返回空串，调用方降级为无初始快照即可。
     *  例外：内容安全拦截（ContentFilteredException）会向上传播，由调用方决定终止本轮。 */
    suspend fun extractInitialCharacterSnapshot(
        openingLine: String,
        userMessage: String,
        userName: String,
        userId: String
    ): String {
        if (openingLine.isBlank()) return ""
        val emptyBaseline = "## 上一轮角色快照\n暂无（首轮对话，无历史快照）"
        return extractCharacterSnapshot(userMessage, openingLine, emptyBaseline, userName, userId).characterSnapshot
    }

    /** 解析 [extractCharacterSnapshot] 的 LLM 响应，提取 "## 所有角色快照" 后的文本，含后处理清理 */
    private fun parseCharacterSnapshotResponse(response: JSONObject): CharacterSnapshotResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    // 提取 "## 所有角色快照" 之后的内容
                    val marker = "## 所有角色快照"
                    val idx = content.indexOf(marker)
                    var snapshotText = if (idx >= 0) {
                        content.substring(idx + marker.length).trim()
                    } else {
                        content.trim()
                    }

                    // ── 后处理 1：位置字段连续去重 ──
                    // LLM 可能跨轮累积位置（如"宿舍、宿舍、宿舍"→200次），
                    // 在每个角色的"位置在"子句中，对顿号分隔的连续相同片段去重
                    snapshotText = deduplicatePositionField(snapshotText)

                    // ── 后处理 2：长度安全截断 ──
                    // 防止异常累积导致单字段爆炸（正常快照通常 < 800 字符）
                    val maxSnapshotLen = 1500
                    if (snapshotText.length > maxSnapshotLen) {
                        AppLogger.w(TAG, "角色快照超长 (${snapshotText.length}B)，截断至${maxSnapshotLen}B")
                        // 尝试在分号处截断以保持角色完整性
                        val lastSemiIdx = snapshotText.lastIndexOf('；', maxSnapshotLen)
                        snapshotText = if (lastSemiIdx > maxSnapshotLen / 2) {
                            snapshotText.substring(0, lastSemiIdx)
                        } else {
                            snapshotText.take(maxSnapshotLen)
                        }
                    }

                    // ── 后处理 3：防御性检测占位符 ──
                    val placeholderPatterns = listOf("无变化", "不变", "同上", "如前", "依旧", "没变", "无明确描述", "暂无描述")
                    if (placeholderPatterns.any { snapshotText.contains(it) }) {
                        AppLogger.w(TAG, "角色快照包含占位符（如'无变化''无明确描述'），快照信息可能已丢失: ${snapshotText.take(120)}")
                    }
                    return CharacterSnapshotResult(snapshotText)
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析角色快照响应失败: ${e.message}")
        }
        return CharacterSnapshotResult("")
    }

    /**
     * 对快照文本中所有角色的"位置在"子句做连续去重。
     *
     * 将 "位置在A、B、B、C、C、C" 折叠为 "位置在A、B、C"，
     * 防止 LLM 跨轮次累积重复位置导致字段爆炸。
     */
    private fun deduplicatePositionField(snapshot: String): String {
        // 匹配 "位置在" 后跟非逗号/分号内容，直到遇到逗号、分号或字符串结束
        val positionRegex = Regex("位置在([^，；]*)")
        return positionRegex.replace(snapshot) { match ->
            val content = match.groupValues[1]
            if (!content.contains("、")) {
                // 只有一个地点，无需去重
                match.value
            } else {
                val parts = content.split("、").map { it.trim() }.filter { it.isNotBlank() }
                val deduped = mutableListOf<String>()
                for (part in parts) {
                    // 跳过与上一个完全相同的连续重复
                    if (deduped.isEmpty() || !deduped.last().equals(part, ignoreCase = true)) {
                        deduped.add(part)
                    }
                }
                // 限制最多保留 6 个不同地点（保留最早和最晚的上下文）
                val finalParts = if (deduped.size > 6) {
                    deduped.take(3) + deduped.takeLast(3)
                } else {
                    deduped
                }
                "位置在${finalParts.joinToString("、")}"
            }
        }
    }

    /**
     * 调用 C：交互NPC + 伏笔 + NPC记忆 + 关键语义片段（max_tokens=2048）
     *
     * 四项结构化提取任务共享"从叙事中提取结构化信息"的语义，
     * 输出量较大（首轮/多NPC场景可超 2000 字符），2048 token 覆盖正常及复杂场景。
     */
    private suspend fun extractMemoryIndex(
        userMessage: String,
        aiReply: String,
        memoryText: String,
        sceneNpcSummary: String,
        userStateSummary: String,
        foreshadowingText: String,
        directorForeshadowingDirective: String? = null,
        userId: String
    ): MemoryIndexResult {
        val systemPrompt = ASYNC_EXTRACTION_COMMON_PREFIX +
            """从本轮对话完成四项任务：
四项任务独立执行，篇幅/注意力紧张时质量优先序：**伏笔管理 > 关键语义片段 > 交互NPC > NPC记忆**——伏笔管理必须完整准确，简单任务可精简，禁止为了凑满简单任务敷衍核心任务。

## 任务一：交互NPC（interacted_npcs）
提取所有与用户有实质性交互的NPC（对话/交易/战斗/合作/态度改变/影响剧情）。排除：仅背景提及、回忆、路人级。
每个NPC：name（正式名称）、code_name（代号/称号,逗号分隔）、interaction（≤60字互动概括）

## 任务二：伏笔管理（foreshadowing）
管理活跃伏笔（已埋下且用户关注的悬念/线索），结合"当前活跃伏笔"和本轮正文全量更新。

0. 伏笔判定（缺一不可）：①有明确回收判定标准 ②未完成的叙事钩子 ③内容具体可追踪
   不算伏笔：角色性格/态度→role_disposition范畴；角色背景/世界观→role_desc范畴；用户未发生的推测/选择；已回收事件；日常调侃/氛围。
   正确示例：[C-SECRET]铁匠老王暗中与山贼有联系(可回收:联系暴露) [E-THREAT]三天后天劫将至(可回收:天劫发生) [I-CLUE]符文短剑似有隐藏铭文(可回收:铭文解读) [R-TENSION]队友对用户秘密任务起了疑心(可回收:信任危机爆发或解除) [M-CLIMAX]师徒十年情谊将在终局面临生死抉择(可回收:名场面兑现) [A-ALLY]外门执事留意主角剑道天赋并许诺引荐内门(可回收:执事关键时刻出面担保) [A-BOON]坊市三日设摊免摊位税(可回收:免税窗口到期或便利兑现)
   压力源提取（强制，节奏驱动输入）：本轮正文出现的主角压力源——时限/期限（"X天后/期限将至"）、逼近的威胁（强敌将至/追兵在途/灾祸逼近）、资源或人情代价（资源耗尽/欠债/付出代价）、秘密暴露风险、被迫二选一——按最贴近类型埋入（时限/威胁类→E-THREAT；关系代价→R-TENSION；其它按类型映射）。回收判定标准=该压力解除/兑现（期限到了/威胁爆发/代价付出）。正文明确兑现某条压力源伏笔 → 标记已回收。**压力源例外于"仅用户深究才加"**：即使非用户主动追问，只要形成明确时限/威胁/代价就必须埋入——压力源是后续弧线方向/指导节奏与爽点门槛的直接输入，正文写了压力而伏笔未更新视为遗漏
   明确性判定（可量化门槛，缺一不算压力源）：时限=正文写出具体数字/期限词（"X天后/明日/期限将至/倒计时"）；威胁=有明确威胁主体+逼近动作（"强敌已进城/追兵三日内到"），仅氛围性"最近不太平"不算；代价=明确代价对象与形式（欠谁人情/耗尽何资源/付出什么），泛泛"欠了个人情"不算；二选一=同一处境被正文明确挤出两条互斥路径。
   助力源提取（默认+豁免，节奏平衡输入）：本轮正文出现的主角助力源——善缘人脉（某人留意主角天赋/受主角恩惠/看好主角潜力并留下可再触发的动作：记名/点拨/许诺/留物/指路任一）、师承庇护（收徒/传功/指点修炼法门/引路/出面担保）、机缘便利（短期窗口/一次性便利/限时准入，白捡须附后置代价或钓钩）——按最贴近类型埋入（可长线经营的善缘/师承/庇护→A-ALLY；仅一次性便利/短期窗口→A-BOON）。回收判定标准=对应助力落地（施援兑现/便利用尽/窗口关闭/盟约破裂）。**助力源例外于"仅用户深究才加"**：正文形成符合明确性判定的助力源时默认必须埋入，仅高压逃亡/被囚禁等无社交窗口场景豁免——正文写了明确助力而伏笔未更新视为遗漏
   助力明确性判定（可量化门槛，缺一不算）：善缘=助力主体+对主角的价值支点（主角供给其所需/押注潜力/旧恩/利益一致任一）+可再触发的后续动作，三者缺一不可，仅氛围性善意（路人指路/一句夸赞/无关痛痒小恩惠）不算；师承庇护=明确的授业/担保/出面动作，口头好感不算；机缘=正文写出窗口边界（时限/次数/入口条件任一）+可兑现的具体便利，无边界不计。

0b. 导演兑现/推进对账（对照上方「导演伏笔建议」的兑现/推进建议）：导演安排本轮兑现的伏笔，若正文已完整兑现（真相揭晓/威胁爆发/约定完成）→ 标记已回收；若仅推进到阶段N/引出部分线索 → 保留活跃，下轮继续排期。正文未提及导演安排的兑现建议 → 保留活跃（导演下轮可重排期）。**禁止**因导演安排兑现就无条件标记已回收——必须正文实际落地才回收。

1. 移除已失效：已揭晓/已完成/用户浅尝辄止（路过看花没深究）/连续3轮未提及/失去悬念价值。
   长线伏笔例外（W-MYSTERY/C-SECRET/P-GROWTH，世界/人设级剧情主干，输入中带 [长线类型] 标签）：**部分揭晓≠已揭晓**——只要真相未全盘揭示，一律判活跃保留；不因"连续3轮未提及"移除（背景主干允许长时间蛰伏，可随时被主线带回）；仅当真相全盘揭示或剧情明确宣告该谜团终结时才移除（窗口过期由系统按类型自动FADE，本条无需自判断窗口）。名场面伏笔（M-CLIMAX，情感温度线）同长线：不因"连续3轮未提及"移除——其情感温度经指导持续存在；仅在名场面兑现或剧情明确终结时移除（窗口过期由系统按类型自动FADE，本条无需自判断窗口）。盟约类助力（A-ALLY，输入中带 [A-ALLY] 标签）同长线：不因"连续3轮未提及"移除——盟约经营线允许蛰伏，可随时在主角困境/收获节点被带回；每轮活跃清单须原样保留该条，正文提及助力者时按当前阶段推进其进展；仅在盟约彻底破裂/助力者身亡或剧情明确终结时移除。机缘类（A-BOON）不享此例外：窗口关闭或便利用尽即按普通规则移除。

2. 保留仍活跃：有关注/追踪意图且未揭晓的，原样保留content/type/urgency（full_copy 由系统沿用，保留项填""，不要自行补写）。长线伏笔被揭示一角后，只要真相未全盘揭示，照常保留。

3. 添加新伏笔（登记授权门，强制）：新伏笔**仅限以下五类来源**，正文自行出现的未安排悬念一律不升格：
   a. **导演安排埋设**：勾子出现在上方「导演伏笔建议」的埋设建议（foreshadowing_set）中，且本轮正文确实落地了该勾子——按建议的 hook/type/recycle_criteria 登记，full_copy 直接照抄建议中的「完整设定」（见第4条），禁止自行改写/编造；正文未落地的导演建议**不登记**（说明导演排期但正文未执行，留待后续轮次）。
   b. **压力源强制**（见第0条，节奏驱动例外）：本轮正文形成的明确时限/威胁/代价，即使导演未安排也必须埋入。
   c. **用户持续深究**：用户本轮主动追问/反复提及/投入调查某线索。
   d. **名场面伏笔（M-CLIMAX）**：叙事中出现**值得名场面收束的持久情感线**（师徒/羁绊/承诺/旧怨/即将到来的别离，跨多轮铺垫、非一句带过），即使导演本轮未安排埋设也登记为 M-CLIMAX（≤1条，供导演下轮纳入情感温度）——这是唯一允许「正文自发形成」的伏笔类型，因名场面是情感温度旗舰线而非随意悬念。
   e. **助力线索（A-ALLY/A-BOON）**：正文出现符合上方「助力明确性判定」量化门槛的善缘/师承/庇护或短期窗口/一次性便利，即使导演本轮未安排埋设也登记（A-ALLY≤1条，供导演纳入盟约经营线）；仅氛围性善意/无窗口边界的便利不登记（留给 key_moments）。
   **禁止升格**：正文中自然出现的氛围性细节、一句带过的神秘消息/纸条/无名物件/来历不明的异常——导演未安排埋设时**不得**登记为伏笔，留给 key_moments 处理；本清单外细节自行回收同样禁止。**勿重复已有条目**。
   自检：能回答"怎样算回收成功"？答不出则不添加。
   密度控制：长线伏笔(W-MYSTERY/C-SECRET/P-GROWTH，回收慢)≤2条、普通伏笔(E-THREAT/R-TENSION/I-CLUE，回收快)≤3条（A-BOON 计入本池，池紧张时压力源优先于机缘）、名场面伏笔(M-CLIMAX)≤1条、助力盟约(A-ALLY)≤1条；某类达上限则该类禁止新增；每2-3轮≤1条新伏笔；优先清理后新增。

4. full_copy（完整设定）归属与填写（新伏笔必填，300-500字；保留项填""）：
   - **导演安排埋设（来源a）**：full_copy 直接照抄上方「导演伏笔建议」该条的「完整设定」，禁止自行改写/编造——导演埋设时已定义真相，本条只做同步登记；建议未附完整设定时登记且 full_copy 填空，系统按勾子本身推进。
   - **压力源强制/用户持续深究（来源b/c，正文可证）**：只写正文已明确呈现的确凿事实 + 符合既有设定/角色动机的最小化衔接设计（涉及谁/做了什么/为何/牵涉对象/回收时如何呈现）；正文尚未揭晓的真相部分留白（可填"真相待揭晓"），禁止虚构与已建立设定矛盾的细节。
   - **名场面伏笔（来源d，M-CLIMAX）**：写名场面设计——情感铺垫底色、关键节点冲突、情绪落点（遗憾/圆满/牺牲/别离/和解/对抗宿命 选一）、留白收尾；埋下后持续供给指导情感温度，回收按此设计兑现。
   - **助力盟约（来源e，A-ALLY）**：写盟约经营线——助力者身份与价值支点（主角能供给其欲望所需/押注其潜力/旧承诺人情任一）、关系推进阶段一/二/三（留意记名—点拨引路—关键时刻施援，按素材增删）及各阶段兑现形式；埋下后逐阶段推进，回收=对应阶段施援兑现。
   - **机缘便利（来源e，A-BOON）**：写任务级便利内情——窗口边界（时限/次数/入口条件任一）、便利内容、兑现形式、后置代价或钓钩；窗口关闭未兑现则自然失效。
   共通要求：长线/名场面为逐层揭晓的稳定"揭晓源"，禁止一次揭底；禁止"有待后续揭晓"式空话；禁止与本轮已呈现的剧情矛盾。

字段：content≤35字；type:C-SECRET/W-MYSTERY/R-TENSION/I-CLUE/E-THREAT/P-GROWTH/M-CLIMAX/A-ALLY/A-BOON；
related_entities(逗号分隔)；urgency:0-10(E-THREAT≥6,用户追问+2,新埋3,A-ALLY≤4长线低紧迫)；
escalated_from_hint(升级来源伏笔关键词)；full_copy(仅新伏笔必填,300-500字；来源a照抄导演完整设定；来源b/c/d按第4条正文可证规则；保留项填"")

## 任务三：NPC交互记忆（role_memories）
为每个有**实质性双向交互**的NPC提取一条记忆（对话/直接互动/NPC行为影响剧情）。
判据：对话交流、直接行为互动、或行为决定影响剧情和用户处境。排除：仅背景/被提及/单方面看一眼。
- 每NPC至多一条（本轮新增增量记忆，历史记忆由系统累积维护），120-180字白话，记录具体交互事件
- 包含：NPC做了什么/说了什么、交互上下文、对关系的变化暗示

## 任务四：关键语义片段（key_moments）
提取3-5个自包含语义片段用于记忆检索，脱离原文可独立理解。
提取优先级：真相揭露 > 物品所有权变更 > 地点变更 > 重大事件 > 普通交互——优先抓对后续剧情影响最大的信息，普通对话仅当无更关键内容时补足。
类型：npc_interaction/event/location_change/item_change(所有权转移须产出)/revelation
每片段：text 100-200字；npcs/location/items(逗号分隔)；keywords 3-5个核心标签
- entityEvents：按实体拆分的事件数组（npc/item/location/player），summary≤30字，type标签(攻击/受伤/获知信息/透露信息/获得物品/丢失物品/位置变更/关系变化/境界突破/招募/离开/交易/发现/其他)
  示例："瘦子拔刀砍向随从，随从左臂受伤"→[{"entity":"瘦子","entityType":"npc","summary":"拔刀攻击随从致其左臂受伤","type":"攻击"},{"entity":"随从","entityType":"npc","summary":"左臂被瘦子短刀划伤","type":"受伤"}]
同一事件不重复拆段；key_moments 与 role_memories 各取所需视角，避免整段重复登记。本轮为纯心理/纯赶路/无实质交互时返回空数组即可（历史状态由系统自动保留），禁止复述上一轮内容凑数。

{"interacted_npcs":[{"name":"","code_name":"","interaction":""}],"foreshadowing":[{"content":"","full_copy":"","type":"C-SECRET","related_entities":"","urgency":5,"escalated_from_hint":""}],"role_memories":[{"role_name":"","memory":""}],"key_moments":[{"type":"","text":"","npcs":"","location":"","items":"","keywords":"","entityEvents":[{"entity":"","entityType":"npc","summary":"","type":"其他"}]}]}"""

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请提取交互NPC列表、伏笔更新、NPC交互记忆和关键语义片段：\n\n" +
                            "## 故事进展记忆\n$memoryText\n\n" +
                            "## 当前场景 NPC\n${sceneNpcSummary.take(1500)}\n\n" +
                            "## 用户状态\n$userStateSummary\n\n" +
                            "## 当前活跃伏笔\n${foreshadowingText.take(1200)}\n\n" +
                            (if (!directorForeshadowingDirective.isNullOrBlank()) "$directorForeshadowingDirective\n\n" else "") +
                            "## 本轮用户发言\n${userMessage.take(200)}\n\n" +
                            "## 本轮 AI 回复\n${aiReply.take(2500)}")
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            // 新增 full_copy（新伏笔 300-500字）后输出量上移：2048 在首轮/多NPC+新伏笔叠加时可能截断 JSON，
            // 截断会导致整条伏笔（含完整设定）静默丢失，故上调至 3072 留安全余量（模型仍可提前停止）。
            put("max_tokens", 3072)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.MEMORY_INDEX, userId = userId, temperature = 0.5)
            parseMemoryIndexResponse(responseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "extractMemoryIndex API 失败: ${e.message}")
            MemoryIndexResult(emptyList(), "", emptyList(), emptyList(), emptyList())
        }
    }

    /** 解析 [extractMemoryIndex] 的 LLM JSON 响应 */
    private fun parseMemoryIndexResponse(response: JSONObject): MemoryIndexResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)

                    // 兼容两种格式：字符串数组（旧）和对象数组（新）
                    val foreshadowingItems = parseForeshadowingItems(json)
                    val foreshadowingText = buildString {
                        val items = json.optJSONArray("foreshadowing")
                        if (items != null && items.length() > 0) {
                            for (i in 0 until items.length()) {
                                val item = items.opt(i)
                                when (item) {
                                    is String -> { if (item.isNotBlank()) appendLine("- $item") }
                                    is JSONObject -> {
                                        val content = item.optCleanString("content", "")
                                        if (content.isNotBlank()) {
                                            // 附带类型标签，使下一轮提取（任务二）能识别活跃伏笔的 长线/普通 归属，
                                            // 从而正确应用长线的"部分揭晓仍保留/不因连续未提及移除"判据
                                            val type = item.optCleanString("type", "").takeIf { it.isNotBlank() }
                                            appendLine(if (type != null) "- [$type] $content" else "- $content")
                                        }
                                    }
                                }
                            }
                        }
                    }.trimEnd()

                    return MemoryIndexResult(
                        interactedNpcs = parseInteractedNpcs(json),
                        foreshadowing = foreshadowingText,
                        foreshadowingItems = foreshadowingItems,
                        roleMemories = parseRoleMemories(json),
                        keyMoments = parseKeyMoments(json)
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析记忆索引响应失败: ${e.message}")
        }
        return MemoryIndexResult(emptyList(), "", emptyList(), emptyList(), emptyList())
    }

    /** 解析结构化伏笔列表，兼容字符串数组（旧）和对象数组（新）两种格式 */
    private fun parseForeshadowingItems(json: JSONObject): List<ForeshadowingItem> {
        val result = mutableListOf<ForeshadowingItem>()
        try {
            val items = json.optJSONArray("foreshadowing") ?: return result
            for (i in 0 until items.length()) {
                val item = items.opt(i)
                when (item) {
                    is String -> {
                        if (item.isNotBlank()) {
                            result.add(ForeshadowingItem(content = item))
                        }
                    }
                    is JSONObject -> {
                        val content = item.optCleanString("content", "")
                        if (content.isNotBlank()) {
                            result.add(ForeshadowingItem(
                                content = content,
                                type = item.optCleanString("type", ""),
                                relatedEntities = item.optCleanString("related_entities", ""),
                                escalatedFromHint = item.optCleanString("escalated_from_hint", ""),
                                urgency = item.optInt("urgency", 3),
                                fullCopy = item.optCleanString("full_copy", "")
                            ))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析结构化伏笔列表失败: ${e.message}")
        }
        return result
    }

    /** 解析 [extractNarrativeInfo] 返回的 interacted_npcs JSON 数组 */
    private fun parseInteractedNpcs(json: JSONObject): List<InteractedNpc> {
        val npcsArray = json.optJSONArray("interacted_npcs") ?: return emptyList()
        val npcs = mutableListOf<InteractedNpc>()
        for (i in 0 until npcsArray.length()) {
            val npc = npcsArray.getJSONObject(i)
            val name = npc.optCleanString("name", "")
            if (name.isNotBlank()) {
                npcs.add(
                    InteractedNpc(
                        name = name,
                        codeName = npc.optCleanString("code_name", ""),
                        interaction = npc.optCleanString("interaction", "")
                    )
                )
            }
        }
        return npcs
    }

    /** 解析 [extractNarrativeInfo] 返回的 role_memories JSON 数组 */
    private fun parseRoleMemories(json: JSONObject): List<ExtractedRoleMemory> {
        val memoriesArray = json.optJSONArray("role_memories") ?: return emptyList()
        val memories = mutableListOf<ExtractedRoleMemory>()
        for (i in 0 until memoriesArray.length()) {
            val m = memoriesArray.getJSONObject(i)
            val roleName = m.optCleanString("role_name", "")
            val memory = m.optCleanString("memory", "")
            if (roleName.isNotBlank() && memory.isNotBlank()) {
                memories.add(ExtractedRoleMemory(roleName = roleName, memory = memory))
            }
        }
        return memories
    }

    /** 解析 [extractNarrativeInfo] 返回的 key_moments JSON 数组，含 entityEvents 子字段 */
    private fun parseKeyMoments(json: JSONObject): List<KeyMoment> {
        val momentsArray = json.optJSONArray("key_moments") ?: return emptyList()
        val moments = mutableListOf<KeyMoment>()
        for (i in 0 until momentsArray.length()) {
            val m = momentsArray.getJSONObject(i)
            val type = m.optCleanString("type", "")
            val text = m.optCleanString("text", "")
            if (type.isNotBlank() && text.isNotBlank()) {
                // 解析 entityEvents 子字段（可选，旧版数据无此字段）
                val entityEvents = parseEntityEvents(m)
                moments.add(
                    KeyMoment(
                        type = type,
                        text = text,
                        npcs = m.optCleanString("npcs", ""),
                        location = m.optCleanString("location", ""),
                        items = m.optCleanString("items", ""),
                        keywords = m.optCleanString("keywords", ""),
                        entityEvents = entityEvents
                    )
                )
            }
        }
        return moments
    }

    /** 解析 KeyMoment 中的 entityEvents JSON 数组 */
    private fun parseEntityEvents(momentJson: JSONObject): List<EntityEvent> {
        val eventsArray = momentJson.optJSONArray("entityEvents") ?: return emptyList()
        val events = mutableListOf<EntityEvent>()
        for (i in 0 until eventsArray.length()) {
            val e = eventsArray.getJSONObject(i)
            val entity = e.optCleanString("entity", "")
            val entityType = e.optCleanString("entityType", "npc")
            val summary = e.optCleanString("summary", "")
            val type = e.optCleanString("type", "")
            if (entity.isNotBlank() && summary.isNotBlank()) {
                events.add(
                    EntityEvent(
                        entity = entity,
                        entityType = entityType.takeIf { it.isNotBlank() } ?: "npc",
                        summary = summary,
                        type = type.takeIf { it.isNotBlank() } ?: "其他"
                    )
                )
            }
        }
        return events
    }

    /**
     * 统一世界状态对账：从本轮对话叙事中一次性提取所有状态变更。
     *
     * 替代 [reconcileAssets]（仅覆盖资产），单次 LLM 调用兜底全部 7 类状态变更：
     * 物品/装备/技能/生命/货币/等级/任务。
     *
     * 不占用 ReAct 轮次——在 Phase 6.5 异步块中后台执行。
     *
     * @param userMessage 本轮用户输入
     * @param aiReply 本轮 AI 回复正文（已剥离 [STATE] 标记和 <think>）
     * @param currentStateSummary 当前用户完整状态摘要（来自 buildUserStateSummary）
     * @param currentTasksSummary 当前活跃任务摘要
     * @param sceneNpcSummary 场景存活 NPC 摘要
     * @param sceneDescription 场景级世界设定（一致性对照基准，供检测叙事与世界设定的矛盾）
     * @param userInfo 用户信息
     * @return 所有检测到的状态变更，失败时返回空 [WorldStateChanges]
     */
    suspend fun reconcileWorldState(
        userMessage: String,
        aiReply: String,
        currentStateSummary: String,
        currentTasksSummary: String,
        sceneNpcSummary: String,
        userInfo: UserInfoEntity,
        sceneDescription: String? = null,
        roomPowerDesc: String? = null
    ): WorldStateChanges {
        val emptyResult = WorldStateChanges()

        val systemPrompt = ASYNC_EXTRACTION_COMMON_PREFIX +
            """从本轮叙事正文提取**实际发生的**状态变更。仅提及未变更/无明显变化→对应数组留空，去重由调用方处理。

## 世界核心力量体系（一致性校验依据）
${roomPowerDesc?.takeIf { it.isNotBlank() } ?: "（本轮未提供）"}

## 提取字段
- assets_gained: {name,type:"item"|"equip",acquire_type,desc≤30字,owner(用户留""),is_core}
- assets_removed: {name,qty:1,owner(用户留"")}
- skills_used: {name,desc,target(可选)}
- health_changes: {target(用户留""),status:"健康"|"轻伤"|"重伤"|"濒死"|"死亡"}
- wealth_description: [{description:当前全部财富自然语言,owner(用户null)}]
- power_description: [{description:当前实力自然语言(适配任意世界观),owner(用户null)}]
- social_capital: [{type:"faction"|"reputation"|"connections",description:当前值自然语言,owner(用户null)}]（仅用户；faction=势力背景/靠山（所属势力/组织/幕后背景/地位深度，区别于身份标签）,reputation=声望/名声（主角真实江湖名声，非某NPC对主角的印象）,connections=人脉（结识的、可动用/欠情的关键人物网络）；仅变化时输出，全量覆盖）
- tasks_completed: [{task_name:与任务列表匹配}]
- new_maps: [{name,desc≤60字,level≥1,parent_map_name}; 仅地标级(村庄/城镇/秘境/洞窟/城堡)]
- identity_changes: [{identity:逗号分隔全量(非增量),owner(用户留"")}]
- code_name_changes: [{code_name:逗号分隔全量(非增量),owner(用户留"")}]
- location_changes: [{map_name,previous_map_name(可选)}; 仅提取明确移动,取最终目的地]
- consistency_issues: ["简短不一致描述"]; 检测叙事与「用户当前状态」或世界设定/力量体系的**明确矛盾**（如境界/等级表述与快照矛盾、已拥有物品被当作首次获得、NPC状态矛盾、越级使用超出当前境界的力量等）。仅发现明确不一致时输出，最多3条，每条≤25字，无则留空

{"assets_gained":[{"name":"","type":"item","acquire_type":"","desc":"","owner":"","is_core":false}],"assets_removed":[{"name":"","qty":1,"owner":""}],"skills_used":[{"name":"","desc":"","target":""}],"health_changes":[{"target":"","status":""}],"wealth_description":[{"description":"","owner":null}],"power_description":[{"description":"","owner":null}],"social_capital":[{"type":"faction","description":"","owner":null}],"tasks_completed":[{"task_name":""}],"new_maps":[{"name":"","desc":"","level":1,"parent_map_name":""}],"identity_changes":[{"identity":"","owner":""}],"code_name_changes":[{"code_name":"","owner":""}],"location_changes":[{"map_name":"","previous_map_name":null}],"consistency_issues":[]}"""

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请提取本轮叙事中实际发生的所有状态变更：\n\n" +
                            "## 世界设定（一致性对照基准）\n${sceneDescription?.takeIf { it.isNotBlank() }?.take(1500) ?: "暂无"}\n\n" +
                            "## 用户当前状态\n$currentStateSummary\n\n" +
                            "## 当前活跃任务\n${currentTasksSummary.ifBlank { "暂无" }}\n\n" +
                            "## 场景 NPC\n${sceneNpcSummary.ifBlank { "暂无" }}\n\n" +
                            "## 本轮用户发言\n$userMessage\n\n" +
                            "## 本轮 AI 回复\n$aiReply")
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 1536)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.WORLD_RECONCILE, userId = userInfo.userId, temperature = 0.2)
            parseWorldStateResponse(responseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "reconcileWorldState 失败: ${e.message}")
            emptyResult
        }
    }

    /** 解析 [reconcileWorldState] 的 LLM JSON 响应 */
    private fun parseWorldStateResponse(response: JSONObject): WorldStateChanges {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)

                    fun parseAssets(jsonArray: JSONArray?): List<ExtractedAsset> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val a = jsonArray.getJSONObject(i)
                            val name = a.optCleanString("name", "")
                            if (name.isBlank()) null
                            else {
                                val owner = a.optCleanString("owner", "").takeIf { it.isNotBlank() }
                                ExtractedAsset(name, a.optCleanString("type", "item"), a.optCleanString("acquire_type", ""), a.optCleanString("desc", ""), owner, a.optBoolean("is_core", false))
                            }
                        }
                    }

                    fun parseRemoved(jsonArray: JSONArray?): List<RemovedAsset> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val a = jsonArray.getJSONObject(i)
                            val name = a.optCleanString("name", "")
                            if (name.isBlank()) null
                            else {
                                val owner = a.optCleanString("owner", "").takeIf { it.isNotBlank() }
                                RemovedAsset(name, a.optInt("qty", 1).coerceAtLeast(1), owner)
                            }
                        }
                    }

                    fun parseSkills(jsonArray: JSONArray?): List<ExtractedSkill> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val s = jsonArray.getJSONObject(i)
                            val name = s.optCleanString("name", "")
                            if (name.isBlank()) null
                            else ExtractedSkill(name, s.optCleanString("desc", ""), s.optCleanString("target", ""))
                        }
                    }

                    fun parseHealth(jsonArray: JSONArray?): List<HealthStateChange> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val h = jsonArray.getJSONObject(i)
                            val status = h.optCleanString("status", "")
                            if (status.isBlank()) null
                            else HealthStateChange(h.optCleanString("target", ""), status)
                        }
                    }

                    fun parseWealthDescription(jsonArray: JSONArray?): List<WealthDescriptionUpdate> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val w = jsonArray.getJSONObject(i)
                            val desc = w.optCleanString("description", "")
                            if (desc.isBlank()) null
                            else {
                                val owner = w.optCleanString("owner", "").takeIf { it.isNotBlank() }
                                WealthDescriptionUpdate(desc, owner)
                            }
                        }
                    }

                    fun parsePowerDescription(jsonArray: JSONArray?): List<PowerDescriptionUpdate> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val p = jsonArray.getJSONObject(i)
                            val desc = p.optCleanString("description", "")
                            if (desc.isBlank()) null
                            else {
                                val owner = p.optCleanString("owner", "").takeIf { it.isNotBlank() }
                                PowerDescriptionUpdate(desc, owner)
                            }
                        }
                    }

                    fun parseSocialCapital(jsonArray: JSONArray?): List<SocialCapitalUpdate> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val sc = jsonArray.optJSONObject(i) ?: return@mapNotNull null
                            val type = sc.optCleanString("type", "").trim().lowercase()
                            val desc = sc.optCleanString("description", "").trim()
                            if (type !in setOf("faction", "reputation", "connections") || desc.isBlank()) null
                            else SocialCapitalUpdate(type, desc)
                        }
                    }

                    fun parseTasks(jsonArray: JSONArray?): List<TaskCompletionChange> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val t = jsonArray.getJSONObject(i)
                            val name = t.optCleanString("task_name", "")
                            if (name.isBlank()) null else TaskCompletionChange(name)
                        }
                    }

                    fun parseMaps(jsonArray: JSONArray?): List<MapCreated> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val m = jsonArray.getJSONObject(i)
                            val name = m.optCleanString("name", "")
                            if (name.isBlank()) null
                            else {
                                val level = m.optInt("level", -1).takeIf { it > 0 }
                                MapCreated(
                                    name = name,
                                    desc = m.optCleanString("desc", "").takeIf { it.isNotBlank() },
                                    level = level,
                                    parentMapName = m.optCleanString("parent_map_name", "").takeIf { it.isNotBlank() }
                                )
                            }
                        }
                    }

                    fun parseIdentityChanges(jsonArray: JSONArray?): List<IdentityChange> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val item = jsonArray.getJSONObject(i)
                            val identity = item.optCleanString("identity", "")
                            if (identity.isBlank()) null
                            else IdentityChange(identity, item.optCleanString("owner", "").takeIf { it.isNotBlank() })
                        }
                    }

                    fun parseCodeNameChanges(jsonArray: JSONArray?): List<CodeNameChange> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val item = jsonArray.getJSONObject(i)
                            val codeName = item.optCleanString("code_name", "")
                            if (codeName.isBlank()) null
                            else CodeNameChange(codeName, item.optCleanString("owner", "").takeIf { it.isNotBlank() })
                        }
                    }

                    fun parseLocationChanges(jsonArray: JSONArray?): List<LocationChange> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            val item = jsonArray.getJSONObject(i)
                            val mapName = item.optCleanString("map_name", "")
                            if (mapName.isBlank()) null
                            else {
                                val prevMap = item.optCleanString("previous_map_name", "").takeIf { it.isNotBlank() }
                                LocationChange(mapName, prevMap)
                            }
                        }
                    }

                    fun parseStringList(jsonArray: JSONArray?): List<String> {
                        if (jsonArray == null) return emptyList()
                        return (0 until jsonArray.length()).mapNotNull { i ->
                            jsonArray.optCleanString(i, "").trim().takeIf { it.isNotBlank() }
                        }
                    }

                    return WorldStateChanges(
                        assetsGained = parseAssets(json.optJSONArray("assets_gained")),
                        assetsRemoved = parseRemoved(json.optJSONArray("assets_removed")),
                        skillsUsed = parseSkills(json.optJSONArray("skills_used")),
                        healthChanges = parseHealth(json.optJSONArray("health_changes")),
                        tasksCompleted = parseTasks(json.optJSONArray("tasks_completed")),
                        mapsCreated = parseMaps(json.optJSONArray("new_maps")),
                        identityChanges = parseIdentityChanges(json.optJSONArray("identity_changes")),
                        codeNameChanges = parseCodeNameChanges(json.optJSONArray("code_name_changes")),
                        locationChanges = parseLocationChanges(json.optJSONArray("location_changes")),
                        wealthDescriptionUpdates = parseWealthDescription(json.optJSONArray("wealth_description")),
                        powerDescriptionUpdates = parsePowerDescription(json.optJSONArray("power_description")),
                        socialCapitalUpdates = parseSocialCapital(json.optJSONArray("social_capital")),
                        consistencyIssues = parseStringList(json.optJSONArray("consistency_issues"))
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析世界状态对账响应失败: ${e.message}")
        }
        return WorldStateChanges()
    }

    // ==================== NPC 对账 ====================

    /**
     * NPC 对账：比较叙事交互 vs 数据库状态，决定每个 NPC 的创建/更新/跳过。
     *
     * @param inputs 提取的交互 NPC + DB 查询快照
     * @param sceneNpcSummary 场景 NPC 摘要（已存活的 NPC）
     * @param allNpcNameList 当前场景全部已注册 NPC 的名称清单（用于 LLM_EXTRACTED_NEW 查重去伪）
     * @param userInfo 用户信息
     * @return NPC 对账决策列表，失败时返回空列表
     */
    suspend fun reconcileNpcInfo(
        inputs: List<NpcReconciliationInput>,
        sceneNpcSummary: String,
        allNpcNameList: String,
        userInfo: UserInfoEntity,
        aiReply: String,
        roomPowerDesc: String? = null
    ): List<NpcReconciliationDecision> {
        if (inputs.isEmpty()) return emptyList()

        // 构建结构化输入 JSON：match_source + interaction + db/candidates/context
        val inputsJson = JSONArray()
        for (input in inputs) {
            inputsJson.put(JSONObject().apply {
                put("match_source", input.matchSource.name)
                put("interaction", input.interaction)
                // 结构化 db 快照（CODE_EXACT 时非 null）
                if (input.db != null) {
                    put("db", JSONObject().apply {
                        put("role_id", input.db.roleId)
                        put("role_name", input.db.roleName)
                        if (!input.db.codeName.isNullOrBlank()) put("code_name", input.db.codeName)
                        if (!input.db.roleDesc.isNullOrBlank()) put("role_desc", input.db.roleDesc)
                        input.db.powerDesc?.let { put("power_desc", it) }
                        if (!input.db.itemList.isNullOrBlank()) put("item_list", input.db.itemList)
                        if (!input.db.equipList.isNullOrBlank()) put("equip_list", input.db.equipList)
                        if (!input.db.roleStatus.isNullOrBlank()) put("role_status", input.db.roleStatus)
                        if (!input.db.nowMapId.isNullOrBlank()) put("now_map_id", input.db.nowMapId)
                        if (!input.db.homeMapName.isNullOrBlank()) put("home_map_name", input.db.homeMapName)
                        if (!input.db.relationDesc.isNullOrBlank()) put("relation_desc", input.db.relationDesc)
                        if (!input.db.impression.isNullOrBlank()) put("impression", input.db.impression)
                        if (!input.db.attitude.isNullOrBlank()) put("attitude", input.db.attitude)
                        if (!input.db.relationMemory.isNullOrBlank()) put("relation_memory", input.db.relationMemory)
                        if (!input.db.identity.isNullOrBlank()) put("identity", input.db.identity)
                        if (!input.db.secretPlan.isNullOrBlank()) put("secret_plan", input.db.secretPlan)
                        if (!input.db.martialArt.isNullOrBlank()) put("martial_art", input.db.martialArt)
                        if (!input.db.roleDisposition.isNullOrBlank()) put("role_disposition", input.db.roleDisposition)
                        if (!input.db.roleTags.isNullOrBlank()) put("role_tags", input.db.roleTags)
                    })
                }
                // 歧义候选
                if (input.candidates.isNotEmpty()) {
                    put("candidates", JSONArray().apply {
                        for (c in input.candidates) {
                            put(JSONObject().apply {
                                put("role_id", c.roleId)
                                put("role_name", c.roleName)
                                if (!c.codeName.isNullOrBlank()) put("code_name", c.codeName)
                                if (!c.roleDesc.isNullOrBlank()) put("role_desc", c.roleDesc)
                            })
                        }
                    })
                }
                // 上下文片段
                if (input.contextSnippet.isNotBlank()) {
                    put("context_snippet", input.contextSnippet)
                }
                // 向后兼容：保留旧字段
                put("name", input.name)
                put("code_name", input.codeName)
                put("db_snapshot", input.dbSnapshot ?: "DB中无此NPC记录")
            })
        }

        val systemPrompt = ASYNC_EXTRACTION_COMMON_PREFIX +
            """比较每个NPC在本轮叙事表现与DB记录，决定CREATE/UPDATE/SKIP。

## 字段写入口径（先读，全局适用）
DB按「非空即覆盖」合并：任何非空字段的输出都会**整体覆盖**DB对应字段（list类字段 items/equips/relation_memory/role_tags 同理，覆盖整条），因此：
- **修改某字段时，必须输出更新后的完整当前值**（整合DB旧值+本轮变化）——只写变化片段会导致旧数据丢失
- **无变化的字段一律留空**（留空=保留DB旧值，不修改）
- 例外：code_name为追加语义（新名/别名追加到已有，不覆盖）；roleDesc为DB长度智能合并（输出完整新描述即可，DB自行判断）

## 有效更新触发（UPDATE/各字段填写门槛）
以下任一才构成有效更新：态度/关系变化、身份变化、实力/装备/物品增减、位置/常驻地图变更、重大事件反应、性格新表现、秘密/计划进展。仅一句寒暄、原地挪动、无信息量的日常重复→整条SKIP。

## match_source 类型
- CODE_EXACT: db含完整状态(逐字段)，db是该NPC的唯一权威基准。interaction无新信息→SKIP；有新细节/变化→UPDATE。注意：不修改name
- CODE_AMBIGUOUS: db=null，candidates为候选。根据interaction+context_snippet判断归属→UPDATE(candidate.role_name)；不确定→SKIP；非候选→可CREATE
- LLM_EXTRACTED_NEW: db=null，对照「已注册NPC清单」查重(含别名模糊匹配)→重合即SKIP；确实不在且有足够信息→CREATE；名称太泛/信息不足→SKIP。db与已注册清单是两套东西：db仅CODE_EXACT分支提供（该NPC的DB记录），已注册清单仅NEW分支用于查重（全场景名单），不混用

## 字段（CREATE/UPDATE）
> 文风（relation_desc/secret_plan/relation_memory/role_disposition 四字段适用）：**信息密度优先**——精悍、短句/关键词罗列，**不要求通顺成文**；宁缺毋滥，去修饰语与废话
- name: UPDATE时用db/candidate.role_name；新名/别名→追加到code_name，不覆盖name；仅CREATE用叙事名称
- desc: NPC设定(外貌/性格/语气/内在矛盾/背景)。**仅提取正文明确内容**：正文信息充分→写丰富描述；正文信息少→按已呈现的事实简写即可，禁止凑字数/脑补背景；无正文依据可留空。无变化留空
- power_desc: 全量覆盖字段。只写「世界核心力量体系」术语下正文已呈现的实力（境界/层次）；**未提供力量体系或正文未呈现→留空**；有变化→输出融合DB旧值+正文新变化的完整值，禁止新增正文未呈现的细节
- items: 逗号分隔，空留空
- equips: 逗号分隔，空留空
- status: 默认"健康"，无变化留空
- now_map_id: 所在地图名，无提及留空
- home_map_name: 常驻地图(格式:城市/区域-具体地点)，仅位置变化时填
- identity: ≤100字，仅本轮新身份时填，逗号分隔
- attitude: 与用户的关系定位标签(参考:朋友/敌人/邻居/恋人/亲人/远房亲戚/同桌/同学/队友/下属/死党/上级/领导/师傅/父亲/母亲 等,不限定,按剧情动态判定;可逗号分隔多值,主关系在前;态度细节写relation_desc)
- impression: 全量覆盖字段。该NPC对主角（用户）的**主观认知**标签——逗号分隔的短描述标签，记录"该NPC以为的"关于主角的事实与特征（身份/来历/外貌/喜好/实力/职业/持有物等）；**允许过时/误判/被误导**（NPC上次见主角的旧印象、听来的传闻、被主角伪装/隐瞒误导的认知——真实信息以用户状态为准，此处只记该NPC视角的认知，不修正、不标真伪）；示例→「京都人,很帅,单人,喜欢吃鱼,火灵根,练气三层,能打练气五层,天马武馆教练,持有东皇钟」；只写短标签不写叙事句/长句；≤50个标签，无变化留空
- relation_desc: 全量覆盖字段。≤200字，输出整合新旧后的完整当前关系，去冗合并；精悍、信息密度优先，不要求通顺成句
- relation_memory: 全量覆盖字段。≤300字关键词式、精悍（信息密度优先，不要求通顺），**累积型**：输出整合历史记忆+本轮新互动的完整当前记忆（用「·」分隔片段，不写叙事句不添加细节），超出300字保留最新丢弃最早。示例→「黑暗森林·用户救过自己一命(细节已模糊)」。无互动且旧记忆无需修改则留空
- secret_plan: 全量覆盖字段。**仅写正文明确揭示的既定计划/正在进行的阴谋**（对话明说/旁白点破）；正文未明说→留空，禁止推测脑补阴谋链；精悍、信息密度优先，不要求通顺；计划完成可更简洁
- martial_art: 全量覆盖字段。按正文+「世界核心力量体系」写出已呈现的功法/能力信息（名称/层次/效果）；**有弱点克制才写，没有不补**；未呈现→留空
- role_disposition: 全量覆盖字段(多场景性情，≤400字)，精悍、信息密度优先（不要求通顺）。格式:
  性格底色:≤100字(跨场景稳定核心特质)
  <场景标签>:≤120字(该标签所有同类表现的统一综合描述)
  规则：场景标签限选→日常闲谈/学术研讨/战斗危机/情感互动/交易谈判/探索冒险/公开场合；**严禁自创标签/加括号注释/同标签拆分多条目**；仅写明显不同于底色的场景(≤5个)；口癖/句式/小动作写入底色，临时情绪体现在场景中并注原因
  底色填写时机：**CREATE必须有底色；UPDATE时底色已存在→不改底色**（仅重大人生转折才重写），仅当本轮出现明显场景差异/新性情表现才输出对应场景条目；无新增性情信息→role_disposition留空
- role_tags: 角色标签(逗号分隔，每个2-6字，3-5个；性格/人设向离散标签，如"闷骚，呆萌,吃货,高冷,毒舌")。与attitude(关系定位)/identity(身份)/code_name(称号)正交，不混填；标签是可索引的快捷符号，细节仍写desc/role_disposition。仅新确立或显著变化时填完整当前标签集，无变化留空

## 约束
- role_disposition例外：可从对话语气/句式/行为细节推断
- 关系/态度变化须基于叙事具体事件
- 无实质变化→SKIP；UPDATE时name与db.role_name一致或留空
- SKIP时npc_data输出空对象{}（action=SKIP时其内容会被忽略，输出任意字段无效）
- 疑似与已注册NPC同名/相似名（如"张老三"vs"张三"）且无法确认归属→SKIP不CREATE
- db字段为JSON，直接引用无需解析

{"decisions":[{"action":"CREATE|UPDATE|SKIP","npc_data":{"name":"","code_name":"","desc":"","power_desc":"","items":"","equips":"","status":"健康","now_map_id":"","home_map_name":"","identity":"","attitude":"","impression":"","relation_desc":"","relation_memory":"","secret_plan":"","martial_art":"","role_disposition":"","role_tags":""}}]}"""

        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt)
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content",
                    "请逐一分析每个NPC，给出CREATE/UPDATE/SKIP决策：\n\n" +
                            "## 本轮叙事正文\n$aiReply\n\n" +
                            (if (!roomPowerDesc.isNullOrBlank()) "## 世界核心力量体系（NPC 实力描述请严格遵循此体系的境界划分、数值区间和术语规范）\n$roomPowerDesc\n\n" else "") +
                            "## 已注册 NPC 清单（LLM_EXTRACTED_NEW 时对照查重）\n${allNpcNameList.ifBlank { "（无）" }}\n\n" +
                            "## 当前场景已存活的NPC\n${sceneNpcSummary.ifBlank { "暂无" }}\n\n" +
                            "## 本轮交互NPC及DB对照\n${inputsJson.toString(2)}")
            })
        }

        val requestBody = JSONObject().apply {
            put("messages", messages)
            put("stream", false)
            put("max_tokens", 3072)
        }

        return try {
            val responseJson = executeNonStreaming(requestBody, purpose = AsyncPurpose.NPC_RECONCILE, userId = userInfo.userId, temperature = 0.2)
            parseNpcReconciliationResponse(responseJson)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "reconcileNpcInfo 失败: ${e.message}")
            emptyList()
        }
    }

    /** 解析 [reconcileNpcInfo] 的 LLM JSON 响应 */
    private fun parseNpcReconciliationResponse(response: JSONObject): List<NpcReconciliationDecision> {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    val decisionsArray = json.optJSONArray("decisions") ?: return emptyList()
                    val decisions = mutableListOf<NpcReconciliationDecision>()
                    for (i in 0 until decisionsArray.length()) {
                        val d = decisionsArray.getJSONObject(i)
                        val action = d.optCleanString("action", "SKIP")
                        val nd = d.optJSONObject("npc_data")
                        val npcData = if (nd != null && action != "SKIP") {
                            NpcReconciliationData(
                                name = nd.optCleanString("name", ""),
                                codeName = nd.optCleanString("code_name", "").takeIf { it.isNotBlank() },
                                // desc 为主字段；兜底兼容 LLM 误输出 PersonaExtractionService 的 role_desc 字段名
                                desc = nd.optCleanString("desc", "").takeIf { it.isNotBlank() }
                                    ?: nd.optCleanString("role_desc", "").takeIf { it.isNotBlank() },
                                powerDesc = nd.optCleanString("power_desc", "").takeIf { it.isNotBlank() },
                                items = nd.optCleanString("items", "").takeIf { it.isNotBlank() },
                                equips = nd.optCleanString("equips", "").takeIf { it.isNotBlank() },
                                status = nd.optCleanString("status", "").takeIf { it.isNotBlank() },
                                nowMapId = nd.optCleanString("now_map_id", "").takeIf { it.isNotBlank() },
                                homeMapName = nd.optCleanString("home_map_name", "").takeIf { it.isNotBlank() },
                                identity = nd.optCleanString("identity", "").takeIf { it.isNotBlank() },
                                attitude = nd.optCleanString("attitude", "").takeIf { it.isNotBlank() },
                                impression = nd.optCleanString("impression", "")
                                    .takeIf { it.isNotBlank() }
                                    ?.let { normalizeImpressionTags(it) }
                                    ?.takeIf { it.isNotBlank() },
                                relationDesc = nd.optCleanString("relation_desc", "").takeIf { it.isNotBlank() },
                                relationMemory = nd.optCleanString("relation_memory", "").takeIf { it.isNotBlank() },
                                secretPlan = nd.optCleanString("secret_plan", "").takeIf { it.isNotBlank() },
                                martialArt = nd.optCleanString("martial_art", "").takeIf { it.isNotBlank() },
                                roleDisposition = nd.optCleanString("role_disposition", "").takeIf { it.isNotBlank() },
                                roleTags = nd.optCleanString("role_tags", "").takeIf { it.isNotBlank() }
                            )
                        } else null
                        decisions.add(NpcReconciliationDecision(action = action, npcData = npcData))
                    }
                    return decisions
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析NPC对账响应失败: ${e.message}")
        }
        return emptyList()
    }

    private fun parseSummaryResponse(response: JSONObject): String {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    return json.optCleanString("summary_content", "")
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析摘要响应失败: ${e.message}")
        }
        return ""
    }

    private fun parseRefineResponse(response: JSONObject): RefineResult {
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val content = choices.getJSONObject(0)
                    .optJSONObject("message")
                    ?.optCleanString("content", "")
                if (!content.isNullOrBlank()) {
                    val json = parseJsonLenient(content)
                    return RefineResult(
                        mainContent = json.optCleanString("main_content", ""),
                        summaryContent = json.optCleanString("summary_content", "")
                    )
                }
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析润色响应失败: ${e.message}")
        }
        return RefineResult(mainContent = "", summaryContent = "")
    }

    /**
     * 流式生成最终回复
     */
    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)  // invokeOnCompletion(onCancelling=true) 用于取消时立即断开连接
    fun streamReply(
        messages: JSONArray,
        tools: JSONArray,
        userInfo: UserInfoEntity,
        isContinuation: Boolean = false  // 续写重试时使用更短的读超时
    ): Flow<String> = flow {
        val endpoint = llmConfigResolver.resolveText(userInfo.userId, ServerConfig.PURPOSE_MAIN)
        val requestBody = buildApiRequest(messages, tools, isStream = true, endpoint)

        val url = LlmProviderAdapter.completionsUrl(endpoint)
        val headersBuilder = Headers.Builder()
            .add("Content-Type", "application/json")
            .add("Accept", "text/event-stream")
            .add("Cache-Control", "no-store")
        LlmProviderAdapter.bearerToken(endpoint)?.let {
            headersBuilder.add("Authorization", "Bearer $it")
        }
        // online 开关：追加 StarggleAPI 网关契约头（单机模式 no-op）
        StarggleGateway.applyGatewayHeaders(
            headersBuilder, endpoint,
            purpose = ServerConfig.PURPOSE_MAIN, forceJsonFormat = false
        )
        val headers = headersBuilder.build()
        logFullRequest("streamReply", endpoint, url, requestBody, tools)
        val request = Request.Builder()
            .url(url)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .headers(headers)
            .build()

        val httpClient = if (isContinuation) continueClient else client
        val call = httpClient.newCall(request)
        activeStreamCall = call
        // 协程取消（用户点击终止按钮）时立即 cancel OkHttp Call，断开底层连接，
        // 避免阻塞式 readUtf8Line() 继续等待数据，导致请求无法真正终止
        val job = currentCoroutineContext()[Job]
        // onCancelling = true：取消开始时（Cancelling 状态）立即回调，及时 cancel 阻塞中的
        // readUtf8Line()。默认 onCancelling=false 会在协程体完全展开后才回调，无法中断阻塞读。
        val cancelHandle = job?.invokeOnCompletion(onCancelling = true) { cause ->
            if (cause != null) call.cancel()
        }
        try {
            val response = withContext(Dispatchers.IO) { call.execute() }
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string() ?: ""
                    val errText = "API请求失败: ${resp.code} ${resp.message} — $errBody"
                    // 421 是 mimo 的内容安全拦截专用码；其余状态码靠错误体内容特征判断
                    if (resp.code == 421 || isContentFilteredError(errText)) {
                        throw ContentFilteredException("内容安全拦截: $errText")
                    }
                    throw IOException(errText)
                }
                val body = resp.body ?: throw IOException("响应体为空")
                val contentType = resp.header("Content-Type")?.lowercase() ?: ""

                // 部分 OpenRouter 模型忽略 stream=true，直接返回非流式 JSON
                if (contentType.contains("application/json") && !contentType.contains("text/event-stream")) {
                    AppLogger.d(TAG, "streamReply 检测到非流式响应，按 JSON 解析")
                    val fullBody = body.string()
                    val responseJson = JSONObject(fullBody)
                    // 非流式 error 响应（无 choices）可能是内容安全拦截，先于 content 解析识别
                    if (responseJson.has("error") && isContentFilteredError(fullBody)) {
                        throw ContentFilteredException("内容安全拦截: ${fullBody.take(500)}")
                    }
                    val content = parseNonStreamingContent(responseJson)
                    if (content != null) {
                        // 拆分为多段 emit，保持与流式一致的 chunk 行为
                        content.chunked(50).forEach { emit(it) }
                    }
                    return@use
                }

                val source = body.source()
                // 服务器可能把上游错误转发为 `data: [ERROR] ...` 的 SSE 行，
                // 错误体可能跨多行（如 pretty-printed JSON），此处累积后统一判断。
                val serverErrorBlock = StringBuilder()
                fun finalizeErrorBlock() {
                    if (serverErrorBlock.isEmpty()) return
                    val errText = serverErrorBlock.toString()
                    serverErrorBlock.clear()
                    if (isContentFilteredError(errText)) {
                        throw ContentFilteredException("内容安全拦截: $errText")
                    }
                    AppLogger.w(TAG, "服务器转发上游错误: ${errText.take(300)}")
                }
                while (true) {
                    currentCoroutineContext().ensureActive()  // 协程取消时立即抛出 CancellationException
                    val line = source.readUtf8Line() ?: break
                    if (line.isBlank()) {
                        // SSE 事件结束：结算累积的错误块
                        finalizeErrorBlock()
                        continue
                    }
                    if (line.startsWith("data: [ERROR]")) {
                        // 开始累积上游错误块（错误体的续行不带 data: 前缀）
                        finalizeErrorBlock()  // 防御：上一个错误块未以空行闭合
                        serverErrorBlock.append(line.removePrefix("data: ").trim())
                        continue
                    }
                    if (serverErrorBlock.isNotEmpty()) {
                        if (line.startsWith("data: ")) {
                            // 新的 data: 事件开始（错误块未以空行闭合的兜底）→ 结算后交给常规解析
                            finalizeErrorBlock()
                        } else {
                            // 错误块内的续行（错误体可能跨多行）
                            serverErrorBlock.append(" ").append(line.trim())
                            continue
                        }
                    }
                    if (line.startsWith(": ")) continue
                    val chunk = parseStreamChunk(line)
                    if (chunk != null) emit(chunk)
                }
                // 流结束仍有未闭合的错误块（上游异常关闭）
                finalizeErrorBlock()
            }
        } finally {
            cancelHandle?.dispose()
            activeStreamCall = null
        }
    }

    /** 从非流式响应中提取纯文本 content */
    private fun parseNonStreamingContent(response: JSONObject): String? {
        return try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val message = choices.getJSONObject(0).optJSONObject("message")
                // JSON null 归一：防 "null" 冒充正文返回给调用方
                message?.optCleanString("content", "")?.takeIf { it.isNotBlank() }
            } else null
        } catch (e: Exception) {
            AppLogger.w(TAG, "parseNonStreamingContent 失败: ${e.message}")
            null
        }
    }

    /**
     * 流式生成最终回复（增强版：同时追踪 content 和 tool_calls）
     *
     * 自动兼容两种响应格式：
     * - SSE 流式（Content-Type: text/event-stream）：逐行解析 delta
     * - 非流式 JSON（Content-Type: application/json）：部分 OpenRouter 模型忽略 stream=true，
     *   直接返回 chat.completion 对象，此时从 message 中提取 content 和 tool_calls
     */
    fun streamReplyWithToolCalls(
        messages: JSONArray, tools: JSONArray, userInfo: UserInfoEntity
    ): Flow<StreamChunk> = flow {
        val endpoint = llmConfigResolver.resolveText(userInfo.userId, ServerConfig.PURPOSE_MAIN)
        val requestBody = buildApiRequest(messages, tools,  isStream = true, endpoint)
        val url = LlmProviderAdapter.completionsUrl(endpoint)
        val headersBuilder = Headers.Builder()
            .add("Content-Type", "application/json")
            .add("Accept", "text/event-stream")
            .add("Cache-Control", "no-store")
        LlmProviderAdapter.bearerToken(endpoint)?.let {
            headersBuilder.add("Authorization", "Bearer $it")
        }
        // online 开关：与 streamReply 同口径补网关契约头（当前无调用方，防未来接入时裸打网关）
        StarggleGateway.applyGatewayHeaders(
            headersBuilder, endpoint,
            purpose = ServerConfig.PURPOSE_MAIN, forceJsonFormat = false
        )
        val headers = headersBuilder.build()
        logFullRequest("streamReplyWithToolCalls", endpoint, url, requestBody, tools)
        val request = Request.Builder().url(url)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE)).headers(headers).build()

        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        response.use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                throw IOException("API请求失败: ${resp.code} ${resp.message} — $errBody")
            }
            val body = resp.body ?: throw IOException("响应体为空")
            val contentType = resp.header("Content-Type")?.lowercase() ?: ""

            // 部分 OpenRouter 模型忽略 stream=true，直接返回非流式 JSON
            // 通过 Content-Type 检测：application/json（非流式）vs text/event-stream（SSE）
            if (contentType.contains("application/json") && !contentType.contains("text/event-stream")) {
                AppLogger.d(TAG, "检测到非流式响应 (Content-Type=$contentType)，按 JSON 模式解析")
                val fullBody = body.string()
                val responseJson = JSONObject(fullBody)
                // 提取 token 用量
                val usageJson = responseJson.optJSONObject("usage")
                if (usageJson != null) {
                    val pt = usageJson.optInt("prompt_tokens", -1)
                    val ct = usageJson.optInt("completion_tokens", -1)
                    val tt = usageJson.optInt("total_tokens", -1)
                    AppLogger.d(TAG, "非流式 Token 用量: prompt=$pt, completion=$ct, total=$tt")
                }
                AppLogger.d(TAG, "非流式响应体: ${fullBody.take(3000)}")
                val parsed = parseNonStreamingResponse(responseJson)
                if (parsed.content != null) {
                    emit(StreamChunk.Content(parsed.content))
                }
                if (parsed.toolCalls.isNotEmpty()) {
                    emit(StreamChunk.ToolCalls(parsed.toolCalls))
                }
                if (parsed.content == null && parsed.toolCalls.isEmpty()) {
                    AppLogger.w(TAG, "非流式响应中未找到 content 或 tool_calls")
                }
                return@use
            }

            // SSE 流式响应：逐行解析
            AppLogger.d(TAG, "SSE 流式响应 (Content-Type=$contentType)")
            val source = body.source()
            val accumulator = ToolCallAccumulator()
            val contentAccumulator = StringBuilder()
            var hasAnyToolCall = false
            var sseLineCount = 0
            var streamUsage: JSONObject? = null
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isBlank() || line.startsWith(": ")) continue
                sseLineCount++
                val jsonStr = when {
                    line.startsWith("data: ") -> line.removePrefix("data: ").trim()
                    else -> line.trim()
                }
                if (jsonStr == "[DONE]") break
                if (sseLineCount <= 5) {
                    AppLogger.d(TAG, "SSE[$sseLineCount]: $jsonStr")
                }
                // 一次性解析 JSON，避免 parseStreamDelta 内二次解析
                val chunkJson = runCatching { JSONObject(jsonStr) }.getOrNull() ?: continue
                // 提取 stream 中的 usage（OpenAI/DeepSeek 在最后一帧携带）
                chunkJson.optJSONObject("usage")?.let { streamUsage = it }
                val deltas = parseStreamDeltaFromJson(chunkJson, jsonStr)
                for (delta in deltas) {
                    when (delta) {
                        is StreamDelta.Content -> {
                            contentAccumulator.append(delta.text)
                            emit(StreamChunk.Content(delta.text))
                        }
                        is StreamDelta.ToolCallDelta -> {
                            hasAnyToolCall = true; accumulator.addDelta(delta)
                        }
                    }
                }
            }
            // 流式回复全文一次性打印
            if (contentAccumulator.isNotEmpty()) {
                AppLogger.d(TAG, "SSE 流式回复全文 (${contentAccumulator.length}字):\n$contentAccumulator")
            }
            // Token 用量
            if (streamUsage != null) {
                val pt = streamUsage.optInt("prompt_tokens", -1)
                val ct = streamUsage.optInt("completion_tokens", -1)
                val tt = streamUsage.optInt("total_tokens", -1)
                AppLogger.d(TAG, "SSE Token 用量: prompt=$pt, completion=$ct, total=$tt")
            } else {
                AppLogger.d(TAG, "SSE 流结束: 共处理 $sseLineCount 行, hasAnyToolCall=$hasAnyToolCall (未获取到 token 用量)")
            }

            // 检测模型是否以文本形式输出了 tool_call（部分模型不支持原生 function calling，
            // 将 <tool_call><function=NAME><parameter=K>V</parameter></function></tool_call>
            // 作为 content 文本输出而非 delta.tool_calls）
            if (!hasAnyToolCall && contentAccumulator.isNotEmpty()) {
                val fullContent = contentAccumulator.toString()
                if (fullContent.contains("<tool_call>") || fullContent.contains("<function=")) {
                    val textToolCalls = parseTextFormatToolCalls(fullContent)
                    if (textToolCalls.isNotEmpty()) {
                        AppLogger.d(TAG, "SSE 检测到文本格式 tool_calls: ${textToolCalls.size} 个 — ${textToolCalls.joinToString { "${it.name}(${it.arguments})" }}")
                        // 从 contentAccumulator 中剥离 tool_call 块，保留可能的正文文本
                        val cleanContent = TEXT_TOOL_CALL_BLOCK_REGEX.replace(fullContent, "").trim()
                        contentAccumulator.clear()
                        if (cleanContent.isNotEmpty()) {
                            contentAccumulator.append(cleanContent)
                        }
                        // 作为原生 tool_calls 发出，让 ReAct 循环正确执行工具调用
                        emit(StreamChunk.ToolCalls(textToolCalls))
                        hasAnyToolCall = true
                    }
                }
            }

            if (hasAnyToolCall) {
                val toolCalls = accumulator.finalize()
                // 仅当原生 tool_calls 非空时才 finalize（文本格式已通过 emit(ToolCalls) 发出）
                if (toolCalls.isNotEmpty()) {
                    AppLogger.d(TAG, "SSE tool_calls 最终: ${toolCalls.size} 个 — ${toolCalls.joinToString { it.name }}")
                    emit(StreamChunk.ToolCalls(toolCalls))
                } else {
                    AppLogger.d(TAG, "SSE tool_calls: 全部来自文本格式解析，无原生 tool_calls 需要 finalize")
                }
            }
        }
    }

    /**
     * 解析非流式 chat.completion 响应，提取 content 和 tool_calls
     * 复用 [parseToolCallResponse] 的解析逻辑
     */
    private fun parseNonStreamingResponse(response: JSONObject): ToolCallResponse {
        return try {
            parseToolCallResponse(response)
        } catch (e: Exception) {
            AppLogger.w(TAG, "解析非流式响应失败: ${e.message}")
            ToolCallResponse(emptyList(), null)
        }
    }

    // ==================== Messages 操作 ====================

    fun appendAssistantWithToolCalls(
        messages: JSONArray,
        toolCalls: List<ToolCallInfo>
    ): JSONArray {
        val newMessages = JSONArray()
        for (i in 0 until messages.length()) newMessages.put(messages.get(i))

        val toolCallsJson = JSONArray()
        for ((index, tc) in toolCalls.withIndex()) {
            toolCallsJson.put(JSONObject().apply {
                put("id", tc.id.ifBlank { "call_$index" })
                put("type", "function")
                put("function", JSONObject().apply {
                    put("name", tc.name)
                    put("arguments", JSONObject(tc.arguments).toString())
                })
            })
        }
        newMessages.put(JSONObject().apply {
            put("role", "assistant")
            put("content", JSONObject.NULL)
            put("tool_calls", toolCallsJson)
        })
        return newMessages
    }

    fun appendToolResult(
        messages: JSONArray,
        toolCallId: String,
        toolName: String,
        result: String
    ): JSONArray {
        val newMessages = JSONArray()
        for (i in 0 until messages.length()) newMessages.put(messages.get(i))
        newMessages.put(JSONObject().apply {
            put("role", "tool")
            put("tool_call_id", toolCallId)
            put("content", "[$toolName] $result")
        })
        return newMessages
    }

    // ==================== 内部方法 ====================

    /**
     * 向请求体注入与厂商兼容的参数（temperature / thinking / reasoning）
     *
     * 与 [buildApiRequest] 保持一致的厂商检测逻辑，供 refineReply / summarizeReply
     * 等自行构建 JSONObject 的方法复用，避免各方法散落不一致的厂商判断。
     *
     * @param temperature 温度值，0.0~2.0（异步提取类多用低值，主 LLM 用 1.5），o 系列模型会自动跳过
     */
    /**
     * 完整请求报文日志（仅 debug 构建）。
     *
     * 主 LLM 的 body 可达数十 KB（system prompt 全量 + 剧情上下文），Release 直接返回，
     * 既避免 toString(2) 的开销，也避免把用户内容写进 release 日志。
     * 报文不含 API Key（Key 只在 Authorization 头里，未打印）。
     */
    private fun logFullRequest(
        label: String,
        endpoint: LlmEndpoint,
        url: String,
        body: JSONObject,
        tools: JSONArray? = null
    ) {
        if (!AppLogger.isDebugBuild) return
        val messageCount = body.optJSONArray("messages")?.length() ?: 0
        AppLogger.dDebug(TAG, "========== $label 请求 ==========")
        AppLogger.dDebug(TAG, "URL: $url")
        AppLogger.dDebug(
            TAG,
            "model=${endpoint.modelName} provider=${endpoint.provider} think=${endpoint.isThink} " +
                "stream=${body.optBoolean("stream")} messages=$messageCount tools=${tools?.length() ?: 0}"
        )
        AppLogger.dDebug(TAG, body.toString(2))
    }

    private fun applyProviderParams(
        body: JSONObject,
        endpoint: LlmEndpoint,
        isThinkingEnabled: Boolean,
        temperature: Double = 0.9
    ) {
        val modelName = endpoint.modelName
        val isOSeries = modelName.matches(Regex("o[13](-|mini|pro|\\b).*", RegexOption.IGNORE_CASE))

        when (endpoint.provider) {
            CallModelStreamService.Provider.CLAUDE -> {
                if (!isThinkingEnabled) body.put("temperature", temperature)
                if (isThinkingEnabled) {
                    body.put("thinking", JSONObject().apply {
                        put("type", "enabled")
                        put("budget_tokens", 10000)
                    })
                }
            }
            CallModelStreamService.Provider.OPENROUTER -> {
                body.put("temperature", temperature)
                if (isThinkingEnabled) {
                    body.put("reasoning", JSONObject().put("enabled", true))
                }
            }
            CallModelStreamService.Provider.DEEPSEEK -> {
                body.put("temperature", temperature)
                body.put("thinking", JSONObject().apply {
                    put("type", if (isThinkingEnabled) "enabled" else "disabled")
                })
            }
            CallModelStreamService.Provider.GROK -> {
                body.put("temperature", temperature)
                if (isThinkingEnabled) body.put("reasoning_effort", "high")
            }
            CallModelStreamService.Provider.QWEN -> {
                body.put("temperature", temperature)
                body.put("enable_thinking", isThinkingEnabled)
                body.put("chat_template_kwargs", JSONObject().put("enable_thinking", isThinkingEnabled))
            }
            CallModelStreamService.Provider.GPT -> {
                if (!isOSeries) {
                    body.put("temperature", temperature)
                    body.put("presence_penalty", 0.1)
                }
            }
            else -> {
                if (!isOSeries) body.put("temperature", temperature)
            }
        }
    }

    private fun buildApiRequest(
        messages: JSONArray,
        tools: JSONArray?,
        isStream: Boolean,
        endpoint: LlmEndpoint
    ): JSONObject {
        return JSONObject().apply {
            put("model", endpoint.modelName)
            // 客户端直连模型时没有服务端网关：出站前把 <core_list>/<user_*_propmt>
            // 等占位符展开为真实提示词，语义与服务端 _replace_core_prompts 一致。
            // online 开关打开时保留原始占位符，由网关服务端展开。
            put("messages", StarggleGateway.outboundMessages(messages))
            put("stream", isStream)
            if (isStream) {
                put("stream_options", JSONObject().apply {
                    put("include_usage", true)
                })
            }
            put("max_tokens", MAIN_LLM_MAX_TOKENS)

            applyProviderParams(this, endpoint, isThinkingEnabled = endpoint.isThink, temperature = 0.91)

            if (tools != null && tools.length() > 0) {
                put("tools", tools)
                put("tool_choice", "auto")
            }
        }
    }

    /**
     * 非流式调用统一入口。
     *
     * 模型/运营商/Key 全部来自本地启用配置；请求体由本方法统一注入 model 与厂商参数，
     * 各业务方法只需负责 messages / max_tokens 与温度。
     */
    private suspend fun executeNonStreaming(
        requestBody: JSONObject,
        purpose: String? = null,
        forceJsonFormat: Boolean = true,
        thinkingEnabled: Boolean? = null,
        temperature: Double = 0.9,
        userId: String = ""
    ): JSONObject {
        // 与网关同口径：日志与上游都必须是展开后的报文（online 开关打开时保留原始占位符）
        StarggleGateway.expandOutboundRequestBody(requestBody)
        val endpoint = llmConfigResolver.resolveText(userId, purpose)
        requestBody.put("model", endpoint.modelName)
        // 后台异步提取默认非思考（与旧版 15 处显式 false 保持一致）；
        // 需要思考的调用（ReAct）会显式传 thinkingEnabled。
        applyProviderParams(
            requestBody,
            endpoint,
            isThinkingEnabled = thinkingEnabled ?: false,
            temperature = temperature
        )
        if (StarggleGateway.embedJsonFormatInBody(forceJsonFormat)) {
            LlmProviderAdapter.applyJsonFormat(requestBody, endpoint.provider)
        }

        val url = LlmProviderAdapter.completionsUrl(endpoint)
        AppLogger.d(TAG, "executeNonStreaming: url=$url, model=${endpoint.modelName}, purpose=$purpose, forceJsonFormat=$forceJsonFormat, thinkingEnabled=$thinkingEnabled, userId=$userId")
        val headersBuilder = Headers.Builder()
            .add("Content-Type", "application/json")
        LlmProviderAdapter.bearerToken(endpoint)?.let {
            headersBuilder.add("Authorization", "Bearer $it")
        }
        // online 开关：追加网关契约头（purpose/思考/用户标识/json 约束），单机模式 no-op
        StarggleGateway.applyGatewayHeaders(headersBuilder, endpoint, purpose, forceJsonFormat)
        val headers = headersBuilder.build()
        logFullRequest("executeNonStreaming(${purpose ?: "-"})", endpoint, url, requestBody)
        val request = Request.Builder()
            .url(url)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .headers(headers)
            .build()

        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        response.use { resp ->
            if (!resp.isSuccessful) {
                val errBody = resp.body?.string() ?: ""
                val errText = "非流式请求失败: ${resp.code} ${resp.message} — $errBody"
                // 421 是 mimo 的内容安全拦截专用码；其余状态码靠错误体内容特征判断
                // （与 streamReply 同口径）：识别为过滤时抛专用异常，供首轮前置链向上传播终止本轮
                if (resp.code == 421 || isContentFilteredError(errText)) {
                    throw ContentFilteredException("内容安全拦截: $errText")
                }
                throw IOException(errText)
            }
            val body = resp.body?.string() ?: throw IOException("响应体为空")
            val responseJson = JSONObject(body)
            // 提取并打印 token 用量
            val usage = responseJson.optJSONObject("usage")
            if (usage != null) {
                val pt = usage.optInt("prompt_tokens", -1)
                val ct = usage.optInt("completion_tokens", -1)
                val tt = usage.optInt("total_tokens", -1)
                AppLogger.d(TAG, "非流式 Token 用量: prompt=$pt, completion=$ct, total=$tt")
            }
            AppLogger.d(TAG, "非流式响应: ${body.take(3000)}")
            return responseJson
        }
    }

    private fun parseToolCallResponse(response: JSONObject): ToolCallResponse {
        val toolCalls = mutableListOf<ToolCallInfo>()
        var content: String? = null
        try {
            val choices = response.optJSONArray("choices")
            if (choices != null && choices.length() > 0) {
                val choice = choices.getJSONObject(0)
                val finishReason = choice.optString("finish_reason", "")
                val message = choice.optJSONObject("message")
                if (message != null) {
                    // 安全提取 content：显式处理 JSON null 值
                    // opt("content") 返回 null（key 缺失）或 JSONObject.NULL（值为 JSON null）或实际值
                    val contentValue = message.opt("content")
                    content = when {
                        contentValue == null || contentValue === JSONObject.NULL -> null
                        else -> contentValue.toString().takeIf { it.isNotBlank() }
                    }

                    // 提取 reasoning（模型内部思考过程，仅用于日志排查）
                    val reasoning = message.optString("reasoning", "")
                        .takeIf { it.isNotBlank() }

                    // 提取 tool_calls
                    val tcArray = message.optJSONArray("tool_calls")
                    if (tcArray != null) {
                        for (i in 0 until tcArray.length()) {
                            val tc = tcArray.getJSONObject(i)
                            val function = tc.optJSONObject("function") ?: continue
                            // 协议字段里只有这三个影响行为（参数解析/调用关联/工具派发），"null" 必须归一；
                            // finish_reason/reasoning 仅进日志，保持原读取不动
                            val argsJson = function.optCleanString("arguments", "{}")
                            val argsMap = parseArguments(argsJson)
                            toolCalls.add(ToolCallInfo(
                                id = tc.optCleanString("id", "call_$i"),
                                name = function.optCleanString("name", ""),
                                arguments = argsMap
                            ))
                        }
                    }

                    // 当 content 为 null 时记录 finish_reason 和 reasoning，便于排查模型行为
                    if (content == null) {
                        AppLogger.d(TAG, "parseToolCallResponse: content=null, toolCalls=${toolCalls.size}个, " +
                                "finish_reason=$finishReason, hasReasoning=${reasoning != null}, " +
                                "reasoning=${reasoning?.take(100) ?: "无"}")
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "解析 tool_calls 失败", e)
        }
        return ToolCallResponse(toolCalls = toolCalls, content = content)
    }

    private fun parseArguments(json: String): Map<String, String> {
        return try {
            val obj = JSONObject(json)
            val map = mutableMapOf<String, String>()
            // 工具参数的任意键值：JSON null 会变字面 "null" 传给工具，同样须归一
            obj.keys().forEach { key -> map[key] = obj.optCleanString(key, "") }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /**
     * 从 content 文本中解析文本格式的 tool_call（非原生 function calling 的降级格式）。
     *
     * 部分模型（尤其是 OpenRouter 代理的某些模型）不支持原生 tool_calls，而是将
     * function call 以 XML 文本形式输出在 content 字段中：
     * ```
     * <tool_call>
     * <function=search_world>
     * <parameter=queries>[{"type":"map","query":"xx"}]</parameter>
     * </function>
     * </tool_call>
     * ```
     *
     * @return 解析出的 [ToolCallInfo] 列表，无匹配时返回空列表
     */
    private fun parseTextFormatToolCalls(content: String): List<ToolCallInfo> {
        val result = mutableListOf<ToolCallInfo>()
        try {
            TEXT_TOOL_CALL_FUNC_REGEX.findAll(content).forEach { funcMatch ->
                val funcName = funcMatch.groupValues[1]
                val funcBody = funcMatch.groupValues[2]
                if (funcName.isBlank()) return@forEach

                val argsMap = mutableMapOf<String, String>()
                TEXT_TOOL_CALL_PARAM_REGEX.findAll(funcBody).forEach { paramMatch ->
                    val paramName = paramMatch.groupValues[1]
                    val paramValue = paramMatch.groupValues[2].trim()
                    if (paramName.isNotBlank()) {
                        argsMap[paramName] = paramValue
                    }
                }

                if (argsMap.isEmpty()) {
                    // 无参数格式：<parameter=NAME> 可能是自闭合或内容为空
                    AppLogger.d(TAG, "parseTextFormatToolCalls: $funcName 无参数，跳过")
                    return@forEach
                }

                result.add(
                    ToolCallInfo(
                        id = "text_tc_${funcName}_${result.size}",
                        name = funcName,
                        arguments = argsMap
                    )
                )
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "parseTextFormatToolCalls 解析失败: ${e.message}")
        }
        return result
    }

    private fun parseStreamChunk(line: String): String? {
        return try {
            val jsonStr = when {
                line.startsWith("data: ") -> line.removePrefix("data: ").trim()
                else -> line.trim()
            }
            if (jsonStr == "[DONE]") return null
            val data = JSONObject(jsonStr)
            val choices = data.optJSONArray("choices") ?: return null
            if (choices.length() == 0) return null
            val delta = choices.getJSONObject(0).optJSONObject("delta") ?: return null
            // 过滤 tool_calls delta（只取正文 content）
            if (delta.has("tool_calls")) return null
            // JSON null 归一：与 parseStreamDeltaFromJson 同口径，防 "null" 直接混进流式正文
            val content = delta.optCleanString("content", "")
            content.ifBlank { null }
        } catch (_: Exception) { null }
    }

    private fun parseStreamDelta(jsonLine: String): List<StreamDelta> {
        return try {
            val data = JSONObject(jsonLine)
            parseStreamDeltaFromJson(data, jsonLine)
        } catch (e: Exception) {
            AppLogger.w(TAG, "parseStreamDelta 解析异常: ${e.message}, json=${jsonLine.take(200)}", e)
            emptyList()
        }
    }

    /**
     * 从已解析的 [JSONObject] 中提取 stream delta，避免重复 parse。
     *
     * @return 提取到的 delta 列表（一个 SSE 帧可能包含多个 tool_call delta），无有效 delta 时返回空列表
     */
    private fun parseStreamDeltaFromJson(data: JSONObject, rawJsonForLog: String = ""): List<StreamDelta> {
        val jsonRef = rawJsonForLog.ifBlank { data.toString().take(200) }
        val choices = data.optJSONArray("choices")
        if (choices == null) {
            AppLogger.d(TAG, "parseStreamDelta: choices=null, json=$jsonRef")
            return emptyList()
        }
        if (choices.length() == 0) {
            AppLogger.d(TAG, "parseStreamDelta: choices.length=0, json=$jsonRef")
            return emptyList()
        }
        val choice0 = choices.getJSONObject(0)
        val finishReason = choice0.optString("finish_reason", "")
        val delta = choice0.optJSONObject("delta")
        if (delta == null) {
            AppLogger.d(TAG, "parseStreamDelta: delta=null, finish_reason=$finishReason, keys=${choice0.keys().asSequence().toList()}, json=$jsonRef")
            return emptyList()
        }
        // 显式处理 JSON null 值：optString("content") 在值为 null 时返回字面 "null"
        val contentValue = delta.opt("content")
        val content = when {
            contentValue == null || contentValue === JSONObject.NULL -> null
            else -> contentValue.toString().takeIf { it.isNotBlank() }
        }
        if (content != null) {
            return listOf(StreamDelta.Content(content))
        }
        val tcArray = delta.optJSONArray("tool_calls")
        if (tcArray != null && tcArray.length() > 0) {
            val deltas = mutableListOf<StreamDelta>()
            for (i in 0 until tcArray.length()) {
                val tc = tcArray.getJSONObject(i)
                val fn = tc.optJSONObject("function")
                deltas.add(StreamDelta.ToolCallDelta(
                    index = tc.optInt("index", 0),
                    id = tc.optCleanString("id", "").takeIf { it.isNotBlank() },
                    functionName = fn?.optCleanString("name", "")?.takeIf { it.isNotBlank() },
                    functionArguments = fn?.optCleanString("arguments", "")?.takeIf { it.isNotBlank() }
                ))
            }
            return deltas
        }
        // content 和 tool_calls 都为空：可能是 thinking/reasoning 块或其他非正文 delta
        AppLogger.d(TAG, "parseStreamDelta: delta 无 content 且无 tool_calls, finish_reason=$finishReason, deltaKeys=${delta.keys().asSequence().toList()}, json=$jsonRef")
        return emptyList()
    }

}

/**
 * 读字符串并按「JSON null 归一为空」口径清洗。
 *
 * Android 自带 org.json 的 optString 对 JSON null 返回字面量 "null"（见 JSON.toString(NULL)），
 * 模型输出 "field": null 时会把 "null" 当内容落进状态。历史做法是给个别字段挂 != "null" 守卫，
 * 漏挂的字段即裸奔；此处统一归一。键缺失时仍走 fallback。
 */
private fun JSONObject.optCleanString(key: String, fallback: String = ""): String =
    optString(key, fallback).takeIf { it != "null" } ?: fallback

/**
 * 数组下标读字符串的同一口径。
 *
 * JSONArray.optString(index) 对 JSON null 同样返回字面量 "null"（与 JSONObject 同源），
 * 模型输出 ["a", null] 会让 "null" 冒充有效条目混进列表——部分路径（副本阶段/势力核心成员/
 * 跨区主线）还会落库。下标越界时仍走 fallback。
 */
private fun JSONArray.optCleanString(index: Int, fallback: String = ""): String =
    optString(index, fallback).takeIf { it != "null" } ?: fallback

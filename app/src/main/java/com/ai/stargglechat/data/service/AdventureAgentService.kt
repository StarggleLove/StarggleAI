// data/service/AdventureAgentService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomRagIndexEntity
import com.ai.stargglechat.data.local.entity.adventure.RoomRoleTaskEntity
import com.ai.stargglechat.data.local.entity.RoomCardSceneEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueEventEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueHistorySummaryEntity

import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.repository.adventure.EntityEventMemoryRepository
import com.ai.stargglechat.data.repository.adventure.ForeshadowingRepository
import com.ai.stargglechat.data.repository.adventure.ActorSchemeRepository
import com.ai.stargglechat.data.repository.adventure.DungeonRepository
import com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity
import com.ai.stargglechat.data.local.entity.adventure.AdventureDungeonEntity
import com.ai.stargglechat.data.local.entity.adventure.AdventureGoldenFingerEntity
import com.ai.stargglechat.data.local.entity.adventure.AdventureWorldOutlineEntity
import com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity
import com.ai.stargglechat.data.util.AgentPromptBuilder
import com.ai.stargglechat.data.util.ForeshadowingPressure
import com.ai.stargglechat.data.util.GenrePromptConfig
import com.ai.stargglechat.data.util.SwitchUtils
import com.ai.stargglechat.data.util.buildContinueNextChapterCommand
import com.ai.stargglechat.data.util.isContinueNextChapterCommand
import com.ai.stargglechat.data.util.isDebugSkipAsyncMessage
import com.ai.stargglechat.embedding.EmbeddingService
import com.ai.stargglechat.network.agent.SceneAnchor
import com.ai.stargglechat.network.agent.TurnDirectorLiteResult
import com.ai.stargglechat.network.service.ContentFilteredException
import com.ai.stargglechat.network.service.RoomAdventureCallService
import com.ai.stargglechat.network.service.RoomAIService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 冒险模式智能体服务
 *
 * 当 roomType="adventure" 时走此分支，支持所有兼容 OpenAI 格式的模型。
 *
 * ## 架构
 *
 * - **[STATE] 注意力锚**：主 LLM 在正文末尾输出 [STATE] 标记以在生成过程中锚定对世界设定的注意力，
 *   标记由 StreamingAdventureEmitter 流式剥离并丢弃，不执行任何状态变更
 * - 所有状态变更统一由 Phase 6.5d reconcileWorldState 异步审计 LLM 提取和存储
 *
 * ## 流程
 *
 * 1. 存储用户消息到 room_dialogue_history
 * 2. 预加载上下文（用户状态、房间成员、场景记忆、RAG检索、NPC、伏笔、任务等）
 * 3. 构建 system prompt（无工具，上下文已全量预加载）
 * 4. 单轮流式调用 → 直接生成叙事文本
 * 5. 存储 AI 回复到历史
 * 6. 异步生成摘要 + RAG 向量化 + reconcileWorldState 状态对账（后台执行）
 */

/** 开场白前置产物复用档位（Phase 3.5 复用闸：撤回/重回首条回复不重骰世界地基）。 */
enum class OpeningFoundationReuse {
    /** 主角快照+导演B均在库 → 3.5 整段跳过（快照经 Phase 2 加载链恢复、B 经 Phase 2.10 注入，零 LLM 调用） */
    FULL_REUSE,
    /** 仅快照在库（上次 3.5c 失败/中断）→ 跳过重复提取（防重骰实力/金手指），只补跑前置导演B */
    DIRECTOR_ONLY,
    /** 全新首轮（或开场白无任何前置产物）→ 照常 3.5a→b→c→d */
    FULL_RERUN
}

/** Phase 0.5 导演B硬门禁的裁决动作（2026-09-09 用户裁决：拿不到剧情建议绝不执行主LLM）。 */
enum class DirectorGateAction {
    /** 上一轮后台链已交付导演B真实内容（directorBStatus=OK）→ 消费状态直接放行 */
    PASS_FRESH_B,
    /** 门禁未武装（真首轮/上一轮debug轮/进程冷启动）→ 放行，首轮由 Phase 3.5c 前置链供料 */
    PASS_UNARMED,
    /** debug 旁路（消息含「调试模式」/「debug」）→ 放行（调试工具语义，先于 armed 判定） */
    PASS_DEBUG_BYPASS,
    /** 无新鲜B（B执行但无内容/链异常死亡/上一轮isError未启动链）→ 同步重跑A+B，拿不到则终止 */
    RETRY_A_B,
    /** B 还在跑（join 超时未返回）→ 拦截本轮并保留状态，B 稍后落地则下次重试自愈 */
    BLOCK_B_IN_FLIGHT,
    /**
     * 重回复用（2026-09-11）：重回时被删 AI 记录里的剧情指导已被 ViewModel 传入
     * （[RevisitDirectorAnchor]）→ 放行，该值直接注入本轮，跳过 Phase 4r 的 A+B 重跑，
     * 并由 Phase 6.5 后台链跳过 A/B。判定先于 armed——进程重启后 armed 丢失同样能复用。
     */
    PASS_REUSE_ANCHOR,
    /**
     * 终止复用（2026-09-12）：上一轮被用户主动终止，再次发消息/触发旁白时 DB 最新 AI 记录
     * 里的剧情指导是「已产出、未消费」态（4r 拿到即落库不受停止取消，停止不取消 4r 只取消
     * 主流式调用）→ 放行，该值直接注入本轮，跳过 Phase 4r 的 A+B 重跑。锚点为空/开关关时
     * 不会走到此分支（调用侧已把关，落回常规重跑路径）。
     */
    PASS_REUSE_STOP
}

/**
 * 重回复用锚点：被删 AI 记录里的导演指导（= 该轮**实际执行过**的那份 `plot_preview_state`）。
 *
 * 契约：只在「本轮用户消息记录 + AI 记录已被删除」的重回路径传入（[AIRoomViewModel.fastForwardAdventure]）。
 * 不删记录的重发/普通发送一律传 null——那些场景下记录里的指导已被本轮正文消费，复用即静默复读旧指导。
 *
 * @param previewState 被删记录的 plot_preview_state（JSON）；空白则不复用，回退 Phase 4r 重跑
 * @param chapterPreview 被删记录的细纲列；空白则该轮细纲走空（chapter_preview 不写、intents 写 "[]"）
 * @param chapterPreviewIntents 被删记录的细纲节点意图列
 */
data class RevisitDirectorAnchor(
    val previewState: String,
    val chapterPreview: String? = null,
    val chapterPreviewIntents: String? = null
)

class AdventureAgentService(
    private val roomAdventureCallService: RoomAdventureCallService,
    private val roomAdventureService: RoomAdventureService,
    private val userInfoRepository: UserInfoRepository,
    private val roomCardRepository: RoomCardRepository,
    private val roomMemberRepository: RoomMemberRepository,
    private val roomDialogueHistoryRepository: RoomDialogueHistoryRepository,
    private val roomCardSceneRepository: RoomCardSceneRepository,
    private val roomDialogueHistorySummaryRepository: RoomDialogueHistorySummaryRepository,
    private val roomDialogueEventRepository: RoomDialogueEventRepository,  // 事件时间线（老旧记忆总结写入）
    private val embeddingService: EmbeddingService? = null,  // RAG语义检索（可空，无TFLite模型时降级）
    private val entityEventMemoryRepo: EntityEventMemoryRepository? = null,  // 实体事件记忆检索（可空，未初始化时降级）
    private val foreshadowingRepo: ForeshadowingRepository? = null,  // 伏笔管理系统（可空，未初始化时降级）
    private val actorSchemeRepo: ActorSchemeRepository? = null,  // 角色/势力独立谋划（可空，未初始化时降级）
    private val dungeonRepo: DungeonRepository? = null,  // 完整副本（可空，未初始化时降级：不生成/不注入/不推进副本）
    private val goldenFingerRepo: com.ai.stargglechat.data.repository.adventure.GoldenFingerRepository? = null,  // 金手指（可空，未初始化时降级：不提取/不注入/不推进来历线）
    private val worldOutlineRepo: com.ai.stargglechat.data.repository.adventure.WorldOutlineRepository? = null  // 全书大纲（可空，未初始化时降级：不生成/不注入/副本退回自由生成）
) {
    companion object {
        private const val TAG = "AdventureAgentService"
        // 冒险模式默认常量
        private const val DEFAULT_NARRATOR_NAME = "Mark" //原旁白
        private const val DEFAULT_NARRATOR_ROLE_ID = "999"
        private const val UNKNOWN = "未知"
        private const val SUCCESS = "1"
        private const val FAILURE = "0"
        // 内容安全拦截提示文案（区别于通用网络失败提示；不重试，直接展示）
        private const val CONTENT_FILTERED_FALLBACK = "内容已被安全过滤。"
        // 审核拒绝文案判定上限：仅当正文很短（单句拒绝）才判定为内容过滤，防止长剧情误判
        private const val CONTENT_FILTERED_REFUSAL_MAX_LEN = 300

        /**
         * Phase 3.5 复用闸档位判定（纯函数）：开场白记录的前置产物有落库先后序——
         * 主角快照（player_snapshot，3.5b）先于导演B产物（plot_preview_state，3.5d），
         * 因此 B 在即快照必然已写过（FULL_REUSE）；仅快照在则说明 B 未落成（DIRECTOR_ONLY）。
         */
        fun resolveOpeningFoundationReuse(hasStoredSnapshot: Boolean, hasStoredPreview: Boolean): OpeningFoundationReuse =
            when {
                hasStoredPreview -> OpeningFoundationReuse.FULL_REUSE
                hasStoredSnapshot -> OpeningFoundationReuse.DIRECTOR_ONLY
                else -> OpeningFoundationReuse.FULL_RERUN
            }

        /**
         * Phase 0.5 导演B硬门禁裁决（纯函数）：判定优先级 debug旁路 > 武装 > 在跑链(仅preTurnOnly) >
         * 前置重跑(仅preTurnOnly) > B状态 > 在跑链。
         *
         * @param armed 门禁武装标记（directorGateArmed 含 key=true）：每轮主流程走完时置位，
         *              仅 B=OK 消费时清除。未武装=真首轮/上一轮debug轮/冷启动，无「必须新鲜B」约束。
         * @param bDelivered 上一轮 directorBStatus 映射：OK=true / FAILED=false / 无条目=null(PENDING)
         * @param prevJobActive 上一轮后台链 Job 是否仍在运行（join 超时后仍 active）
         * @param debugBypass 本轮用户消息命中 debug 旁路（isDebugSkipAsyncMessage）
         * @param preTurnOnly 关模式（SwitchUtils.DIRECTOR_ASYNC_AFTER_MAIN_LLM="1"）：后台链不再产B，
         *        武装轮一律回复前重跑A+B；但在跑链仍须先 BLOCK（join 超时旧链 6.5-merge 未落库时
         *        本轮会脏读旧锚点+与后台双跑 LLM）。默认 false=开模式，判定序与旧版完全一致。
         * @param reuseAnchor 重回复用锚点可用（见 [shouldReuseRevisitAnchor]）→ 跳过 A+B 重跑。
         *        插在 debugBypass 之后（debug 轮状态机零变化）、armed 之前（重启后 armed 丢失也复用）。
         * @param stopReuse 终止复用可用（见 [shouldReuseAfterStop]）→ 跳过 A+B 重跑。
         *        与 reuseAnchor 同层：重回会清终止标记、终止不会带重回锚点，两者实际互斥，
         *        排序仅防御性（锚点已在手的优先）。关模式 armed 无条件 RETRY_A_B，复用必须插在它之前。
         */
        fun resolveDirectorGateAction(
            armed: Boolean,
            bDelivered: Boolean?,
            prevJobActive: Boolean,
            debugBypass: Boolean,
            preTurnOnly: Boolean = false,
            reuseAnchor: Boolean = false,
            stopReuse: Boolean = false
        ): DirectorGateAction = when {
            debugBypass -> DirectorGateAction.PASS_DEBUG_BYPASS
            reuseAnchor -> DirectorGateAction.PASS_REUSE_ANCHOR
            stopReuse -> DirectorGateAction.PASS_REUSE_STOP
            !armed -> DirectorGateAction.PASS_UNARMED
            preTurnOnly && prevJobActive -> DirectorGateAction.BLOCK_B_IN_FLIGHT
            preTurnOnly -> DirectorGateAction.RETRY_A_B
            bDelivered == true -> DirectorGateAction.PASS_FRESH_B
            bDelivered == false -> DirectorGateAction.RETRY_A_B
            prevJobActive -> DirectorGateAction.BLOCK_B_IN_FLIGHT
            else -> DirectorGateAction.RETRY_A_B
        }

        /**
         * 重回复用是否生效（纯函数）：开关开 + 重回传入的锚点预览非空。
         * 任一不满足即回退现有 Phase 4r 重跑通路（软兜底，不报错）。
         *
         * @param anchorPreview 重回传入的 [RevisitDirectorAnchor.previewState]（非重回为 null）
         * @param switchEnabled SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled（作为入参便于测试——
         *        const val 编译期内联，mockk/反射都翻不动）
         */
        fun shouldReuseRevisitAnchor(anchorPreview: String?, switchEnabled: Boolean): Boolean =
            switchEnabled && !anchorPreview.isNullOrBlank()

        /**
         * 终止复用是否生效（纯函数，2026-09-12）：终止标记在 + 开关开 + DB 锚点非空。
         * 任一不满足即回退常规重跑通路（标记仍一次性消费，防跨轮滞后触发）。
         *
         * 新鲜性依据：停止不取消 4r（只取消主流式调用），终止轮的「拿到即落库」总会完成，
         * 停止退出时 DB 最新 AI 记录的指导恒为「已产出、未消费」态——空=该轮 4r 本就失败
         * （失败 early-return 不写锚点），按「为空才重跑」落回重跑路径。
         *
         * @param markerPresent 上一轮被用户主动终止的标记（stopReusePendingKeys 含 key）
         * @param switchEnabled SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled（入参便于测试）
         * @param anchorPresent DB 最新 AI 记录 plot_preview_state 非空
         */
        fun shouldReuseAfterStop(
            markerPresent: Boolean,
            switchEnabled: Boolean,
            anchorPresent: Boolean
        ): Boolean = markerPresent && switchEnabled && anchorPresent

        /**
         * 首轮前置导演链无产出的终止判定（纯函数，2026-09-10 用户裁决）：前置链已启动
         * （deferred 非空 = FULL_RERUN/DIRECTOR_ONLY）但 B 产物缺失（A/B 调用失败如服务端
         * 未配异步模型 503，或产出为空）→ 本轮无剧情建议锚点，终止报错而非「降级全量设定
         * 注入」裸跑主LLM——与 Phase 0.5 硬门禁同一口径：拿不到剧情建议绝不执行主LLM。
         *
         * 不在管辖内：FULL_REUSE（链未启动，DB 开场白记录已有预告锚点）、无开场白房间
         * （前置链整体不启用，维持现状）、内容过滤（firstTurnFiltered 走 Phase 5 前落过滤文案）、
         * debug 旁路（调试语义：异步基建故障不阻塞调试，维持旧降级行为）。
         */
        fun shouldAbortOnFirstTurnDirectorMiss(
            directorChainStarted: Boolean,
            previewPresent: Boolean,
            contentFiltered: Boolean,
            debugBypass: Boolean
        ): Boolean = directorChainStarted && !previewPresent && !contentFiltered && !debugBypass

        /**
         * 未武装轮的 DB 锚点兜底判定（纯函数，2026-09-10 用户裁决「强制锚定最新历史消息的
         * 剧情建议」）：门禁未武装（进程重启 armed 丢失/上一轮 debug 轮）且非首轮，而最新成功
         * AI 记录无 plot_preview_state → 主LLM同样不得裸跑，置重跑标记交 Phase 4r 同一执行体
         * （A+B 失败即报错终止）。首轮不适用（锚点由 3.5 前置链供给并独立裁决）；
         * debug 旁路已被 [resolveDirectorGateAction] 判为 PASS_DEBUG_BYPASS，天然排除。
         *
         * @param preTurnOnly 关模式：后台链不产B，DB 锚点必是「本轮回复前产物被上一轮消费」的
         *        陈旧态——未武装轮也一律重跑，锚点有无不再豁免。
         */
        fun shouldRetryUnarmedMissingAnchor(
            gateAction: DirectorGateAction,
            isFirstTurn: Boolean,
            storedPreviewPresent: Boolean,
            preTurnOnly: Boolean = false
        ): Boolean = gateAction == DirectorGateAction.PASS_UNARMED &&
                !isFirstTurn && (preTurnOnly || !storedPreviewPresent)

        /**
         * Phase 4r 重跑基准正文判定（纯函数）：优先最新成功 AI 正文；缺失时回退开场白——
         * 开场白=round 0 的 AI 回复（recentHistory 已剔除开场白记录，仅看 recentHistory 会在
         * 「有用户消息但 AI 正文缺失/已撤回」的房间态永久判失败，异步 LLM 永不被调用）。
         * 两者皆无返回 null（调用方按重跑失败终止，绝不裸跑主LLM）。
         */
        fun resolveRetryBaseAiReply(latestReplyText: String?, openingLine: String?): String? =
            latestReplyText?.takeIf { it.isNotBlank() }
                ?: openingLine?.takeIf { it.isNotBlank() }

        // 上下文阈值（token 估算值，非字符数）
        // CJK 字符 ≈ 1.5 token，ASCII ≈ 0.25 token；取 0.6 作为混合内容平均系数
        //
        // 🔴 安全：以下所有 RAG 参数使用 XOR 混淆存储，防止 jadx 直接读取。
        // 真实值通过 decodeInt/decodeFloat 运行时解码。密钥拆分为两段防止简单搜索。
        private const val _XK_HI = 0x5A3C.toInt()
        private const val _XK_LO = 0x71E9.toInt()
        private fun _xk(): Int = (_XK_HI shl 16) or _XK_LO
        private fun _df(bits: Int): Float = Float.fromBits(bits xor _xk())
        private fun _di(bits: Int): Int = bits xor _xk()

        // RAG 相似度阈值（统一检索）
        private val RAG_PASSIVE_MIN_SIMILARITY: Float get() = _df(0x653C71E9.toInt())  // 0.5f

        // RAG 混合打分权重
        private val HYBRID_DENSE_WEIGHT: Float get() = _df(0x651A178F.toInt())     // 0.65f 语义相似度
        private val HYBRID_KEYWORD_WEIGHT: Float get() = _df(0x648F42DA.toInt())   // 0.35f 关键词匹配
        private val KEYWORD_BONUS_NPC: Float get() = _df(0x64BC71E9.toInt())       // 0.25f 命中 NPC
        private val KEYWORD_BONUS_ITEM: Float get() = _df(0x6425E873.toInt())      // 0.15f 命中物品
        private val KEYWORD_BONUS_LOCATION: Float get() = _df(0x67F0BD24.toInt())  // 0.10f 命中地点
        private val KEYWORD_BONUS_KEYWORD: Float get() = _df(0x6770BD24.toInt())   // 0.05f 命中事件关键词

        // RAG 时间衰减参数：weight = max(0.3, 1.0 - 0.02 * hoursAgo)
        // (基于 dialogueTime 时间戳，每小时衰减 2%)
        private val TEMPORAL_DECAY_PER_HOUR: Float get() = _df(0x669FA6E3.toInt())  // 0.02f
        private val TEMPORAL_DECAY_MIN_WEIGHT: Float get() = _df(0x64A5E873.toInt()) // 0.3f
        private val TEMPORAL_DECAY_MAX_HOURS: Float get() = _df(0x183071E9.toInt())  // 35f

        // 上下文 token 限制 + 关键词预筛候选集
        private val CONTEXT_TOKEN_LIMIT: Int get() = _di(0x5A3CB2B9.toInt())       // 50_000
        private val KEYWORD_PRE_FILTER_LIMIT: Int get() = _di(0x5A3C71B9.toInt())  // 80

        // 生产环境是否打印完整请求/响应报文（含用户输入与场景设定，PII 风险，默认关闭false；调试时改为 true）
        private const val VERBOSE_PAYLOAD_LOGGING = false

        // 老旧记忆总结记录 isRefined=="2"（进行中）超时阈值：超过即视为上次运行被中断，允许本轮重试
        private const val MEMORY_SUMMARY_STALE_MS = 10 * 60 * 1000L

        // 导演B未交付内容（超时未响应/失败降级）时终止请求的提示文案（经 "error" 事件透传 ViewModel 灰色错误提示）
        private const val DIRECTOR_B_TIMEOUT_HINT = "构造剧情内容失败"

        // 滑窗历史加载条数（Phase 2.7 取最近 N 条进 messages 原文）。两处强耦合需同步：
        // - Phase 2.7 用 limit=HISTORY_WINDOW_LIMIT 加载滑窗记录
        // - Phase 2.5 finalSceneMemory 会 drop 前 HISTORY_WINDOW_LIMIT 条（滑窗边界内记录），
        //   避免同一批 per-turn 摘要被滑窗槽位 + finalSceneMemory 重复注入
        private const val HISTORY_WINDOW_LIMIT = 17

        // 匹配 XML/HTML 标签：用于剥离模型可能在正文中输出的原始 function call 标签
        // 如 <function_calls>、<invoke name="...">、<parameter ...>、</invoke> 等
        private val XML_TAG_REGEX = Regex("</?[a-zA-Z_][\\w]*(?:\\s[^>]*)?/?>")

        /**
         * 粗略 token 估算：CJK 字符 ~1.5 token，ASCII ~0.25 token
         * 用于替代 [String.length] 做上下文窗口超限判断，避免中文场景下过早截断。
         */
        private fun estimateTokens(text: String): Int {
            var tokens = 0.0
            for (ch in text) {
                tokens += if (ch.code > 127) 1.5 else 0.25
            }
            return tokens.toInt()
        }

        /**
         * 解析 LLM 响应，提取 [EVENTS] 和 [SUMMARY] 区块（移植自 RoomAIService.parseSummarizationResponse，
         * 并增强：剔除 LLM 回显的标题行/指令行/无事件占位）。
         * 容错：如果 LLM 没有按格式输出，返回空事件列表 + 整个响应作为摘要。
         */
        internal fun parseMemoryResponse(raw: String, maxSummaryChars: Int): Pair<List<String>, String> {
            val events = mutableListOf<String>()
            val summaryLines = mutableListOf<String>()
            var section: String? = null

            for (line in raw.lines()) {
                val trimmed = line.trim()
                when {
                    trimmed.startsWith("[EVENTS]") -> section = "events"
                    trimmed.startsWith("[SUMMARY]") -> section = "summary"
                    section == "events" && trimmed.startsWith("-") -> {
                        val eventText = trimmed.removePrefix("-").trim()
                        if (eventText.isNotBlank() && eventText != "无新事件") {
                            events.add(eventText)
                        }
                    }
                    section == "summary" -> summaryLines.add(line)
                }
            }

            // 统一清理：剔除 LLM 可能回显的旧标题行/新指令行/无事件占位，再拼接。
            // 对所有三条兜底分支统一生效，避免 label 从 substringAfter 分支漏回。
            val summary = (if (summaryLines.isNotEmpty()) {
                summaryLines.joinToString("\n").trim()
            } else if (events.isEmpty()) {
                raw.trim()
            } else {
                raw.substringAfter("[SUMMARY]").trim()
            }).lines().filterNot { line ->
                val t = line.trim()
                t.startsWith("故事进展记忆内容") ||
                    t.startsWith("场景描述内容") ||
                    t.startsWith("直接输出事实条目") ||
                    t == "无新事件" || t == "- 无新事件"
            }.joinToString("\n").trim().take(maxSummaryChars)

            return events to summary
        }

        /**
         * 从故事记忆摘要中提取提及的地点，兼容两种格式：
         * - 旧叙事散文：动词模式（来到/进入/到达/前往/返回/离开/在）
         * - 新高密度事实条目：位置：X
         */
        internal fun extractMentionedLocations(summary: String): List<String> {
            val prosePattern = Regex("""(来到|进入|到达|前往|返回|离开|在)(了?)([^\s，。,\.]{2,8})""")
            val factPattern = Regex("""位置[:：]\s*([^\s，。,；;]{1,16})""")
            return buildList {
                addAll(prosePattern.findAll(summary).map { it.groupValues[3] })
                addAll(factPattern.findAll(summary).map { it.groupValues[1] })
            }.filter { it.length >= 2 }
        }
    }

    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // 异步任务作用域：用于摘要生成等不阻塞主流程的后台任务
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 用户点击终止按钮时的协作式停止标志（替代 streamJob.cancel()）。
    // 取消协程会在恢复点抛 JobCancellationException，触发 ART "No pending exception expected"
    // 崩溃（try/catch 无法捕获）。改为设置此标志 + cancelActiveCall() 解除底层阻塞读，
    // 流式循环检测到标志后优雅退出，不触发协程取消。
    @Volatile
    private var stopRequested = false

    /** 请求终止当前冒险回复：设置协作停止标志（配合 RoomAdventureCallService.cancelActiveCall） */
    fun requestStop() {
        stopRequested = true
    }

    /**
     * 取消并等待指定房间进行中的后台叙事提取任务（Phase 6.5：摘要/RAG/伏笔/快照/预告等）。
     *
     * 重置对话（resetRoom）前必须调用：resetRoom 会清空 adventure_foreshadowing、
     * room_dialogue_history、room_dialogue_history_summary 等表，而这些后台任务运行在独立的
     * [serviceScope]（不随 streamJob 一起取消）。若上一轮回复刚结束、后台提取仍在进行，
     * 清库之后它们会把手里的旧伏笔/快照/预告/总结重新写回数据库，形成「界面不可见但下一轮
     * 可见」的幽灵数据。cancelAndJoin 等待任务完全退出，避免与清库产生写竞态。
     *
     * 覆盖两类独立作用域任务：
     * - Phase 6.5 叙事提取（[launchBackgroundTasks]，key=userId:roomId）：写伏笔/快照/预告/RAG/NPC 记忆
     * - Phase 6.5f 老旧记忆总结（[summarizeAdventureMemory]，key=userId:roomId:summary）：写总结表 + 事件日志
     */
    suspend fun cancelBackgroundTasks(userId: String, roomId: String) {
        val key = lockKey(userId, roomId)
        backgroundJobFutures.remove(key)?.cancelAndJoin()
        backgroundJobFutures.remove("$key:summary")?.cancelAndJoin()
        // 门禁状态一并清理：撤回/重回/重置/切场景后下一轮回到「真首轮」语义（PASS_UNARMED，
        // 由 Phase 3.5c 前置链/DB 既有预告供料），并清掉残留 FAILED 防无谓同步重跑
        directorBStatus.remove(key)
        directorGateArmed.remove(key)
        stopReusePendingKeys.remove(key)  // 重回有自己的锚点通路，终止标记一并作废
    }

    /**
     * 无等待取消指定房间的后台叙事提取任务（撤回/重回 使用）。
     *
     * 与 [cancelBackgroundTasks] 的区别：不 join 等待任务真正退出（不阻塞调用方）。
     *
     * 适用场景：撤回/重回（fastForwardAdventure）回滚 DB 后，上一轮基于「已回滚轮次」计算的后台
     * 状态（伏笔/快照/细纲/预告/RAG/NPC 记忆）已是过时数据——既不值得新请求在 Phase 0.5 的
     * `prevJob.join()` 上无限阻塞等它跑完（导演轮 LLM 可能长达数分钟），也不应让它把陈旧状态写回。
     *
     * cancel() 立即把 job 置为 Cancelling（isActive=false）：新 flow 的 Phase 0.5 检测到
     * prevJob.isActive==false 会跳过 join 立刻放行；后台协程在下一个挂起点（Room suspend 写）
     * 抛 CancellationException 终止，阻止陈旧状态落库。
     */
    fun cancelBackgroundTasksNoWait(userId: String, roomId: String) {
        val key = lockKey(userId, roomId)
        backgroundJobFutures.remove(key)?.cancel()
        backgroundJobFutures.remove("$key:summary")?.cancel()
        // 门禁状态一并清理（与 [cancelBackgroundTasks] 同语义，见其注释）
        directorBStatus.remove(key)
        directorGateArmed.remove(key)
        stopReusePendingKeys.remove(key)  // 重回有自己的锚点通路，终止标记一并作废
    }

    // 主流程串行化锁：确保同一 (userId, roomId) 的并发调用按序执行，防止对话存储和后台状态更新的写冲突
    private val mainFlowLocks = ConcurrentHashMap<String, Mutex>()
    // 后台任务串行化锁：确保同一 (userId, roomId) 的摘要/RAG/资产对账不并发执行
    private val backgroundLocks = ConcurrentHashMap<String, Mutex>()
    // 后台任务 Job 追踪：用于下一轮启动前 join 上一轮尚未完成的后台写入，
    // 防止 characterSnapshot/foreshadowing/plotPreviewState/chapterPreview 等字段竞态读脏
    private val backgroundJobFutures = ConcurrentHashMap<String, Job>()
    // 导演B内容状态（硬门禁，2026-09-08 用户裁决：主LLM必须拿到导演B真实内容才执行——
    // 只拿背景/兜底骨架写不出合格正文）。由 launchBackgroundTasks 维护、下一轮主 LLM
    // Phase 0.5 消费：OK=B报告已随 6.5-merge 合并写落库（放行唯一条件）；FAILED=B执行了
    // 但无内容(失败/整链降级)或合并写被跳过（下轮同步重跑A+B）；无条目=B未返回（链在跑
    // 超时→BLOCK 自愈；链死亡/上一轮isError未启动→下轮同步重跑A+B）。
    // 2026-09-09 起不再「拦截一次后自清放行」：无新鲜B一律重跑（[directorGateArmed] 持久标记）。
    private val directorBStatus = ConcurrentHashMap<String, DirectorBStatus>()

    // 门禁武装标记（per-room 主 key，2026-09-09 用户裁决）：true = 下一轮主LLM执行前必须交付新鲜导演B。
    // 置位：每轮主流程走完时（Phase 6.7，含 isError/停止/空回复；debug 轮不置位）；
    // 消费：仅 Phase 0.5 看到 B=OK 时清除；RETRY 失败/BLOCK 路径一律保留 → 下次触发必有新尝试（反粘滞，
    // 用户驱动重试环）。清理点仅：cancel×2（撤回/重回/重置/切场景回归真首轮语义）、close()、lockKey 容量保护。
    // 严禁在 launchBackgroundTasks 链启动处清除——那会拆掉下一轮的门禁。
    private val directorGateArmed: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // 终止复用待用标记（per-room 主 key，2026-09-12 用户裁决）：上一轮被用户主动终止 → 置位，
    // 下一轮 Phase 0.5 一次性消费：开关开 + DB 最新 AI 记录有未消费剧情指导 → PASS_REUSE_STOP
    // 复用不跑 A+B，为空/开关关落回常规重跑。置位点：Phase 6 stopRequested 分支 + Phase 5 入口
    // 提前结束（两处都是停止出口，此时 4r 已完成「拿到即落库」，锚点恒为已产出未消费态）。
    // 清理点：Phase 0.5 消费、cancel×2（撤回/重回/重置/切场景，重回有自己的锚点通路）、close()。
    private val stopReusePendingKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** 见 [directorBStatus]。map 中无条目 = PENDING（B 未落库） */
    private enum class DirectorBStatus { OK, FAILED }
    // 老旧记忆总结并发防护锁：串行化同一 (userId, roomId) 的"检查 isRefined → 创建占位"临界区，
    // 防止 TOCTOU 竞态（两次触发同时通过检查、重复建总结/重复写事件）
    private val memorySummaryLocks = ConcurrentHashMap<String, Mutex>()
    // 锁表容量上限，防止长期运行后内存泄漏（正常场景下同一用户最多同时活跃 2-3 个房间）
    private val maxLockEntries = 50
    // Phase 0.5 等待上一轮后台任务的有界超时：导演轮 LLM 可能运行数分钟，
    // 不能无限阻塞当前请求。100s 策略（用户指定，2026-09-07 由 10s 上调）：
    // 剧情预告 plotPreviewState 由后台导演链（A→B‖C）在合并写落库，下一轮主 LLM 请求前在此有界等待。
    // 硬门禁（用户指定 2026-09-08）：等待结束后按导演B内容状态分流——B报告已落库→放行；
    // B无内容/B未响应→终止请求并提示「构造剧情内容失败」（不再降级裸奔/兜底注入）。
    private val mainFlowBgJoinTimeoutMs = 100_000L
    // Phase 4r 同步重跑导演A+B 的有界上限：A、B 串行两次 LLM 调用。持 mainMutex 执行可接受——
    // 整轮主流程（含 Phase 5 流式主LLM）本就在锁内，锁的意义即同房间轮次串行；此处只新增
    // 有界的失败恢复耗时，withTimeoutOrNull 保证不无限持锁（2026-09-09 门禁收紧配套）。
    private val directorRetryTimeoutMs = 240_000L

    private fun lockKey(userId: String, roomId: String): String {
        // 容量保护：超出上限时清空旧条目（正常使用不会达到此值，仅作兜底）
        if (mainFlowLocks.size > maxLockEntries) {
            AppLogger.w(TAG, "mainFlowLocks 超出容量上限 ($maxLockEntries)，执行清理")
            mainFlowLocks.clear()
        }
        if (backgroundLocks.size > maxLockEntries) {
            AppLogger.w(TAG, "backgroundLocks 超出容量上限 ($maxLockEntries)，执行清理")
            backgroundLocks.clear()
        }
        if (backgroundJobFutures.size > maxLockEntries) {
            AppLogger.w(TAG, "backgroundJobFutures 超出容量上限 ($maxLockEntries)，执行清理")
            backgroundJobFutures.clear()
        }
        if (memorySummaryLocks.size > maxLockEntries) {
            AppLogger.w(TAG, "memorySummaryLocks 超出容量上限 ($maxLockEntries)，执行清理")
            memorySummaryLocks.clear()
        }
        if (directorBStatus.size > maxLockEntries) {
            AppLogger.w(TAG, "directorBStatus 超出容量上限 ($maxLockEntries)，执行清理")
            directorBStatus.clear()
        }
        if (directorGateArmed.size > maxLockEntries) {
            AppLogger.w(TAG, "directorGateArmed 超出容量上限 ($maxLockEntries)，执行清理")
            directorGateArmed.clear()
        }
        if (stopReusePendingKeys.size > maxLockEntries) {
            AppLogger.w(TAG, "stopReusePendingKeys 超出容量上限 ($maxLockEntries)，执行清理")
            stopReusePendingKeys.clear()
        }
        return "$userId:$roomId"
    }

    /** 取消所有后台任务并清理锁，建议在登出/切场景时调用 */
    fun close() {
        serviceScope.cancel()
        mainFlowLocks.clear()
        backgroundLocks.clear()
        backgroundJobFutures.clear()
        memorySummaryLocks.clear()
        directorBStatus.clear()
        directorGateArmed.clear()
        stopReusePendingKeys.clear()
    }

    // ==================== 数据类 ====================

    /**
     * RAG 检索结果：上下文文本 + 命中的对话 historyId 集合（供主动锚定检索去重，避免重复注入）
     */
    private data class RagResult(val context: String, val hitHistoryIds: Set<Int>)

    // ==================== 公开方法 ====================

    /**
     * 冒险模式入口（单轮流式生成，上下文已全量预加载无需工具查询）
     *
     * @param userMessage 用户输入 / 角色触发指令
     * @param userId 用户ID
     * @param roomId 房间ID
     * @param sceneId 场景ID
     * @param triggeredRoleId 触发发言的角色ID（null=旁白Mark模式, non-null=角色发言模式）
     * @param triggeredRoleName 触发发言的角色名称
     * @param triggeredRoleHeadImg 触发发言的角色头像
     * @param triggeredRoleDescription 触发发言的角色设定描述
     * @param isTriggerMessage 是否为构造触发消息（true=不在聊天界面显示此条用户消息，默认 false）
     * @param revisitAnchor 重回复用锚点（见 [RevisitDirectorAnchor]）：非空即「本轮是重回且可复用」，
     *        跳过 Phase 4r 的 A+B 重跑并让 Phase 6.5 后台链跳过 A/B；空白/为 null 一律回退现有重跑通路。
     * @return Flow<Map<String, Any?>> emit 回复文本块和元数据
     */
    fun adventureReplyStream(
        userMessage: String,
        userId: String,
        roomId: String,
        sceneId: String? = null,
        triggeredRoleId: String? = null,
        triggeredRoleName: String? = null,
        triggeredRoleHeadImg: String? = null,
        triggeredRoleDescription: String? = null,
        isTriggerMessage: Boolean = false,
        revisitAnchor: RevisitDirectorAnchor? = null
    ): Flow<Map<String, Any?>> = flow {
        // 自由冒险：独立轻编排入口（每轮 B-lite + 主叙事），不再走旧小说链
        if (SwitchUtils.freeAdventureModeEnabled) {
            emitAll(freeAdventureReplyStream(
                userMessage = userMessage,
                userId = userId,
                roomId = roomId,
                sceneId = sceneId,
                triggeredRoleId = triggeredRoleId,
                triggeredRoleName = triggeredRoleName,
                triggeredRoleHeadImg = triggeredRoleHeadImg,
                triggeredRoleDescription = triggeredRoleDescription,
                isTriggerMessage = isTriggerMessage
            ))
            return@flow
        }

        val effectiveSceneId = sceneId ?: ""
        val chatNo = snowflakeIdGenerator.nextIdString()

        AppLogger.d(TAG, "========== 冒险回复开始 ==========")
        AppLogger.d(TAG, "参数: userId=$userId, roomId=$roomId, sceneId=$effectiveSceneId, chatNo=$chatNo")
        AppLogger.d(TAG, "用户输入: ${userMessage.take(80)}${if (userMessage.length > 80) "..." else ""}")

        // 0. 串行化锁：确保同一用户/房间的并发调用按序执行，防止写冲突
        val mainMutex = mainFlowLocks.computeIfAbsent(lockKey(userId, roomId)) { Mutex() }
        mainMutex.withLock {
            // 协作停止标志必须在持有串行锁后重置：避免上一轮优雅停止尚未结束时，
            // 新消息并发执行本流顶部将其重置为 false，导致旧流停止判定失效
            stopRequested = false
            // 0.5 等待上一轮后台任务完成：确保 characterSnapshot / foreshadowing /
            //     plotPreviewState / chapterPreview / summaryContent 均已写入 DB，
            //     防止下一轮上下文加载时读到脏数据导致 turnContext 重复。
            // 有界等待：导演轮 LLM 可能运行数分钟，不能无限阻塞当前请求；
            // 超时后放行（撤回/重回 场景已由 ViewModel 侧 cancelBackgroundTasksNoWait 提前取消）。
            val key = lockKey(userId, roomId)
            // 0.5a 有界等待上一轮后台链完成：后台链会写 DB（6.5-merge），必须先 join 再加载上下文防读脏。
            val prevJob = backgroundJobFutures[key]
            if (prevJob?.isActive == true) {
                AppLogger.d(TAG, "[Phase 0.5] 等待上一轮后台任务完成 (超时 ${mainFlowBgJoinTimeoutMs}ms)...")
                withTimeoutOrNull(mainFlowBgJoinTimeoutMs) { prevJob.join() }
            }
            // 0.5b 硬门禁（2026-09-08 立门 / 2026-09-09 收紧）：主LLM必须拿到导演B真实内容才执行。
            // 门禁对每轮请求都评估（不再以 backgroundJobFutures 有条目为前提——旧版失败自清后
            // 下轮整体跳过，主LLM拿 DB 陈旧/合成预告裸跑）。无新鲜B（B无内容/链死亡/上一轮isError
            // 未启动链）→ 本轮先同步重跑A+B（Phase 4r），拿不到即终止；「下次重试放行」的旧妥协废除，
            // 改为 [directorGateArmed] 持久武装 + 用户驱动重试环（每次触发都有新尝试，无粘滞砖死）。
            // debug 旁路一次计算三处复用（0.5b 门禁 / Phase 6.5 后台链跳过 / Phase 6.7 不武装）
            val debugSkipAsync = isDebugSkipAsyncMessage(userMessage)
            // 导演链前置迁移（2026-09-10）：关模式（后台链不产B）门禁前置重跑态——武装轮一律
            // RETRY_A_B（在跑链 join 超时仍 BLOCK 防脏读双跑），每轮回复前同步跑A+B
            val directorPreTurnOnly = !SwitchUtils.directorAsyncAfterMainEnabled
            // 重回复用（2026-09-11）：重回时 ViewModel 已把被删 AI 记录的剧情指导传入（[RevisitDirectorAnchor]），
            // 非空即直接复用、跳过本轮 A+B。判定先于 armed——进程重启后 armed 丢失同样能复用。
            val reuseAnchorActive = shouldReuseRevisitAnchor(
                anchorPreview = revisitAnchor?.previewState,
                switchEnabled = SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled
            )
            val gate = resolveTurnGate(
                key = key,
                freeMode = false,
                debugSkipAsync = debugSkipAsync,
                directorPreTurnOnly = directorPreTurnOnly,
                reuseAnchorActive = reuseAnchorActive,
                visitAnchor = revisitAnchor,
                userId = userId,
                roomId = roomId,
                effectiveSceneId = effectiveSceneId,
                prevJobActive = prevJob?.isActive == true
            )
            val gateAction = gate.action
            var needDirectorRetry = gate.needRetry
            val stopReuseAnchorRecord = gate.stopReuseAnchorRecord
            gate.retryStatusMessage?.let { emit(mapOf("type" to "retry_status", "message" to it)) }
            if (gate.blocked) {
                emit(mapOf("type" to "error", "message" to DIRECTOR_B_TIMEOUT_HINT))
                return@flow
            }

            // ===== Phase 1-3: 加载所有上下文 =====
            val ctx = loadAdventureContext(
                userMessage = userMessage,
                userId = userId,
                roomId = roomId,
                effectiveSceneId = effectiveSceneId,
                chatNo = chatNo,
                triggeredRoleId = triggeredRoleId,
                triggeredRoleName = triggeredRoleName,
                triggeredRoleHeadImg = triggeredRoleHeadImg,
                isTriggerMessage = isTriggerMessage
            )

            // ===== Phase 4: 构建 system prompt + tools =====
            // 开场白已永久固定在 messages[2]（从场景初始化时复制到 history 的 openingLine），
            // 不再需要通过滑动窗口状态判定是否需要注入 system prompt。
            val sceneOpeningLine = ctx.sceneCard?.openingLine
            AppLogger.d(TAG, "[Phase 4] hasOpeningLine=${sceneOpeningLine != null}, openingLen=${sceneOpeningLine?.length ?: 0}")

            // 用户核心设定（优先 sceneCard 场景定制，回退 roomCard 房间全局）：Phase 3.5 前置提取
            // 与回合上下文注入共用；随回合上下文注入用户最新会话层「## 即时状态参考项」首位
            // （近因效应），不再进入静态 system prompt
            val userMainSettings = ctx.sceneCard?.userMainSettings?.takeIf { it.isNotBlank() }
                ?: ctx.roomCard.userMainSettings?.takeIf { it.isNotBlank() }

            // ===== Phase 3.5: 首轮前置提取 + 前置导演（2026-09-06 落地，2026-09-08 重构时序）=====
            // 首轮主 LLM 回复前，以「开场白=round 0 的 AI 回复」预跑导演 A+B，产出首轮剧情指导
            // （含 world_brief）——旁白正文的世界资料全靠它（世界核心设定/力量体系两节已从主 LLM
            // system prompt 整体移除，2026-09-11）。
            // 【时序 2026-09-08】A/B 不再盲跑：先前置提取主角实力/财富/金手指+开场白NPC（3.5a），
            // 落库并更新 playerCache（3.5b）后再跑 A/B（3.5c）——A 不知道主角境界/金手指无法锚定
            // 弧线实力坐标（弱肉强食/助力价值导向全失锚），不知道开场白角色则 scene_roster 选角
            // 无边界（B 的选角来自 A 的 roster，A 拿到即 B 拿到）。两条 async 串联：前置提取与
            // 主流程 Phase 4x~2.13 并行，A/B 在前置产物就绪后启动。
            // 产物去向：NPC→room_map_role_info（正式链 6.5c-3 幂等跳过）；实力/财富→playerCache
            // （Phase 4d 主 LLM 快照随取随新）+ 开场白记录 playerSnapshot（第 2 轮 Phase 2 的
            // 「最新非空快照」恢复真源，首轮回复中断也不丢）；金手指种子→golden_finger（room 级
            // 唯一闸幂等）。主线/资产不前置——待首轮正文由 6.5c 正式链提取（质量更高）。
            // 导演产物去向（2026-09-09 起）：B 产物落库开场白记录 plot_preview_state（3.5d）——
            // Phase 6.5 正式链 merge 后同样落开场白记录（关模式坐标约定：record k 的 preview = 第 k+1 轮的
            // 指导，首轮 N-1 即开场白 round 0，merge+富集版覆盖 3.5d 前置版；开模式仍落当轮 AI 记录）；
            // C/D 不前置（C 依赖上一轮报告/D 正式链以真实正文重跑）。
            // 复用闸（2026-09-09）：撤回/重回首条回复只重骰正文，世界地基（实力/金手指/NPC/导演B
            // 方向）不重骰——重跑 3.5 会以 LLM 非确定性产出新快照/新方向，与既有大纲/金手指错位。
            // 仅重置对话清掉开场白记录后才回到全量重跑。
            // 失败口径（2026-09-10 收紧）：3.5a 前置提取失败 → A/B 输入留空维持盲跑（A/B 本身仍执行）；
            // 但 A/B 自身失败或产出为空 → 本轮终止报错，不再「降级全量设定注入」裸跑主LLM
            // （与 Phase 0.5 硬门禁同一口径：拿不到剧情建议绝不执行主LLM，见 Phase 4 await 处）。
            // 例外：内容安全拦截（ContentFilteredException）同样终止——同一输入重发必再被拦，
            // 置 firstTurnFiltered 后落过滤文案（Phase 5 前终止）。debug 旁路维持旧降级放行。
            var firstTurnOpeningNpcRegistered = false
            // 首轮前置链（3.5a/3.5c/4x.1）命中内容安全拦截：跳过主 LLM 调用，直接落过滤文案
            var firstTurnFiltered = false
            // 前置链共用的非空开场白引用（null=无开场白，前置链整体不启用）：
            // 复用档位判定与 3.5a/c 调用分处两个 if 作用域，须先捕获非空局部值保住智能转换
            val checkedOpeningLine: String? = if (!sceneOpeningLine.isNullOrBlank()) sceneOpeningLine else null
            val openingReuseMode = if (ctx.isFirstTurn && checkedOpeningLine != null) {
                val stored = try {
                    roomDialogueHistoryRepository.getMinHistoryIdByRoomScene(roomId, effectiveSceneId, userId)
                        ?.let { roomDialogueHistoryRepository.getById(it) }
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 3.5] 开场白记录读取失败（按全新首轮处理）: ${e.message}")
                    null
                }
                resolveOpeningFoundationReuse(
                    hasStoredSnapshot = !stored?.playerSnapshot.isNullOrBlank(),
                    hasStoredPreview = !stored?.plotPreviewState.isNullOrBlank()
                )
            } else null
            if (openingReuseMode == OpeningFoundationReuse.FULL_REUSE) {
                AppLogger.d(TAG, "[Phase 3.5] 命中前置产物复用闸（快照+导演B均在库）：整段跳过，零 LLM 调用")
            }
            // 重回复用命中时前置链整体不启动：本轮指导已由被删记录供给，3.5a/b/c/d 纯属白跑 LLM。
            // （首轮重回时 isFirstTurn 会被判 true——recentHistory 剔除了开场白记录——档位可能是
            //  DIRECTOR_ONLY/FULL_RERUN，故不能只靠 FULL_REUSE 闸拦住。）
            val firstTurnDirectorDeferred = if (!reuseAnchorActive && checkedOpeningLine != null &&
                (openingReuseMode == OpeningFoundationReuse.DIRECTOR_ONLY ||
                    openingReuseMode == OpeningFoundationReuse.FULL_RERUN)
            ) {
                val firstTurnRoomPowerDesc = ctx.sceneCard?.roomPowerDesc?.takeIf { it.isNotBlank() }
                    ?: ctx.roomCard.roomPowerDesc?.takeIf { it.isNotBlank() }
                // 3.5a 前置提取（开场白→主角快照+NPC，与主流程 Phase 4x~2.13 并行）；
                // DIRECTOR_ONLY 跳过——快照已在库，重跑会以非确定性提取重骰实力/金手指
                val openingFoundationDeferred = if (openingReuseMode == OpeningFoundationReuse.FULL_RERUN) {
                    serviceScope.async {
                        try {
                            roomAdventureCallService.extractOpeningFoundation(
                                sceneDescription = ctx.sceneDescription,
                                openingLine = checkedOpeningLine,
                                userMessage = userMessage,
                                userMainSettings = userMainSettings,
                                roomPowerDesc = firstTurnRoomPowerDesc,
                                userId = userId
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: ContentFilteredException) {
                            // 内容安全拦截不降级盲跑：向上传播终止本轮（Phase 4 await 处接管）
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 3.5a] 首轮前置提取失败（A/B 降级盲跑）: ${e.message}")
                            null
                        }
                    }
                } else null
                // 3.5b/c 前置产物落库 → A/B 预跑（串行依赖前置产物）
                serviceScope.async {
                    val foundation = if (openingFoundationDeferred != null) {
                        try {
                            openingFoundationDeferred.await()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: ContentFilteredException) {
                            // 内容安全拦截不降级：A/B 不再盲跑，向上传播终止本轮
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 3.5b] 前置提取 await 失败（A/B 降级盲跑）: ${e.message}")
                            null
                        }
                    } else null
                    var npcRegistered = false
                    if (foundation != null) {
                        npcRegistered = try {
                            applyFirstTurnOpeningFoundation(
                                foundation = foundation,
                                roomId = roomId,
                                sceneId = effectiveSceneId,
                                userId = userId,
                                playerCache = ctx.playerCache,
                                userInfo = ctx.userInfo,
                                openingLine = checkedOpeningLine,
                                roomPowerDesc = firstTurnRoomPowerDesc
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 3.5b] 前置产物落库失败（A/B 降级盲跑）: ${e.message}")
                            false
                        }
                        // await（Phase 4）建立 happens-before，主流程 Phase 6.5 正式链读此标志安全
                        firstTurnOpeningNpcRegistered = npcRegistered
                    }
                    // A/B 输入：前置成功或快照已在库（DIRECTOR_ONLY 复用，NPC/playerCache 已由
                    // 注册链/Phase 2 加载链恢复）都有值；否则留空走既有降级文案（现状盲跑行为）。
                    // includeWithoutMemory=true：注册只写 room_map_role_info 不写交互记忆，
                    // 不绕过交互门控则首轮 A/B 的 scene_roster 选角边界/激活名单恒为空（2026-09-12）
                    val firstTurnNpcSummary = if (npcRegistered || openingReuseMode == OpeningFoundationReuse.DIRECTOR_ONLY) {
                        try {
                            roomAdventureService.buildSceneNpcSummary(
                                roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                            )
                        } catch (e: CancellationException) { throw e
                        } catch (_: Exception) { "" }
                    } else ""
                    val firstTurnUserState = if ((foundation != null || openingReuseMode == OpeningFoundationReuse.DIRECTOR_ONLY) &&
                        (!ctx.playerCache.powerDescription.isNullOrBlank() ||
                            !ctx.playerCache.wealthDescription.isNullOrBlank())
                    ) ctx.playerCache.toSnapshot() else ""
                    val directorOutcome = try {
                        roomAdventureCallService.extractFirstTurnDirector(
                            userMessage = userMessage,
                            openingLine = checkedOpeningLine,
                            sceneDescription = ctx.sceneDescription,
                            roomPowerDesc = firstTurnRoomPowerDesc,
                            tagList = ctx.sceneCard?.tagList,
                            specialContentSupplement = ctx.sceneCard?.specialContentSupplement,
                            userMainSettings = userMainSettings,
                            sceneNpcSummary = firstTurnNpcSummary,
                            userStateSummary = firstTurnUserState,
                            userId = userId
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ContentFilteredException) {
                        // 内容安全拦截不降级：向上传播终止本轮（Phase 4 await 处接管）
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 3.5c] 首轮前置导演失败（无产出→Phase 4 终止本轮）: ${e.message}")
                        null
                    }
                    // 3.5d 前置导演B产物落库（开场白记录 plot_preview_state，injected 版=merge+剥伏笔）：
                    // 撤回/重回首条回复时由复用闸回放，方向不重骰；落库失败不影响首轮回复（仅少一次复用机会）
                    directorOutcome?.injectedPreviewState
                        ?.takeIf { it.isNotBlank() }
                        ?.let { persistFirstTurnPreviewState(roomId, effectiveSceneId, userId, it) }
                    directorOutcome
                }
            } else null
            val composedUserDescription = try {
                val sceneRoleDesc = roomCardSceneRepository.getByUserAndRoom(ctx.userId, ctx.roomId)?.roleDesc
                if (!sceneRoleDesc.isNullOrBlank()) "${ctx.userInfo.userName} | $sceneRoleDesc"
                else ctx.userInfo.userName
            } catch (_: Exception) { ctx.userInfo.userName }

            // 注意：buildAdventureSystemPrompt 调用已延迟到 Phase 2.13 之后、Phase 4d 之前——
            // 9 类回合级动态上下文（角色即时状态/行动计划/伏笔/细纲/预告等）在 Phase 4x~2.13 加载完毕，
            // 需在就绪后注入 system prompt（旁白模式）。

            // ===== Phase 4x: 读取场景级累积状态（从最新存活对话记录，撤回即回滚） =====
            // 锚定 AI 记录（system_dialogue 非空）：场景级累积状态只落 AI 记录，孤儿用户记录
            // （systemDialogue=null、状态列恒 null）须显式排除，防其排在最新 AI 记录后干扰取数
            val latestStateRecord = ctx.recentHistory.findLast { record ->
                !record.systemDialogue.isNullOrBlank() &&
                        (record.characterSnapshot != null || record.foreshadowing != null
                                || record.plotPreviewState != null)
            }
            val sceneForeshadowing = latestStateRecord?.foreshadowing
            var sceneCharacterSnapshot = latestStateRecord?.characterSnapshot?.takeIf { it.isNotBlank() } ?: ""
            AppLogger.d(TAG, "[Phase 4x] foreshadowing=${sceneForeshadowing != null}, characterSnapshot=${sceneCharacterSnapshot.isNotBlank()}")

            // ===== Phase 4x.1: 首轮开场白初始快照提取 =====
            // 开场白是 round 0 的叙事：主 LLM 回复前先用它从空基线建立一次初始快照，
            // (1) 注入首轮 turnContext 供主 LLM 参考（首轮原本无快照区，一致性缺失，牛仔裤→裙摆类漂移由此而生）；
            // (2) 作为首轮 6.5a+e 调用B 的基线（经 initialSnapshot 传入 launchBackgroundTasks），
            //     增量规则"本轮未提及维度→逐字复制基线"让开场白里的状态（如穿着）存活进首轮快照并落库。
            var firstTurnInitialSnapshot = ""
            val openingLine = sceneOpeningLine?.takeIf { it.isNotBlank() }
            if (ctx.isFirstTurn && openingLine != null && sceneCharacterSnapshot.isBlank()) {
                // 重置后首轮复用开场白基线：开场白不变 → 初始快照确定性相同，
                // 直接复用 sceneCard 缓存的基线，跳过重复 LLM 提取（与「重置复制、不走 LLM」同理念）。
                // 该缓存仅在真实首轮（首次进入场景）时写入，resetRoom 不清它。
                val cachedBaseline = ctx.sceneCard?.characterSnapshot?.takeIf { it.isNotBlank() }
                if (cachedBaseline != null) {
                    firstTurnInitialSnapshot = cachedBaseline
                    sceneCharacterSnapshot = cachedBaseline
                    AppLogger.d(TAG, "[Phase 4x.1] 复用 sceneCard 开场白基线快照: len=${cachedBaseline.length}（跳过 LLM 提取）")
                } else {
                    try {
                        firstTurnInitialSnapshot = roomAdventureCallService.extractInitialCharacterSnapshot(
                            openingLine = openingLine,
                            userMessage = userMessage,
                            userName = ctx.userInfo.userName,
                            userId = ctx.userId
                        )
                        AppLogger.d(TAG, "[Phase 4x.1] 开场白初始快照: len=${firstTurnInitialSnapshot.length}")
                        if (firstTurnInitialSnapshot.isNotBlank()) {
                            sceneCharacterSnapshot = firstTurnInitialSnapshot
                            // 持久化开场白基线到 sceneCard，供重置后首轮复用（resetRoom 保留该字段）
                            try {
                                roomCardSceneRepository.saveScene(
                                    sceneId = ctx.effectiveSceneId,
                                    userId = ctx.userId,
                                    roomId = ctx.roomId,
                                    characterSnapshot = firstTurnInitialSnapshot
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 4x.1] 开场白基线快照落库失败（下次重置将重新提取）: ${e.message}")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ContentFilteredException) {
                        // 内容安全拦截：置标志，Phase 5 前终止本轮（开场白输入重发必再被拦）
                        AppLogger.w(TAG, "[Phase 4x.1] 开场白初始快照提取被内容安全拦截，本轮跳过主LLM")
                        firstTurnFiltered = true
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 4x.1] 开场白初始快照提取失败（降级为无初始快照）: ${e.message}")
                    }
                }
            }

            // Phase 4x.2: 主角行动计划（独立读取，不并入 latestStateRecord 过滤器——
            // 避免"仅有计划的记录"遮蔽仍携带快照/伏笔的旧记录；镜像 Phase 2.9 的最新非空读法）
            val scenePlayerPlan = try {
                roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                    roomId = roomId, userId = userId,
                    orderByAsc = false, onlySuccess = true,
                    sceneId = effectiveSceneId, limit = 5
                ).firstOrNull { it.playerPlan?.isNotBlank() == true }?.playerPlan
            } catch (e: CancellationException) { throw e
            } catch (_: Exception) { null }
            AppLogger.d(TAG, "[Phase 4x.2] 主角行动计划: ${scenePlayerPlan?.isNotBlank() == true}")

            // ===== Phase 4x.5: 从新表读取结构化伏笔 =====
            val activeForeshadowings = if (foreshadowingRepo != null) {
                try {
                    foreshadowingRepo.getActiveForeshadowings(roomId, effectiveSceneId)
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 4x.5] 结构化伏笔读取失败: ${e.message}")
                    emptyList()
                }
            } else {
                emptyList()
            }
            AppLogger.d(TAG, "[Phase 4x.5] 结构化伏笔: ${activeForeshadowings.size}条活跃")

            // ===== Phase 4x.5a: 自动 FADE 过期伏笔 =====
            // currentRound 提升到外层：供 Phase 6.5 导演侧伏笔排期渲染复用
            val currentRound = ctx.recentHistory.maxOfOrNull { it.roomHistoryId.toLong() } ?: 0L
            val stillActiveForeshadowings = if (foreshadowingRepo != null && activeForeshadowings.isNotEmpty()) {
                activeForeshadowings.filter { fs ->
                    val maxWindow = ForeshadowingPressure.typeWindowMax(fs.foreshadowType)
                    if (maxWindow != null && (currentRound - fs.plantedRound) > maxWindow) {
                        try {
                            val age = currentRound - fs.plantedRound
                            val summary = "超过${ForeshadowingPressure.typeWindowLabel(fs.foreshadowType)}回收窗口上限（${age}轮）未回收，自然淡化"
                            foreshadowingRepo.updateStatus(fs.foreshadowId, "FADED", currentRound, "FADE", summary)
                            AppLogger.d(TAG, "[Phase 4x.5a] 伏笔自动FADE: ${fs.content.take(20)}... (${age}轮 > ${maxWindow}轮上限)")
                            false  // 从活跃列表移除
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 4x.5a] FADE失败 ${fs.foreshadowId}: ${e.message}")
                            true  // FADE 失败则保留在活跃列表，下轮重试
                        }
                    } else true
                }
            } else activeForeshadowings

            // ===== Phase 4x.6: 用户追问检测（自动递增 attention_count） =====
            if (foreshadowingRepo != null && stillActiveForeshadowings.isNotEmpty() && userMessage.isNotBlank()) {
                try {
                    for (fs in stillActiveForeshadowings) {
                        val entities = fs.relatedEntities?.split(",")?.map { it.trim() } ?: continue
                        if (entities.any { entity -> entity.isNotBlank() && userMessage.contains(entity) }) {
                            foreshadowingRepo.incrementAttention(fs.foreshadowId)
                            AppLogger.d(TAG, "[Phase 4x.6] 伏笔追问检测: ${fs.content.take(20)}... attentionCount++")
                        }
                    }
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 4x.6] 追问检测失败: ${e.message}")
                }
            }

            // ===== Phase 2.9: 加载最新章节细纲预告 + 细纲节点意图 =====
            // 两字段从「最新非空 chapterPreview 的同一记录」读取，避免 mid-deploy 过渡期混代：
            // 最新细纲记录无意图（legacy）→ previousNodeIntents=null → A2 回退旧全文承接；
            // 若取更早记录的意图会与最新细纲错配，错误地把旧意图传给下一轮。
            AppLogger.d(TAG, "[Phase 2.9] 加载最新章节细纲预告...")
            val latestPreviewRecord: RoomDialogueHistoryEntity? = try {
                roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                    roomId = roomId, userId = userId,
                    orderByAsc = false, onlySuccess = true,
                    sceneId = effectiveSceneId, limit = 5
                ).firstOrNull { it.chapterPreview?.isNotBlank() == true }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "加载章节预告失败: ${e.message}")
                null
            }
            val latestChapterPreview: String? = latestPreviewRecord?.chapterPreview
            val latestChapterPreviewIntents: List<String>? = latestPreviewRecord?.chapterPreviewIntents?.let { raw ->
                try {
                    val arr = JSONArray(raw)
                    buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }.filter { it.isNotBlank() }
                } catch (e: Exception) {
                    AppLogger.w(TAG, "解析章节意图失败: ${e.message}")
                    null
                }
            }
            AppLogger.d(TAG, "[Phase 2.9] 完成: hasChapterPreview=${latestChapterPreview != null}, len=${latestChapterPreview?.length ?: 0}, " +
                    "hasIntents=${latestChapterPreviewIntents != null}, intentsCnt=${latestChapterPreviewIntents?.size ?: 0}")

            // ===== Phase 2.10: 加载剧情预告状态 + 代码兜底：step变化时强制duration=1 =====
            // 后台 Call A 的 LLM 应在阶段切换时自行重置 duration，但偶有遗漏。
            // 此处代码层对比最近两轮 plotPreviewState 的 step 是否变化，变化时强制 duration=1，
            // 防止「高潮分期推进」因 duration 漂移而误报阶段轮数（如高潮收束后仍带着旧 duration 进入休整期）。
            // 剧情预告与 room_history_id 绑定（room_dialogue_history.plot_preview_state 列），逐条独立存储。
            // 坐标约定（2026-09-11 前置B产物迁移后统一）：record k 的 plot_preview_state = 第 k+1 轮的指导
            // （开模式后台链产的是下一轮指导落当轮记录，天然满足；关模式前置B产物落其执行轮的前一条记录）。
            // 指导真源 = 最近一条「带非空预告」的成功 AI 记录（不再限定最新一条）：关模式下当轮记录按约定
            // 无预告，若只认最新一条会整轮丢失递推基准。旧「绝不回退」口径作废——回退读到的是上一轮
            // 已消费的指导，仅作递推基准/兜底注入，不会重复充当「本轮预告」（关模式每轮前置重跑，
            // 主LLM恒拿新鲜前置产物；开模式 PASS_FRESH_B 门禁保证落库指导即下一轮指导）。
            val recordsWithPreview = ctx.recentHistory.filter { !it.plotPreviewState.isNullOrBlank() }
            val latestAiRecord = ctx.recentHistory.lastOrNull { !it.systemDialogue.isNullOrBlank() }
            val latestGuidanceRecord = ctx.recentHistory.lastOrNull {
                !it.systemDialogue.isNullOrBlank() && !it.plotPreviewState.isNullOrBlank()
            }
            val latestPlotPreviewRaw = latestGuidanceRecord?.plotPreviewState?.takeIf { it.isNotBlank() }
            // 导演侧兜底（仅喂给 A2 导演，不注入主请求）：剧情预告缺失时，
            // 用最新成功 AI 记录的 summary_content 替代（再兜底 system_dialogue 原文、截断），
            // 保证导演规划下一轮细纲/预告时仍有上一轮叙事连续性上下文可依。
            val directorPreviousPreviewFallback: String? = latestAiRecord?.let { rec ->
                rec.summaryContent?.takeIf { it.isNotBlank() }
                    ?: rec.systemDialogue?.takeIf { it.isNotBlank() }?.take(800)
            }
            val latestPlotPreviewState: String? = if (latestPlotPreviewRaw != null) {
                val prevStep = recordsWithPreview.dropLast(1).lastOrNull()?.plotPreviewState?.let {
                    try { JSONObject(it).optInt("step", 0) } catch (_: Exception) { 0 }
                } ?: 0
                val curStep = try { JSONObject(latestPlotPreviewRaw).optInt("step", 0) } catch (_: Exception) { 0 }
                if (prevStep != 0 && curStep != prevStep) {
                    try {
                        val fixed = JSONObject(latestPlotPreviewRaw)
                        val oldDuration = fixed.optInt("duration", 1)
                        fixed.put("duration", 1)
                        AppLogger.d(TAG, "[Phase 2.10] 🔄 剧情阶段切换 step $prevStep→$curStep，duration $oldDuration→1（代码兜底）")
                        fixed.toString()
                    } catch (_: Exception) { latestPlotPreviewRaw }
                } else {
                    latestPlotPreviewRaw
                }
            } else null
            AppLogger.d(TAG, "[Phase 2.10] 完成: hasPlotPreviewState=${latestPlotPreviewState != null}, len=${latestPlotPreviewState?.length ?: 0}")

            // ===== Phase 2.11: 条件型任务激活检查 =====
            // 扫描 DORMANT 任务，检查 triggerCondition 是否满足，满足则 DORMANT→ACTIVE。
            // 同时检查 parentTaskId 链：父任务已完成 → 子任务 DORMANT→ACTIVE。
            val allSceneTasks = try {
                roomAdventureService.getTasksByRoomAndScene(roomId, effectiveSceneId)
            } catch (e: CancellationException) { throw e
            } catch (_: Exception) { emptyList() }
            val activatedTasks = evaluateAndActivateTasks(
                roomId = roomId,
                sceneId = effectiveSceneId,
                playerCache = ctx.playerCache,
                allTasks = allSceneTasks
            )
            val activatedTaskIds = activatedTasks.map { it.taskId }.toSet()
            if (activatedTasks.isNotEmpty()) {
                AppLogger.d(TAG, "[Phase 2.11] 激活了 ${activatedTasks.size} 个条件型任务: ${activatedTasks.map { it.taskName }}")
            } else {
                AppLogger.d(TAG, "[Phase 2.11] 无新激活任务 (dormantCount=${allSceneTasks.count { it.taskStatus == "DORMANT" }})")
            }

            // ===== Phase 2.12: 高潮优先级状态恢复 =====
            // 从最近一轮 plotPreviewState 的 climaxMeta 中恢复 ClimaxState 计数器
            // climaxMeta 由代码层在每轮高潮状态更新时注入（不再依赖 LLM 分类）
            val lastPreviewWithClimaxMeta = recordsWithPreview.lastOrNull { r ->
                try { JSONObject(r.plotPreviewState ?: "{}").has("climaxMeta") } catch (_: Exception) { false }
            }
            if (lastPreviewWithClimaxMeta != null) {
                try {
                    val meta = JSONObject(lastPreviewWithClimaxMeta.plotPreviewState ?: "{}").optJSONObject("climaxMeta")
                    if (meta != null) {
                        ctx.playerCache.climaxState.apply {
                            consecutiveBClimaxCount = meta.optInt("consecutiveBCount", 0)
                            totalRoundsSinceLastS = meta.optInt("totalRoundsSinceLastS", 0)
                        }
                    }
                } catch (_: Exception) { /* ignore parse error, keep defaults */ }
            }
            val lastClimaxTier = try {
                lastPreviewWithClimaxMeta?.let {
                    JSONObject(it.plotPreviewState ?: "{}").optString("climaxTier", "")
                }
            } catch (_: Exception) { null }
            // climaxTier 由代码层 classifySatisfyingType 确定；AgentPromptBuilder 据此生成导演指令
            AppLogger.d(TAG, "[Phase 2.12] 高潮追踪状态: consecutiveB=${ctx.playerCache.climaxState.consecutiveBClimaxCount}, " +
                    "roundsSinceS=${ctx.playerCache.climaxState.totalRoundsSinceLastS}, " +
                    "lastTier=${lastClimaxTier ?: "无"}")

            // ===== Phase 2.13: 身份意识检测 =====
            val coverIdentityText: String? = detectCoverIdentity(
                userDescription = ctx.userInfo.userBasicInfo,
                specialContent = ctx.sceneSpecialSupplement,
                playerIdentity = ctx.playerCache.identity
            )
            if (coverIdentityText != null) {
                AppLogger.d(TAG, "[Phase 2.13] 身份意识检测: 检测到双重身份，注入意识提醒")
            } else {
                AppLogger.d(TAG, "[Phase 2.13] 身份意识检测: 未检测到双重身份")
            }

            // 导演侧伏笔回收排期输入：正文看不到压力，仅供导演在细纲/预告中规划回收节点/阶段。
            // 2026-09-09 上移到 Phase 4r 之前统一构建：失败重跑链（Phase 4r）与 Phase 6.5 正式链共用。
            val directorForeshadowingSection = if (stillActiveForeshadowings.isNotEmpty()) {
                try {
                    AgentPromptBuilder.buildForeshadowingSchedulingSection(stillActiveForeshadowings, currentRound)
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { "" }
            } else ""

            // ===== Phase 4q: 未武装轮 DB 锚点兜底（2026-09-10 强制锚定剧情建议）=====
            // 门禁未武装（进程重启 armed 丢失/上一轮 debug 轮）且最新成功 AI 记录无 plot_preview_state
            // 时，主LLM同样不得裸跑——置重跑标记交 Phase 4r 同一执行体（A+B 失败即报错终止）。
            // 实测漏洞：服务端未配异步模型（503）+ 进程重启 armed 丢失 → PASS_UNARMED 放行裸跑。
            // 关模式（preTurnOnly）下 DB 锚点必是陈旧态，未武装轮一律重跑，锚点有无不再豁免。
            if (shouldRetryUnarmedMissingAnchor(
                    gateAction = gateAction,
                    isFirstTurn = ctx.isFirstTurn,
                    storedPreviewPresent = !latestPlotPreviewState.isNullOrBlank(),
                    preTurnOnly = directorPreTurnOnly
                )
            ) {
                needDirectorRetry = true
                // 日志按真实触发原因分流（2026-09-11 实测误报教训）：关模式=未武装轮一律重跑
                // （锚点在不在都跑，旧文案「无剧情建议锚点」在有锚时是误报，会误导排查方向）；
                // 开模式=锚点缺失兜底。附带打印锚点有无，便于核对查询是否正常。
                val reason = if (directorPreTurnOnly) "关模式未武装轮一律前置重跑" else "最新记录无剧情建议锚点"
                AppLogger.w(TAG, "[Phase 4q] 门禁未武装（$reason），本轮同步重跑导演A+B " +
                        "(hasStoredPreview=${!latestPlotPreviewState.isNullOrBlank()})")
                emit(mapOf("type" to "retry_status", "message" to if (directorPreTurnOnly) "正在规划剧情..." else "剧情指导缺失，正在重新规划剧情..."))
            }

            // ===== Phase 4r: 无新鲜导演B时同步重跑 A→B（2026-09-09 硬门禁收紧）=====
            // Phase 0.5 判定 RETRY_A_B（B 无内容/链死亡/上一轮isError未启动链）时在此补跑剧情指导，
            // 产物仅内存注入本轮（retry 优先级最高，压制 B 失败场景下 latestPlotPreviewState 的
            // A锚点合成兜底态）；失败则终止本轮——拿不到剧情建议绝不执行主LLM（用户驱动重试环）。
            var retryPreviewState: String? = null
            // 导演链前置迁移（2026-09-10）：关模式每轮捕获完整三元组——rawPreview+outline 供
            // Phase 6.5 后台链跳过A/B时复用（merge落库/C意图对账），开模式仅作恢复路径产物
            var retryDirectorOutcome: RoomAdventureCallService.PreTurnDirectorOutcome? = null
            // 重回复用/终止复用：锚点走与 Phase 4r 完全相同的注入槽（[retryPreviewState] 优先级最高），
            // strip 口径也一致（关模式下主LLM恒拿 strip 版）——保证重回/终止重发轮拿到与首次执行逐字相同的指导。
            // 与重跑互斥：PASS_REUSE_ANCHOR / PASS_REUSE_STOP 分支不置 needDirectorRetry。
            // 锚点来源分流：重回=VM 传入的被删记录；终止=Phase 0.5 查得的 DB 最新 AI 记录（未消费指导）。
            val reusedAnchorPreview = when (gateAction) {
                DirectorGateAction.PASS_REUSE_ANCHOR -> revisitAnchor?.previewState?.takeIf { it.isNotBlank() }
                DirectorGateAction.PASS_REUSE_STOP ->
                    stopReuseAnchorRecord?.plotPreviewState?.takeIf { it.isNotBlank() }
                else -> null
            }
            if (reusedAnchorPreview != null) {
                retryPreviewState = RoomAdventureCallService.stripForeshadowingDirectives(reusedAnchorPreview)
                AppLogger.d(TAG, "[Phase 4] 复用锚点已注入本轮 (action=$gateAction, len=${retryPreviewState?.length ?: 0})")
            }
            if (needDirectorRetry && !ctx.isFirstTurn && firstTurnDirectorDeferred == null) {
                retryDirectorOutcome = try {
                    runDirectorRetry(
                        userMessage = userMessage,
                        userId = userId,
                        roomId = roomId,
                        ctx = ctx,
                        userMainSettings = userMainSettings,
                        previousChapterPreview = latestChapterPreview,
                        previousPlotPreviewState = latestPlotPreviewState,
                        previousPreviewFallback = directorPreviousPreviewFallback,
                        previousNodeIntents = latestChapterPreviewIntents,
                        foreshadowingSection = directorForeshadowingSection
                    )
                } catch (e: ContentFilteredException) {
                    // 内容安全拦截不降级：置标志走 Phase 5 前终止机制（同一输入重发必再被拦）
                    AppLogger.w(TAG, "[Phase 4r] 重跑导演链被内容安全拦截，本轮跳过主LLM执行")
                    firstTurnFiltered = true
                    null
                }
                retryPreviewState = retryDirectorOutcome?.injectedPreviewState
                if (retryPreviewState == null && !firstTurnFiltered) {
                    // 重跑失败：终止本轮（armed 未消费 → 用户再次触发即再重跑；旁白触发语防孤儿）
                    markContinueTriggerFailedIfStopped(ctx.createdUserMsg, userMessage)
                    emit(mapOf("type" to "error", "message" to DIRECTOR_B_TIMEOUT_HINT))
                    return@flow
                }
                // 前置B产物「拿到即落库」N-1 记录（2026-09-11 坐标约定，时机对齐 3.5d 两段式）：
                // raw 原文先行落库——本轮失败/停止时指导不丢，下一轮递推基准不滞后一代；
                // 本轮回复完成后 Phase 6.5-merge 再以 merge+富集版覆盖同一条记录（终态与旧实现一致）。
                // 落 raw 版不落 injected 版：落库值是下一轮 buildDirectorForeshadowingDirective 的授权源
                // （伏笔下发不能断链）；重回复用锚点的注入侧自带 strip（Phase 4 处），不受影响。
                // 仅关模式（directorPreTurnOnly）：开模式 4r 属异常恢复路径，产物仍由后台链落库（现状）。
                if (directorPreTurnOnly && retryDirectorOutcome != null &&
                    retryDirectorOutcome.rawPreview.isNotBlank()
                ) {
                    latestAiRecord?.roomHistoryId?.let { targetId ->
                        try {
                            roomDialogueHistoryRepository.getById(targetId)?.let { targetRecord ->
                                roomDialogueHistoryRepository.update(
                                    targetRecord.copy(plotPreviewState = retryDirectorOutcome.rawPreview)
                                )
                                AppLogger.d(TAG, "[Phase 4r] 前置B产物拿到即落库N-1: " +
                                        "targetId=$targetId, len=${retryDirectorOutcome.rawPreview.length}")
                            }
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 4r] 前置B产物拿到即落库失败（不阻塞本轮）: ${e.message}")
                        }
                    }
                }
            }

            // 剧情指导分流：本轮剧情指导一律从 system prompt 迁至用户最新会话层
            // （[RoomAdventureCallService.buildMessagesArray] 篇幅指令正下方，享受近因效应），
            // system prompt 传 includePlotPreview=false 跳过同节。导演链前置迁移后每轮发言都先跑 A/B
            // （或复用未消费锚点），指导本就含最新用户输入，system/user 两层等价，用户层近因更优（2026-09-12）。
            // 例外一：debug 轮保留 system 注入——用户层指导注入点在 buildMessagesArray 的
            // if (!debugFlag) 块内，debug 轮用户层不渲染指导，system 再跳过则指导完全丢失（排查观测失真）。
            // 例外二：角色发言模式不注入指导（meta 层信息与角色第四面墙 P0 冲突，见 Phase 5）。
            // 触发语本体（补全具体章节名后的「续写下一章《章节名》」）作为用户指令注入报文——原实现整段剔除，
            // 旁白轮报文里既无用户回合、章节名也无从下达。
            // 指导真源（effectivePlotPreviewState）在下方 system prompt 构建处解析：retry 优先级最高
            // （Phase 4r 刚生成 / 重回复用锚点，压制 B 失败场景下 latestPlotPreviewState 的 A 锚点合成兜底态）
            val isNarrationTrigger = isContinueNextChapterCommand(userMessage)

            // ===== Phase 4（延迟构建，动态状态就绪后）: system prompt + tools =====
            // 9 类回合级动态上下文（主角剧情设定/人设、特殊指导、行动计划、故事进展记忆、
            // 角色即时状态、活跃伏笔、剧情细纲、本轮剧情预告）在此刻已加载完毕，一并注入 system prompt（旁白模式）。
            // 角色发言模式不注入这些节（其动态上下文仍经 buildTurnContext 走用户消息层）。
            // 首轮前置导演产物在此 await（Phase 3.5 三段串联：3.5a 前置提取与开场白快照提取/
            // Phase 2.9~2.13 并行 → 3.5b 产物落库 → 3.5c A/B；await 等待完整链条）：
            // 首轮无历史预告（latestPlotPreviewState=null），以前置产物作为本轮剧情指导注入
            // （world_brief 是旁白正文世界资料的唯一来源；失败/为空由下方硬锚定终止本轮，不降级裸跑）。
            // 首轮前置导演 await（导演链前置迁移后捕获完整三元组：injected 注入本轮，
            // rawPreview+outline 供 Phase 6.5 后台链跳过A/B时复用——FULL_REUSE 无前置链则传 null 回落）
            val firstTurnDirectorOutcome = firstTurnDirectorDeferred?.let { deferred ->
                try {
                    deferred.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ContentFilteredException) {
                    // 内容安全拦截：置标志，Phase 5 前终止本轮，不执行主 LLM（同一输入重发必再被拦）
                    AppLogger.w(TAG, "[Phase 4] 首轮前置导演链被内容安全拦截，本轮跳过主LLM执行")
                    firstTurnFiltered = true
                    null
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 4] 首轮前置导演 await 异常（无产出→下方终止本轮）: ${e.message}")
                    null
                }
            }
            val firstTurnPreviewState = firstTurnDirectorOutcome
                ?.injectedPreviewState
                ?.takeIf { it.isNotBlank() }
            // 首轮场景NPC兜底重建（2026-09-12）：Phase 2.8 取数早于 3.5b 注册（时序）+ 交互记忆门控
            // （room_map_role_memory 首轮必空）→ 首轮 ctx.sceneNpcSummary 恒为空串，主LLM不认识
            // 开场白NPC。此处前置链已 await（3.5b 注册完成），对空摘要按无记忆口径重建，经
            // sceneNpcSummaryOverride 注入本轮 system prompt。FULL_REUSE 复用轮（撤回重发首轮）
            // 同样命中——NPC在库而交互记忆已随撤回级联删除；非首轮或有值时不触发，零影响。
            var sceneNpcSummaryOverride: String? = null
            if (ctx.isFirstTurn && ctx.sceneNpcSummary.isBlank()) {
                try {
                    roomAdventureService.flushRoleInfoUpdates()
                    val rebuilt = roomAdventureService.buildSceneNpcSummary(
                        roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                    )
                    if (rebuilt.isNotBlank()) {
                        sceneNpcSummaryOverride = rebuilt
                        AppLogger.d(TAG, "[Phase 4] 首轮场景NPC兜底重建: len=${rebuilt.length}")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 4] 首轮场景NPC兜底重建失败: ${e.message}")
                }
            }
            // 首轮硬锚定（2026-09-10 用户裁决，废除「降级全量设定注入」裸跑）：前置链已启动但
            // B 产物缺失（A/B 调用失败如服务端未配异步模型 503 / 产出为空）→ 终止本轮报错，
            // 与 Phase 0.5 硬门禁同一口径「拿不到剧情建议绝不执行主LLM」。armed 不在此处置位
            // （首轮无先前轮次，早退后下次触发仍走首轮前置链重跑，天然用户驱动重试环）。
            if (shouldAbortOnFirstTurnDirectorMiss(
                    directorChainStarted = firstTurnDirectorDeferred != null,
                    previewPresent = !firstTurnPreviewState.isNullOrBlank(),
                    contentFiltered = firstTurnFiltered,
                    debugBypass = debugSkipAsync
                )
            ) {
                AppLogger.w(TAG, "[Phase 4] 首轮前置导演无产出，终止本轮不执行主LLM（用户重试即重跑A+B）")
                markContinueTriggerFailedIfStopped(ctx.createdUserMsg, userMessage)
                emit(mapOf("type" to "error", "message" to DIRECTOR_B_TIMEOUT_HINT))
                return@flow
            }
            // 本轮指导真源（system prompt 与 Phase 5 用户层共用同一表达式，避免两处口径漂移）
            val effectivePlotPreviewState = retryPreviewState ?: latestPlotPreviewState ?: firstTurnPreviewState
            val (finalSystemPrompt, tools) = buildAdventureSystemPrompt(
                ctx = ctx,
                triggeredRoleDescription = triggeredRoleDescription,
                ctrlByScene = ctx.userInfo.ctrlByScene,
                sceneOpeningLine = sceneOpeningLine,
                composedUserDescription = composedUserDescription,
                userMainSettings = userMainSettings,
                sceneCharacterSnapshot = sceneCharacterSnapshot,
                sceneForeshadowing = sceneForeshadowing,
                activeForeshadowings = stillActiveForeshadowings.ifEmpty { null },
                currentRound = currentRound,
                scenePlayerPlan = scenePlayerPlan,
                latestChapterPreview = latestChapterPreview,
                // retry 优先（见 Phase 4 处 effectivePlotPreviewState 说明）；仅内存注入不落库，
                // 本轮 Phase 6.5 正式链会基于本轮真实正文写权威 B（对齐首轮 3.5c 当轮消费先例）
                latestPlotPreviewState = effectivePlotPreviewState,
                sceneNpcSummaryOverride = sceneNpcSummaryOverride,
                // 正常轮/旁白轮：指导改走用户最新会话层（见 Phase 5 plotPreviewUserSection），
                // system prompt 跳过同节避免双份注入。仅 debug 轮保留 system 注入——用户层指导
                // 注入点在 buildMessagesArray 的 if (!debugFlag) 块内，debug 轮用户层不渲染指导，
                // system 再跳过则指导完全丢失（见 Phase 4 前分流注释）
                includePlotPreview = debugSkipAsync
            )

            // ===== Phase 4d: 构建玩家快照 =====
            val playerSnapshot = buildPlayerSnapshotFromCache(ctx.playerCache, userId, roomId, effectiveSceneId, activatedTaskIds)
            AppLogger.d(TAG, "[Phase 4d] 玩家快照长度=${playerSnapshot.length}")

            // ===== Phase 4e: 构建回合上下文 =====
            val isModern = com.ai.stargglechat.data.util.GenrePromptConfig.isModernNonSupernatural(ctx.sceneCard?.tagList)
            val turnContext = AgentPromptBuilder.buildTurnContext(
                playerSnapshot = playerSnapshot,
                // 以下 9 类动态上下文旁白模式已迁入 system prompt（buildAdventureSystemPrompt），此处传 null 避免重复；
                // 角色发言模式仍经 turnContext 注入用户消息层（角色 system prompt 无这些 P0/P1 节）
                characterSnapshot = if (ctx.isRoleTriggered) sceneCharacterSnapshot else null,
                foreshadowing = if (ctx.isRoleTriggered) sceneForeshadowing else null,
                ragContext = ctx.ragContext,
                sceneMemory = if (ctx.isRoleTriggered) ctx.finalSceneMemory else null,
                // 剧情细纲/预告：旁白已迁入 system prompt；角色发言模式本就为 null（细纲/预告是 meta 层信息，
                // 与角色「禁止知晓不该知道的信息/禁止打破第四面墙」P0 规则冲突）
                chapterPreview = null,
                plotPreviewState = null,
                // 伏笔【完整设定】旁白已在 system prompt 全量注入；角色仅给勾子作氛围参考
                includeFullText = false,
                foreshadowingEntities = if (ctx.isRoleTriggered) stillActiveForeshadowings.ifEmpty { null } else null,
                currentRound = if (ctx.isRoleTriggered) currentRound else 0L,
                coverIdentityState = coverIdentityText,
                isModern = isModern,
                // 特殊指导内容：旁白已迁入 system prompt core_list；角色发言模式仍注入
                specialContentSupplement = if (ctx.isRoleTriggered) ctx.sceneSpecialSupplement else null,
                // 锚定最新 AI 记录（system_dialogue 非空）：用户终止/撤回遗留的孤儿用户记录
                // （systemDialogue=null）排在最新 AI 记录之后，不锚定会把上轮一致性警告静默吞掉
                consistencyWarning = ctx.recentHistory.lastOrNull { !it.systemDialogue.isNullOrBlank() }?.consistencyWarning,
                // 操控指令仅注入旁白模式（未迁移，仍走 turnContext）：角色发言模式（isRoleTriggered）有独立规则
                // 「不能替用户做重大决策/指定内心想法」，混入操控指令会与其 P0 规则冲突
                userCtrlInstruction = if (ctx.userInfo.ctrlByScene != 0 && !ctx.isRoleTriggered) {
                    AgentPromptBuilder.buildUserCtrlInstruction(ctx.userInfo.userName, ctx.sceneCard?.tagList)
                } else null,
                // 主角行动计划/用户核心设定/用户个性设定：旁白已迁入 system prompt；角色发言模式本就为 null
                // （角色锚定在NPC身上，注入主角议程会与其「不能替用户做重大决策」P0 规则冲突；
                //  角色 system prompt 中已有「用户核心设定 [P1]」）
                playerPlan = null,
                userMainSettings = null,
                userDescription = null
            )

            // ===== Phase 5: 构建 messages =====
            // 剧情建议注入位置分流（注入物由 buildMessagesArray 落到用户最新会话层，篇幅指令正下方）：
            // - 正常用户发言/点名旁白：渲染本轮指导供用户层注入（system prompt 已 includePlotPreview=false
            //   跳过同节）；指导为空属异常（硬门禁保证非空），用结构兜底防止用户层裸奔；
            // - debug 轮：指导保留 system prompt 注入（用户层 if (!debugFlag) 块会跳过本节，见 Phase 4）；
            // - 角色发言模式：不注入指导（meta 层信息与角色第四面墙 P0 冲突）。
            val plotPreviewUserSection: String? = if (!ctx.isRoleTriggered && !debugSkipAsync) {
                AgentPromptBuilder.buildPlotPreviewSection(effectivePlotPreviewState, isModern)
                    .ifBlank { AgentPromptBuilder.buildPreviewMissingFallback() }
            } else null
            // 旁白触发语补全具体章节名（B 报告的 chapterName）：指导规则给出本章内容，章节名给出本章名义标识，
            // 二者同处用户层一条消息。回写触发记录使 DB=本轮实际执行报文（record 只存短指令，不含指导正文——
            // 指导会随历史注入后续每一轮，落库即成永久噪音）。
            // 回写限 UI 不可见触发记录（userContentVisible=0）：用户手打「续写下一章」时该记录是用户可见气泡，
            // 改写 user_dialogue 会让 DB 与界面上的原文不一致（界面按用户输入展示，不回读这一列）。
            // 回写后的实体快照交后续 markContinueTriggerFailedIfStopped 复用：那里用回写前的旧快照整行 update，
            // 会把章节名抹回占位符（该记录随后被判失败不进报文，纯属口径一致性问题，但不留暗坑）。
            val effectiveUserMessage = if (isNarrationTrigger) {
                buildContinueNextChapterCommand(chapterNameFromPreviewState(effectivePlotPreviewState))
            } else userMessage
            val narratedUserMsg = if (effectiveUserMessage != userMessage && ctx.createdUserMsg.userContentVisible == 0) {
                ctx.createdUserMsg.copy(userDialogue = effectiveUserMessage).also { updated ->
                    try {
                        roomDialogueHistoryRepository.update(updated)
                        AppLogger.d(TAG, "[Phase 5] 旁白触发语补全章节名: $effectiveUserMessage")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 5] 旁白触发语回写章节名失败（不影响本轮报文）: ${e.message}")
                    }
                }
            } else ctx.createdUserMsg
            val initialMessages = roomAdventureCallService.buildMessagesArray(
                systemPrompt = finalSystemPrompt,
                userMessage = effectiveUserMessage,
                history = ctx.recentHistory,
                userInfo = ctx.userInfo,
                userName = ctx.userInfo.userName,
                sceneBotReplyLength = ctx.sceneCard?.sceneBotReplyLength ?: 300,
                skipGuidance = ctx.isRoleTriggered,
                turnContext = turnContext,
                ctrlByScene = ctx.userInfo.ctrlByScene,
                openingLine = sceneOpeningLine,
                tagList = ctx.sceneCard?.tagList,
                plotPreviewSection = plotPreviewUserSection
            )
            AppLogger.d(TAG, "[Phase 5] 初始 messages 构建完成: messagesCount=${initialMessages.length()}")

            // ===== Phase 5.5: 拍摄回合快照 =====
            AppLogger.d(TAG, "[Phase 5.5] 拍摄回合快照...")
            val snapshotId = try {
                roomAdventureService.takeSnapshot(userId, roomId, effectiveSceneId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 5.5] 拍摄快照失败（非致命，继续）: ${e.message}")
                null
            }
            emit(mapOf("type" to "snapshot", "snapshotId" to (snapshotId ?: "")))
            AppLogger.d(TAG, "[Phase 5.5] 完成: snapshotId=$snapshotId")

            // 用户在上下文加载阶段点击终止：提前优雅结束（协程未被取消，直接返回）
            if (stopRequested) {
                AppLogger.d(TAG, "[Phase 5] 用户已在上下文加载阶段请求停止，提前结束")
                markContinueTriggerFailedIfStopped(narratedUserMsg, effectiveUserMessage)
                // 停止=本轮走完，关模式须与 Phase 6.7 同语义武装门禁（2026-09-11 实测漏洞）：
                // 此前提前 return 漏武装 → 下一轮落 PASS_UNARMED 走 4q 兜底——重跑照跑但状态机
                // 错位、日志误报「无剧情建议锚点」。开模式不武装是有意保留：DB 锚点=上一轮后台链
                // 产的本轮指导（仍未消费、有效），PASS_UNARMED 放行可直接复用省 2 跳重跑。
                if (directorPreTurnOnly && !debugSkipAsync) {
                    directorGateArmed.add(key)
                }
                // 终止复用标记（2026-09-12）：置位后下一轮 Phase 0.5 复用 DB 未消费指导。
                // 此时 4r 若在跑必已完成「拿到即落库」（停止不取消 4r），锚点=本轮新鲜指导。
                stopReusePendingKeys.add(key)
                return@flow
            }

            // ===== Phase 5: 单轮流式调用（上下文已全量预加载，无需工具查询） =====
            // 支持 LLM 对话前缀续写：当流中断时，将已收到的部分内容作为 assistant prefill
            // 附加到 messages 末尾重新请求，模型会从断点自然续写。
            AppLogger.d(TAG, "[Phase 5] 开始单轮流式调用 (messagesCount=${initialMessages.length()})")
            var emitter = StreamingAdventureEmitter(roleName = ctx.outputRoleName)
            var replyText = ""
            var isError = false
            // 内容安全拦截标记：命中时（ContentFilteredException / 审核拒绝正文）不重试，直接提示过滤文案
            var contentFiltered = false
            var currentMessages = initialMessages
            val maxRetries = 2  // 最多续写重试 2 次（总共 3 次尝试）
            var retryCount = 0
            // 跨尝试累积的部分内容：中断后作为续写 prefill，续写成功后与续写内容拼接为最终正文
            var accumulatedPartial = ""
            // UI 是否已追加 "..." 中断指示（续写轮次开始时先移除，实现"成功续写时覆盖三个点"）
            var dotsAppended = false

            // 首轮前置链（3.5a/3.5c/4x.1）被内容安全拦截：主 LLM 不再调用（同一输入重发必再被拦），
            // 直接落过滤文案结束——与 Phase 5 主调用被拦截同 UX（落库+isError+contentFiltered）。
            // isError=true → Phase 6.5 后台链不启动（下方 !isError 门禁）；下轮 Phase 0.5 依
            // directorGateArmed 判 RETRY_A_B 同步重跑A+B（2026-09-09 起，不再整体跳过门禁裸跑）
            if (firstTurnFiltered) {
                AppLogger.w(TAG, "[Phase 5] 前置链内容安全拦截，跳过主LLM调用，直接落过滤文案")
                val cleanedFallback = cleanAdventureReply(CONTENT_FILTERED_FALLBACK, ctx.outputRoleName, ctx.memberNames)
                emit(mapOf("type" to "chunk", "text" to cleanedFallback))
                replyText = cleanedFallback
                isError = true
                contentFiltered = true
            } else while (retryCount <= maxRetries) {
                // 用户点击终止：停止重试，保留已接收的部分内容，优雅结束（不取消协程）
                if (stopRequested) {
                    AppLogger.d(TAG, "[Phase 5] 用户已请求停止，停止续写重试 (已累积 ${accumulatedPartial.length} chars)")
                    if (accumulatedPartial.isNotBlank()) {
                        replyText = cleanAdventureReply(accumulatedPartial, ctx.outputRoleName, ctx.memberNames)
                    }
                    isError = true
                    break
                }
                try {
                    // 续写轮次：先移除上次中断追加的 "..."，让新流从断点自然续写（覆盖三个点）
                    if (dotsAppended) {
                        emit(mapOf("type" to "remove_suffix", "chars" to 3))
                        dotsAppended = false
                    }
                    // 再次检查：emit 是挂起点，此窗口内用户可能已点击终止（此时 activeStreamCall 为 null，
                    // cancelActiveCall() 是 no-op），直接退出，避免发起一个无法被终止的新网络调用
                    if (stopRequested) {
                        AppLogger.d(TAG, "[Phase 5] 用户已请求停止，跳过发起网络调用")
                        isError = true
                        break
                    }
                    roomAdventureCallService.streamReply(
                        messages = currentMessages,
                        tools = tools,
                        userInfo = ctx.userInfo,
                        isContinuation = retryCount > 0  // 续写请求用更短读超时
                    ).collect { chunk ->
                        emitter.feed(chunk) { cleaned ->
                            emit(mapOf("type" to "chunk", "text" to cleaned))
                        }
                    }
                    val fullContent = emitter.flush { cleaned ->
                        if (cleaned.isNotEmpty()) {
                            emit(mapOf("type" to "chunk", "text" to cleaned))
                        }
                    }
                    if (fullContent.isNotBlank()) {
                        // 上游返回 200 但正文是内容安全拒绝文案（如 mimo 的
                        // "The request was rejected because it was considered high risk"）→ 视为内容过滤。
                        // 仅首尝试（无已累积部分）且正文较短（单句拒绝，非长剧情）时判定，
                        // 先移除已发射的拒绝文案再提示。
                        if (accumulatedPartial.isBlank() &&
                            fullContent.length <= CONTENT_FILTERED_REFUSAL_MAX_LEN &&
                            RoomAdventureCallService.isContentFilteredRefusal(fullContent)
                        ) {
                            contentFiltered = true
                            AppLogger.w(TAG, "[Phase 5] 模型输出内容安全拒绝文案，视为内容过滤")
                            emit(mapOf("type" to "remove_suffix", "chars" to fullContent.length))
                            val cleanedFallback = cleanAdventureReply(CONTENT_FILTERED_FALLBACK, ctx.outputRoleName, ctx.memberNames)
                            emit(mapOf("type" to "chunk", "text" to cleanedFallback))
                            replyText = cleanedFallback
                            isError = true
                            break
                        }
                        // 成功：本次尝试有实际输出，最终正文 = 已累积的部分内容 + 本次输出
                        val combined = accumulatedPartial + fullContent
                        val attemptLabel = if (retryCount > 0) " (续写第${retryCount}次尝试成功)" else ""
                        AppLogger.d(TAG, "[Phase 5] 流式输出完成$attemptLabel (contentLen=${combined.length})")
                        replyText = cleanAdventureReply(combined, ctx.outputRoleName, ctx.memberNames)
                        isError = false
                        break
                    }
                    if (accumulatedPartial.isNotBlank()) {
                        // 续写尝试无新内容，仅有历史部分内容 → 视为不完整，重新追加 "..."（保留中断指示）
                        AppLogger.w(TAG, "[Phase 5] 续写无新内容，仅累积部分内容 (${accumulatedPartial.length} chars)，视为不完整")
                        emit(mapOf("type" to "chunk", "text" to "..."))
                        dotsAppended = true
                        if (retryCount < maxRetries) {
                            emitter = StreamingAdventureEmitter(roleName = ctx.outputRoleName)
                            retryCount++
                            continue
                        }
                        // 续写重试耗尽：保留部分内容 + "..."
                        replyText = cleanAdventureReply(accumulatedPartial + "...", ctx.outputRoleName, ctx.memberNames)
                        isError = true
                        break
                    }
                    // 完全无内容且无累积部分
                    AppLogger.w(TAG, "[Phase 5] 流式输出为空 (retries=$retryCount)")
                    if (retryCount >= maxRetries) {
                        // 重试耗尽仍无内容，兜底提示
                        val fallbackText = "冒险引擎暂时无法回应，请稍后重试。"
                        val cleanedFallback = cleanAdventureReply(fallbackText, ctx.outputRoleName, ctx.memberNames)
                        emit(mapOf("type" to "chunk", "text" to cleanedFallback))
                        replyText = cleanedFallback
                        isError = true
                        break
                    }
                    // 有重试机会且无内容 → 普通重试（无内容可续，无需追加 "..."）
                    retryCount++
                    continue
                } catch (e: CancellationException) {
                    throw e  // 用户主动取消，不重试
                } catch (e: ContentFilteredException) {
                    // 内容安全拦截：同一请求重发仍会被拦截，不重试，直接提示过滤文案
                    contentFiltered = true
                    AppLogger.e(TAG, "[Phase 5] 内容安全拦截，不重试: ${e.message}", e)
                    // 异常前若已发射部分文本（内容过滤通常发生在请求开头，正常为空），先清除再提示
                    val emittedLen = emitter.getPartialContent().length
                    if (emittedLen > 0) {
                        emit(mapOf("type" to "remove_suffix", "chars" to emittedLen))
                    }
                    val cleanedFallback = cleanAdventureReply(CONTENT_FILTERED_FALLBACK, ctx.outputRoleName, ctx.memberNames)
                    emit(mapOf("type" to "chunk", "text" to cleanedFallback))
                    replyText = cleanedFallback
                    isError = true
                    break
                } catch (e: Exception) {
                    // 用户点击终止按钮：协作式优雅停止（协程未被取消，isActive 仍为 true）。
                    // 底层 OkHttp call 已被 cancelActiveCall() 取消 → 此处收到 IOException("Canceled")。
                    // 冲刷 emitter 缓冲区残留内容到 UI，保留最大已生成文本后正常结束，
                    // 不重试、不抛 CancellationException（避免触发 ART 崩溃）。
                    if (stopRequested) {
                        AppLogger.d(TAG, "[Phase 5] 用户已请求停止，终止流式调用: ${e.message}")
                        try {
                            emitter.flush { cleaned ->
                                if (cleaned.isNotEmpty()) {
                                    emit(mapOf("type" to "chunk", "text" to cleaned))
                                }
                            }
                        } catch (flushEx: CancellationException) {
                            throw flushEx  // 屏幕退出等并发取消：不得吞掉
                        } catch (_: Exception) {
                            // 冲刷失败不影响停止流程
                        }
                        isError = true
                        break
                    }
                    // 协程已被取消（resetRoom/onCleared/旧版 stop 等触发 streamJob.cancel → invokeOnCompletion
                    // 取消底层 call）：不新建 CancellationException 向上抛——新建会在恢复点抛
                    // JobCancellationException，触发 ART "No pending exception expected" 崩溃（native abort）。
                    // 改为优雅结束：不存储半截内容，取消信号由协程框架在后续挂起点自然传播。
                    if (!currentCoroutineContext().isActive) {
                        isError = true
                        replyText = ""
                        break
                    }
                    AppLogger.e(TAG, "[Phase 5] 流式调用失败 (尝试 ${retryCount + 1}/${maxRetries + 1}): ${e.message}", e)

                    // 获取已生成的清洗后部分文本（含缓冲区残留内容），并 emit 到 UI
                    val partialContent = try {
                        emitter.flush { cleaned ->
                            if (cleaned.isNotEmpty()) {
                                emit(mapOf("type" to "chunk", "text" to cleaned))
                            }
                        }
                    } catch (flushEx: CancellationException) {
                        throw flushEx  // 用户主动取消，不重试
                    } catch (flushEx: Exception) {
                        AppLogger.w(TAG, "[Phase 5] flush 部分内容失败: ${flushEx.message}")
                        emitter.getPartialContent()
                    }
                    accumulatedPartial += partialContent

                    // 中断：在正文末尾追加 "..." 作为中断指示（有内容时）
                    if (accumulatedPartial.isNotBlank()) {
                        emit(mapOf("type" to "chunk", "text" to "..."))
                        dotsAppended = true
                    }

                    if (retryCount < maxRetries) {
                        // 无论部分内容长短，都调用 LLM 对话前缀续写
                        AppLogger.d(TAG, "[Phase 5] 检测到中断，累积部分内容 (${accumulatedPartial.length} chars)，" +
                                "尝试续写 (第${retryCount + 1}次)...")
                        emit(mapOf(
                            "type" to "retry_status",
                            "message" to "连接中断，正在续写..."
                        ))

                        // 构建续写 messages：原始 messages + assistant 消息（部分内容作为 prefill）
                        // 注意：部分内容是清洗后的文本（已剥离角色名前缀），
                        // assistant prefill 格式须与历史注入一致：点名角色发言拼回角色名前缀，
                        // 旁白轮不带前缀（叙事者非故事内角色）
                        // 无部分内容时使用原始 messages 普通重试（避免空 assistant prefill）
                        val prefillContent = if (accumulatedPartial.isNotBlank()) {
                            if (RoomAdventureCallService.isNarratorSpeaker(ctx.outputRoleName)) accumulatedPartial
                            else "${ctx.outputRoleName}：$accumulatedPartial"
                        } else {
                            ""
                        }
                        currentMessages = if (prefillContent.isBlank()) {
                            initialMessages
                        } else {
                            roomAdventureCallService.buildContinueMessages(
                                originalMessages = initialMessages,
                                assistantPrefillContent = prefillContent
                            )
                        }
                        AppLogger.d(TAG, "[Phase 5] 续写 messages 构建完成: " +
                                "originalCount=${initialMessages.length()}, " +
                                "continuedCount=${currentMessages.length()}, " +
                                "prefillLen=${prefillContent.length}")

                        // 重置 emitter 用于新的流（新 emitter 从空开始累积续写部分）
                        emitter = StreamingAdventureEmitter(roleName = ctx.outputRoleName)
                        retryCount++
                        // 继续 while 循环，发起续写请求
                    } else {
                        // 续写重试耗尽：保留部分内容 + "..." 作为中断标记
                        if (accumulatedPartial.isNotBlank()) {
                            AppLogger.w(TAG, "[Phase 5] 续写重试耗尽: 保留部分内容 (${accumulatedPartial.length} chars) + '...'")
                            replyText = cleanAdventureReply(accumulatedPartial + "...", ctx.outputRoleName, ctx.memberNames)
                        } else {
                            AppLogger.w(TAG, "[Phase 5] 无任何部分内容且续写重试耗尽，显示完整 fallback")
                            val fallbackText = "冒险引擎暂时无法回应，请稍后重试。"
                            val cleanedFallback = cleanAdventureReply(fallbackText, ctx.outputRoleName, ctx.memberNames)
                            emit(mapOf("type" to "chunk", "text" to cleanedFallback))
                            replyText = cleanedFallback
                        }
                        isError = true
                        break
                    }
                }
            }

            // ===== Phase 6: 存储 AI 回复 + 启动后台任务 =====
            AppLogger.d(TAG, "[Phase 6] 存储 AI 回复到 room_dialogue_history...")
            // 用户已点击终止：部分回复不落库（与旧版协程取消行为一致，不持久化半截内容）
            if (!stopRequested && replyText.isNotBlank()) {
                // 🔧 首轮兜底：确保 Phase 6 同步写入快照时实力描述不为空。
                // 6.5c 异步提取会在后台用 LLM 推断的更准确值覆盖此默认值，
                // 但为了防止异步更新未完成时下一轮读到 "未知"（race condition），
                // 此处先同步设置一个有意义的默认值。
                if (ctx.isFirstTurn && ctx.playerCache.powerDescription.isNullOrBlank()) {
                    ctx.playerCache.updatePowerDescription("初入此界，尚未展现任何实力")
                    AppLogger.d(TAG, "[Phase 6] 首轮实力描述兜底设置（同步），避免快照中出现'未知'")
                }
                val snapshotAtSave = buildPlayerSnapshotFromCache(ctx.playerCache, userId, roomId, effectiveSceneId, activatedTaskIds)
                AppLogger.d(TAG, "[Phase 6] 同步写入 playerSnapshot: len=${snapshotAtSave.length}")
                val aiRecord = RoomDialogueHistoryEntity(
                    roomHistoryId = 0,
                    roomId = roomId,
                    userId = userId,
                    roleId = ctx.outputRoleId,
                    roleName = ctx.outputRoleName,
                    roleHeadImg = ctx.outputRoleHeadImg,
                    sceneId = effectiveSceneId,
                    chatNo = chatNo,
                    userDialogue = null,
                    systemDialogue = replyText,
                    summaryContent = null,
                    playerSnapshot = snapshotAtSave.takeIf { it.isNotBlank() },
                    isSuccess = if (isError) FAILURE else SUCCESS,
                    dialogueTime = System.currentTimeMillis(),
                    isSensitive = 0
                )
                val createdAiRecord = roomDialogueHistoryRepository.create(aiRecord)
                emit(mapOf(
                    "type" to "ai_message",
                    "roomHistoryId" to createdAiRecord.roomHistoryId.toString()
                ))
                AppLogger.d(TAG, "[Phase 6] 完成: roomHistoryId=${createdAiRecord.roomHistoryId}, isSuccess=${if (isError) FAILURE else SUCCESS}, mainLen=${replyText.length}")

                // 6.5 异步摘要 + RAG向量化 + L0基石记忆生成（后台执行，不阻塞主流程）。
                // 执行标准：最新正文长度 > 300 字才触发——短回复不发起 4 路并行导演 LLM（A/B/C/D），
                // 省成本且避免为碎片化/过短的正文做无效规划与状态提取。
                // 调试旁路：用户消息带「调试模式」或「debug」时本轮整体跳过后台异步 LLM（含记忆总结），
                // 主 LLM 照常回复落库，便于单独观察主 LLM 表现（debugSkipAsync 于 Phase 0.5b 统一计算）
                if (debugSkipAsync) {
                    AppLogger.d(TAG, "[Phase 6.5] 调试旁路命中（用户消息含「调试模式」/「debug」）：本轮跳过全部后台异步 LLM")
                }
                if (!isError && replyText.length > 300 && !debugSkipAsync) {
                    val finalReplyText = replyText
                    // 导演链前置迁移：关模式把回复前置链产物传给后台链（includeDirector=false 跳过后台A/B）；
                    // 开模式传 null=后台照跑A/B（现状）。首轮取 3.5 前置链产物，后续轮取 4r 产物，
                    // 两者互斥（首轮不走 4r；FULL_REUSE 首轮两者皆 null → 后台照跑回落）
                    val directorPreTurnOnly = !SwitchUtils.directorAsyncAfterMainEnabled
                    val preTurnOutcome = if (directorPreTurnOnly) {
                        firstTurnDirectorOutcome ?: retryDirectorOutcome
                    } else null
                    // 重回复用/终止复用：必须显式让后台链跳过 A/B——不跳的话 preTurnOutline 为 null →
                    // includeDirector=true → 后台把 A+B 补跑一遍，成本省不下来。
                    // 锚点已是完整状态（重回=被删轮实际执行的 merge 版；终止=上一轮 4r raw 版），
                    // 后台链以整体覆盖方式采用（禁止二次 merge）。
                    // 细纲锚字段来源分流：终止复用=Phase 0.5 查得的 DB 锚点记录自身；重回=VM 传入的被删记录。
                    val preTurnReuse = reusedAnchorPreview?.let { anchor ->
                        val anchorRecord =
                            stopReuseAnchorRecord?.takeIf { gateAction == DirectorGateAction.PASS_REUSE_STOP }
                        RoomAdventureCallService.PreTurnReusedAnchor(
                            mergedPreviewState = anchor,
                            outline = RoomAdventureCallService.buildReusedOutlineFromAnchor(
                                anchorPreviewState = anchor,
                                anchorChapterPreview = anchorRecord?.chapterPreview
                                    ?: revisitAnchor?.chapterPreview,
                                anchorNodeIntentsJson = anchorRecord?.chapterPreviewIntents
                                    ?: revisitAnchor?.chapterPreviewIntents
                            )
                        )
                    }
                    // 导演指导落库坐标（2026-09-11 前置B产物迁移）：非空 = 前置产物轮（关模式前置/重回复用）
                    // → plotPreviewState 落该记录（N-1，本轮执行所用指导的 merge+富集版），当轮新记录不写；
                    // null = 后台链自跑A/B（开模式/FULL_REUSE 回落）→ 落当轮记录（现状，产的是下一轮指导）。
                    // N-1 = 本轮开始时的最新 AI 记录；首轮 recentHistory 已滤除开场白（Phase 2.7），
                    // 仅首轮补查开场白记录（round 0，镜像 3.5d 取法）。
                    val previewTargetRecordId = if (preTurnOutcome != null || preTurnReuse != null) {
                        try {
                            latestAiRecord?.roomHistoryId
                                ?: (if (ctx.isFirstTurn) roomDialogueHistoryRepository.getMinHistoryIdByRoomScene(
                                    roomId, effectiveSceneId, userId
                                ) else null)
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5] 前置B产物落库目标记录查询失败，回退当轮记录: ${e.message}")
                            null
                        }
                    } else null
                    val bgJob = serviceScope.launch {
                        launchBackgroundTasks(
                            replyText = finalReplyText,
                            userId = userId,
                            roomId = roomId,
                            effectiveSceneId = effectiveSceneId,
                            userInfo = ctx.userInfo,
                            userDescription = composedUserDescription,
                            sceneCard = ctx.sceneCard,
                            isFirstTurn = ctx.isFirstTurn,
                            effectiveSceneDescription = ctx.sceneDescription,
                            userMessage = userMessage,
                            finalSceneMemory = ctx.finalSceneMemory,
                            playerCache = ctx.playerCache,
                            chatNo = chatNo,
                            createdAiRecord = createdAiRecord,
                            latestChapterPreview = latestChapterPreview,
                            // 重回复用时以锚点为准：本轮正文复现的正是被删那一轮的指导，C 的伏笔登记
                            // 授权源（buildDirectorForeshadowingDirective）与 merge 的跨轮基准都应对齐该轮
                            // ——Phase 2.10 读到的是再上一轮，错位一轮。
                            latestPlotPreviewState = preTurnReuse?.mergedPreviewState ?: latestPlotPreviewState,
                            previousNodeIntents = latestChapterPreviewIntents,
                            previousPreviewFallback = directorPreviousPreviewFallback,
                            foreshadowingForDirector = directorForeshadowingSection,
                            initialSnapshot = firstTurnInitialSnapshot,
                            openingNpcPreRegistered = firstTurnOpeningNpcRegistered,
                            preTurnOutline = preTurnOutcome?.outline,
                            preTurnPreviewRaw = preTurnOutcome?.rawPreview,
                            preTurnReuse = preTurnReuse,
                            previewTargetRecordId = previewTargetRecordId
                        )
                    }
                    // 追踪后台 Job：下一轮启动时 join 等待其完成，防止读脏
                    backgroundJobFutures[key] = bgJob

                    // 6.5f 老旧记忆总结（自包含于冒险服务，替代已废弃 RoomAIService.summarizeConversation 的 adventure 分支）
                    // 独立 serviceScope.launch，避免被 launchBackgroundTasks 的房间级 backgroundLocks 互斥锁串行阻塞；
                    // 内部由 isRefined=="2" 并发防护 + minDialogueCount=5 阈值 + 游标天然节流。
                    // 以独立 key 追踪 Job：重置对话时 cancelBackgroundTasks 需一并取消，防止清库后写回幽灵总结。
                    val summaryJob = serviceScope.launch {
                        summarizeAdventureMemory(
                            roomId = roomId,
                            userId = userId,
                            sceneId = effectiveSceneId.takeIf { it.isNotBlank() },
                            minDialogueCount = 5
                        )
                    }
                    backgroundJobFutures["$key:summary"] = summaryJob
                }
            } else if (stopRequested) {
                // 用户点击停止终止本轮：AI 回复不落库。
                // 「续写下一章」旁白触发记录标记为失败，避免孤儿用户消息在历史中累积。
                markContinueTriggerFailedIfStopped(narratedUserMsg, effectiveUserMessage)
                // 终止复用标记（2026-09-12 用户裁决）：下一轮复用本轮 4r 写入 N-1 的未消费指导
                // （停止不取消 4r，锚点=本轮已产出未消费的剧情指导），为空才重跑。
                stopReusePendingKeys.add(key)
            } else {
                AppLogger.w(TAG, "[Phase 6] AI 回复为空，跳过存储")
            }

            // ===== Phase 6.7: 门禁武装（2026-09-09）=====
            // 本轮主流程已走完（成功/isError/停止/空回复），下一轮必须交付新鲜导演B才放行主LLM。
            // debug 轮不武装（调试语义：下一轮沿用 DB 既有预告）。门禁拦截与 Phase 4r 重跑失败的
            // return@flow 早退不触达此处 → armed 保持，用户再次触发即再重跑（反粘滞）。
            if (!debugSkipAsync) {
                directorGateArmed.add(key)
            }
            AppLogger.d(TAG, "========== 冒险回复结束: chatNo=$chatNo, isError=$isError, contentFiltered=$contentFiltered, gateArmed=${!debugSkipAsync} ==========")
        } // mainMutex.withLock
    }

    /**
     * 从本轮导演指导（plot_preview_state JSON）提取 B 报告的本章章节名，供旁白触发语
     * 「续写下一章《章节名》」补全（见 Phase 5）。
     *
     * 字段真源 = B 的 chapter_title（merge 层落盘为 chapterName，与 A 的弧线高潮锚 chapterTitle 并存不互覆，
     * 见 RoomAdventureCallService 合并层）；缺失/解析失败返回 null → 触发语退化为不含书名号的「续写下一章」，
     * 不阻塞本轮。
     */
    private fun chapterNameFromPreviewState(previewState: String?): String? = try {
        previewState?.takeIf { it.isNotBlank() }
            ?.let { JSONObject(it).optString("chapterName", "").trim() }
            ?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        null
    }

    /**
     * 自由冒险前置导演执行体（外提，避免 adventureReplyStream 触 JVM 64KB 方法上限）。
     *
     * 一次 B-lite 调用完成：上轮状态结算（复用 6.5d 落库通道）+ 上轮一句话摘要写回 + 本轮锚点。
     * 任何失败都返回空结果，主 LLM 照常执行。
     */
    private suspend fun runFreeTurnDirector(
        ctx: AdventureContext,
        userMessage: String,
        userMainSettings: String?,
        userId: String,
        roomId: String,
        effectiveSceneId: String
    ): TurnDirectorLiteResult {
        val previousAiRecord = ctx.recentHistory.lastOrNull { !it.systemDialogue.isNullOrBlank() }
        val previousAiReply = resolveRetryBaseAiReply(
            latestReplyText = previousAiRecord?.systemDialogue,
            openingLine = ctx.sceneCard?.openingLine
        )
        val result = roomAdventureCallService.extractTurnDirectorLite(
            userMessage = userMessage,
            previousAiReply = previousAiReply,
            sceneDescription = ctx.sceneDescription,
            userMainSettings = userMainSettings,
            playerSnapshot = ctx.playerCache.toSnapshot(),
            sceneNpcSummary = ctx.sceneNpcSummary,
            taskLinesSummary = buildTaskLinesSummary(roomId, effectiveSceneId, userId),
            userId = userId
        )
        // 上一轮状态结算：复用 6.5d 的落库通道（资产/生命/位置/任务/地图/身份/财富/实力/社会资本）
        applyWorldStateChanges(
            worldChanges = result.worldChanges,
            playerCache = ctx.playerCache,
            userId = userId,
            roomId = roomId,
            effectiveSceneId = effectiveSceneId,
            firstTurnExtractionDone = false
        )

        // NPC 建档/更新：复用 6.5e 的名字匹配与字段级合并，失败不阻塞本轮。
        // 过滤主角别名，避免 B-lite 把玩家自己写进 NPC 表。
        val protagonistAliases = setOf(ctx.userInfo.userName, "主角", "我")
        val npcUpdates = result.npcUpdates.filterNot { update ->
            protagonistAliases.any { it.isNotBlank() && update.name.equals(it, ignoreCase = true) }
        }
        if (npcUpdates.isNotEmpty()) {
            val decisions = npcUpdates.map { update ->
                val mergedDesc = listOf(
                    update.identity.takeIf { it.isNotBlank() },
                    update.appearance.takeIf { it.isNotBlank() },
                    update.persona.takeIf { it.isNotBlank() }
                ).filterNotNull().joinToString("；").takeIf { it.isNotBlank() }
                RoomAdventureCallService.NpcReconciliationDecision(
                    action = update.action,
                    npcData = RoomAdventureCallService.NpcReconciliationData(
                        name = update.name,
                        desc = mergedDesc,
                        identity = update.identity.takeIf { it.isNotBlank() },
                        attitude = update.attitude.takeIf { it.isNotBlank() },
                        relationMemory = update.memo.takeIf { it.isNotBlank() },
                        secretPlan = update.secretPlan.takeIf { it.isNotBlank() },
                        roleDisposition = update.persona.takeIf { it.isNotBlank() }
                    )
                )
            }
            try {
                roomAdventureService.reconcileNpcs(decisions, roomId, effectiveSceneId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[FreeAdventure] NPC 建档失败（不阻塞本轮）: ${e.message}")
            }
        }

        // 初始状态种子：快照里的「位置未知」会让主 LLM 把场景写飘；只做中性占位，不虚构数值
        result.scene.location.trim().takeIf { it.isNotBlank() }?.let { sceneLocation ->
            val currentLocation = ctx.playerCache.nowMapName?.trim()
            if (currentLocation.isNullOrBlank() || currentLocation == "未知") {
                ctx.playerCache.moveTo(ctx.playerCache.nowMapId, sceneLocation)
            }
        }
        if (ctx.playerCache.powerDescription.isNullOrBlank()) {
            ctx.playerCache.updatePowerDescription("尚未明确展现（以叙事为准）")
        }
        val wealth = ctx.playerCache.wealthDescription?.trim()
        if (wealth.isNullOrBlank() || wealth == "0") {
            ctx.playerCache.updateWealthDescription("未明确")
        }

        // 上轮一句话摘要写回记录，替代每轮摘要 LLM：历史滑窗对旧轮走 summaryContent，控制上下文膨胀
        if (result.recap.isNotBlank() && previousAiRecord != null) {
            try {
                roomDialogueHistoryRepository.update(
                    previousAiRecord.copy(summaryContent = result.recap)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[FreeAdventure] 上轮摘要写回失败（不阻塞本轮）: ${e.message}")
            }
        }
        AppLogger.d(TAG, "[FreeAdventure] B-lite 完成: recapLen=${result.recap.length}, " +
                "hooks=${result.scene.hooks.size}, npcMoves=${result.npcMoves.size}, " +
                "changesEmpty=${result.worldChanges.isEmpty}")
        return result
    }

    /** Phase 0.5 门禁裁决结果（外提后 adventureReplyStream 只消费结论）。 */
    private data class TurnGateResolution(
        val action: DirectorGateAction,
        val needRetry: Boolean,
        val blocked: Boolean,
        val retryStatusMessage: String?,
        val stopReuseAnchorRecord: RoomDialogueHistoryEntity?
    )

    /**
     * Phase 0.5 导演门禁（外提，避免 adventureReplyStream 触 JVM 64KB 方法上限）。
     *
     * 自由冒险直接返回 PASS_UNARMED 并清理旧链状态；小说模式与原逻辑逐分支一致。
     * BLOCK 与 retry_status 的 emit 移交调用方，本方法只返回结论。
     */
    private suspend fun resolveTurnGate(
        key: String,
        freeMode: Boolean,
        debugSkipAsync: Boolean,
        directorPreTurnOnly: Boolean,
        reuseAnchorActive: Boolean,
        visitAnchor: RevisitDirectorAnchor?,
        userId: String,
        roomId: String,
        effectiveSceneId: String,
        prevJobActive: Boolean
    ): TurnGateResolution {
        if (freeMode) {
            backgroundJobFutures.remove(key)
            directorBStatus.remove(key)
            directorGateArmed.remove(key)
            AppLogger.d(TAG, "[Phase 0.5] 自由冒险模式：跳过导演门禁与 A/B 重跑")
            return TurnGateResolution(DirectorGateAction.PASS_UNARMED, false, false, null, null)
        }

        // 终止复用标记一次性消费：无论开关/锚点结果如何都只对紧随终止的下一轮生效
        val stopReuseMarked = stopReusePendingKeys.remove(key)
        var stopReuseAnchorRecord: RoomDialogueHistoryEntity? = null
        if (stopReuseMarked && SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled) {
            stopReuseAnchorRecord = try {
                // 与 Phase 2.9/2.10/VM 重回回溯同口径：最近一条 system_dialogue 与预告均非空的成功记录
                roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                    roomId = roomId, userId = userId,
                    orderByAsc = false, onlySuccess = true,
                    sceneId = effectiveSceneId, limit = 5
                ).firstOrNull {
                    !it.systemDialogue.isNullOrBlank() && !it.plotPreviewState.isNullOrBlank()
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 0.5] 终止复用锚点查询失败，回退重跑: ${e.message}")
                null
            }
        }

        val action = resolveDirectorGateAction(
            armed = directorGateArmed.contains(key),
            bDelivered = when (directorBStatus[key]) {
                DirectorBStatus.OK -> true
                DirectorBStatus.FAILED -> false
                null -> null
            },
            prevJobActive = prevJobActive,
            debugBypass = debugSkipAsync,
            preTurnOnly = directorPreTurnOnly,
            reuseAnchor = reuseAnchorActive,
            stopReuse = shouldReuseAfterStop(
                markerPresent = stopReuseMarked,
                switchEnabled = SwitchUtils.revisitOrStopReuseDirectorPreviewEnabled,
                anchorPresent = stopReuseAnchorRecord != null
            )
        )

        var needRetry = false
        var blocked = false
        var retryStatusMessage: String? = null
        when (action) {
            DirectorGateAction.PASS_REUSE_ANCHOR -> {
                backgroundJobFutures.remove(key)
                directorBStatus.remove(key)
                AppLogger.d(TAG, "[Phase 0.5] 重回复用：命中被删记录的剧情指导，跳过本轮 A+B 重跑 " +
                        "(anchorLen=${visitAnchor?.previewState?.length ?: 0})")
            }
            DirectorGateAction.PASS_REUSE_STOP -> {
                backgroundJobFutures.remove(key)
                directorBStatus.remove(key)
                AppLogger.d(TAG, "[Phase 0.5] 终止复用：上一轮被终止，复用其未消费的剧情指导 " +
                        "(anchorLen=${stopReuseAnchorRecord?.plotPreviewState?.length ?: 0})")
            }
            DirectorGateAction.PASS_FRESH_B -> {
                directorBStatus.remove(key)
                directorGateArmed.remove(key)
                backgroundJobFutures.remove(key)
                AppLogger.d(TAG, "[Phase 0.5] 导演B内容已落库，放行 (prevJobActive=$prevJobActive)")
            }
            DirectorGateAction.PASS_UNARMED, DirectorGateAction.PASS_DEBUG_BYPASS -> {
                directorBStatus.remove(key)
                backgroundJobFutures.remove(key)
                AppLogger.d(TAG, "[Phase 0.5] 门禁未武装/debug旁路，放行 (action=$action)")
            }
            DirectorGateAction.BLOCK_B_IN_FLIGHT -> {
                AppLogger.w(TAG, "[Phase 0.5] 等待超时且导演B未返回，终止本轮请求（保留在跑链自愈）")
                blocked = true
            }
            DirectorGateAction.RETRY_A_B -> {
                backgroundJobFutures.remove(key)
                directorBStatus.remove(key)
                needRetry = true
                AppLogger.w(TAG, "[Phase 0.5] 无新鲜导演B内容，本轮同步重跑导演A+B (armed=${directorGateArmed.contains(key)})")
                retryStatusMessage = if (directorPreTurnOnly) {
                    "正在规划剧情..."
                } else {
                    "剧情指导缺失，正在重新规划剧情..."
                }
            }
        }
        return TurnGateResolution(action, needRetry, blocked, retryStatusMessage, stopReuseAnchorRecord)
    }

    /**
     * 自由冒险主流程（每轮 2 跳）：
     *
     * 1. 前置 B-lite：结算上一轮 + 生成本轮轻锚点（失败 fail-open）；
     * 2. 主 LLM 流式出正文；
     * 3. 落库，无后台提取链、无硬门禁、无章节/弧线/副本。
     */
    private fun freeAdventureReplyStream(
        userMessage: String,
        userId: String,
        roomId: String,
        sceneId: String?,
        triggeredRoleId: String?,
        triggeredRoleName: String?,
        triggeredRoleHeadImg: String?,
        triggeredRoleDescription: String?,
        isTriggerMessage: Boolean
    ): Flow<Map<String, Any?>> = flow {
        val effectiveSceneId = sceneId ?: ""
        val chatNo = snowflakeIdGenerator.nextIdString()
        val mainMutex = mainFlowLocks.computeIfAbsent(lockKey(userId, roomId)) { Mutex() }
        mainMutex.withLock {
            stopRequested = false
            val key = lockKey(userId, roomId)
            // 切换模式后可能残留旧后台 Job：有界等待，防读脏
            backgroundJobFutures.remove(key)?.takeIf { it.isActive }?.let { prev ->
                withTimeoutOrNull(mainFlowBgJoinTimeoutMs) { prev.join() }
            }

            val ctx = loadAdventureContext(
                userMessage = userMessage,
                userId = userId,
                roomId = roomId,
                effectiveSceneId = effectiveSceneId,
                chatNo = chatNo,
                triggeredRoleId = triggeredRoleId,
                triggeredRoleName = triggeredRoleName,
                triggeredRoleHeadImg = triggeredRoleHeadImg,
                isTriggerMessage = isTriggerMessage
            )
            val sceneOpeningLine = ctx.sceneCard?.openingLine
            val userMainSettings = ctx.sceneCard?.userMainSettings?.takeIf { it.isNotBlank() }
                ?: ctx.roomCard.userMainSettings?.takeIf { it.isNotBlank() }
            val composedUserDescription = try {
                val sceneRoleDesc = roomCardSceneRepository.getByUserAndRoom(ctx.userId, ctx.roomId)?.roleDesc
                if (!sceneRoleDesc.isNullOrBlank()) "${ctx.userInfo.userName} | $sceneRoleDesc"
                else ctx.userInfo.userName
            } catch (_: Exception) {
                ctx.userInfo.userName
            }

            if (stopRequested) {
                markContinueTriggerFailedIfStopped(ctx.createdUserMsg, userMessage)
                return@withLock
            }

            // ① 前置 B-lite（1 跳）：上轮结算 + 本轮轻锚点
            val director = runFreeTurnDirector(
                ctx = ctx,
                userMessage = userMessage,
                userMainSettings = userMainSettings,
                userId = userId,
                roomId = roomId,
                effectiveSceneId = effectiveSceneId
            )
            // 新建/更新 NPC 后重建摘要，本轮主 LLM 立刻能看到新角色
            val npcSummaryOverride = if (director.npcUpdates.isNotEmpty()) {
                try {
                    roomAdventureService.buildSceneNpcSummary(
                        roomId, effectiveSceneId,
                        includeOmittedHint = false, includeWithoutMemory = true
                    ).takeIf { it.isNotBlank() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[FreeAdventure] NPC 摘要重建失败（不阻塞本轮）: ${e.message}")
                    null
                }
            } else null

            // ② 主 LLM（1 跳）
            val playerSnapshot = buildPlayerSnapshotFromCache(
                ctx.playerCache, userId, roomId, effectiveSceneId, emptySet()
            )
            val (basePrompt, tools) = buildAdventureSystemPrompt(
                ctx = ctx,
                triggeredRoleDescription = triggeredRoleDescription,
                ctrlByScene = ctx.userInfo.ctrlByScene,
                sceneOpeningLine = sceneOpeningLine,
                composedUserDescription = composedUserDescription,
                userMainSettings = userMainSettings,
                sceneCharacterSnapshot = "",
                sceneForeshadowing = null,
                activeForeshadowings = null,
                currentRound = 0L,
                scenePlayerPlan = null,
                latestChapterPreview = null,
                latestPlotPreviewState = null,
                sceneNpcSummaryOverride = npcSummaryOverride,
                includePlotPreview = false
            )
            val systemPrompt = buildSystemPromptForTurn(true, basePrompt, ctx)
            val isModern = com.ai.stargglechat.data.util.GenrePromptConfig.isModernNonSupernatural(ctx.sceneCard?.tagList)
            val turnContext = AgentPromptBuilder.buildTurnContext(
                playerSnapshot = playerSnapshot,
                characterSnapshot = null,
                foreshadowing = null,
                ragContext = ctx.ragContext,
                sceneMemory = null,
                chapterPreview = null,
                plotPreviewState = null,
                includeFullText = false,
                foreshadowingEntities = null,
                currentRound = 0L,
                coverIdentityState = null,
                isModern = isModern,
                specialContentSupplement = null,
                consistencyWarning = ctx.recentHistory.lastOrNull { !it.systemDialogue.isNullOrBlank() }?.consistencyWarning,
                userCtrlInstruction = if (ctx.userInfo.ctrlByScene != 0 && !ctx.isRoleTriggered) {
                    AgentPromptBuilder.buildUserCtrlInstruction(ctx.userInfo.userName, ctx.sceneCard?.tagList)
                } else null,
                playerPlan = null,
                userMainSettings = null,
                userDescription = null
            )
            val messages = roomAdventureCallService.buildMessagesArray(
                systemPrompt = systemPrompt,
                userMessage = userMessage,
                history = ctx.recentHistory,
                userInfo = ctx.userInfo,
                userName = ctx.userInfo.userName,
                sceneBotReplyLength = ctx.sceneCard?.sceneBotReplyLength ?: 300,
                skipGuidance = ctx.isRoleTriggered,
                turnContext = turnContext,
                ctrlByScene = ctx.userInfo.ctrlByScene,
                openingLine = sceneOpeningLine,
                tagList = ctx.sceneCard?.tagList,
                plotPreviewSection = buildFreeSceneAnchorSection(director.scene)
            )

            val snapshotId = try {
                roomAdventureService.takeSnapshot(userId, roomId, effectiveSceneId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[FreeAdventure] 快照失败（非致命）: ${e.message}")
                null
            }
            emit(mapOf("type" to "snapshot", "snapshotId" to (snapshotId ?: "")))

            if (stopRequested) {
                markContinueTriggerFailedIfStopped(ctx.createdUserMsg, userMessage)
                return@withLock
            }

            var replyText = ""
            var isError = false
            val emitter = StreamingAdventureEmitter(roleName = ctx.outputRoleName)
            try {
                roomAdventureCallService.streamReply(messages, tools, ctx.userInfo).collect { chunk ->
                    emitter.feed(chunk) { cleaned ->
                        emit(mapOf("type" to "chunk", "text" to cleaned))
                    }
                }
                val fullContent = emitter.flush { cleaned ->
                    if (cleaned.isNotEmpty()) emit(mapOf("type" to "chunk", "text" to cleaned))
                }
                if (fullContent.isNotBlank() &&
                    fullContent.length <= CONTENT_FILTERED_REFUSAL_MAX_LEN &&
                    RoomAdventureCallService.isContentFilteredRefusal(fullContent)
                ) {
                    isError = true
                    emit(mapOf("type" to "remove_suffix", "chars" to fullContent.length))
                    replyText = cleanAdventureReply(CONTENT_FILTERED_FALLBACK, ctx.outputRoleName, ctx.memberNames)
                    emit(mapOf("type" to "chunk", "text" to replyText))
                } else if (fullContent.isNotBlank()) {
                    replyText = cleanAdventureReply(fullContent, ctx.outputRoleName, ctx.memberNames)
                } else {
                    isError = true
                    replyText = cleanAdventureReply("冒险引擎暂时无法回应，请稍后重试。", ctx.outputRoleName, ctx.memberNames)
                    emit(mapOf("type" to "chunk", "text" to replyText))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ContentFilteredException) {
                isError = true
                val emittedLen = emitter.getPartialContent().length
                if (emittedLen > 0) emit(mapOf("type" to "remove_suffix", "chars" to emittedLen))
                replyText = cleanAdventureReply(CONTENT_FILTERED_FALLBACK, ctx.outputRoleName, ctx.memberNames)
                emit(mapOf("type" to "chunk", "text" to replyText))
            } catch (e: Exception) {
                if (stopRequested) {
                    try {
                        emitter.flush { cleaned ->
                            if (cleaned.isNotEmpty()) emit(mapOf("type" to "chunk", "text" to cleaned))
                        }
                    } catch (_: Exception) { /* 停止时冲刷失败不影响结束 */ }
                    isError = true
                } else {
                    AppLogger.e(TAG, "[FreeAdventure] 主 LLM 失败: ${e.message}", e)
                    isError = true
                    replyText = cleanAdventureReply("冒险引擎暂时无法回应，请稍后重试。", ctx.outputRoleName, ctx.memberNames)
                    emit(mapOf("type" to "chunk", "text" to replyText))
                }
            }

            if (!stopRequested && replyText.isNotBlank()) {
                if (ctx.isFirstTurn && ctx.playerCache.powerDescription.isNullOrBlank()) {
                    ctx.playerCache.updatePowerDescription("初入此界，尚未展现任何实力")
                }
                val snapshotAtSave = buildPlayerSnapshotFromCache(
                    ctx.playerCache, userId, roomId, effectiveSceneId, emptySet()
                )
                val created = roomDialogueHistoryRepository.create(
                    RoomDialogueHistoryEntity(
                        roomHistoryId = 0,
                        roomId = roomId,
                        userId = userId,
                        roleId = ctx.outputRoleId,
                        roleName = ctx.outputRoleName,
                        roleHeadImg = ctx.outputRoleHeadImg,
                        sceneId = effectiveSceneId,
                        chatNo = chatNo,
                        userDialogue = null,
                        systemDialogue = replyText,
                        summaryContent = null,
                        playerSnapshot = snapshotAtSave.takeIf { it.isNotBlank() },
                        isSuccess = if (isError) FAILURE else SUCCESS,
                        dialogueTime = System.currentTimeMillis(),
                        isSensitive = 0
                    )
                )
                emit(mapOf("type" to "ai_message", "roomHistoryId" to created.roomHistoryId.toString()))
            } else if (stopRequested) {
                markContinueTriggerFailedIfStopped(ctx.createdUserMsg, userMessage)
            }

            AppLogger.d(TAG, "[FreeAdventure] 结束: chatNo=$chatNo, isError=$isError, len=${replyText.length}")
        }
    }

    /** 自由冒险在旧小说 system prompt 前补轻规则与场景设定；小说模式原样返回。 */
    private fun buildSystemPromptForTurn(
        freeMode: Boolean,
        finalSystemPrompt: String,
        ctx: AdventureContext
    ): String {
        if (!freeMode) return finalSystemPrompt
        return buildString {
            append(AgentPromptBuilder.buildFreeAdventureRules())
            append("\n\n")
            append(finalSystemPrompt)
            if (ctx.sceneDescription.isNotBlank()) {
                append("\n\n## 场景设定\n")
                append(ctx.sceneDescription)
            }
        }
    }

    /**
     * 自由冒险场景锚点 → 用户层注入文本。
     *
     * 只给方向（地点/处境/压力/机会/钩子），不给逐句脚本，也不强制主 LLM 执行；
     * B-lite 失败（scene 为空）时返回 null，主 LLM 无锚点照常执行。
     */
    private fun buildFreeSceneAnchorSection(scene: SceneAnchor?): String? {
        if (scene == null) return null
        val hasContent = scene.location.isNotBlank() || scene.situation.isNotBlank() ||
                scene.pressure.isNotBlank() || scene.opportunity.isNotBlank() ||
                scene.hooks.isNotEmpty()
        if (!hasContent) return null
        return buildString {
            append("## 本轮场景锚点（方向参考，不是脚本）\n")
            scene.location.takeIf { it.isNotBlank() }?.let { append("- 地点：$it\n") }
            scene.situation.takeIf { it.isNotBlank() }?.let { append("- 处境：$it\n") }
            scene.pressure.takeIf { it.isNotBlank() }?.let { append("- 压力：$it\n") }
            scene.opportunity.takeIf { it.isNotBlank() }?.let { append("- 机会：$it\n") }
            if (scene.hooks.isNotEmpty()) {
                append("- 可交互钩子：\n")
                scene.hooks.forEach { append("  - $it\n") }
            }
        }.trimEnd()
    }

    /**
     * 「继续下一章」旁白触发被终止（用户点击停止）时的孤儿记录治理。
     *
     * 旁白触发记录（userDialogue=继续下一章，userContentVisible=0，UI 不展示）若保持 is_success=1，
     * 会因无对应成功 AI 回复而在历史中累积为孤儿用户消息（onlySuccess 加载时被当作真实用户输入注入后续报文）。
     * 用户点击停止终止本轮时将其标记为 is_success=0，使其被 onlySuccess 过滤，不再进入后续报文。
     */
    private suspend fun markContinueTriggerFailedIfStopped(
        createdUserMsg: RoomDialogueHistoryEntity,
        userMessage: String
    ) {
        if (!isContinueNextChapterCommand(userMessage)) return
        try {
            roomDialogueHistoryRepository.update(createdUserMsg.copy(isSuccess = FAILURE))
            AppLogger.d(TAG, "「继续下一章」触发被终止，触发记录标记失败: roomHistoryId=${createdUserMsg.roomHistoryId}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "「继续下一章」触发记录标记失败异常: ${e.message}")
        }
    }

    /**
     * Phase 4r 重跑执行体（独立函数防主方法超 JVM 字节码上限）：以上一轮真实正文为输入
     * 同步重跑导演A→B（[RoomAdventureCallService.extractRetryDirector]），有界 240s。
     *
     * @return 非空 [PreTurnDirectorOutcome]=重跑成功（injectedPreviewState 内存注入本轮；
     *         rawPreview+outline 供后台链 merge 落库与 C 意图对账，导演链前置迁移后每轮捕获）；
     *         null=重跑失败（调用方终止本轮，armed 保留，用户再次触发即再重跑）。
     *         ContentFilteredException 不在此捕获——向上传播由调用点置 firstTurnFiltered
     *         （该标志为 adventureReplyStream 局部变量），走 Phase 5 前终止机制。
     */
    /** 回复前置导演链的增强输入（关模式装配；见 [buildPreTurnDirectorSections]）。 */
    private data class PreTurnDirectorSections(
        val dungeonSection: String?,
        val goldenFingerSection: String?,
        val worldOutlineSection: String?,
        val mapDesc: String?
    )

    /**
     * 关模式回复前置导演链的增强输入装配（2026-09-10 导演链前置迁移）：按后台链同款口径读
     * 副本/金手指/全书大纲/势力地图，消除前置链精简口径导致的弧线脱钩。
     *
     * 与后台链的两处刻意差异（均为只读，避免与后台链的写路径竞态）：
     * - 副本只取已 ACTIVE 行，不做 PENDING→ACTIVE 激活——激活需 createdAiRecord.roomHistoryId 作
     *   activatedRound，而前置链执行时本轮 AI 记录尚未创建；激活仍由后台链独占（下一轮前置链即可见）。
     * - 金手指不执行 ensureGoldenFingerForeshadowing 幂等重建，同理留给后台链。
     * 任一路失败降级为 null（fail-open，不阻塞重跑）。
     */
    private suspend fun buildPreTurnDirectorSections(
        roomId: String,
        effectiveSceneId: String,
        ctx: AdventureContext
    ): PreTurnDirectorSections {
        // 副本轮次口径：以场景内最新记录 id 近似本轮（仅影响「已用/剩余轮数」提示文案，
        // 阶段推进真源是后台链按 B 报告 dungeonProgress + createdAiRecord 的代码侧判定）
        val roundHint = ctx.recentHistory.maxOfOrNull { it.roomHistoryId.toLong() } ?: 0L
        val dungeonSection = if (dungeonRepo != null) {
            try {
                dungeonRepo?.getActiveByRoom(roomId)?.let {
                    com.ai.stargglechat.data.util.DungeonPromptBuilder.buildDirectorDungeonSection(it, roundHint)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 4r] 副本节装配失败（本轮空窗）: ${e.message}")
                null
            }
        } else null
        val goldenFingerSection = if (goldenFingerRepo != null) {
            try {
                goldenFingerRepo?.getByRoom(roomId)?.let {
                    com.ai.stargglechat.data.util.GoldenFingerPromptBuilder.buildDirectorSection(it)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 4r] 金手指节装配失败（本轮空窗）: ${e.message}")
                null
            }
        } else null
        val worldOutlineSection = if (worldOutlineRepo != null) {
            try {
                worldOutlineRepo?.getByRoom(roomId)?.let {
                    com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildDirectorOutlineSection(it)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 4r] 全书大纲节装配失败（本轮空窗）: ${e.message}")
                null
            }
        } else null
        val mapDesc = try {
            val maps = roomAdventureService.getMapsByRoomAndScene(roomId, effectiveSceneId)
            val orgLike = maps.filter {
                it.mapScope == "组织" || it.mapDesc?.contains("势力") == true ||
                        it.mapDesc?.contains("<事件>") == true
            }
            val pool = if (orgLike.isNotEmpty()) orgLike else maps.filter { !it.mapDesc.isNullOrBlank() }
            pool.take(5).takeIf { it.isNotEmpty() }?.joinToString("\n") { map ->
                "「${map.mapName}」" + (map.mapDesc?.take(120)?.let { "：$it" } ?: "")
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { null }
        return PreTurnDirectorSections(
            dungeonSection = dungeonSection,
            goldenFingerSection = goldenFingerSection,
            worldOutlineSection = worldOutlineSection,
            mapDesc = mapDesc
        )
    }

    private suspend fun FlowCollector<Map<String, Any?>>.runDirectorRetry(
        userMessage: String,
        userId: String,
        roomId: String,
        ctx: AdventureContext,
        userMainSettings: String?,
        previousChapterPreview: String?,
        previousPlotPreviewState: String?,
        previousPreviewFallback: String?,
        previousNodeIntents: List<String>?,
        foreshadowingSection: String?
    ): RoomAdventureCallService.PreTurnDirectorOutcome? {
        // 重跑输入=最新成功 AI 正文（recentHistory 已按 onlySuccess 过滤且剔除开场白记录，
        // 与 Phase 2.10 latestAiRecord 同口径）；无 AI 正文时回退开场白——开场白=round 0 的
        // AI 回复（与首轮前置链 extractFirstTurnDirector 的 aiReply 口径一致），覆盖
        // 「有用户消息但 AI 正文缺失/已撤回」的房间态，否则 4r 永久失败且异步 LLM 永不被调用
        // （2026-09-10 实测：开关异步模型重试全程报错）。两者皆无（异常态）绝不裸跑主LLM。
        val prevAiReply = resolveRetryBaseAiReply(
            latestReplyText = ctx.recentHistory.lastOrNull { !it.systemDialogue.isNullOrBlank() }?.systemDialogue,
            openingLine = ctx.sceneCard?.openingLine
        )
        if (prevAiReply.isNullOrBlank()) {
            AppLogger.w(TAG, "[Phase 4r] 无上一轮正文且无开场白可作重跑输入，判定重跑失败")
            return null
        }
        // 关模式下本链为每轮主通路：装配后台链同款增强输入（副本/金手指/大纲/势力地图），
        // 防弧线与副本·大纲·金手指脱钩；开模式恢复路径传默认 null 保持精简口径不变
        val preTurnSections = if (!SwitchUtils.directorAsyncAfterMainEnabled) {
            buildPreTurnDirectorSections(roomId, ctx.effectiveSceneId, ctx)
        } else null
        return try {
            withTimeoutOrNull(directorRetryTimeoutMs) {
                roomAdventureCallService.extractRetryDirector(
                    userMessage = userMessage,
                    aiReply = prevAiReply,
                    sceneDescription = ctx.sceneDescription,
                    roomPowerDesc = ctx.sceneCard?.roomPowerDesc?.takeIf { it.isNotBlank() }
                        ?: ctx.roomCard.roomPowerDesc?.takeIf { it.isNotBlank() },
                    tagList = ctx.sceneCard?.tagList,
                    specialContentSupplement = ctx.sceneCard?.specialContentSupplement,
                    userMainSettings = userMainSettings,
                    sceneNpcSummary = ctx.sceneNpcSummary,
                    userStateSummary = ctx.playerCache.toSnapshot(),
                    previousChapterPreview = previousChapterPreview,
                    previousPlotPreviewState = previousPlotPreviewState,
                    previousPreviewFallback = previousPreviewFallback,
                    previousNodeIntents = previousNodeIntents,
                    foreshadowingForDirector = foreshadowingSection,
                    userId = userId,
                    dungeonSection = preTurnSections?.dungeonSection,
                    goldenFingerSection = preTurnSections?.goldenFingerSection,
                    worldOutlineSection = preTurnSections?.worldOutlineSection,
                    mapDesc = preTurnSections?.mapDesc
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ContentFilteredException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 4r] 重跑导演链失败: ${e.message}")
            null
        }
    }

    // ==================== 上下文数据类（Phase 1-3 聚合） ====================

    /**
     * 冒险模式上下文聚合：将 Phase 1-3 加载的所有数据打包传递，
     * 避免 [adventureReplyStream] 方法内局部变量过多导致字节码超限。
     */
    private data class AdventureContext(
        val userId: String,
        val roomId: String,
        val effectiveSceneId: String,
        val chatNo: String,
        val userInfo: UserInfoEntity,
        val roomCard: RoomCardEntity,
        val memberNames: List<String>,
        val isRoleTriggered: Boolean,
        val outputRoleId: String,
        val outputRoleName: String,
        val outputRoleHeadImg: String,
        val createdUserMsg: RoomDialogueHistoryEntity,
        val sceneCard: RoomCardSceneEntity?,
        val sceneDescription: String,
        val sceneSpecialSupplement: String?,
        val playerCache: PlayerStateCache,
        val roomMembersSummary: String,
        val finalSceneMemory: String?,
        val ragContext: String,
        val sceneNpcSummary: String,
        val unintroducedNpcSummary: String,
        val appearedNpcList: String,
        val recentHistory: List<RoomDialogueHistoryEntity>,
        val isFirstTurn: Boolean,
        val recentNpcSupplement: String,
    )

    // ==================== 上下文加载（Phase 1-3） ====================

    /**
     * 加载冒险模式所需的全部上下文数据（原 [adventureReplyStream] Phase 1-3）。
     * 提取为独立方法以避免主方法超出 JVM 字节码上限 (65535)。
     */
    private suspend fun FlowCollector<Map<String, Any?>>.loadAdventureContext(
        userMessage: String,
        userId: String,
        roomId: String,
        effectiveSceneId: String,
        chatNo: String,
        triggeredRoleId: String?,
        triggeredRoleName: String?,
        triggeredRoleHeadImg: String?,
        isTriggerMessage: Boolean,
    ): AdventureContext {
        // 1. 加载上下文
        AppLogger.d(TAG, "[Phase 1] 加载上下文...")
        val userInfo = userInfoRepository.getByUserId(userId)
            ?: throw Exception("用户不存在")
        val roomCard = roomCardRepository.getByRoomId(roomId)
            ?: throw Exception("房间不存在")
        val members = roomMemberRepository.getMembersByRoom(roomId)
        // 允许空成员——用户可进行单人冒险，由 Mark 旁白主导叙事
        if (members.isEmpty()) {
            AppLogger.d(TAG, "[Phase 1] 房间成员为空，进入单人冒险模式")
        }
        AppLogger.d(TAG, "[Phase 1] 完成: userName=${userInfo.userName}, roomName=${roomCard.roomName}, memberCount=${members.size}")

        val isRoleTriggered = !triggeredRoleId.isNullOrBlank()
        val outputRoleId = if (isRoleTriggered) triggeredRoleId else DEFAULT_NARRATOR_ROLE_ID
        val outputRoleName = if (isRoleTriggered) (triggeredRoleName ?: "角色") else DEFAULT_NARRATOR_NAME
        val outputRoleHeadImg = if (isRoleTriggered) (triggeredRoleHeadImg ?: "") else ""
        AppLogger.d(TAG, "[Phase 1] isRoleTriggered=$isRoleTriggered, outputRoleId=$outputRoleId, outputRoleName=$outputRoleName")

        // 1.5 存储用户消息到历史
        AppLogger.d(TAG, "[Phase 1.5] 存储用户消息到 room_dialogue_history...")
        val userMsgEntity = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = null,
            roleName = userInfo.userName,
            roleHeadImg = userInfo.userHeadImg ?: "",
            sceneId = effectiveSceneId,
            chatNo = chatNo,
            userDialogue = userMessage,
            systemDialogue = null,
            isSuccess = SUCCESS,
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0,
            userContentVisible = if (isTriggerMessage) 0 else 1
        )
        val createdUserMsg = roomDialogueHistoryRepository.create(userMsgEntity)
        emit(mapOf("type" to "user_message", "roomHistoryId" to createdUserMsg.roomHistoryId.toString()))
        AppLogger.d(TAG, "[Phase 1.5] 完成: roomHistoryId=${createdUserMsg.roomHistoryId}")

        // 场景卡
        val sceneCard = if (effectiveSceneId.isNotBlank()) {
            roomCardSceneRepository.getSceneById(effectiveSceneId)
        } else null
        val sceneDescription = sceneCard?.dialogueScene ?: ""
        val sceneSpecialSupplement = sceneCard?.specialContentSupplement?.takeIf { it.isNotBlank() }
        AppLogger.d(TAG, "[Phase 1] 场景描述长度: ${sceneDescription.length}, hasSpecialSupplement=${sceneSpecialSupplement != null}")

        // 2. 初始化玩家状态缓存（从最新快照反序列化，首轮用默认值）
        AppLogger.d(TAG, "[Phase 2] 初始化玩家状态缓存...")
        val latestSnapshot = try {
            roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                roomId = roomId, userId = userId,
                orderByAsc = false, onlySuccess = true,
                sceneId = effectiveSceneId, limit = 10
            ).firstOrNull { !it.playerSnapshot.isNullOrBlank() }?.playerSnapshot
        } catch (_: Exception) { null }
        val playerCache = roomAdventureService.initPlayerStateFromSnapshot(roomId, latestSnapshot)
        AppLogger.d(TAG, "[Phase 2] 完成: snapshot=${playerCache.toSnapshot().take(80)}..., cacheAssets=${playerCache.assets.size}")

        // 2.3 预加载房间成员（从 room_map_role_info，替代 get_character_state 工具，减少 tool call 消耗）
        AppLogger.d(TAG, "[Phase 2.3] 预加载房间成员...")
        val roomMembersSummary = try {
            roomAdventureService.buildRoomMembersSummary(roomId, effectiveSceneId)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "预加载房间成员失败: ${e.message}")
            ""
        }
        AppLogger.d(TAG, "[Phase 2.3] 完成: memberSummary长度=${roomMembersSummary.length}")

        // 2.5 加载场景记忆（合并摘要表 + 对话历史 summaryContent，限制 6 条防止上下文膨胀）
        AppLogger.d(TAG, "[Phase 2.5] 加载场景记忆 (max=6)...")
        val finalSceneMemory: String? = try {
            val summaryEntities = roomDialogueHistorySummaryRepository.getRecentSummaries(
                roomId = roomId, userId = userId,
                sceneId = effectiveSceneId, limit = 3
            )
            val fromSummaryTable = summaryEntities
                .mapNotNull { it.systemDialogueSummary?.takeIf { s -> s.isNotBlank() } }
                .distinct()
            // B1: 滑窗（Phase 2.7 limit=HISTORY_WINDOW_LIMIT，减去当前消息与开场白后 ~15 条进窗口）
            // 内的 per-turn summaryContent 已由 buildMessagesArray 槽位展示，若再并入 finalSceneMemory
            // 会重复注入同一批摘要。此处一次查询 limit=30、drop 前 HISTORY_WINDOW_LIMIT 条（滑窗边界），
            // 只保留更早记录的摘要——既去重，又给窗口之外的历史内容腾出槽位。
            val historySummaries = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                roomId = roomId, userId = userId,
                orderByAsc = false, onlySuccess = true,
                sceneId = effectiveSceneId, limit = 30
            ).drop(HISTORY_WINDOW_LIMIT)
                .mapNotNull { it.summaryContent?.takeIf { s -> s.isNotBlank() } }
                .distinct()
            // 合并去重，限制 6 条：摘要表优先在前，对话历史补充到上限
            val merged = (fromSummaryTable + historySummaries).distinct().take(6)
            AppLogger.d(TAG, "[Phase 2.5] 合并记忆: 摘要表=${fromSummaryTable.size}, 历史=${historySummaries.size}, 最终=${merged.size}")
            merged.joinToString("\n").takeIf { it.isNotBlank() }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "获取场景记忆失败: ${e.message}")
            null
        }
        AppLogger.d(TAG, "[Phase 2.5] 完成: hasSceneMemory=${finalSceneMemory != null}, len=${finalSceneMemory?.length ?: 0}")

        // 2.6 已阵亡 NPC 不再单独注入 system prompt
        // —— roleStatus 字段已标记死亡状态，AI 通过 NPC 列表可自行感知

        // 2.7 统一 RAG 语义检索（合并被动+锚定为单次扫描）
        // 先加载 recentHistory 用于构建排除集合（原 Phase 3 前置）
        // 同时查询开场白记录的 ID，用于从滑动窗口中过滤（开场白已永久固定在 messages[2]）
        val (recentHistory, openingHistoryId) = try {
            // limit=17 记录 ≈ 8 回合（每回合 user+AI 两条记录），减去当前用户消息与开场白后 ~16 条，
            // 供 buildMessagesArray 约 8 条 AI 记录：最新 1 条全文 + 最多 7 条摘要
            val rawHistory = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                roomId = roomId, userId = userId,
                orderByAsc = true, onlySuccess = true,
                sceneId = effectiveSceneId, limit = HISTORY_WINDOW_LIMIT
            ).filter { it.roomHistoryId != createdUserMsg.roomHistoryId }
            // 查询开场白记录的 room_history_id（该场景下 userDialogue 为空的首条记录）
            val openingId = roomDialogueHistoryRepository.getMinHistoryIdByRoomScene(
                roomId, effectiveSceneId, userId
            )
            AppLogger.d(TAG, "[Phase 2.7] openingHistoryId=$openingId, rawHistoryCount=${rawHistory.size}")
            // 从滑动窗口中过滤掉开场白记录（已永久固定在 messages[2]，无需占用窗口槽位）
            val filtered = if (openingId != null) {
                rawHistory.filter { it.roomHistoryId != openingId }
            } else rawHistory
            Pair(filtered, openingId)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "获取历史对话失败: ${e.message}")
            Pair(emptyList(), null)
        }
        // 过滤开场白记录后 history 为空 = 首轮对话
        val isFirstTurn = recentHistory.isEmpty() || recentHistory.all { it.userDialogue.isNullOrBlank() }
        // 点名旁白（继续下一章）跳过 RAG 检索：查询键「继续下一章。」无语义（兜底短查询只锚定上轮结尾前200字，
        // 检索方向与 B 本章设计脱节），检索回的记忆大概率与本章无关、纯占注入 token；
        // 旁白的执导依据是 B 报告 + 世界状态节，不依赖按用户输入检索的旧记忆
        val isNarrationTrigger = isContinueNextChapterCommand(userMessage)
        AppLogger.d(TAG, "[Phase 2.7] 统一 RAG 语义检索... (isNarrationTrigger=$isNarrationTrigger)")
        val parsedQuery = if (isNarrationTrigger) {
            RoomAdventureService.ParsedQuery("", "", "", "")
        } else try {
            roomAdventureService.parseQueryEntities(userMessage, roomId, effectiveSceneId, userId)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "查询实体解析失败: ${e.message}")
            RoomAdventureService.ParsedQuery("", "", "", "")
        }
        AppLogger.d(TAG, "[Phase 2.7] 查询实体: npcs=${parsedQuery.npcFilter}, items=${parsedQuery.itemFilter}, loc=${parsedQuery.locationFilter}")
        // 排除已出现在 recentHistory 中的 historyId，避免与 sceneMemory 内容重复
        val ragExcludeIds = recentHistory.map { it.roomHistoryId }.toSet()
        val ragResult = if (isNarrationTrigger) {
            AppLogger.d(TAG, "[Phase 2.7] 点名旁白触发，跳过 RAG 检索")
            RagResult("", emptySet())
        } else try {
            retrieveSimilarDialogues(
                userMessage = userMessage,
                userId = userId,
                roomId = roomId,
                sceneId = effectiveSceneId,
                sceneDescription = sceneDescription,
                parsedQuery = parsedQuery,
                excludeHistoryIds = ragExcludeIds,
                maxResults = 5,
                minSimilarity = RAG_PASSIVE_MIN_SIMILARITY,
                // A1: 最近一轮 AI 正文作为短查询兜底的上下文（"继续/然后呢"时使用）
                fallbackQueryContext = recentHistory
                    .lastOrNull { !it.systemDialogue.isNullOrBlank() }
                    ?.systemDialogue
                    ?.take(200)
            )
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "RAG检索失败: ${e.message}")
            RagResult("", emptySet())
        }
        val ragContext = ragResult.context
        AppLogger.d(TAG, "[Phase 2.7] 完成: ragContext长度=${ragContext.length}")

        // 2.8 预加载当前场景存活 NPC（防止 AI 不知场上 NPC 而重复创建）
        AppLogger.d(TAG, "[Phase 2.8] 预加载场景NPC...")
        // 2.8a 先填充空 roleDesc 的骨架记录（从 role_card.customContent 降级）
        val filledCount = try {
            roomAdventureService.fillEmptyRoleDescs(roomId, effectiveSceneId)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { 0 }
        if (filledCount > 0) AppLogger.d(TAG, "[Phase 2.8a] 填充了 $filledCount 个空 roleDesc")
        val sceneNpcSummary = try {
            roomAdventureService.buildSceneNpcSummary(roomId, effectiveSceneId, includeWithoutMemory = true)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "预加载场景NPC失败: ${e.message}")
            ""
        }
        AppLogger.d(TAG, "[Phase 2.8] 完成: npcSummary长度=${sceneNpcSummary.length}")

        // 2.8b 锚定 RAG 已合并到 Phase 2.7 的统一检索中，不再独立调用

        // 2.8c 未登场NPC推荐：按当前地图模糊匹配 home_map_name，随机推荐 relation_memory 为空的待引入NPC
        AppLogger.d(TAG, "[Phase 2.8c] 未登场NPC推荐...")
        val unintroducedNpcSummary = try {
            roomAdventureService.buildUnintroducedNpcSummary(
                roomId, effectiveSceneId, playerCache.nowMapName
            )
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "未登场NPC推荐失败: ${e.message}")
            ""
        }
        AppLogger.d(TAG, "[Phase 2.8c] 完成: hasUnintroduced=${unintroducedNpcSummary.isNotBlank()}, len=${unintroducedNpcSummary.length}")

        // 2.8d 已登场角色精简列表：随机选取已登场但非 Top-5 活跃的 NPC，仅展示名称和身份
        AppLogger.d(TAG, "[Phase 2.8d] 已登场角色列表...")
        val appearedNpcList = try {
            roomAdventureService.buildAppearedNpcList(roomId, effectiveSceneId)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "已登场角色列表失败: ${e.message}")
            ""
        }
        AppLogger.d(TAG, "[Phase 2.8d] 完成: hasAppearedList=${appearedNpcList.isNotBlank()}, len=${appearedNpcList.length}")

        // 2.9 从上一轮 AI 记录读取 Phase 6.5 提取的交互 NPC，构建补充信息
        AppLogger.d(TAG, "[Phase 2.9] 读取上轮交互NPC补充信息...")
        val recentNpcSupplement: String = try {
            // 找到最近一条有 recentNpcIds 的 AI 记录（且不是首轮）
            val previousRecentNpcIds = recentHistory.findLast {
                it.recentNpcIds != null && it.systemDialogue != null
            }?.recentNpcIds
            if (previousRecentNpcIds.isNullOrBlank()) {
                AppLogger.d(TAG, "[Phase 2.9] 上轮无交互NPC记录")
                ""
            } else {
                // 收集已出现在 4 个 NPC section 中的角色名+codeName（用于去重）
                val excludeNames = buildSet {
                    addAll(members.map { it.roleName })
                    val combined = roomMembersSummary + sceneNpcSummary + unintroducedNpcSummary + appearedNpcList
                    // 提取「角色名」
                    Regex("「([^」]+)」").findAll(combined).forEach {
                        add(it.groupValues[1])
                    }
                    // 提取 [codeName1, codeName2]
                    Regex("\\[([^\\]]+)\\]").findAll(combined).forEach {
                        it.groupValues[1].split(",").map { c -> c.trim() }.filter { c -> c.isNotBlank() }
                            .forEach { c -> add(c) }
                    }
                }
                val supplement = roomAdventureService.buildRecentNpcSupplement(
                    roomId, effectiveSceneId, previousRecentNpcIds, excludeNames
                )
                AppLogger.d(TAG, "[Phase 2.9] 完成: hasSupplement=${supplement.isNotBlank()}, len=${supplement.length}")
                supplement
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 2.9] 交互NPC补充信息构建失败: ${e.message}")
            ""
        }

        return AdventureContext(
            userId = userId,
            roomId = roomId,
            effectiveSceneId = effectiveSceneId,
            chatNo = chatNo,
            userInfo = userInfo,
            roomCard = roomCard,
            memberNames = members.map { it.roleName },
            isRoleTriggered = isRoleTriggered,
            outputRoleId = outputRoleId,
            outputRoleName = outputRoleName,
            outputRoleHeadImg = outputRoleHeadImg,
            createdUserMsg = createdUserMsg,
            sceneCard = sceneCard,
            sceneDescription = sceneDescription,
            sceneSpecialSupplement = sceneSpecialSupplement,
            playerCache = playerCache,
            roomMembersSummary = roomMembersSummary,
            finalSceneMemory = finalSceneMemory,
            ragContext = ragContext,
            sceneNpcSummary = sceneNpcSummary,
            unintroducedNpcSummary = unintroducedNpcSummary,
            appearedNpcList = appearedNpcList,
            recentHistory = recentHistory,
            isFirstTurn = isFirstTurn,
            recentNpcSupplement = recentNpcSupplement,
        )
    }

    // ==================== System Prompt 构建（Phase 4） ====================

    /**
     * 构建冒险模式 system prompt + tools（原 [adventureReplyStream] Phase 4）。
     * 提取为独立方法以避免主方法超出 JVM 字节码上限 (65535)。
     *
     * @return Pair(finalSystemPrompt, tools)
     */
    private suspend fun buildAdventureSystemPrompt(
        ctx: AdventureContext,
        triggeredRoleDescription: String?,
        ctrlByScene: Int,
        sceneOpeningLine: String?,
        composedUserDescription: String,
        userMainSettings: String?,
        sceneCharacterSnapshot: String? = "",
        sceneForeshadowing: String? = null,
        activeForeshadowings: List<ForeshadowingEntity>? = null,
        currentRound: Long = 0L,
        scenePlayerPlan: String? = null,
        latestChapterPreview: String? = null,
        latestPlotPreviewState: String? = null,
        includePlotPreview: Boolean = true,
        // 首轮场景NPC兜底（2026-09-12）：Phase 2.8 早于 3.5b 注册 + 交互记忆门控 → 首轮
        // ctx.sceneNpcSummary 恒空，await 后按无记忆口径重建的非空值经此覆盖注入
        sceneNpcSummaryOverride: String? = null
    ): Pair<String, JSONArray> {
        AppLogger.d(TAG, "[Phase 4] 构建 system prompt + tools... (isRoleTriggered=${ctx.isRoleTriggered})")
        val effectiveSceneDescription = ctx.sceneDescription
        AppLogger.d(TAG, "[Phase 4] isFirstTurn=${ctx.isFirstTurn}, sceneDescLen=${effectiveSceneDescription.length}")
        // 用户核心设定/用户个性设定由调用方（adventureReplyStream）计算后随回合上下文注入用户最新会话，
        // 此处仅接收 userMainSettings 供角色发言分支透传；composedUserDescription（含场景马甲 roleDesc）供旁白分支透传
        AppLogger.d(TAG, "[Phase 4a] userDescription长度=${composedUserDescription.length}, hasUserMainSettings=${!userMainSettings.isNullOrBlank()}")

        AppLogger.d(TAG, "[Phase 4] hasOpeningLine=${sceneOpeningLine != null}, openingLen=${sceneOpeningLine?.length ?: 0}")

        val tools = JSONArray()  // 上下文已全量预加载，不再需要工具查询
        // 世界核心力量体系：优先取 sceneCard（可能为单独场景定制），回退到 roomCard
        val roomPowerDesc = ctx.sceneCard?.roomPowerDesc?.takeIf { it.isNotBlank() }
            ?: ctx.roomCard.roomPowerDesc?.takeIf { it.isNotBlank() }
        // 检查触发角色是否已完成提取（room_map_role_info 中存在且 roleDesc 非空）
        // 已提取的角色详细信息已在「核心NPC设定 [P0]」中展示，无需重复的 NPC 身份设定小节
        val roleAlreadyExtracted = if (ctx.isRoleTriggered) {
            try {
                val roleInfos = roomAdventureService.getRoleInfosByRoomAndScene(ctx.roomId, ctx.effectiveSceneId)
                roleInfos.any { it.roleId == ctx.outputRoleId && !it.roleDesc.isNullOrBlank() }
            } catch (_: Exception) { false }
        } else false

        val systemPrompt = if (ctx.isRoleTriggered) {
            AgentPromptBuilder.buildRoleSpeechSystemPrompt(
                roleName = ctx.outputRoleName,
                roleDescription = triggeredRoleDescription,
                sceneDescription = effectiveSceneDescription,
                sceneMemory = ctx.finalSceneMemory,
                roomMembersSummary = ctx.roomMembersSummary,
                specialContentSupplement = ctx.sceneSpecialSupplement,
                sceneNpcSummary = sceneNpcSummaryOverride ?: ctx.sceneNpcSummary,
                ctrlByScene = ctrlByScene,
                tagList = ctx.sceneCard?.tagList,
                openingLine = sceneOpeningLine,
                userName = ctx.userInfo.userName,
                roomPowerDesc = roomPowerDesc,
                userMainSettings = userMainSettings,
                roleAlreadyExtracted = roleAlreadyExtracted
            )
        } else {
            AgentPromptBuilder.buildAdventureSystemPrompt(
                userName = ctx.userInfo.userName,
                userDescription = composedUserDescription,
                sceneDescription = effectiveSceneDescription,
                sceneMemory = ctx.finalSceneMemory,
                roomMembersSummary = ctx.roomMembersSummary,
                sceneNpcSummary = sceneNpcSummaryOverride ?: ctx.sceneNpcSummary,
                tagList = ctx.sceneCard?.tagList,
                openingLine = sceneOpeningLine,
                roomPowerDesc = roomPowerDesc,
                userMainSettings = userMainSettings,
                // 9 类回合级动态上下文（旁白模式注入 system prompt；角色发言模式经 buildTurnContext）
                specialContentSupplement = ctx.sceneSpecialSupplement,
                characterSnapshot = sceneCharacterSnapshot,
                foreshadowing = sceneForeshadowing,
                foreshadowingEntities = activeForeshadowings,
                currentRound = currentRound,
                chapterPreview = latestChapterPreview,
                plotPreviewState = latestPlotPreviewState,
                includePlotPreview = includePlotPreview,
                playerPlan = scenePlayerPlan
            )
        }
        // 4b. 将 RAG 检索结果注入 system prompt（被动 + 主动锚定）
        // 4c. 加载 NPC 滑动窗口记忆
        val npcMemorySection = buildNpcMemorySection(ctx.roomId, ctx.effectiveSceneId, ctx.userId)
        // 4d. 世界地图结构已停止注入主LLM（2026-09-11 用户裁决）：地图树（含 Lv/描述）与 RAG 记忆、
        // 场景NPC、回合上下文三处地点信息来源重叠，整棵树占 token 且易把地点名当既定清单写进正文；
        // 正文地点由用户指令/剧情指导决定，需要新地图时 6.5d 对账照常建档（机制不依赖本注入）。
        // 回滚 = 取消下方注释并恢复 finalSystemPrompt 里的 mapNameList 段（buildMapNameList 保持可用）。
        // val mapNameList = try {
        //     roomAdventureService.buildMapNameList(ctx.roomId, ctx.effectiveSceneId)
        // } catch (e: CancellationException) { throw e
        // } catch (e: Exception) {
        //     AppLogger.w(TAG, "加载地图列表失败: ${e.message}")
        //     ""
        // }

        val finalSystemPrompt = buildString {
            append(systemPrompt)
            if (npcMemorySection.isNotBlank()) {
                append("\n")
                append(npcMemorySection)
            }
            if (ctx.unintroducedNpcSummary.isNotBlank()) {
                append("\n")
                append(ctx.unintroducedNpcSummary)
            }
            if (ctx.appearedNpcList.isNotBlank()) {
                append("\n")
                append(ctx.appearedNpcList)
            }
            if (ctx.recentNpcSupplement.isNotBlank()) {
                append("\n")
                append(ctx.recentNpcSupplement)
            }
            // [STATE] 标记指南始终追加在最末尾，确保注意力锚效应最强
            append("\n\n")
            append(AgentPromptBuilder.buildStateGuides(isRoleSpeech = ctx.isRoleTriggered, tagList = ctx.sceneCard?.tagList))
        }
        return Pair(finalSystemPrompt, tools)
    }

    /**
     * 老旧记忆总结（冒险模式自包含）：对"世界观基础 + 事件时间线 + 现有故事记忆 + 最新对话"
     * 增量累积生成"故事进展记忆"并写入 room_dialogue_history_summary 表。
     *
     * 由 [adventureReplyStream] Phase 6.5f 每轮回复后自动触发，替代已废弃的
     * RoomAIService.summarizeConversation 的 adventure 分支。忠实保留原三层记忆 prompt、
     * [EVENTS]/[SUMMARY] 文本格式、事件 FIFO 与位置一致性验证，不改变 LLM 输出契约。
     *
     * @param minDialogueCount 触发总结所需的最小成功对话记录数（超出后才会总结）
     */
    suspend fun summarizeAdventureMemory(
        roomId: String,
        userId: String,
        sceneId: String?,
        minDialogueCount: Int = 5
    ) {
        val validSceneId = sceneId?.takeIf { it.isNotBlank() && it != "null" }
        withContext(Dispatchers.IO) {
            try {
                // 1. 预读最新总结（仅用于游标与现有记忆；权威并发防护在下文锁内进行）
                val latestSummary = roomDialogueHistorySummaryRepository.getLatestByRoomAndUser(
                    roomId, userId, validSceneId
                )
                val lastSummarizedId = latestSummary?.roomHistoryId?.toIntOrNull()

                // 2. COUNT 阈值（避免全量加载）
                val totalCount = roomDialogueHistoryRepository.countDialoguesByRoomAndUser(
                    roomId, userId, onlySuccess = true, sceneId = validSceneId
                )
                if (totalCount <= minDialogueCount) return@withContext

                // 3. 三层记忆上下文
                // Tier 0: 世界观基础（不可变）
                val sceneCard = if (!validSceneId.isNullOrBlank()) {
                    try { roomCardSceneRepository.getSceneById(validSceneId) } catch (_: Exception) { null }
                } else null
                if (roomCardRepository.getByRoomId(roomId) == null) return@withContext
                val worldFoundation = sceneCard?.dialogueScene?.takeIf { it.isNotBlank() } ?: ""

                // Tier 1: 事件时间线（不可变，逐条累积）
                val existingEvents = roomDialogueEventRepository.getEventsForSummary(roomId, userId)

                // Tier 2: 现有叙事摘要（连续性参考，如矛盾以事件时间为准）
                val existingMemory = latestSummary?.systemDialogueSummary?.takeIf { it.isNotBlank() } ?: ""

                // 4. 加载需要总结的新对话
                val dialoguesToSummarize: List<RoomDialogueHistoryEntity>
                if (lastSummarizedId == null) {
                    dialoguesToSummarize = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId, userId, orderByAsc = true, onlySuccess = true,
                        sceneId = validSceneId, limit = minDialogueCount
                    )
                } else {
                    val newDialogues = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId, userId, orderByAsc = true, onlySuccess = true,
                        sceneId = validSceneId, limit = 50
                    ).filter { it.roomHistoryId > lastSummarizedId }
                    if (newDialogues.size <= minDialogueCount) return@withContext
                    dialoguesToSummarize = newDialogues.take(minDialogueCount)
                }

                // 5. 构建对话文本
                val userInfo = userInfoRepository.getByUserId(userId) ?: return@withContext
                val dialogueText = dialoguesToSummarize.map { record ->
                    val builder = StringBuilder()
                    // 「继续下一章」等旁白控制指令为 UI 触发残留，非真实剧情内容，不进入摘要
                    if (!record.userDialogue.isNullOrBlank() && !isContinueNextChapterCommand(record.userDialogue)) {
                        builder.appendLine("${userInfo.userName}（用户）：${record.userDialogue}")
                    }
                    if (!record.systemDialogue.isNullOrBlank()) {
                        // 旁白记录标注"场景正文"而非角色（防摘要把 Mark 记成故事内角色，摘要回流历史二次污染）
                        if (RoomAdventureCallService.isNarratorSpeaker(record.roleName)) {
                            builder.appendLine("场景正文：${record.systemDialogue}")
                        } else {
                            val speaker = record.roleName.ifBlank { "当前场景" }
                            builder.appendLine("$speaker（角色）：${record.systemDialogue}")
                        }
                    }
                    builder.toString()
                }.joinToString("\n")

                // 6. 构建三层 prompt（忠实移植自 RoomAIService.summarizeConversation 冒险分支）
                val maxChars = 1000
                val systemContent = "你是一个冒险故事记录员。请严格按照用户提供的格式要求输出，不要添加额外评论。"
                val prompt = buildString {
                    if (worldFoundation.isNotBlank()) {
                        appendLine("# 世界观基础（不变的事实，不得违背）")
                        appendLine("<world_foundation>")
                        appendLine(worldFoundation)
                        appendLine("</world_foundation>")
                        appendLine()
                    }
                    if (existingEvents.isNotBlank()) {
                        appendLine("# 已确认的事件时间线（以下是已发生的事实，核心信息必须保留）")
                        appendLine("<event_timeline>")
                        appendLine(existingEvents)
                        appendLine("</event_timeline>")
                        appendLine()
                    }
                    if (existingMemory.isNotBlank()) {
                        appendLine("# 现有故事记忆（仅供连续性参考，如与事件时间线矛盾以事件时间线为准）")
                        appendLine("<current_memory>")
                        appendLine(existingMemory)
                        appendLine("</current_memory>")
                        appendLine()
                    }
                    appendLine("# 最新对话内容")
                    appendLine("<new_dialogues>")
                    appendLine(dialogueText)
                    appendLine("</new_dialogues>")
                    appendLine()
                    appendLine("请完成两个任务：")
                    appendLine()
                    appendLine("任务一：从最新对话中提取关键事件")
                    appendLine("每条事件一行，格式：- 事件描述 | 地点变更 | 物品变化 | 任务进展")
                    appendLine("只记录有明确变化的事件，不记录对话中的闲聊、猜测或未发生的事。")
                    appendLine("每条事件不超过80字。如果最新对话中没有值得记录的事件，输出 - 无新事件")
                    appendLine()
                    appendLine("任务二：生成更新的故事进展记忆")
                    appendLine("要求：")
                    appendLine("- 世界观基础是不变的事实，不得违背")
                    if (existingEvents.isNotBlank()) {
                        appendLine("- 事件时间线中的每个事件的核心信息必须保留（不得遗漏或扭曲）")
                    }
                    if (existingMemory.isNotBlank()) {
                        appendLine("- 现有故事记忆仅供连续性参考，如与事件时间线矛盾，一律以事件时间线为准")
                    }
                    appendLine("- 新对话内容中，如果存在内部矛盾，优先采用更具体、更直接的信息")
                    appendLine("- 信息密度优先：输出高密度事实条目，短小精悍，不考虑语句通顺")
                    appendLine("- 每条一行，以「- 」开头，一条只记录一个事实；禁止完整长句、禁止连接词、禁止场景铺陈、禁止情绪渲染")
                    appendLine("- 地点用固定格式「位置：X」；物品增减用「获得：X」或「失去：X」；任务进展用「任务：X」")
                    appendLine("- 必须覆盖：关键事件、位置变化、获得或失去的物品、任务进展、重要的世界状态变化、人物关系变化")
                    appendLine("- 示例：")
                    appendLine("- 位置：客栈大厅")
                    appendLine("- 获得：黑铁钥匙")
                    appendLine("- 任务：护送商队至北山")
                    appendLine("- 与李铁匠结怨")
                    appendLine("- 不超过${maxChars}字")
                    appendLine()
                    appendLine("输出格式（严格遵守）：")
                    appendLine("[EVENTS]")
                    appendLine("- 事件内容...")
                    appendLine("[SUMMARY]")
                    appendLine("直接输出事实条目，不要输出标题行")
                }

                // 7. 原子临界区：权威并发防护 + 超时恢复 + 创建占位记录 + 标记精炼中
                //    锁内重新读取 latest，避免"检查 isRefined → 创建占位"的 TOCTOU 竞态：
                //    同一 (userId, roomId) 的第二次触发在锁内看到 isRefined=="2" 后直接跳过。
                val lastDialogue = dialoguesToSummarize.last()
                val created = memorySummaryLocks.computeIfAbsent(lockKey(userId, roomId)) { Mutex() }
                    .withLock {
                        val fresh = roomDialogueHistorySummaryRepository.getLatestByRoomAndUser(
                            roomId, userId, validSceneId
                        )
                        if (fresh?.isRefined == "2") {
                            val isStale = (System.currentTimeMillis() - fresh.updatedAt) > MEMORY_SUMMARY_STALE_MS
                            if (!isStale) {
                                AppLogger.d(TAG, "[Memory] 已有进行中的总结任务，跳过")
                                return@withContext
                            }
                            // 超时未完成的进行中记录（上次运行被中断）→ 重置为失败，允许本轮重试
                            AppLogger.w(TAG, "[Memory] 检测到超时未完成的总结记录，重置为失败重试")
                            roomDialogueHistorySummaryRepository.updateSummary(fresh.copy(isRefined = "3"))
                        }
                        roomDialogueHistorySummaryRepository.createSummary(
                            RoomDialogueHistorySummaryEntity(
                                dialogueSummaryId = "",
                                roomId = roomId,
                                userId = userId,
                                roomHistoryId = lastDialogue.roomHistoryId.toString(),
                                chatNo = lastDialogue.chatNo,
                                sceneId = validSceneId,
                                systemDialogueSummary = "",
                                isRefined = "0"
                            )
                        ).also { roomDialogueHistorySummaryRepository.updateSummary(it.copy(isRefined = "2")) }
                    }

                // 8. 调用 AI 总结
                val rawResponse = try {
                    roomAdventureCallService.summarizeConversationMemory(
                        systemContent = systemContent,
                        prompt = prompt,
                        maxTokens = 1500,
                        temperature = 0.9,
                        userId = userId
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.e(TAG, "[Memory] 总结调用失败: ${e.message}")
                    roomDialogueHistorySummaryRepository.updateSummary(created.copy(isRefined = "3"))
                    return@withContext
                }
                if (rawResponse.isBlank()) {
                    AppLogger.e(TAG, "[Memory] 总结调用返回为空")
                    roomDialogueHistorySummaryRepository.updateSummary(created.copy(isRefined = "3"))
                    return@withContext
                }

                // 9. 解析 LLM 响应
                val (newEvents, summaryContent) = parseMemoryResponse(rawResponse, maxChars)

                // 10. 存储事件日志（FIFO）
                if (newEvents.isNotEmpty()) {
                    try {
                        val eventEntities = newEvents.map { eventText ->
                            RoomDialogueEventEntity(
                                eventId = roomDialogueEventRepository.nextId(),
                                roomId = roomId,
                                userId = userId,
                                sceneId = validSceneId,
                                eventText = eventText,
                                sourceHistoryId = lastDialogue.roomHistoryId.toString()
                            )
                        }
                        roomDialogueEventRepository.appendEvents(eventEntities, roomId, userId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Memory] 事件日志存储失败: ${e.message}")
                    }
                }

                // 11. 位置一致性验证（冒险模式）
                val finalSummary = verifySummaryAgainstState(
                    summary = summaryContent,
                    userId = userId,
                    roomId = roomId,
                    sceneId = validSceneId
                )

                // 12. 更新总结为已完成
                roomDialogueHistorySummaryRepository.updateSummary(
                    created.copy(systemDialogueSummary = finalSummary, isRefined = "1")
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.e(TAG, "[Memory] 总结失败", e)
            }
        }
    }

    /**
     * 轻量级验证：检查叙述性摘要是否与结构化冒险状态矛盾。
     * 使用正则匹配进行快速检查，不发起额外的 LLM 调用（忠实移植自 RoomAIService.verifySummaryAgainstState）。
     */
    private suspend fun verifySummaryAgainstState(
        summary: String,
        userId: String,
        roomId: String,
        sceneId: String?
    ): String {
        if (sceneId.isNullOrBlank()) return summary
        try {
            val state = roomAdventureService.getUserFullState(userId, roomId, sceneId) ?: return summary
            val adventure = state["adventure"] as? Map<*, *> ?: return summary
            val currentMap = adventure["now_map_id"] as? String ?: return summary

            // 匹配地点：兼容旧叙事散文动词模式 + 新高密度事实条目「位置：X」
            val mentionedLocations = extractMentionedLocations(summary)

            val corrections = mutableListOf<String>()
            for (mentioned in mentionedLocations.distinct()) {
                if (mentioned.isNotBlank() &&
                    !currentMap.contains(mentioned) &&
                    !mentioned.contains(currentMap)
                ) {
                    corrections.add("提及位置「$mentioned」与记录「$currentMap」不一致")
                }
            }

            if (corrections.isNotEmpty()) {
                return "$summary\n[注：${corrections.joinToString("；")}]"
            }
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Memory] 总结验证失败: ${e.message}")
        }
        return summary
    }

    /**
     * 后台异步处理：摘要生成、RAG向量化、NPC对账、资产对账、世界状态对账。
     * 从 [adventureReplyStream] 的 Phase 6.5 提取，避免主方法超出 JVM 字节码上限 (65535)。
     */
    /**
     * 副本进度推进（代码侧对账 B 报告 dungeonProgress，以正文已发生事实为判定依据）：
     * stage_cleared → 阶段指针+1（最后阶段的 cleared 不推进，交由 final_cleared 判终局）；
     * final_cleared → 完成判定：roundsUsed < 3 的提前宣告视为误报忽略并告警，
     * 否则置 COMPLETED——同轮 Phase 7 发现无未完结副本即触发下一副本生成（完成触发闭环）。
     * 自 [launchBackgroundTasks] 外提为独立函数（JVM 64KB 方法上限，导演链迁移加参触顶）。
     */
    private suspend fun advanceDungeonProgress(
        plotPreviewState: String,
        roomId: String,
        dungeonCurrentRound: Long
    ) {
        val repo = dungeonRepo ?: return
        if (plotPreviewState.isBlank()) return
        try {
            val dungeonProgress = JSONObject(plotPreviewState).optString("dungeonProgress")
            if (dungeonProgress.isNotBlank()) {
                val dungeon = repo.getActiveByRoom(roomId)
                if (dungeon != null) {
                    when (dungeonProgress) {
                        "stage_cleared" -> {
                            val stageCount = dungeon.stageList().size
                            if (dungeon.currentStageIndex < stageCount - 1) {
                                repo.update(dungeon.copy(
                                    currentStageIndex = dungeon.currentStageIndex + 1,
                                    updatedAt = System.currentTimeMillis()
                                ))
                                AppLogger.d(TAG, "[副本] 阶段推进: 「${dungeon.title}」第${dungeon.currentStageIndex + 1}/${stageCount}阶段已完成 → 进入下一阶段")
                            } else {
                                AppLogger.d(TAG, "[副本] 阶段已全部完成，stage_cleared 不再推进（等待 final_cleared）")
                            }
                        }
                        "final_cleared" -> {
                            val roundsUsed = dungeon.activatedRound
                                ?.let { (dungeonCurrentRound - it).coerceAtLeast(0).toInt() } ?: 0
                            if (roundsUsed < 3) {
                                AppLogger.w(TAG, "[副本] 疑似提前宣告 final_cleared（激活仅 $roundsUsed 轮），忽略本轮判定")
                            } else {
                                repo.update(dungeon.copy(
                                    status = "COMPLETED",
                                    roundsUsed = roundsUsed,
                                    updatedAt = System.currentTimeMillis()
                                ))
                                AppLogger.d(TAG, "[副本] 副本完成: 「${dungeon.title}」目标=${dungeon.finalGoal}，用时${roundsUsed}轮（预算${dungeon.roundBudget}轮）")
                            }
                        }
                        // "ontrack" 或未知值：不处理
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[副本] 进度推进失败: ${e.message}")
        }
    }

    /**
     * 6.5a+ 结构化伏笔持久化：去重 → 分类配额（长线2/普通3/名场面1/盟约1/金手指1）→
     * 全局间距（名场面/盟约/金手指豁免）→ 实体写入与升级链挂接 → 回收闭环（证据门 RESOLVED）→
     * 伪回收检测。自 [launchBackgroundTasks] 外提为独立函数（JVM 64KB 方法上限，导演链迁移加参触顶）。
     */
    private suspend fun persistDirectorForeshadowings(
        foreshadowingItems: List<RoomAdventureCallService.ForeshadowingItem>,
        roomId: String,
        effectiveSceneId: String,
        createdAiRecord: RoomDialogueHistoryEntity,
        replyText: String
    ) {
        val foreshadowingRepo = foreshadowingRepo ?: return
        if (foreshadowingItems.isEmpty()) return
        try {
            val dialogueRound = createdAiRecord.roomHistoryId.toLong()
            // 伏笔链关联 + 去重：处理 escalated_from_hint
            // 读取当前DB中的活跃伏笔用于链匹配和去重
            val currentActive = try {
                foreshadowingRepo.getActiveForeshadowings(roomId, effectiveSceneId)
            } catch (_: Exception) { emptyList() }

            // 去重：检查新伏笔是否与已有活跃伏笔内容高度相似
            // 相似判定：任一方的content包含另一方（忽略大小写），表示同一plot point
            val dedupedItems = mutableListOf<RoomAdventureCallService.ForeshadowingItem>()
            val duplicateExistingIds = mutableListOf<String>()
            for (item in foreshadowingItems) {
                val duplicate = currentActive.find { existing ->
                    existing.content.contains(item.content, ignoreCase = true) ||
                            item.content.contains(existing.content, ignoreCase = true)
                }
                if (duplicate != null) {
                    // 已存在：更新 lastReferencedRound，不重复创建
                    duplicateExistingIds.add(duplicate.foreshadowId)
                    AppLogger.d(TAG, "[Phase 6.5a+] 伏笔去重: '${item.content.take(20)}' 已存在(${duplicate.foreshadowId})，跳过创建")
                } else {
                    dedupedItems.add(item)
                }
            }
            // 逐条更新重复伏笔的 lastReferencedRound
            if (duplicateExistingIds.isNotEmpty()) {
                for (dupId in duplicateExistingIds) {
                    try {
                        foreshadowingRepo.updateLastReferencedRound(dupId, dialogueRound)
                    } catch (_: Exception) {}
                }
            }
            AppLogger.d(TAG, "[Phase 6.5a+] 伏笔去重结果: ${foreshadowingItems.size}条 → ${dedupedItems.size}条新增")

            // ── 密度控制：长线/普通/名场面/盟约伏笔独立配额，防止伏笔泛滥且长线不垄断容量 ──
            val MAX_LONG_LINE_FORES = 2   // 长线伏笔（W-MYSTERY/C-SECRET/P-GROWTH）：慢回收从严
            val MAX_NORMAL_FORES = 3      // 普通伏笔（E-THREAT/R-TENSION/I-CLUE/A-BOON）：快回收放宽
            val MAX_MID_LINE_FORES = 1    // 名场面伏笔（M-CLIMAX）：情感温度线独立单槽
            val MAX_ALLY_FORES = 1        // 助力盟约（A-ALLY）：盟约经营线独立单槽
            val MAX_GOLDEN_FINGER_FORES = 1 // 金手指来历线（A-GOLD）：room 级常态唯一，独立单槽
            val MIN_SPACING_ROUNDS = 2L
            var quotaBlocked = false      // 本批是否有伏笔被配额拦截（用于诊断日志）

            if (dedupedItems.isNotEmpty()) {
                // 规则1: 分类配额——某类已达上限则该类禁止新增，其余类不受影响（长线/名场面/盟约不挤占普通）
                val activeLongLine = currentActive.count { ForeshadowingPressure.isLongLineType(it.foreshadowType) }
                val activeMidLine = currentActive.count { ForeshadowingPressure.isMidLineType(it.foreshadowType) }
                val activeAlly = currentActive.count { ForeshadowingPressure.isAllianceType(it.foreshadowType) }
                val activeGoldenFinger = currentActive.count { ForeshadowingPressure.isGoldenFingerType(it.foreshadowType) }
                val activeNormal = currentActive.size - activeLongLine - activeMidLine - activeAlly - activeGoldenFinger
                var longLineAccepted = 0
                var normalAccepted = 0
                var midLineAccepted = 0
                var allyAccepted = 0
                var goldenFingerAccepted = 0
                val quotaFiltered = mutableListOf<RoomAdventureCallService.ForeshadowingItem>()
                for (item in dedupedItems) {
                    when {
                        ForeshadowingPressure.isGoldenFingerType(item.type) -> {
                            // A-GOLD 仅代码侧注册（导演 B 禁埋），防御分支：C 误报类型时按独立单槽拦截
                            if (activeGoldenFinger + goldenFingerAccepted < MAX_GOLDEN_FINGER_FORES) {
                                goldenFingerAccepted++
                                quotaFiltered.add(item)
                            } else {
                                quotaBlocked = true
                                AppLogger.d(TAG, "[Phase 6.5a+] 金手指来历线配额已满($activeGoldenFinger/$MAX_GOLDEN_FINGER_FORES)，跳过: ${item.content.take(20)}")
                            }
                        }
                        ForeshadowingPressure.isLongLineType(item.type) -> {
                            if (activeLongLine + longLineAccepted < MAX_LONG_LINE_FORES) {
                                longLineAccepted++
                                quotaFiltered.add(item)
                            } else {
                                quotaBlocked = true
                                AppLogger.d(TAG, "[Phase 6.5a+] 长线伏笔配额已满($activeLongLine/$MAX_LONG_LINE_FORES)，跳过新增: ${item.content.take(20)}")
                            }
                        }
                        ForeshadowingPressure.isMidLineType(item.type) -> {
                            if (activeMidLine + midLineAccepted < MAX_MID_LINE_FORES) {
                                midLineAccepted++
                                quotaFiltered.add(item)
                            } else {
                                quotaBlocked = true
                                AppLogger.d(TAG, "[Phase 6.5a+] 名场面伏笔配额已满($activeMidLine/$MAX_MID_LINE_FORES)，跳过新增: ${item.content.take(20)}")
                            }
                        }
                        ForeshadowingPressure.isAllianceType(item.type) -> {
                            if (activeAlly + allyAccepted < MAX_ALLY_FORES) {
                                allyAccepted++
                                quotaFiltered.add(item)
                            } else {
                                quotaBlocked = true
                                AppLogger.d(TAG, "[Phase 6.5a+] 助力盟约配额已满($activeAlly/$MAX_ALLY_FORES)，跳过新增: ${item.content.take(20)}")
                            }
                        }
                        else -> {
                            if (activeNormal + normalAccepted < MAX_NORMAL_FORES) {
                                normalAccepted++
                                quotaFiltered.add(item)
                            } else {
                                quotaBlocked = true
                                AppLogger.d(TAG, "[Phase 6.5a+] 普通伏笔配额已满($activeNormal/$MAX_NORMAL_FORES)，跳过新增: ${item.content.take(20)}")
                            }
                        }
                    }
                }
                dedupedItems.clear()
                dedupedItems.addAll(quotaFiltered)

                // 规则2: 距上次埋笔不足2轮 → 跳过，给用户留出自由探索时间（全局间距，跨类别）；
                // 名场面伏笔（M-CLIMAX）豁免——独立单槽不会泛滥，保证情感温度线可即时埋下；
                // 盟约伏笔（A-ALLY）同豁免——全局间距取全类别最近埋笔轮，新势力入场当轮常已埋威胁伏笔，
                // 不豁免则「前2-3轮默认埋1条助力」在首轮即被静默拦截（埋设时机口径形同虚设）；
                // 金手指来历线（A-GOLD）同豁免——代码侧注册不占导演埋设名额，节奏由回收排期控制
                val spacingBlocked = dedupedItems.filterNot {
                    ForeshadowingPressure.isMidLineType(it.type) ||
                            ForeshadowingPressure.isAllianceType(it.type) ||
                            ForeshadowingPressure.isGoldenFingerType(it.type)
                }
                if (spacingBlocked.isNotEmpty()) {
                    val lastPlantedRound = currentActive.maxOfOrNull { it.plantedRound } ?: 0L
                    val spacing = dialogueRound - lastPlantedRound
                    if (spacing < MIN_SPACING_ROUNDS) {
                        AppLogger.d(TAG, "[Phase 6.5a+] 伏笔间距控制: 距上次埋笔仅${spacing}轮(需≥${MIN_SPACING_ROUNDS}轮)，跳过${spacingBlocked.size}条非名场面新增")
                        dedupedItems.removeAll(spacingBlocked.toSet())
                    }
                }
            }

            if (dedupedItems.isEmpty()) {
                // 全量去重或密度控制拦截，无新增伏笔，跳过写入
                val reason = when {
                    quotaBlocked -> "配额满"
                    foreshadowingItems.isNotEmpty() -> "已去重"
                    else -> "无新增"
                }
                AppLogger.d(TAG, "[Phase 6.5a+] 无新增伏笔($reason)，跳过结构化伏笔写入")
            } else {
                val entities = dedupedItems.map { item ->
                    com.ai.stargglechat.data.local.entity.adventure.ForeshadowingEntity(
                        foreshadowId = snowflakeIdGenerator.nextIdString(),
                        roomId = roomId,
                        sceneId = effectiveSceneId,
                        content = item.content,
                        // 完整设定副本：仅新埋伏笔由调用 C 生成；空则存 NULL，兑现时该条只能按勾子本身推进
                        fullText = item.fullCopy.takeIf { it.isNotBlank() },
                        foreshadowType = item.type,
                        plantedRound = dialogueRound,
                        relatedEntities = item.relatedEntities.takeIf { it.isNotBlank() },
                        roomHistoryId = createdAiRecord.roomHistoryId,
                        urgencyLevel = item.urgency.coerceIn(0, 10)
                    )
                }
                val entitiesWithChain = entities.map { newEntity ->
                    val hint = dedupedItems
                        .find { it.content == newEntity.content }
                        ?.escalatedFromHint
                    if (!hint.isNullOrBlank() && currentActive.isNotEmpty()) {
                        val parentFs = currentActive.find {
                            it.content.contains(hint, ignoreCase = true) ||
                                    hint.contains(it.content, ignoreCase = true)
                        }
                        if (parentFs != null) {
                            try {
                                foreshadowingRepo.updateEscalation(parentFs.foreshadowId, newEntity.foreshadowId)
                                AppLogger.d(TAG, "[Phase 6.5a+] 伏笔链: ${parentFs.content.take(20)} → ${newEntity.content.take(20)}")
                            } catch (_: Exception) {}
                            newEntity.copy(parentForeshadowId = parentFs.foreshadowId)
                        } else newEntity
                    } else newEntity
                }
                foreshadowingRepo.deleteByHistoryId(createdAiRecord.roomHistoryId)
                foreshadowingRepo.saveForeshadowings(entitiesWithChain)
                AppLogger.d(TAG, "[Phase 6.5a+] 结构化伏笔已保存: ${entitiesWithChain.size}条")
            }

            // ── 回收闭环：本轮被调用C判定"已失效/已回收"的旧活跃伏笔标记 RESOLVED ──
            // 现有写入路径纯追加，已回收伏笔若不移出 ACTIVE，导演会重复排期、正文会重复看到。
            // 守卫：仅当本轮 foreshadowingItems 非空（调用C确实管理了伏笔集合）时执行，防提取失败误删；
            // 升级链已把父级移出 ACTIVE（ESCALATED_TO），此处自动跳过。
            try {
                val stillActiveAfterWrite = foreshadowingRepo.getActiveForeshadowings(roomId, effectiveSceneId)
                val currentNewContents = foreshadowingItems.map { it.content }
                for (existing in stillActiveAfterWrite) {
                    // 盟约线（A-ALLY）跳过自动 RESOLVED：其关联实体（宗门/长老名）几乎每轮出现在正文，
                    // C（flash）漏报一次即被误判回收——30轮盟约长线只允许走自然 FADE 或显式回收。
                    // 金手指来历线（A-GOLD）同跳过：回收唯一真源=unlock 载荷（代码侧推进揭露进度），
                    // C 漏报/误判不得提前终结来历线
                    if (ForeshadowingPressure.isAllianceType(existing.foreshadowType) ||
                        ForeshadowingPressure.isGoldenFingerType(existing.foreshadowType)
                    ) continue
                    val matched = currentNewContents.any { newContent ->
                        existing.content.contains(newContent, ignoreCase = true) ||
                                newContent.contains(existing.content, ignoreCase = true)
                    }
                    // 证据门：仅当本轮正文实际提及该伏笔的关联实体时才允许自动 RESOLVED，
                    // 防止调用C漏报/改写导致仍活跃的伏笔被误判为已回收。
                    // 保守策略：无关联实体或正文未命中的，保持 ACTIVE 走自然 FADE 过期。
                    val entityEvidence = existing.relatedEntities
                        ?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
                        ?.any { replyText.contains(it, ignoreCase = true) } == true
                    if (!matched && entityEvidence) {
                        foreshadowingRepo.updateStatus(
                            existing.foreshadowId, "RESOLVED", dialogueRound, "FULL",
                            "正文命中关联实体，判定已回收"
                        )
                        AppLogger.d(TAG, "[Phase 6.5a+] 伏笔回收闭环: '${existing.content.take(20)}' → RESOLVED（正文命中关联实体）")
                    }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 6.5a+] 伏笔回收闭环失败: ${e.message}")
            }

            // 伪回收检测
            for (item in foreshadowingItems) {
                val relatedEnts = item.relatedEntities.split(",").map { it.trim() }.filter { it.isNotBlank() }
                if (relatedEnts.isNotEmpty() && relatedEnts.none { replyText.contains(it, ignoreCase = true) }) {
                    AppLogger.w(TAG, "[Phase 6.5a++] 疑似伪回收: '${item.content.take(30)}'关联实体均未出现在本轮正文")
                }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 6.5a+] 结构化伏笔保存失败: ${e.message}")
        }
    }

    /**
     * 6.5d 世界状态对账应用：资产/技能/生命/财富/实力/社会资本/任务/地图/身份/称号/位置变更
     * 应用到 playerCache + DB（首轮资产/财富/实力三段由 6.5c 处理则跳过，避免与 extractWorldFoundation 竞态）。
     * 自 [launchBackgroundTasks] 外提为独立函数（JVM 64KB 方法上限，导演链迁移加参触顶）。
     */
    private suspend fun applyWorldStateChanges(
        worldChanges: RoomAdventureCallService.WorldStateChanges,
        playerCache: PlayerStateCache,
        userId: String,
        roomId: String,
        effectiveSceneId: String,
        firstTurnExtractionDone: Boolean
    ) {
        if (worldChanges.isEmpty) {
            AppLogger.d(TAG, "[Phase 6.5d] 无状态变更")
            return
        }
        // 查询当前资产用于去重（从 cache，不再读旧表）
                    val existingNames = playerCache.assets.map { it.name.lowercase() }.toSet()

                    // 统计
                    var gainedCount = 0; var removedCount = 0; var skillCount = 0
                    var healthCount = 0; var currencyCount = 0; var powerCount = 0; var taskCount = 0; var socialCount = 0

                    // ── 1. 资产获得（首轮 6.5c 已处理则跳过）──
                    if (!firstTurnExtractionDone) {
                        for (asset in worldChanges.assetsGained) {
                            // 去重：仅对用户资产做 name 去重，NPC 资产不做去重（不同 NPC 可能获得同名物品）
                            if (asset.owner.isNullOrBlank() && asset.name.lowercase() in existingNames) {
                                AppLogger.d(TAG, "[Phase 6.5d] 跳过已有资产: ${asset.name}")
                                continue
                            }
                            try {
                                val assetValue6d = JSONObject().apply {
                                    put("qty", 1)
                                    put("type", asset.type)
                                    put("acquire_type", asset.acquireType)
                                    put("desc", asset.desc)
                                    put("is_core", asset.isCore)
                                    if (!asset.owner.isNullOrBlank()) put("owner", asset.owner)
                                }.toString()
                                roomAdventureService.applyWorldUpdate(
                                    action = if (asset.type == "equip") "equip" else "add_item",
                                    target = asset.name,
                                    value = assetValue6d,
                                    userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                    cache = playerCache
                                )
                                // 同步 cache
                                if (asset.owner.isNullOrBlank()) {
                                    playerCache.addAsset(asset.name, asset.type, 1, asset.desc, isCore = asset.isCore)
                                }
                                gainedCount++
                                AppLogger.d(TAG, "[Phase 6.5d] 补录资产: ${asset.name}" +
                                        (if (asset.isCore) " [核心资产]" else "") +
                                        (if (!asset.owner.isNullOrBlank()) " → ${asset.owner}" else ""))
                                // 6.5d 中途获得核心资产 → 金手指 SEED 行（独立闸：room 级唯一；
                                // 无金手指文章不构造——仅资产对账判定 is_core 时顺带落种子）
                                if (asset.isCore && asset.owner.isNullOrBlank()) {
                                    try {
                                        if (goldenFingerRepo?.getByRoom(roomId) == null) {
                                            goldenFingerRepo?.upsertSeed(AdventureGoldenFingerEntity(
                                                goldenFingerId = goldenFingerRepo.nextId(),
                                                roomId = roomId,
                                                sceneId = effectiveSceneId,
                                                name = asset.name,
                                                functionBrief = asset.desc,
                                                status = "SEED"
                                            ))
                                            AppLogger.d(TAG, "[Phase 6.5d] 核心资产升格金手指种子: ${asset.name}")
                                        }
                                    } catch (e: CancellationException) { throw e
                                    } catch (e: Exception) {
                                        AppLogger.w(TAG, "[Phase 6.5d] 金手指种子落库失败（不影响主流程）: ${e.message}")
                                    }
                                }
                            } catch (e: CancellationException) { throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5d] 补录资产失败: ${asset.name}, ${e.message}")
                            }
                        }
                    }

                    // ── 2. 资产消耗 ──
                    for (item in worldChanges.assetsRemoved) {
                        try {
                            val removeValue = JSONObject().apply {
                                put("qty", item.qty)
                                if (!item.owner.isNullOrBlank()) put("owner", item.owner)
                            }.toString()
                            roomAdventureService.applyWorldUpdate(
                                action = "remove_item", target = item.name,
                                value = removeValue,
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            // 同步 cache
                            if (item.owner.isNullOrBlank()) {
                                playerCache.removeAsset(item.name)
                            }
                            removedCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 消耗资产失败: ${item.name}, ${e.message}")
                        }
                    }

                    // ── 3. 技能 ──
                    for (skill in worldChanges.skillsUsed) {
                        try {
                            roomAdventureService.applyWorldUpdate(
                                action = "use_skill", target = skill.name,
                                value = JSONObject().apply {
                                    put("desc", skill.desc)
                                    if (skill.target.isNotBlank()) put("target", skill.target)
                                }.toString(),
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            skillCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 技能记录失败: ${skill.name}, ${e.message}")
                        }
                    }

                    // ── 4. 生命状态 ──
                    for (hc in worldChanges.healthChanges) {
                        try {
                            val valueJson = JSONObject().apply {
                                put("status", hc.status)
                                if (hc.target.isNotBlank()) put("owner", hc.target)
                            }.toString()
                            roomAdventureService.applyWorldUpdate(
                                action = "update_health",
                                target = hc.target.ifBlank { "未指定" },
                                value = valueJson,
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            // 同步 cache（无 owner 的玩家生命状态）
                            if (hc.target.isBlank()) {
                                playerCache.updateHealth(hc.status)
                            }
                            healthCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 生命状态更新失败: ${hc.target}, ${e.message}")
                        }
                    }

                    // ── 5. 财富描述（首轮6.5c已处理则跳过，避免与extractWorldFoundation竞态）──
                    if (!firstTurnExtractionDone) {
                        for (wd in worldChanges.wealthDescriptionUpdates) {
                            try {
                                val valueJson = JSONObject().apply {
                                    put("description", wd.description)
                                    if (!wd.owner.isNullOrBlank()) put("owner", wd.owner)
                                }.toString()
                                roomAdventureService.applyWorldUpdate(
                                    action = "update_wealth_description", target = "",
                                    value = valueJson,
                                    userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                    cache = playerCache
                                )
                                // 同步 cache（无 owner 的玩家财富）
                                if (wd.owner.isNullOrBlank()) {
                                    playerCache.updateWealthDescription(wd.description)
                                }
                                currencyCount++
                            } catch (e: CancellationException) { throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5d] 财富描述更新失败: ${wd.description}, ${e.message}")
                            }
                        }
                    }

                    // ── 6. 实力描述（首轮6.5c已处理则跳过，避免与extractWorldFoundation竞态）──
                    if (!firstTurnExtractionDone) {
                        for (pd in worldChanges.powerDescriptionUpdates) {
                            try {
                                val valueJson = JSONObject().apply {
                                    put("description", pd.description)
                                    if (!pd.owner.isNullOrBlank()) put("owner", pd.owner)
                                }.toString()
                                roomAdventureService.applyWorldUpdate(
                                    action = "update_power_description", target = "",
                                    value = valueJson,
                                    userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                    cache = playerCache
                                )
                                // 同步 cache（无 owner 的玩家实力）
                                if (pd.owner.isNullOrBlank()) {
                                    playerCache.updatePowerDescription(pd.description)
                                }
                                powerCount++
                            } catch (e: CancellationException) { throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5d] 实力描述更新失败: ${pd.description}, ${e.message}")
                            }
                        }
                    }

                    // ── 6.6 用户社会资本（势力背景/声望/人脉——真源，导演信息差对账用；首轮不跳过）──
                    for (sc in worldChanges.socialCapitalUpdates) {
                        try {
                            when (sc.type) {
                                "faction" -> playerCache.updateFactionDescription(sc.description)
                                "reputation" -> playerCache.updateReputationDescription(sc.description)
                                "connections" -> playerCache.updateConnectionsDescription(sc.description)
                            }
                            socialCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 社会资本更新失败: type=${sc.type}, ${e.message}")
                        }
                    }

                    // ── 7. 任务完成 ──
                    for (tc in worldChanges.tasksCompleted) {
                        try {
                            roomAdventureService.applyWorldUpdate(
                                action = "complete_task", target = tc.taskName, value = null,
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            taskCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 任务完成失败: ${tc.taskName}, ${e.message}")
                        }
                    }

                    // ── 8. 新地图发现 ──
                    var mapCount = 0
                    for (mc in worldChanges.mapsCreated) {
                        try {
                            // 查找父地图 mapId（在场景级地图中匹配）：优先精确匹配，回退到模糊匹配
                            val parentMapId = mc.parentMapName?.let { name ->
                                try {
                                    val maps = roomAdventureService.getMapsByRoomAndScene(roomId, effectiveSceneId)
                                    // 1. 精确匹配（大小写不敏感）
                                    maps.find { it.mapName.equals(name, ignoreCase = true) }?.mapId
                                    // 2. 回退：AI 给的父地名包含已知地图名（如 "王都神殿" 包含 "王都"）
                                        ?: maps.find { name.contains(it.mapName, ignoreCase = true) }?.mapId
                                } catch (_: Exception) { null }
                            }
                            val entity = com.ai.stargglechat.data.local.entity.adventure.RoomMapEntity(
                                mapId = "",
                                roomId = roomId,
                                sceneId = effectiveSceneId,
                                mapName = mc.name,
                                mapDesc = mc.desc?.take(200),
                                mapLevel = mc.level ?: 1,
                                parentMapId = parentMapId
                            )
                            roomAdventureService.createMap(entity)
                            mapCount++
                            AppLogger.d(TAG, "[Phase 6.5d] 新地图「${mc.name}」已创建" +
                                    if (parentMapId != null) " (父地图: ${mc.parentMapName})" else "")
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 创建地图失败: ${mc.name}, ${e.message}")
                        }
                    }

                    // ── 9. 身份变更 ──
                    var identityCount = 0
                    for (ic in worldChanges.identityChanges) {
                        try {
                            val valueJson = JSONObject().apply {
                                put("identity", ic.identity)
                                if (!ic.owner.isNullOrBlank()) put("owner", ic.owner)
                            }.toString()
                            roomAdventureService.applyWorldUpdate(
                                action = "update_identity",
                                target = ic.identity,
                                value = valueJson,
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            // 同步 cache（无 owner 的玩家身份）
                            if (ic.owner.isNullOrBlank()) {
                                playerCache.identity = ic.identity
                            }
                            identityCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 身份更新失败: ${ic.identity}, ${e.message}")
                        }
                    }

                    // ── 10. 称号变更 ──
                    var codeNameCount = 0
                    for (cc in worldChanges.codeNameChanges) {
                        try {
                            val valueJson = JSONObject().apply {
                                put("code_name", cc.codeName)
                                if (!cc.owner.isNullOrBlank()) put("owner", cc.owner)
                            }.toString()
                            roomAdventureService.applyWorldUpdate(
                                action = "update_code_name",
                                target = cc.codeName,
                                value = valueJson,
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            // 同步 cache（无 owner 的玩家称号）
                            if (cc.owner.isNullOrBlank()) {
                                playerCache.codeName = cc.codeName
                            }
                            codeNameCount++
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 称号更新失败: ${cc.codeName}, ${e.message}")
                        }
                    }

                    // ── 11. 位置变更 ──
                    var locationCount = 0
                    for (lc in worldChanges.locationChanges) {
                        try {
                            // applyWorldUpdate("move") 内部 resolveMapByName 完成：
                            // 层级名解析 → 缓存更新 → 地图上下文返回
                            roomAdventureService.applyWorldUpdate(
                                action = "move",
                                target = lc.mapName,
                                value = null,
                                userId = userId, roomId = roomId, sceneId = effectiveSceneId,
                                cache = playerCache
                            )
                            locationCount++
                            AppLogger.d(TAG, "[Phase 6.5d] 位置变更: → ${lc.mapName}" +
                                    if (lc.previousMapName != null) " (原位置: ${lc.previousMapName})" else "")
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 位置变更失败: ${lc.mapName}, ${e.message}")
                        }
                    }

                    AppLogger.d(TAG, "[Phase 6.5d] 状态对账完成: 资产+$gainedCount -$removedCount, " +
                            "技能$skillCount, 生命$healthCount, 财富$currencyCount, 实力$powerCount, 社会资本$socialCount, 任务$taskCount, 地图+$mapCount, " +
                            "身份$identityCount, 称号$codeNameCount, 位置$locationCount" +
                            if (firstTurnExtractionDone) " (首轮资产由6.5c处理)" else "")
    }

    private suspend fun launchBackgroundTasks(
        replyText: String,
        userId: String,
        roomId: String,
        effectiveSceneId: String,
        userInfo: UserInfoEntity,
        userDescription: String? = null,
        sceneCard: RoomCardSceneEntity?,
        isFirstTurn: Boolean,
        effectiveSceneDescription: String,
        userMessage: String,
        finalSceneMemory: String?,
        playerCache: PlayerStateCache,
        chatNo: String,
        createdAiRecord: RoomDialogueHistoryEntity,
        latestChapterPreview: String?,
        latestPlotPreviewState: String?,
        previousNodeIntents: List<String>? = null,
        previousPreviewFallback: String? = null,
        foreshadowingForDirector: String? = null,
        initialSnapshot: String = "",
        openingNpcPreRegistered: Boolean = false,
        // 导演链前置迁移（2026-09-10）：关模式传入回复前置链产物（outline 非空 → includeDirector=false
        // 跳过后台导演A/B，merge 复用产物落库）；开模式传 null=后台照跑A/B。FULL_REUSE 首轮无前置链
        // → null → 后台照跑（回落产出第 1 轮锚点）
        preTurnOutline: RoomAdventureCallService.DirectorOutlineResult? = null,
        preTurnPreviewRaw: String? = null,
        // 重回复用（2026-09-11）：非空即「本轮是重回且已复用被删记录的指导」→ 同样跳过后台导演A/B，
        // 且 plotPreviewState 以锚点整体覆盖（禁止二次 merge，见 resolveReusedPlotPreviewState）
        preTurnReuse: RoomAdventureCallService.PreTurnReusedAnchor? = null,
        // 导演指导落库坐标（2026-09-11 前置B产物迁移）：非空（=前置产物轮：关模式前置/重回复用）→
        // plotPreviewState 落该记录（N-1：本轮执行所用指导的 merge+富集版），当轮新记录 plotPreviewState 置空；
        // null（=后台链自跑A/B：开模式/FULL_REUSE 回落，产的是下一轮指导）→ 落当轮记录（现状）。
        // 坐标约定统一为「record k 的 plot_preview_state = 第 k+1 轮的指导」，与 3.5d 开场白落点一致。
        previewTargetRecordId: Int? = null
    ) {
        val mutex = backgroundLocks.computeIfAbsent(lockKey(userId, roomId)) { Mutex() }
        mutex.withLock {
            try {
                // 清除上一轮残留的 B 内容状态：状态只描述「本轮后台链的 B」，
                // 跨轮残留会让下一轮 Phase 0.5 硬门禁误判放行
                directorBStatus.remove(lockKey(userId, roomId))
                // 在后台锁内重新从 DB 读取场景卡，确保拿到上一轮后台任务已完成的最新写入
                // （不能信任主流程闭包捕获的 sceneCard，因为上一轮后台可能在主流程
                //  加载 sceneCard 之后才提交 DB 写入）
                val freshScene = try {
                    roomCardSceneRepository.getSceneById(effectiveSceneId)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    sceneCard
                }

                // 房间级上下文：一次性读取 room_card，避免多次查询
                val freshRoomCard = try { roomCardRepository.getByRoomId(roomId) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }

                // 世界核心力量体系：优先取 sceneCard（可能为单独场景定制），回退到 roomCard
                // 用于 NPC 对账时保持 power_desc 风格一致，同时供 6.5 导演/细纲/预告 LLM 规划成长提升
                val roomPowerDesc = freshScene?.roomPowerDesc?.takeIf { it.isNotBlank() }
                    ?: freshRoomCard?.roomPowerDesc?.takeIf { it.isNotBlank() }

                // 用户主线设定：优先 sceneCard（场景定制），回退 roomCard（房间全局）
                val userMainSettings = freshScene?.userMainSettings?.takeIf { it.isNotBlank() }
                    ?: freshRoomCard?.userMainSettings?.takeIf { it.isNotBlank() }

                // 最近6轮对话总结：最新6条非空 summary_content（升序），供导演评估连续性与自检
                val recentDialogueSummaries = try {
                    roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId = roomId, userId = userId,
                        orderByAsc = false, onlySuccess = true,
                        sceneId = effectiveSceneId, limit = 20
                    )
                        .filter { it.roomHistoryId != createdAiRecord.roomHistoryId && !it.summaryContent.isNullOrBlank() }
                        .take(6)                    // 最新的6条（DESC）
                        .asReversed()               // → 时间升序
                        .joinToString("\n") { "- ${it.summaryContent.orEmpty().trim()}" }
                        .takeIf { it.isNotBlank() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }

                // 从上一轮对话记录读取场景级累积状态（替代 room_card_scene，撤回即回滚）
                val previousStateRecord = try {
                    roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId = roomId, userId = userId,
                        orderByAsc = false, onlySuccess = true,
                        sceneId = effectiveSceneId, limit = 10
                    ).firstOrNull { record ->
                        record.roomHistoryId != createdAiRecord.roomHistoryId &&
                                (record.characterSnapshot != null || record.foreshadowing != null)
                    }
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { null }

                // 上一轮主角行动计划（独立读取，不并入 previousStateRecord 过滤器——
                // 避免"仅有计划的记录"遮蔽仍携带快照/伏笔的旧记录；镜像 Phase 4x.2 的最新非空读法）
                val previousPlayerPlan = try {
                    roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                        roomId = roomId, userId = userId,
                        orderByAsc = false, onlySuccess = true,
                        sceneId = effectiveSceneId, limit = 5
                    ).firstOrNull { it.playerPlan?.isNotBlank() == true }?.playerPlan
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { null }

                // 世界势力/组织地图摘要：从 room_map（组织类地图 map_desc，含 <事件> 块）凝练——
                // 注入导演 A/B 供「世界独立运转」引用（世界此刻独立在发生什么，碰撞素材源）。
                // 优先组织/势力类地图，否则回退全部非空描述地图；同活展示 ≤5 张。
                val mapDescForDirector = try {
                    val maps = roomAdventureService.getMapsByRoomAndScene(roomId, effectiveSceneId)
                    val orgLike = maps.filter {
                        it.mapScope == "组织" || it.mapDesc?.contains("势力") == true ||
                                it.mapDesc?.contains("<事件>") == true
                    }
                    val pool = if (orgLike.isNotEmpty()) orgLike else maps.filter { !it.mapDesc.isNullOrBlank() }
                    val selected = pool.take(5)
                    if (selected.isEmpty()) null
                    else selected.joinToString("\n") { map ->
                        "「${map.mapName}」" + (map.mapDesc?.take(120)?.let { "：$it" } ?: "")
                    }
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { null }

                // 场景 NPC 摘要（提升复用：导演 D 提取/锚定校验共用，避免重复 DB 查询）。
                // includeWithoutMemory=true：本摘要在并发块之前构建（早于交互记忆落库），
                // 首轮后台链的 A/B/D 无记忆可用，交互门控会把已注册的开场白NPC整节清空；
                // 常规轮记忆非空时门控本就通过，此开关零影响（2026-09-12）
                val sceneNpcSummaryForDirector = try {
                    roomAdventureService.buildSceneNpcSummary(
                        roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                    )
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { "" }

                // 上一轮角色/势力独立谋划（世界独立运转推进态）：读活跃 ACTIVE 谋划 →
                // 供 D 连续性契约基准（必须原样推进保留）+ A/B 跨轮追踪注入
                val previousActorSchemeEntities = try {
                    actorSchemeRepo?.getActiveSchemes(roomId).orEmpty()
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { emptyList() }
                val previousActorSchemesText = if (previousActorSchemeEntities.isEmpty()) null
                else previousActorSchemeEntities.joinToString("\n") { s ->
                    buildString {
                        append("- ${s.actorName}：目标=${s.goal}")
                        s.motive?.takeIf { it.isNotBlank() }?.let { append("；动机=$it") }
                        if (s.currentStep.isNotBlank()) append("；进展=${s.currentStep}")
                        append("；下一步=${s.nextMove}")
                        if (s.conflictWithPlayer.isNotBlank()) append("；与主角冲突=${s.conflictWithPlayer}")
                        if (s.timeline.isNotBlank()) append("；时间线=${s.timeline}")
                    }
                }

                // ===== 异步后台变量声明（提升到并发块之前） =====
                var summary = ""
                var interactedNpcs = emptyList<RoomAdventureCallService.InteractedNpc>()
                var foreshadowing = ""
                var roleMemories = emptyList<RoomAdventureCallService.ExtractedRoleMemory>()
                var keyMoments = emptyList<RoomAdventureCallService.KeyMoment>()
                var characterSnapshot = ""
                var chapterPreview = ""
                var plotPreviewState = ""
                var playerPlan = ""
                var nodeIntents = emptyList<String>()
                var conditionalTasks = emptyList<RoomAdventureCallService.ConditionalTaskData>()
                var actorSchemes = emptyList<RoomAdventureCallService.ActorScheme>()
                var memoryExtractionSucceeded = false

                // 6.5c 首轮世界基础提取：主线任务 + 资产 + NPC（首次对话后执行一次，已存在则跳过）
                // 删除了 foundationMemory 提取——开场白原文 openingLine 直接永久注入 system prompt，无需 LLM 摘要
                var firstTurnExtractionDone = false
                if (isFirstTurn && freshScene != null) {
                    val existingMainlineTasks = try {
                        roomAdventureService.getTasksByRoomAndScene(roomId, effectiveSceneId)
                            .filter { it.taskType == "主线" }
                    } catch (e: CancellationException) { throw e
                    } catch (_: Exception) { emptyList() }
                    if (existingMainlineTasks.isEmpty()) {
                        try {
                            AppLogger.d(TAG, "[Phase 6.5c] 首轮世界基础提取开始...")
                            val extraction = roomAdventureCallService.extractWorldFoundation(
                                sceneDescription = effectiveSceneDescription,
                                openingLine = freshScene.openingLine ?: "",
                                userMessage = userMessage,
                                aiReply = replyText,
                                userId = userId,
                                userMainSettings = userMainSettings,
                                roomPowerDesc = roomPowerDesc
                            )
                            firstTurnExtractionDone = true

                            // 6.5c-0 金手指种子落库（独立闸：room 级唯一，仅首条落库，防场景重跑/二次提取反复改写；
                            // 不受主线任务闸约束——种子发现不依赖主线任务是否为空）
                            extraction.goldenFinger?.let { seed ->
                                try {
                                    val existingGf = goldenFingerRepo?.getByRoom(roomId)
                                    if (existingGf == null) {
                                        goldenFingerRepo?.upsertSeed(AdventureGoldenFingerEntity(
                                            goldenFingerId = goldenFingerRepo.nextId(),
                                            roomId = roomId,
                                            sceneId = effectiveSceneId,
                                            name = seed.name,
                                            form = seed.form,
                                            functionBrief = seed.functionBrief,
                                            sourceQuote = seed.sourceQuote,
                                            status = "SEED"
                                        ))
                                        AppLogger.d(TAG, "[Phase 6.5c] 金手指种子已落库: ${seed.name} (${seed.form}), 来源引用=${seed.sourceQuote.take(30)}")
                                    } else {
                                        AppLogger.d(TAG, "[Phase 6.5c] 金手指已存在(${existingGf.status}: ${existingGf.name})，跳过重复种子")
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    AppLogger.w(TAG, "[Phase 6.5c] 金手指种子落库失败（不影响主线流程）: ${e.message}")
                                }
                            }

                            // 6.5c-1 写入主线任务（仅当当前场景尚无主线任务时创建）
                            if (extraction.mainStorylines.isNotEmpty()) {
                                // 规范化去重键（含本批次即时登记），见 normalizeTaskDedupKey
                                val seenMainlineKeys = existingMainlineTasks
                                    .mapNotNull { it.taskName?.let(::normalizeTaskDedupKey) }.toMutableSet()
                                var storylineAdded = 0
                                for (storyline in extraction.mainStorylines) {
                                    val mainlineKey = normalizeTaskDedupKey(storyline.taskName)
                                    if (mainlineKey.isNotBlank() && mainlineKey in seenMainlineKeys) {
                                        AppLogger.d(TAG, "[Phase 6.5c] 主线任务已存在，跳过: ${storyline.taskName}")
                                        continue
                                    }
                                    try {
                                        roomAdventureService.createTask(RoomRoleTaskEntity(
                                            taskId = "",
                                            roomId = roomId,
                                            sceneId = effectiveSceneId,
                                            roleId = userId,
                                            publisherNpc = storyline.publisher.ifBlank { null },
                                            taskName = storyline.taskName,
                                            taskType = storyline.taskType.ifBlank { "主线" },
                                            taskDesc = storyline.taskDesc.ifBlank { null },
                                            completeCondition = storyline.completeCondition.ifBlank { null },
                                            taskStatus = "进行中"
                                        ))
                                        storylineAdded++
                                        if (mainlineKey.isNotBlank()) seenMainlineKeys.add(mainlineKey)
                                        AppLogger.d(TAG, "[Phase 6.5c] 主线任务已创建: ${storyline.taskName}")
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        AppLogger.w(TAG, "[Phase 6.5c] 主线任务创建失败: ${storyline.taskName}, ${e.message}")
                                    }
                                }
                                AppLogger.d(TAG, "[Phase 6.5c] 主线任务: 提取=${extraction.mainStorylines.size}, 新增=$storylineAdded, 已有=${seenMainlineKeys.size - storylineAdded}")
                            }

                            // 6.5c-2 写入资产（首轮替代 reconcileAssets，减少一次 LLM 调用）
                            if (extraction.assets.isNotEmpty()) {
                                val existingNames = playerCache.assets.map { it.name.lowercase() }.toSet()
                                var assetAdded = 0
                                for (asset in extraction.assets) {
                                    if (asset.name.lowercase() in existingNames) {
                                        AppLogger.d(TAG, "[Phase 6.5c] 跳过已有资产: ${asset.name}")
                                        continue
                                    }
                                    try {
                                        val assetValue = JSONObject().apply {
                                            put("qty", 1)
                                            put("type", asset.type)
                                            put("acquire_type", asset.acquireType)
                                            put("desc", asset.desc)
                                            put("is_core", asset.isCore)
                                            if (!asset.owner.isNullOrBlank()) put("owner", asset.owner)
                                        }.toString()
                                        roomAdventureService.applyWorldUpdate(
                                            action = if (asset.type == "equip") "equip" else "add_item",
                                            target = asset.name,
                                            value = assetValue,
                                            userId = userId,
                                            roomId = roomId,
                                            sceneId = effectiveSceneId,
                                            cache = playerCache
                                        )
                                        // 同步 cache（无 owner 的玩家资产）
                                        if (asset.owner.isNullOrBlank()) {
                                            playerCache.addAsset(asset.name, asset.type, 1, asset.desc, isCore = asset.isCore)
                                        }
                                        assetAdded++
                                        AppLogger.d(TAG, "[Phase 6.5c] 补录资产: ${asset.name} (${asset.type}, ${asset.acquireType})" +
                                                (if (asset.isCore) " [核心资产]" else "") +
                                                (if (!asset.owner.isNullOrBlank()) " → ${asset.owner}" else ""))
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        AppLogger.w(TAG, "[Phase 6.5c] 补录资产失败: ${asset.name}, ${e.message}")
                                    }
                                }
                                AppLogger.d(TAG, "[Phase 6.5c] 资产对账完成: 提取=${extraction.assets.size}, 补录=$assetAdded, 已有=${existingNames.size}")
                            }

                            // 6.5c-3 写入开场白 NPC（首轮注册，后续轮次由 Phase 6.5e 交互 NPC 对账更新）
                            // 2026-09-08 幂等：Phase 3.5b 前置已注册（基于开场白）时跳过整段，
                            // 省一次 reconcileNpcInfo LLM 查重调用——前置已把开场白 NPC 全部落库
                            if (!openingNpcPreRegistered && extraction.npcs.isNotEmpty()) {
                                try {
                                    // 将提取的 NPC 转为 NpcReconciliationInput 格式，复用 reconcileNpcInfo
                                    val inputs = extraction.npcs.map { npc ->
                                        RoomAdventureCallService.NpcReconciliationInput(
                                            name = npc.name,
                                            codeName = npc.codeName,
                                            interaction = npc.interaction,
                                            dbSnapshot = null  // 首轮 DB 中无记录
                                        )
                                    }
                                    val currentNpcSummary = try {
                                        roomAdventureService.buildSceneNpcSummary(
                                            roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                                        )
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        ""
                                    }
                                    val decisions = roomAdventureCallService.reconcileNpcInfo(
                                        inputs = inputs,
                                        sceneNpcSummary = currentNpcSummary,
                                        allNpcNameList = "",  // 首轮：尚无已注册 NPC
                                        userInfo = userInfo,
                                        aiReply = replyText,
                                        roomPowerDesc = roomPowerDesc
                                    )
                                    if (decisions.isNotEmpty()) {
                                        roomAdventureService.reconcileNpcs(decisions, roomId, effectiveSceneId)
                                        val createCount = decisions.count { it.action == "CREATE" }
                                        val skipCount = decisions.count { it.action == "SKIP" }
                                        AppLogger.d(TAG, "[Phase 6.5c] 开场白NPC注册完成: 提取=${extraction.npcs.size}, 创建=$createCount, 跳过=$skipCount")
                                        // 创建后立即回填空 roleDesc（从 role_card 降级），解决时序问题：
                                        // Phase 2.8a 的 fillEmptyRoleDescs 跑在 NPC 创建之前，此处补调
                                        if (createCount > 0) {
                                            try {
                                                val filled = roomAdventureService.fillEmptyRoleDescs(roomId, effectiveSceneId)
                                                if (filled > 0) AppLogger.d(TAG, "[Phase 6.5c] 补填空 roleDesc: $filled 个")
                                            } catch (e: CancellationException) { throw e
                                            } catch (e: Exception) {
                                                AppLogger.w(TAG, "[Phase 6.5c] 补填 roleDesc 失败: ${e.message}")
                                            }
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    AppLogger.w(TAG, "[Phase 6.5c] 开场白NPC注册失败: ${e.message}")
                                }
                            }
                            // 6.5c-4 写入首轮实力描述（从开场白+正文推断用户初始实力）
                            // 2026-09-08 前置兼容：仅在 LLM 给出确切坐标时覆盖——Phase 3.5b 前置已锚定
                            // 实力时，正式链 LLM 空值不得把好值降级为默认表述；「初入此界」默认兜底由
                            // 下方 6.5c-fallback 统一负责（前置+正式均为空时才设置）
                            extraction.powerDescription?.takeIf { it.isNotBlank() }?.let {
                                playerCache.updatePowerDescription(it)
                                AppLogger.d(TAG, "[Phase 6.5c] 实力描述已更新: ${it.take(60)}...")
                            }
                            // 6.5c-5 写入首轮财富描述（从开场白推断用户初始财富）
                            if (!extraction.wealthDescription.isNullOrBlank()) {
                                playerCache.updateWealthDescription(extraction.wealthDescription)
                                AppLogger.d(TAG, "[Phase 6.5c] 财富描述已设置: ${extraction.wealthDescription.take(60)}...")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5c] 首轮世界基础提取失败: ${e.message}")
                        }
                    } // existingMainlineTasks.isEmpty()

                    // 首轮兜底：若实力描述仍为空（6.5c 被跳过或 LLM 返回空），设默认值
                    if (isFirstTurn && playerCache.powerDescription.isNullOrBlank()) {
                        playerCache.updatePowerDescription("初入此界，尚未展现任何实力")
                        AppLogger.d(TAG, "[Phase 6.5c-fallback] 实力描述兜底设置")
                    }
                }

                // 拍快照：在并发块之前将 playerCache 序列化为不可变字符串，避免并发读写冲突
                val preSnapshot = playerCache.toSnapshot()
                // 实力进展基线（2026-09-06）：6.5d 对账前的实力描述，供本轮「是否有实力获取」比对
                //（实力进展计数 noProgressStreak 的信号源之一，与 6.5d 的主角资产获得共用判定）
                val preRoundPowerDesc = playerCache.powerDescription

                // ===== Phase 6.5e Step 0: 代码层 NPC 匹配（不依赖任何 LLM，可提前完成）=====
                val fullText = "$userMessage\n$replyText"
                val codeMatches = roomAdventureService.matchNpcsInText(roomId, effectiveSceneId, fullText)
                AppLogger.d(TAG, "[Phase 6.5e] 代码层匹配: ${codeMatches.size} 个NPC (Exact=${codeMatches.count { it is RoomAdventureService.NpcMatchResult.Exact }}, Ambiguous=${codeMatches.count { it is RoomAdventureService.NpcMatchResult.Ambiguous }})")

                // 构造 CODE_EXACT + CODE_AMBIGUOUS 输入（不依赖 asyncA 的 interaction）
                val matchedNames = mutableSetOf<String>()
                val updateInputs = mutableListOf<RoomAdventureCallService.NpcReconciliationInput>()
                for (match in codeMatches) {
                    when (match) {
                        is RoomAdventureService.NpcMatchResult.Exact -> {
                            val entity = match.entity
                            matchedNames.add(entity.roleName)
                            entity.codeName?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() }
                                ?.forEach { matchedNames.add(it) }
                            updateInputs.add(RoomAdventureCallService.NpcReconciliationInput(
                                name = entity.roleName,
                                codeName = entity.codeName ?: "",
                                interaction = "",  // 不等 asyncA，LLM 自己读 aiReply
                                matchSource = RoomAdventureCallService.MatchSource.CODE_EXACT,
                                db = roomAdventureService.toStructuredSnapshot(entity)
                            ))
                        }
                        is RoomAdventureService.NpcMatchResult.Ambiguous -> {
                            updateInputs.add(RoomAdventureCallService.NpcReconciliationInput(
                                name = match.term,
                                codeName = "",
                                interaction = "",
                                matchSource = RoomAdventureCallService.MatchSource.CODE_AMBIGUOUS,
                                candidates = match.candidates.map { roomAdventureService.toStructuredSnapshot(it) },
                                contextSnippet = match.contextSnippet
                            ))
                        }
                    }
                }

                // 预取 NPC 摘要（asyncC 也需要）
                val updateNpcSummary = try {
                    roomAdventureService.buildSceneNpcSummary(
                        roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                    )
                } catch (_: Exception) { "" }
                val updateAllNpcNameList = try {
                    roomAdventureService.buildAllNpcNameList(roomId, effectiveSceneId)
                } catch (_: Exception) { "" }

                // 任务线摘要（供导演/记忆路判定主线与支线优先级；与 playerSnapshot 同源过滤）
                val taskLinesSummary = buildTaskLinesSummary(roomId, effectiveSceneId, userId)

                // ===== 并行 Phase: 6.5a+e (叙事提取) || 6.5d (世界状态对账) || 6.5e-Update (NPC更新对账) =====

                // 副本就绪检查（轮级原子，导演 A/B 同轮同份注入）：
                // PENDING → 激活（本轮 A/B 首次注入副本节）；ACTIVE → 直接注入；无 → null（A/B 空窗过渡轮）。
                // 同一份 dungeonSection 字符串传 A 与 B，保证同轮导演视角一致；主 LLM 不注入（防泄底）。
                val dungeonCurrentRound = createdAiRecord.roomHistoryId.toLong()
                val dungeonSection = if (dungeonRepo != null) {
                    try {
                        val active = dungeonRepo.getActiveByRoom(roomId)
                            ?: dungeonRepo.getLatestPendingByRoom(roomId)?.let { pending ->
                                val activated = pending.copy(
                                    status = "ACTIVE",
                                    activatedRound = dungeonCurrentRound,
                                    updatedAt = System.currentTimeMillis()
                                )
                                dungeonRepo.update(activated)
                                AppLogger.d(TAG, "[副本] 副本已激活: 「${activated.title}」目标=${activated.finalGoal}")
                                activated
                            }
                        active?.let {
                            com.ai.stargglechat.data.util.DungeonPromptBuilder.buildDirectorDungeonSection(it, dungeonCurrentRound)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[副本] 就绪检查失败（本轮空窗）: ${e.message}")
                        null
                    }
                } else null

                // 金手指就绪检查（轮级原子，导演 A/B 同轮同份注入；主 LLM 不注入——防泄底，dungeonSection 同款纪律）：
                // SEED → 注入种子+补全指令（本轮 B 输出 golden_finger_complete）；ACTIVE → 注入完整设定与揭露排期；无 → null。
                // ACTIVE 态附带幂等 ensure：活跃伏笔已无 A-GOLD（撤回级联删除了伏笔行）时代码侧重建回收通道，不依赖 LLM。
                val goldenFingerSection = if (goldenFingerRepo != null) {
                    try {
                        val gf = goldenFingerRepo.getByRoom(roomId)
                        when {
                            gf == null -> null
                            gf.status == "SEED" ->
                                com.ai.stargglechat.data.util.GoldenFingerPromptBuilder.buildDirectorSection(gf)
                            else -> {
                                ensureGoldenFingerForeshadowing(roomId, effectiveSceneId, gf, createdAiRecord.roomHistoryId)
                                com.ai.stargglechat.data.util.GoldenFingerPromptBuilder.buildDirectorSection(gf)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[金手指] 就绪检查失败（本轮空窗）: ${e.message}")
                        null
                    }
                } else null

                // 全书大纲就绪检查（仅导演 A 注入；导演 B 与主 LLM 不直连——防泄底，势力身份走 A 的选角通路）：
                // 生成即 ACTIVE 单行制，无 PENDING→ACTIVE 激活仪式；无大纲 → null（A 空窗，副本/弧线退回自由生成）。
                val worldOutlineSection = if (worldOutlineRepo != null) {
                    try {
                        worldOutlineRepo.getByRoom(roomId)?.let {
                            com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildDirectorOutlineSection(it)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[大纲] 就绪检查失败（本轮空窗）: ${e.message}")
                        null
                    }
                } else null

                // B 是否真实产出（onDirectorPreviewReady 回填，plotPreviewState 非空）：
                // 硬门禁 OK 态的必要条件，与下方 6.5-merge 合并写落库联合判定。
                // 导演链前置迁移：关模式 B 在回复前已交付（preTurnPreviewRaw 非空），据此初始化；
                // 开模式 onDirectorPreviewReady 回调照常回填；重回复用轮的指导来自 DB 锚点（A/B 未跑、
                // 无回调），同样视为已交付——否则本轮会把 directorBStatus 落成 FAILED，下一轮门禁误判。
                var directorBDelivered = !preTurnPreviewRaw.isNullOrBlank() ||
                        !preTurnReuse?.mergedPreviewState.isNullOrBlank()

                coroutineScope {
                    // 异步 A: 叙事提取（原 6.5a+e）
                    val narrativeDeferred = async {
                        try {
                            AppLogger.d(TAG, "[Phase 6.5a+e] 摘要+分支方向+伏笔合并提取开始...")
                            val result = roomAdventureCallService.extractNarrativeInfo(
                                userMessage = userMessage,
                                aiReply = replyText,
                                sceneDescription = effectiveSceneDescription,
                                sceneMemory = finalSceneMemory,
                                userStateSummary = preSnapshot,
                                sceneNpcSummary = sceneNpcSummaryForDirector,
                                userInfo = userInfo,
                                currentForeshadowing = previousStateRecord?.foreshadowing,
                                currentSnapshot = if (isFirstTurn && initialSnapshot.isNotBlank()) {
                                    initialSnapshot
                                } else {
                                    previousStateRecord?.characterSnapshot
                                },
                                previousChapterPreview = latestChapterPreview,
                                previousPlotPreviewState = latestPlotPreviewState,
                                previousNodeIntents = previousNodeIntents,
                                previousPreviewFallback = previousPreviewFallback,
                                previousPlayerPlan = previousPlayerPlan,
                                tagList = sceneCard?.tagList,
                                specialContentSupplement = sceneCard?.specialContentSupplement,
                                userMainSettings = userMainSettings,
                                userDescription = userDescription,
                                roomPowerDesc = roomPowerDesc,
                                recentDialogueSummaries = recentDialogueSummaries,
                                foreshadowingForDirector = foreshadowingForDirector,
                                taskLinesSummary = taskLinesSummary,
                                mapDesc = mapDescForDirector,
                                previousActorSchemes = previousActorSchemesText,
                                dungeonSection = dungeonSection,
                                goldenFingerSection = goldenFingerSection,
                                worldOutlineSection = worldOutlineSection,
                                // 导演链前置迁移：关模式（outline 已有回复前置产物）跳过后台导演A/B，
                                // merge 复用产物落库；开模式/FULL_REUSE 回落（preTurnOutline=null）照跑后台A/B。
                                // 重回复用同样跳过（preTurnReuse 非空，判定在 extractNarrativeInfo 内）
                                includeDirector = preTurnOutline == null,
                                preTurnOutline = preTurnOutline,
                                preTurnPreview = preTurnPreviewRaw,
                                preTurnReuse = preTurnReuse,
                                onDirectorOutlineReady = { outlineResult ->
                                    // 竞态修复：导演A完成即落库 A-only 中间态（B 未完成前主LLM点继续也能吃到弧线锚点）。
                                    // 复用 mergeDirectorResults 的 B 空白兜底分支（A 锚点 + 上轮 step/duration 构造合法状态）；
                                    // B 完成后走下方 Phase 6.5-merge 全量覆盖，中间态只兜竞态窗口。
                                    val intermediate = roomAdventureCallService.mergeDirectorResults(
                                        outlineResult,
                                        RoomAdventureCallService.DirectorPreviewResult(),
                                        RoomAdventureCallService.DirectorReviewResult(),
                                        previousPlayerPlan,
                                        latestPlotPreviewState
                                    )
                                    if (intermediate.plotPreviewState.isNotBlank()) {
                                        roomDialogueHistoryRepository.update(
                                            createdAiRecord.copy(plotPreviewState = intermediate.plotPreviewState)
                                        )
                                        AppLogger.d(TAG, "[Phase 6.5a-A中间态] 导演A完成即落库: previewLen=${intermediate.plotPreviewState.length}, anchor=${outlineResult.chapterTitle}")
                                    }
                                },
                                onDirectorPreviewReady = { delivered ->
                                    directorBDelivered = delivered
                                }
                            )
                            AppLogger.d(TAG, "[Phase 6.5a+e] 完成: summaryLen=${result.summary.length}, npcs=${result.interactedNpcs.size}, memories=${result.roleMemories.size}, moments=${result.keyMoments.size}")
                            result
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5a+e] 合并提取失败: ${e.message}，回退到独立调用...")
                            // 整链失败：B 交付态重置（关模式初始化的 preTurn 交付不算数——
                            // merge 未执行，plotPreviewState 不会落库，OK 态必须撤销）
                            directorBDelivered = false
                            // fallback: 仅生成摘要
                            try {
                                val fallbackSummary = roomAdventureCallService.summarizeReply(replyText, userId = userId)
                                RoomAdventureCallService.AsyncNarrativeResult(
                                    summary = fallbackSummary,
                                    memoryExtractionSucceeded = false
                                )
                            } catch (e2: CancellationException) { throw e2
                            } catch (e2: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5a+e-fallback] 摘要生成也失败: ${e2.message}")
                                RoomAdventureCallService.AsyncNarrativeResult(
                                    summary = "",
                                    memoryExtractionSucceeded = false
                                )
                            }
                        }
                    }

                    // 异步 B: 世界状态对账 LLM 调用（原 6.5d 的 LLM 部分，不含状态变更应用）
                    val worldStateDeferred = async {
                        try {
                            AppLogger.d(TAG, "[Phase 6.5d] 统一状态对账 LLM 调用开始...")
                            val currentTasks = roomAdventureService.getTasksByRoomAndScene(roomId, effectiveSceneId)
                            val tasksSummary = currentTasks
                                .filter { it.taskType != "事件日志" }
                                .joinToString("\n") { t ->
                                    "- ${t.taskName ?: "未命名"} [${t.taskStatus ?: "进行中"}]"
                                }
                            val npcSummary = try {
                                roomAdventureService.buildSceneNpcSummary(
                                    roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                                )
                            } catch (_: Exception) { "" }
                            val changes = roomAdventureCallService.reconcileWorldState(
                                userMessage = userMessage,
                                aiReply = replyText,
                                currentStateSummary = preSnapshot,
                                currentTasksSummary = tasksSummary,
                                sceneNpcSummary = npcSummary,
                                userInfo = userInfo,
                                sceneDescription = effectiveSceneDescription,
                                // 主LLM 不持全量设定（2026-09-11 两节自旁白 prompt 移除后更彻底），
                                // 力量体系一致性校验依据在审计侧（world_check/power_check 标记为「涉及信号」）
                                roomPowerDesc = roomPowerDesc
                            )
                            AppLogger.d(TAG, "[Phase 6.5d] LLM 调用完成: isEmpty=${changes.isEmpty}")
                            changes
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5d] 统一状态对账失败: ${e.message}")
                            RoomAdventureCallService.WorldStateChanges()
                        }
                    }

                    // 异步 C: NPC 更新对账（仅 CODE_EXACT + CODE_AMBIGUOUS，不依赖 asyncA）
                    val updateDeferred = async {
                        if (updateInputs.isEmpty()) {
                            AppLogger.d(TAG, "[Phase 6.5e-Update] 无代码匹配 NPC，跳过")
                            return@async emptyList<RoomAdventureCallService.NpcReconciliationDecision>()
                        }
                        try {
                            AppLogger.d(TAG, "[Phase 6.5e-Update] 开始: ${updateInputs.size} 条 (CODE_EXACT=${updateInputs.count { it.matchSource == RoomAdventureCallService.MatchSource.CODE_EXACT }}, AMBIGUOUS=${updateInputs.count { it.matchSource == RoomAdventureCallService.MatchSource.CODE_AMBIGUOUS }})")
                            val decisions = roomAdventureCallService.reconcileNpcInfo(
                                inputs = updateInputs,
                                sceneNpcSummary = updateNpcSummary,
                                allNpcNameList = updateAllNpcNameList,
                                userInfo = userInfo,
                                aiReply = replyText,
                                roomPowerDesc = roomPowerDesc
                            )
                            if (decisions.isNotEmpty()) {
                                roomAdventureService.reconcileNpcs(decisions, roomId, effectiveSceneId)
                                AppLogger.d(TAG, "[Phase 6.5e-Update] 完成: 更新${decisions.count { it.action == "UPDATE" }}, 跳过${decisions.count { it.action == "SKIP" }}")
                            }
                            decisions
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5e-Update] 失败: ${e.message}")
                            emptyList()
                        }
                    }

                    // 等待三者完成
                    val narrativeResult = narrativeDeferred.await()
                    val worldChanges = worldStateDeferred.await()
                    @Suppress("UNUSED_VARIABLE")
                    val updateResult = updateDeferred.await()  // 确保 NPC 更新已落盘

                    // --- 以下为并发后的串行处理 ---

                    // 处理 6.5a+e 结果：赋值给外层变量
                    summary = narrativeResult.summary
                    interactedNpcs = narrativeResult.interactedNpcs
                    foreshadowing = narrativeResult.foreshadowing
                    roleMemories = narrativeResult.roleMemories
                    keyMoments = narrativeResult.keyMoments
                    characterSnapshot = narrativeResult.characterSnapshot
                    chapterPreview = narrativeResult.chapterPreview
                    plotPreviewState = narrativeResult.plotPreviewState
                    playerPlan = narrativeResult.playerPlan
                    nodeIntents = narrativeResult.nodeIntents
                    conditionalTasks = narrativeResult.conditionalTasks
                    actorSchemes = narrativeResult.actorSchemes
                    memoryExtractionSucceeded = narrativeResult.memoryExtractionSucceeded

                    // ── 高潮优先级状态更新（代码层分类 + 时钟推进） ──
                    // 代码层根据 satisfyingType 确定高潮层级，替代 LLM 分类规则（节省 ~3800 tokens）
                    val enrichedPlotPreviewState = try {
                        val previewJson = JSONObject(plotPreviewState)
                        val step = previewJson.optInt("step", 0)
                        val satisfyingType = previewJson.optString("satisfyingType", "").trim()
                        val cs = playerCache.climaxState
                        // 时钟：距离上次S级+1
                        cs.totalRoundsSinceLastS++
                        // 代码映射 satisfyingType → tier
                        val tier = if (step == 4 && satisfyingType.isNotBlank()) {
                            GenrePromptConfig.classifySatisfyingType(satisfyingType, sceneCard?.tagList)
                        } else ""
                        when {
                            step == 4 && tier == "S" -> {
                                cs.totalRoundsSinceLastS = 0
                                cs.consecutiveBClimaxCount = 0
                            }
                            step == 4 && tier == "A" -> {
                                cs.consecutiveBClimaxCount = 0
                            }
                            step == 4 && tier == "B" -> {
                                cs.consecutiveBClimaxCount++
                            }
                        }
                        // 注入 climaxTier + climaxMeta 到 plotPreviewState（供 AgentPromptBuilder 读取）
                        val enriched = JSONObject(plotPreviewState)
                        if (tier.isNotBlank()) enriched.put("climaxTier", tier)
                        enriched.put("climaxMeta", JSONObject().apply {
                            put("consecutiveBCount", cs.consecutiveBClimaxCount)
                            put("totalRoundsSinceLastS", cs.totalRoundsSinceLastS)
                        })
                        // 金手指补全消费：SEED 态本轮 B 输出 golden_finger_complete → 落库转 ACTIVE
                        // （注册 A-GOLD 回收通道），消费后剥除——主LLM渲染白名单本就不含此键，剥除仅为状态整洁防残留
                        enriched.optJSONObject("goldenFingerComplete")?.let { gfComplete ->
                            applyGoldenFingerComplete(roomId, effectiveSceneId, createdAiRecord.roomHistoryId, gfComplete)
                            enriched.remove("goldenFingerComplete")
                        }
                        // 金手指来历线回收解锁：本轮 foreshadowingRecycle 命中活跃 A-GOLD 且带 unlock →
                        // 揭露进度+1 + 玩家资产 desc 刷新；终层揭露后 A-GOLD 代码侧 RESOLVED（表行保持 ACTIVE 功能常驻）
                        applyGoldenFingerUnlockIfRecycled(roomId, effectiveSceneId, createdAiRecord.roomHistoryId, enriched.optJSONArray("foreshadowingRecycle"))
                        // 金手指突破检测（境界突破轮 → 下轮导演排期揭示/解锁）：step=4 高潮轮且爽点为突破类，
                        // 或 6.5d 对账到实力描述跃迁（含突破词）。生命周期自洽：merge 白名单重建自动剥除
                        // （B 正常产出轮），主LLM 渲染白名单不含此键（不进正文）
                        if (goldenFingerRepo?.getByRoom(roomId) != null) {
                            val powerUpdateText = worldChanges.powerDescriptionUpdates.joinToString("；") { it.description }
                            val isBreakthrough = (step == 4 && GenrePromptConfig.isBreakthroughType(satisfyingType)) ||
                                    GenrePromptConfig.isBreakthroughType(powerUpdateText)
                            if (isBreakthrough) {
                                enriched.put("gf_breakthrough", true)
                                AppLogger.d(TAG, "[金手指] 突破检测命中: step=$step, satisfyingType=$satisfyingType, powerUpdate=${powerUpdateText.take(40)}")
                            }
                        }
                        AppLogger.d(TAG, "[Phase 6.5-climax] 状态更新: satisfyingType=$satisfyingType → tier=$tier, " +
                                "consecutiveB=${cs.consecutiveBClimaxCount}, " +
                                "roundsSinceS=${cs.totalRoundsSinceLastS}")
                        enriched.toString()
                    } catch (_: Exception) {
                        AppLogger.d(TAG, "[Phase 6.5-climax] 状态更新跳过（plotPreviewState解析失败）")
                        plotPreviewState
                    }
                    plotPreviewState = enrichedPlotPreviewState
                    // 处理 6.5d 结果：应用世界状态变更到 playerCache + DB（首轮资产已由 6.5c 处理则跳过资产获得）。
                    // 体量过大整体外提 [applyWorldStateChanges]（JVM 64KB 方法上限，导演链迁移加参触顶）
                    applyWorldStateChanges(
                        worldChanges = worldChanges,
                        playerCache = playerCache,
                        userId = userId,
                        roomId = roomId,
                        effectiveSceneId = effectiveSceneId,
                        firstTurnExtractionDone = firstTurnExtractionDone
                    )

                    // 实力进展计数（2026-09-06）：6.5d 对账后判定本轮是否有实力/资源获取并写入状态层。
                    // 信号源 = DB 真源（实力描述前后比对 + 主角实力向资产获得），不信 B 自报（自报口径污染先例）。
                    // 资产须过 [isPowerAsset] 白名单：信息/道具类小件（玉符/密信/名单）不算实力获取，
                    // 否则权谋线每轮进账把计数归零，实力进展门禁永不触发（2026-09-07 死水循环归因）。
                    val playerAssetsGainedThisRound = worldChanges.assetsGained.any {
                        it.owner.isNullOrBlank() && roomAdventureCallService.isPowerAsset(it)
                    }
                    val powerChangedThisRound = playerCache.powerDescription != preRoundPowerDesc
                    plotPreviewState = roomAdventureCallService.applyNoProgressStreak(
                        plotPreviewState,
                        latestPlotPreviewState,
                        powerChanged = powerChangedThisRound,
                        playerAssetsGained = playerAssetsGainedThisRound
                    )
                    if (powerChangedThisRound || playerAssetsGainedThisRound) {
                        AppLogger.d(TAG, "[Phase 6.5-streak] 本轮有实力/资源获取 → noProgressStreak 归 0 " +
                                "(powerChanged=$powerChangedThisRound, assetsGained=$playerAssetsGainedThisRound)")
                    }

                    // collision_status 交叉复核（判定源物理事实化）：B 报 landed 但 6.5d 对账无代价信号
                    // → 降级 avoided 并 escalateStreak+1（B 虚报 landed 短路避战升级令，同上归因）。
                    val crossCheckedState = roomAdventureCallService.applyCollisionCrossCheck(
                        plotPreviewState,
                        latestPlotPreviewState,
                        worldChanges
                    )
                    if (crossCheckedState != plotPreviewState) {
                        AppLogger.d(TAG, "[Phase 6.5-streak] collision_status 交叉复核降级: " +
                                "B报landed但6.5d无代价信号(受伤/损失/财富/负面社会资本全空) → avoided, escalateStreak+1")
                    }
                    plotPreviewState = crossCheckedState

                    // 合并写入: 叙事字段 + 玩家快照 一次 update（融合原 6.5a+e、6.5c-snapshot、6.5d-snapshot）
                    val finalSnapshot = buildPlayerSnapshotFromCache(playerCache, userId, roomId, effectiveSceneId, emptySet())

                    // 主角行动计划合并防护：导演(A2)同时写计划又写剧情，存在利益冲突——
                    // 可能为随机剧情自编新目标来"自圆其说"。此处对主线目标变更做证据门禁：
                    // 无用户/世界依据时拒绝新计划，保守保留上一轮。
                    val mergedPlayerPlan = mergePlayerPlan(
                        previousPlan = previousPlayerPlan,
                        newPlan = playerPlan,
                        userMessage = userMessage,
                        tasksCompletedNames = worldChanges.tasksCompleted.map { it.taskName },
                        worldChanges = worldChanges
                    )

                    // 角色/势力独立谋划合并门禁（世界独立运转推进态）：
                    // 连续性门禁 ≠ player_plan 的证据门禁——已有谋划的推进（next_move/timeline 前移）**信任**，
                    // 不做证据校验（主角不在场时世界照转）；新谋划进入须锚定既有素材；并集保全 D 遗忘的离线势力。
                    val mergedActorSchemes = mergeActorSchemes(
                        previous = previousActorSchemeEntities,
                        new = actorSchemes,
                        anchorTexts = listOfNotNull(
                            sceneNpcSummaryForDirector,
                            mapDescForDirector,
                            finalSceneMemory,
                            foreshadowingForDirector
                        )
                    )

                    val hasNarrativeState = summary.isNotBlank() || chapterPreview.isNotBlank()
                            || characterSnapshot.isNotBlank() || foreshadowing.isNotBlank()
                            || plotPreviewState.isNotBlank() || mergedPlayerPlan?.isNotBlank() == true
                            || nodeIntents.isNotEmpty()

                    // 收集本轮交互 NPC 的 roleId，供下一轮 system prompt 注入补充信息
                    val recentNpcIds = buildSet {
                        // CODE_EXACT 匹配：直接拿到 roleId
                        for (match in codeMatches) {
                            if (match is RoomAdventureService.NpcMatchResult.Exact) {
                                add(match.entity.roleId)
                            }
                        }
                        // LLM 提取的交互 NPC：按名称查询 DB 获取 roleId
                        if (interactedNpcs.isNotEmpty()) {
                            try {
                                val allNpcs = roomAdventureService.getRoleInfosByRoomAndScene(roomId, effectiveSceneId)
                                for (npc in interactedNpcs) {
                                    val matched = allNpcs.find {
                                        it.roleName.equals(npc.name, ignoreCase = true) ||
                                                it.roleName.contains(npc.name, ignoreCase = true) ||
                                                npc.name.contains(it.roleName, ignoreCase = true)
                                    }
                                    if (matched != null) add(matched.roleId)
                                }
                            } catch (_: Exception) { /* 查询失败不影响主流程 */ }
                        }
                    }.joinToString(",").takeIf { it.isNotBlank() }

                    val hasRecentNpcIds = recentNpcIds != null
                    val consistencyWarning = worldChanges.consistencyIssues
                        .takeIf { it.isNotEmpty() }
                        ?.joinToString("\n")

                    if (hasNarrativeState || finalSnapshot.isNotBlank() || hasRecentNpcIds || consistencyWarning != null) {
                        val updatedRecord = createdAiRecord.copy(
                            summaryContent = summary.takeIf { it.isNotBlank() },
                            chapterPreview = chapterPreview.takeIf { it.isNotBlank() },
                            characterSnapshot = characterSnapshot.takeIf { it.isNotBlank() },
                            // 伏笔仅在调用C成功时覆盖写入；失败时保留旧值，防止清空DB中活跃伏笔
                            foreshadowing = if (memoryExtractionSucceeded)
                                foreshadowing.takeIf { it.isNotBlank() } else previousStateRecord?.foreshadowing,
                            // 前置产物轮（previewTargetRecordId 非空）指导落 N-1 记录（下方补写），当轮记录不写
                            plotPreviewState = if (previewTargetRecordId != null) null
                            else plotPreviewState.takeIf { it.isNotBlank() },
                            playerPlan = mergedPlayerPlan?.takeIf { it.isNotBlank() },
                            // 细纲未实现意图：空列表写 "[]"（有意图数据但本轮已全兑现 → 下轮导演按结束状态全新规划），
                            // 不写 null（null 会被下一轮误判为 legacy 无意图 → 回退旧全文承接，复活复制 bug）
                            chapterPreviewIntents = nodeIntents.let { JSONArray(it).toString() },
                            playerSnapshot = finalSnapshot.takeIf { it.isNotBlank() },
                            recentNpcIds = recentNpcIds,
                            consistencyWarning = consistencyWarning
                        )
                        roomDialogueHistoryRepository.update(updatedRecord)
                        // 前置B产物落库到 N-1 记录（本轮执行所用指导的 merge+富集版；与 3.5d 开场白落点同一坐标约定：
                        // record k 的 plot_preview_state = 第 k+1 轮的指导）。merge 产出为空时不触碰 N-1
                        // （保留其既有预告作递推基准，仅滞后一代，优于清空断链）。
                        if (previewTargetRecordId != null && previewTargetRecordId != createdAiRecord.roomHistoryId
                            && plotPreviewState.isNotBlank()
                        ) {
                            try {
                                roomDialogueHistoryRepository.getById(previewTargetRecordId)?.let { targetRecord ->
                                    roomDialogueHistoryRepository.update(
                                        targetRecord.copy(plotPreviewState = plotPreviewState)
                                    )
                                    AppLogger.d(TAG, "[Phase 6.5-merge] 前置B产物落库N-1记录: " +
                                            "targetId=$previewTargetRecordId, previewLen=${plotPreviewState.length}")
                                }
                            } catch (e: CancellationException) { throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5-merge] 前置B产物落库N-1失败（下轮递推基准滞后一代）: ${e.message}")
                            }
                        }
                        AppLogger.d(TAG, "[Phase 6.5-merge] 叙事字段+快照已合并写入: " +
                                "summaryLen=${summary.length}, outlineLen=${chapterPreview.length}, " +
                                "snapshotLen=${characterSnapshot.length}, foreshadowingLen=${foreshadowing.length}, " +
                                "plotPreviewLen=${plotPreviewState.length}, plotPreviewTargetId=$previewTargetRecordId, " +
                                "playerPlanLen=${mergedPlayerPlan?.length ?: 0}, " +
                                "intentsCnt=${nodeIntents.size}, " +
                                "playerSnapshotLen=${finalSnapshot.length}, recentNpcIds=${recentNpcIds?.split(",")?.size ?: 0}, " +
                                "consistencyWarnLen=${consistencyWarning?.length ?: 0}")
                    } else {
                        AppLogger.w(TAG, "[Phase 6.5-merge] 叙事字段和快照均为空")
                    }

                    // 硬门禁状态落定：B 报告随 6.5-merge 合并写落库 → OK（下一轮 Phase 0.5
                    // 唯一放行条件）；B 无内容(失败/整链降级)或合并写被跳过 → FAILED。
                    // 异常路径未执行到此处时保持无条目(PENDING)，同样被下一轮终止——
                    // 凡 B 内容不在 DB 一律不放行。
                    directorBStatus[lockKey(userId, roomId)] =
                        if (directorBDelivered) DirectorBStatus.OK else DirectorBStatus.FAILED

                    // 副本进度推进（判定依据见 [advanceDungeonProgress]；外提控 64KB 方法上限）
                    advanceDungeonProgress(plotPreviewState, roomId, dungeonCurrentRound)

                    // 角色/势力独立谋划持久化（世界独立运转推进态）：每 actor 幂等 upsert
                    if (actorSchemeRepo != null && mergedActorSchemes.isNotEmpty()) {
                        try {
                            actorSchemeRepo.upsertSchemes(
                                roomId = roomId,
                                updatedRoundId = createdAiRecord.roomHistoryId.toLong(),
                                schemes = mergedActorSchemes.map { s ->
                                    com.ai.stargglechat.data.local.entity.adventure.ActorSchemeEntity(
                                        schemeId = "",
                                        actorName = s.actor,
                                        roomId = roomId,
                                        goal = s.goal,
                                        motive = s.motive.takeIf { it.isNotBlank() },
                                        currentStep = s.currentStep,
                                        nextMove = s.nextMove,
                                        conflictWithPlayer = s.conflictWithPlayer,
                                        timeline = s.timeline,
                                        status = s.status,
                                        updatedRoundId = createdAiRecord.roomHistoryId.toLong()
                                    )
                                }
                            )
                            AppLogger.d(TAG, "[Phase 6.5-actorScheme] 独立谋划已写入: ${mergedActorSchemes.size} 条 (ACTIVE=${mergedActorSchemes.count { it.status == "ACTIVE" }})")
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 6.5-actorScheme] 独立谋划写入失败: ${e.message}")
                        }
                    }

                    // 6.5a+: 保存结构化伏笔到 adventure_foreshadowing 表（外提控 64KB 方法上限）
                    persistDirectorForeshadowings(
                        foreshadowingItems = narrativeResult.foreshadowingItems,
                        roomId = roomId,
                        effectiveSceneId = effectiveSceneId,
                        createdAiRecord = createdAiRecord,
                        replyText = replyText
                    )
                } // coroutineScope 结束

                // 6.5b RAG语义索引（旧版单向量 + 新版多粒度索引）
                // 旧版：保持兼容，summaryContent → 单向量存入 room_dialogue_history
                saveDialogueEmbedding(
                    roomHistoryId = createdAiRecord.roomHistoryId,
                    userMessage = userMessage,
                    systemResponse = replyText,
                    summaryContent = summary.takeIf { it.isNotBlank() }
                )
                // 新版：key_moments → 多向量 + 实体标签存入 room_rag_index
                if (keyMoments.isNotEmpty()) {
                    try {
                        roomAdventureService.saveKeyMoments(
                            roomHistoryId = createdAiRecord.roomHistoryId,
                            roomId = roomId,
                            sceneId = effectiveSceneId,
                            chatNo = chatNo,
                            moments = keyMoments,
                            embeddingService = embeddingService,
                            dialogueTime = createdAiRecord.dialogueTime,
                            dialogueRound = createdAiRecord.roomHistoryId.toLong()
                        )
                        AppLogger.d(TAG, "[Phase 6.5b] RAG多粒度索引已保存: chunks=${keyMoments.size}")
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 6.5b] RAG多粒度索引保存失败: ${e.message}")
                    }
                } else {
                    AppLogger.d(TAG, "[Phase 6.5b] 无key_moments，跳过多粒度索引（将使用旧版单向量RAG）")
                }

                // 6.5b2 冒险事件日志：将关键事件/约定持久化到 room_role_task 表
                // 仅填充 publisher_npc 和 task_desc，其他非必填字段置空，作为事件日志供后续查询
                if (keyMoments.isNotEmpty()) {
                    try {
                        var eventLogCount = 0
                        for (moment in keyMoments) {
                            try {
                                roomAdventureService.createTask(RoomRoleTaskEntity(
                                    taskId = "",
                                    roomId = roomId,
                                    sceneId = effectiveSceneId,
                                    roleId = userId,
                                    publisherNpc = moment.npcs.takeIf { it.isNotBlank() },
                                    taskName = moment.type.takeIf { it.isNotBlank() },
                                    taskType = "事件日志",
                                    taskDesc = moment.text.takeIf { it.isNotBlank() },
                                    taskReward = null,
                                    taskPenalty = null,
                                    taskStatus = null,
                                    completeCondition = null
                                ))
                                eventLogCount++
                            } catch (e: CancellationException) { throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5b2] 事件日志写入失败: type=${moment.type}, ${e.message}")
                            }
                        }
                        AppLogger.d(TAG, "[Phase 6.5b2] 冒险事件日志已保存: $eventLogCount/${keyMoments.size} 条")
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 6.5b2] 冒险事件日志保存失败: ${e.message}")
                    }
                }

                // 6.5e-New 新增 NPC 对账：仅处理 asyncA 中代码层未匹配到的 NPC
                // CODE_EXACT/CODE_AMBIGUOUS 更新已在 coroutineScope 中并行完成
                try {
                    val unmatchedNpcs = interactedNpcs.filter { npc ->
                        matchedNames.none { matched ->
                            npc.name.equals(matched, ignoreCase = true) ||
                                    npc.name.contains(matched, ignoreCase = true) ||
                                    matched.contains(npc.name, ignoreCase = true)
                        }
                    }
                    if (unmatchedNpcs.isNotEmpty()) {
                        AppLogger.d(TAG, "[Phase 6.5e-New] 未匹配 NPC: ${unmatchedNpcs.size} 个 → 查重判断")
                        val newInputs = unmatchedNpcs.map { npc ->
                            RoomAdventureCallService.NpcReconciliationInput(
                                name = npc.name,
                                codeName = npc.codeName,
                                interaction = npc.interaction,
                                matchSource = RoomAdventureCallService.MatchSource.LLM_EXTRACTED_NEW
                            )
                        }
                        val newNpcSummary = try {
                            roomAdventureService.buildSceneNpcSummary(
                                roomId, effectiveSceneId, includeOmittedHint = false, includeWithoutMemory = true
                            )
                        } catch (_: Exception) { "" }
                        val newAllNpcNameList = try {
                            roomAdventureService.buildAllNpcNameList(roomId, effectiveSceneId)
                        } catch (_: Exception) { "" }

                        val decisions = roomAdventureCallService.reconcileNpcInfo(
                            inputs = newInputs,
                            sceneNpcSummary = newNpcSummary,
                            allNpcNameList = newAllNpcNameList,
                            userInfo = userInfo,
                            aiReply = replyText,
                            roomPowerDesc = roomPowerDesc
                        )
                        if (decisions.isNotEmpty()) {
                            roomAdventureService.reconcileNpcs(decisions, roomId, effectiveSceneId)
                            val createCount = decisions.count { it.action == "CREATE" }
                            val skipCount = decisions.count { it.action == "SKIP" }
                            AppLogger.d(TAG, "[Phase 6.5e-New] 完成: 创建$createCount, 跳过$skipCount")
                        }
                    } else {
                        AppLogger.d(TAG, "[Phase 6.5e-New] 全部 NPC 已被代码层匹配覆盖，跳过")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 6.5e-New] 新增 NPC 对账失败: ${e.message}")
                }

                // 6.5f NPC 交互记忆持久化：将 extractNarrativeInfo 提取的记忆写入独立表
                if (roleMemories.isNotEmpty()) {
                    try {
                        val sceneRoles = roomAdventureService.getRoleInfosByRoomAndScene(roomId, effectiveSceneId)
                        var persisted = 0
                        for (mem in roleMemories) {
                            // 按名称模糊匹配 role_id
                            val matched = sceneRoles.find { r ->
                                r.roleName.equals(mem.roleName, ignoreCase = true) ||
                                        r.roleName.contains(mem.roleName, ignoreCase = true) ||
                                        mem.roleName.contains(r.roleName, ignoreCase = true)
                            }
                            if (matched != null) {
                                roomAdventureService.persistRoleMemory(
                                    roleId = matched.roleId,
                                    roleName = matched.roleName,
                                    roomId = roomId,
                                    sceneId = effectiveSceneId,
                                    historyId = createdAiRecord.roomHistoryId,
                                    relationMemory = mem.memory
                                )
                                persisted++
                            } else {
                                AppLogger.d(TAG, "[Phase 6.5f] 未匹配到NPC「${mem.roleName}」的 roleId，跳过记忆持久化")
                            }
                        }
                        AppLogger.d(TAG, "[Phase 6.5f] NPC记忆持久化完成: $persisted/${roleMemories.size} 条")

                        // 6.5g NPC 记忆入 RAG 索引：将每条记忆嵌入到 room_rag_index，
                        // 使其可被语义检索召回（用户问"老张上次"→命中"铁匠老张打造精钢长剑"）
                        if (persisted > 0 && embeddingService != null) {
                            try {
                                val npcChunks = mutableListOf<RoomRagIndexEntity>()
                                for (mem in roleMemories) {
                                    val matched = sceneRoles.find { r ->
                                        r.roleName.equals(mem.roleName, ignoreCase = true) ||
                                                r.roleName.contains(mem.roleName, ignoreCase = true) ||
                                                mem.roleName.contains(r.roleName, ignoreCase = true)
                                    }
                                    if (matched != null && mem.memory.isNotBlank()) {
                                        val vector = try {
                                            embeddingService.embedDocument("npc_memory: ${mem.memory.take(256)}")
                                        } catch (_: Exception) { continue }
                                        val vectorStr = vector.joinToString(",") { String.format("%.8f", it) }
                                        npcChunks.add(
                                            RoomRagIndexEntity(
                                                chunkId = "",
                                                roomHistoryId = createdAiRecord.roomHistoryId,
                                                roomId = roomId,
                                                sceneId = effectiveSceneId,
                                                chatNo = chatNo,
                                                chunkText = mem.memory,
                                                chunkType = "npc_memory",
                                                npcNames = matched.roleName,
                                                locationTags = null,
                                                itemTags = null,
                                                keywords = null,
                                                embeddingVector = vectorStr,
                                                dialogueTime = createdAiRecord.dialogueTime
                                            )
                                        )
                                    }
                                }
                                if (npcChunks.isNotEmpty()) {
                                    roomAdventureService.saveRagChunks(npcChunks)
                                    AppLogger.d(TAG, "[Phase 6.5g] NPC记忆入RAG索引完成: ${npcChunks.size} 条")
                                }
                            } catch (e2: CancellationException) { throw e2
                            } catch (e2: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5g] NPC记忆入RAG索引失败: ${e2.message}")
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 6.5f] NPC记忆持久化失败: ${e.message}")
                    }
                }

                // 6.5h 条件型任务写入：将 Call A 提取的承诺/约定/条件目标写入 room_role_task
                if (conditionalTasks.isNotEmpty()) {
                    try {
                        // 去重基准：同 room+scene 下本人活跃任务（排除 DORMANT/已完成/他人任务，
                        // 与展示端过滤一致，避免已完成约定被规范化查重误挡无法重新登记）
                        val existingTasks = roomAdventureService.getTasksByRoomAndScene(roomId, effectiveSceneId)
                            .filter { it.roleId == userId && it.taskStatus != "DORMANT" &&
                                    !it.taskStatus.equals("completed", ignoreCase = true) }
                        // 规范化任务名/描述去重键（历史脏数据 + 本批次即时登记，见 normalizeTaskDedupKey）
                        val seenNameKeys = existingTasks
                            .mapNotNull { it.taskName?.let(::normalizeTaskDedupKey) }.toMutableSet()
                        val seenDescKeys = existingTasks
                            .mapNotNull { it.taskDesc?.let(::normalizeTaskDedupKey) }.toMutableSet()
                        var written = 0
                        for (task in conditionalTasks) {
                            val nameKey = normalizeTaskDedupKey(task.taskName)
                            val descKey = task.taskDesc?.let(::normalizeTaskDedupKey).orEmpty()
                            // 去重：规范化名或描述已存在（含本批次已写入的）则跳过
                            val isDup = (nameKey.isNotBlank() && nameKey in seenNameKeys) ||
                                    (descKey.isNotBlank() && descKey in seenDescKeys)
                            if (isDup) {
                                AppLogger.d(TAG, "[Phase 6.5h] 任务已存在（规范化查重），跳过: ${task.taskName}")
                                continue
                            }
                            // 解析 parent_task_id：LLM 给的是 task_name，需映射到实际 task_id
                            val parentId = task.parentTaskId.takeIf { it.isNotBlank() }?.let { parentName ->
                                existingTasks.find {
                                    it.taskName?.contains(parentName, ignoreCase = true) == true
                                }?.taskId
                            }
                            try {
                                roomAdventureService.createTask(RoomRoleTaskEntity(
                                    taskId = "",
                                    roomId = roomId,
                                    sceneId = effectiveSceneId,
                                    roleId = userId,
                                    publisherNpc = task.publisherNpc.takeIf { it.isNotBlank() },
                                    taskName = task.taskName,
                                    taskType = task.taskType.ifBlank { "约定" },
                                    taskDesc = task.taskDesc.takeIf { it.isNotBlank() },
                                    taskStatus = task.taskStatus.takeIf { it.isNotBlank() } ?: "ACTIVE",
                                    triggerType = task.triggerType.takeIf { it.isNotBlank() },
                                    triggerCondition = task.triggerCondition.takeIf { it.isNotBlank() },
                                    parentTaskId = parentId,
                                    dormantUntilCondition = task.dormantUntilCondition
                                ))
                                written++
                                // 写入后即时登记去重键，防止同批次内近重复约定重复写入
                                if (nameKey.isNotBlank()) seenNameKeys.add(nameKey)
                                if (descKey.isNotBlank()) seenDescKeys.add(descKey)
                                AppLogger.d(TAG, "[Phase 6.5h] 写入条件型任务: ${task.taskName}" +
                                        if (parentId != null) " (依赖: ${task.parentTaskId})" else "")
                            } catch (e: CancellationException) { throw e
                            } catch (e: Exception) {
                                AppLogger.w(TAG, "[Phase 6.5h] 写入条件型任务失败: ${task.taskName}, ${e.message}")
                            }
                        }
                        AppLogger.d(TAG, "[Phase 6.5h] 条件型任务写入完成: $written/${conditionalTasks.size}")
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "[Phase 6.5h] 条件型任务写入失败: ${e.message}")
                    }
                }

                // ===== Phase 6.9 全书大纲补生成（幂等检查，非每轮产出）=====
                // 置于 Phase 7 之前：冷启动首轮即先有大纲，首个副本便受大纲约束（region_action 判定有据）。
                // 单行制（生成即 ACTIVE）：有行 → 跳过；无行 → 生成；失败仅告警下一轮重试——
                // 大纲是增强层不是依赖层，缺大纲时副本/弧线退回自由生成（fail-open），绝不阻塞主流程。
                // （生成体在 generateWorldOutlineIfNeeded：launchBackgroundTasks 方法体已逼近 JVM 64KB 上限，禁止再内联扩张）
                if (worldOutlineRepo != null) {
                    val outlineWorldFoundation = listOf(
                        freshScene?.dialogueScene?.takeIf { it.isNotBlank() },
                        effectiveSceneDescription.takeIf { it.isNotBlank() },
                        roomPowerDesc?.let { "力量体系：$it" }
                    ).filterNotNull().joinToString("\n").takeIf { it.isNotBlank() }
                    generateWorldOutlineIfNeeded(
                        roomId = roomId,
                        sceneId = effectiveSceneId,
                        userId = userId,
                        tagList = freshScene?.tagList,
                        worldFoundation = outlineWorldFoundation,
                        playerSnapshotText = try { playerCache.toSnapshot() } catch (e: Exception) { null },
                        userPreference = try {
                            latestPlotPreviewState?.let { JSONObject(it).optString("userPreference") }?.takeIf { it.isNotBlank() }
                        } catch (e: Exception) { null },
                        recentSummaries = recentDialogueSummaries,
                        actorSchemesText = previousActorSchemesText,
                        // 既有势力/NPC 预设（世界内生取材）：组织地图 + 场景NPC档案已在导演注入链算好，直接复用零新增查询
                        presetMapSummary = mapDescForDirector,
                        presetNpcSummary = sceneNpcSummaryForDirector
                    )
                }

                // ===== Phase 7 完整副本补生成（幂等检查，非每轮产出；判定见 [generateDungeonIfNeeded]，外提控 64KB）=====
                generateDungeonIfNeeded(
                    roomId = roomId,
                    effectiveSceneId = effectiveSceneId,
                    userId = userId,
                    playerCache = playerCache,
                    freshScene = freshScene,
                    effectiveSceneDescription = effectiveSceneDescription,
                    roomPowerDesc = roomPowerDesc,
                    latestPlotPreviewState = latestPlotPreviewState,
                    recentDialogueSummaries = recentDialogueSummaries,
                    previousActorSchemesText = previousActorSchemesText
                )

            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 6.5] 异步摘要/RAG/L0记忆/NPC对账/资产对账/分支方向存储失败: ${e.message}")
            }
        } // mutex.withLock
    }

    /**
     * Phase 7 完整副本补生成（幂等检查，非每轮产出）。
     * 触发时机三合一：冷启动（开局无副本）/ 空窗兜底（PENDING 未就绪的轮次）/
     * 完成触发（本轮 final_cleared 置 COMPLETED 后，此处发现无未完结副本即生成下一个）。
     * 生成失败仅日志告警，下一轮后台任务再查再补——副本是结构层不是状态层，宁缺勿滥，绝不阻塞主流程。
     * 自 [launchBackgroundTasks] 外提为独立函数（JVM 64KB 方法上限，导演链迁移加参触顶）。
     */
    private suspend fun generateDungeonIfNeeded(
        roomId: String,
        effectiveSceneId: String,
        userId: String,
        playerCache: PlayerStateCache,
        freshScene: RoomCardSceneEntity?,
        effectiveSceneDescription: String,
        roomPowerDesc: String?,
        latestPlotPreviewState: String?,
        recentDialogueSummaries: String?,
        previousActorSchemesText: String?
    ) {
        val dungeonRepo = dungeonRepo ?: return
        try {
            val unfinished = dungeonRepo.getUnfinishedByRoom(roomId)
            if (unfinished.isEmpty()) {
                // 主角状态快照（实力/资产真源，实力保底对账基准）+ 用户核心欲望（上轮 plotPreviewState 解析）
                val playerSnapshotText = try { playerCache.toSnapshot() } catch (e: Exception) { null }
                val userPreferenceFromPreview = try {
                    latestPlotPreviewState?.let { JSONObject(it).optString("userPreference") }?.takeIf { it.isNotBlank() }
                } catch (e: Exception) { null }

                // 上一副本结算与未回收伏笔遗留（副本间连续性：禁无视遗留另起炉灶）
                val lastCompleted = dungeonRepo.getByRoom(roomId).lastOrNull { it.status == "COMPLETED" }
                val activeForeshadowings = try {
                    foreshadowingRepo?.getActiveForeshadowings(roomId, effectiveSceneId).orEmpty()
                } catch (e: Exception) { emptyList() }
                val lastDungeonContext = buildString {
                    if (lastCompleted != null) {
                        appendLine("上一副本「${lastCompleted.title}」已完成：最终目标=${lastCompleted.finalGoal}；完成方式=${lastCompleted.completionCriteria}")
                    } else {
                        appendLine("无上一副本（首个副本）")
                    }
                    if (activeForeshadowings.isNotEmpty()) {
                        appendLine("未回收伏笔遗留（可择机编入本副本收束）：")
                        activeForeshadowings.take(10).forEach { appendLine("- [${it.foreshadowType}] ${it.content}") }
                    }
                }.trim()

                val tagList = freshScene?.tagList
                val worldFoundation = listOf(
                    freshScene?.dialogueScene?.takeIf { it.isNotBlank() },
                    effectiveSceneDescription.takeIf { it.isNotBlank() },
                    roomPowerDesc?.let { "力量体系：$it" }
                ).filterNotNull().joinToString("\n").takeIf { it.isNotBlank() }

                // 全书大纲·当前地区段投影（副本按大纲当前地区生成；无大纲=null 自由生成）
                val outlineContext = try {
                    worldOutlineRepo?.getByRoom(roomId)?.let {
                        com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildDungeonContext(it)
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

                AppLogger.d(TAG, "[Phase 7] 无未完结副本，开始生成完整副本...")
                val design = roomAdventureCallService.extractDungeonBrief(
                    worldFoundation = worldFoundation,
                    playerSnapshotText = playerSnapshotText,
                    userPreference = userPreferenceFromPreview,
                    recentSummaries = recentDialogueSummaries,
                    lastDungeonContext = lastDungeonContext,
                    actorSchemesText = previousActorSchemesText,
                    tagList = tagList,
                    userId = userId,
                    outlineContext = outlineContext
                )
                if (design != null) {
                    // 地区指针推进（副本生成已按 region_action 判定：advance=新副本即下一地区开局副本）：
                    // 在 create 副本前更新，保证副本与大纲地区指针一致
                    advanceOutlineRegionIfNeeded(roomId, design.regionAction)
                    dungeonRepo.create(AdventureDungeonEntity(
                        dungeonId = dungeonRepo.nextId(),
                        roomId = roomId,
                        sceneId = effectiveSceneId,
                        userId = userId,
                        title = design.title,
                        finalGoal = design.finalGoal,
                        completionCriteria = design.completionCriteria,
                        powerGuarantee = design.powerGuarantee.takeIf { it.isNotBlank() },
                        entryHook = design.entryHook.takeIf { it.isNotBlank() },
                        stagesJson = org.json.JSONArray(design.stages).toString(),
                        dungeonBrief = design.brief,
                        roundBudget = design.roundBudget,
                        status = "PENDING",
                        genreLabel = GenrePromptConfig.resolve(tagList).genreLabel
                    ))
                    AppLogger.d(TAG, "[Phase 7] 完整副本已生成（PENDING）: 「${design.title}」目标=${design.finalGoal}, 阶段=${design.stages.size}, 预算=${design.roundBudget}轮")
                } else {
                    AppLogger.w(TAG, "[Phase 7] 完整副本生成失败（无效输出），下一轮重试")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 7] 完整副本补生成失败（下一轮重试）: ${e.message}")
        }
    }

    // ==================== 全书大纲（Phase 6.9 / Phase 7 联动） ====================

    /**
     * Phase 6.9 全书大纲补生成/滚动延伸（幂等，非每轮产出）：置于 Phase 7 之前保证冷启动首个副本受大纲约束。
     * 单行制（生成即 ACTIVE）：无行 → 初次生成；有行 → 滚动延伸闸（见 [extendWorldOutlineIfNeeded]）；
     * 失败仅告警下一轮重试——
     * 增强层非依赖层，缺大纲时副本/弧线退回自由生成（fail-open），绝不阻塞主流程。
     *
     * 注意：从 launchBackgroundTasks 抽出的独立方法——该方法体已逼近 JVM 64KB 上限
     * （MethodTooLargeException），新增逻辑一律走独立私有方法，禁止再内联扩张。
     */
    private suspend fun generateWorldOutlineIfNeeded(
        roomId: String,
        sceneId: String,
        userId: String,
        tagList: String?,
        worldFoundation: String?,
        playerSnapshotText: String?,
        userPreference: String?,
        recentSummaries: String?,
        actorSchemesText: String?,
        presetMapSummary: String?,
        presetNpcSummary: String?
    ) {
        val repo = worldOutlineRepo ?: return
        try {
            val existing = repo.getByRoom(roomId)
            if (existing != null) {
                // 已有大纲 → 滚动延伸闸（指针逼近末段时追加下一段地区链；未逼近则无操作）
                extendWorldOutlineIfNeeded(existing, playerSnapshotText, recentSummaries)
                return
            }
            AppLogger.d(TAG, "[Phase 6.9] 无全书大纲，开始生成...")
            val outline = roomAdventureCallService.extractWorldOutlineBrief(
                worldFoundation = worldFoundation,
                playerSnapshotText = playerSnapshotText,
                userPreference = userPreference,
                recentSummaries = recentSummaries,
                actorSchemesText = actorSchemesText,
                tagList = tagList,
                userId = userId,
                presetMapSummary = presetMapSummary,
                presetNpcSummary = presetNpcSummary
            )
            if (outline != null) {
                repo.create(AdventureWorldOutlineEntity(
                    outlineId = repo.nextId(),
                    roomId = roomId,
                    sceneId = sceneId,
                    userId = userId,
                    title = outline.title,
                    globalEndpoint = outline.globalEndpoint,
                    protagonistAnchor = outline.protagonistAnchor.takeIf { it.isNotBlank() },
                    regionsJson = AdventureWorldOutlineEntity.serializeRegions(outline.regions),
                    mainLinesJson = AdventureWorldOutlineEntity.serializeMainLines(outline.mainLines),
                    status = "ACTIVE",
                    genreLabel = GenrePromptConfig.resolve(tagList).genreLabel
                ))
                AppLogger.d(TAG, "[Phase 6.9] 全书大纲已生成: 「${outline.title}」终点=${outline.globalEndpoint}, 地区=${outline.regions.size}, 主线=${outline.mainLines.size}")
            } else {
                AppLogger.w(TAG, "[Phase 6.9] 全书大纲生成失败（无效输出），下一轮重试")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 6.9] 全书大纲补生成失败（下一轮重试）: ${e.message}")
        }
    }

    /**
     * Phase 6.9 滚动延伸：指针逼近地区链末段（距末段 ≤1 个地区）时，以骨架续写模式追加下一段地区链。
     * append-only：全局终点/既有地区/既有势力/既有配角一律不动；主线旧优先合并去重（总量 ≤3）。
     * 幂等口径：新段 3-6 个地区落库后指针与新末端的距离自然拉开，闸自动关闭，无需行外延伸状态；
     * 失败不落库不推进，下一轮 Phase 6.9 重试。首轮与已有大纲均不受影响（增强层非依赖层）。
     */
    private suspend fun extendWorldOutlineIfNeeded(
        outline: AdventureWorldOutlineEntity,
        playerSnapshotText: String?,
        recentSummaries: String?
    ) {
        if (!outline.needsExtension()) return
        val repo = worldOutlineRepo ?: return
        try {
            val context = com.ai.stargglechat.data.util.WorldOutlinePromptBuilder.buildExtensionContext(outline)
            if (context == null) {
                AppLogger.w(TAG, "[Phase 6.9] 大纲延伸跳过（地区链缺失，无法续写）")
                return
            }
            val result = roomAdventureCallService.extendWorldOutlineBrief(
                extensionContext = context,
                playerSnapshotText = playerSnapshotText,
                recentSummaries = recentSummaries,
                userId = outline.userId
            )
            if (result == null) {
                AppLogger.w(TAG, "[Phase 6.9] 大纲延伸生成失败（无效输出），下一轮重试")
                return
            }
            // append-only 合并：旧地区链在前，新段追加；主线旧优先去重合并（旧满 3 条则新线不收）
            val mergedRegions = outline.regionList() + result.regions
            val mergedLines = AdventureWorldOutlineEntity.mergeMainLines(outline.mainLineList(), result.mainLines)
            repo.update(outline.copy(
                regionsJson = AdventureWorldOutlineEntity.serializeRegions(mergedRegions),
                mainLinesJson = AdventureWorldOutlineEntity.serializeMainLines(mergedLines),
                updatedAt = System.currentTimeMillis()
            ))
            AppLogger.d(TAG, "[Phase 6.9] 大纲滚动延伸: +${result.regions.size} 地区（共 ${mergedRegions.size}），主线=${mergedLines.size} 条")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 6.9] 大纲滚动延伸失败（下一轮重试）: ${e.message}")
        }
    }

    /**
     * Phase 7 联动：副本生成 region_action=advance 时推进大纲地区指针（越界钳制，地区链走完不再推进）。
     * 失败仅告警不影响副本创建（副本内容已按下一地区设计，指针下轮自愈）。
     */
    private suspend fun advanceOutlineRegionIfNeeded(roomId: String, regionAction: String) {
        if (regionAction != "advance") return
        val repo = worldOutlineRepo ?: return
        try {
            val outline = repo.getByRoom(roomId) ?: return
            val nextIndex = (outline.currentRegionIndex + 1).coerceAtMost(outline.regionList().size - 1)
            if (nextIndex != outline.currentRegionIndex) {
                repo.update(outline.copy(currentRegionIndex = nextIndex, updatedAt = System.currentTimeMillis()))
                AppLogger.d(TAG, "[Phase 7] 大纲地区推进: 第 ${nextIndex + 1} 地区（region_action=advance）")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 7] 大纲地区推进失败（副本照常创建）: ${e.message}")
        }
    }

    // ==================== 主角行动计划合并防护 ====================

    /**
     * 主角行动计划合并防护（冲突防火墙）。
     *
     * 导演(A2)同时写计划又写剧情，存在利益冲突：可能为随机剧情自编新目标来"自圆其说"。
     * 此处对主线目标变更做证据门禁 + 形状归一化：无用户/世界依据时拒绝新计划，保守保留上一轮。
     *
     * @param previousPlan 上一轮计划 JSON 文本（null=首轮）
     * @param newPlan 导演本轮输出的计划 JSON 文本
     * @param userMessage 本轮用户发言（主线目标变更的证据来源之一）
     * @param tasksCompletedNames 本轮已完成任务名列表（世界事实）
     * @param worldChanges 6.5d 世界状态对账结果（实力/财富变化证据）
     * @return 归一化后的计划 JSON 文本；无有效计划时返回 previousPlan（含 null）
     */
    private fun mergePlayerPlan(
        previousPlan: String?,
        newPlan: String?,
        userMessage: String,
        tasksCompletedNames: List<String>,
        worldChanges: RoomAdventureCallService.WorldStateChanges?
    ): String? {
        // 1. 空输入 → 保留上一轮
        val newText = newPlan?.takeIf { it.isNotBlank() } ?: return previousPlan
        val newJson = try { JSONObject(newText) } catch (_: Exception) { return previousPlan }

        // 2. 形状归一化：1 主线 + ≤2 次线，每项必须含 goal + next_step，否则整份弃用
        val normalized = normalizePlanShape(newJson) ?: return previousPlan

        // 3. 主线目标变更证据门禁（只有用户/世界信号可换主轴，导演自编剧情不算依据）
        val prevPrimaryGoal = try {
            JSONObject(previousPlan ?: "{}")
                .optJSONObject("primary")?.optString("goal", "")?.trim()
        } catch (_: Exception) { null }

        if (prevPrimaryGoal != null && prevPrimaryGoal != normalized.first) {
            val hasEvidence = hasPrimaryChangeEvidence(userMessage, tasksCompletedNames, worldChanges)
            if (!hasEvidence) {
                AppLogger.w(TAG, "[主角行动计划] 主线目标变更无本轮依据，拒绝新计划，保留上一轮: '$prevPrimaryGoal' → '${normalized.first}'")
                return previousPlan
            }
        }
        return normalized.second
    }

    /**
     * 计划形状归一化：保证 1 主线 + ≤2 次线，每项含 goal + next_step。
     * @return (primaryGoal, 归一化 JSON 文本)；形状非法返回 null（整份弃用）
     */
    private fun normalizePlanShape(json: JSONObject): Pair<String, String>? {
        val primary = json.optJSONObject("primary") ?: return null
        val goal = primary.optString("goal", "").trim()
        val nextStep = primary.optString("next_step", "").trim()
        if (goal.isBlank() || nextStep.isBlank()) return null  // 无目标或无下一步动作的目标不可执行

        fun track(obj: JSONObject): JSONObject = JSONObject().apply {
            put("goal", obj.optString("goal", "").trim().take(20))
            obj.optString("motive", "").trim().take(30).takeIf { it.isNotBlank() }?.let { put("motive", it) }
            obj.optString("progress", "").trim().take(30).takeIf { it.isNotBlank() }?.let { put("progress", it) }
            put("next_step", obj.optString("next_step", "").trim())
            obj.optString("needs", "").trim().take(30).takeIf { it.isNotBlank() }?.let { put("needs", it) }
            put("status", obj.optString("status", "ACTIVE").takeIf { it.isNotBlank() } ?: "ACTIVE")
        }

        val secondaryArr = json.optJSONArray("secondary") ?: JSONArray()
        val secondaries = JSONArray()
        for (i in 0 until secondaryArr.length()) {
            val t = secondaryArr.optJSONObject(i) ?: continue
            if (t.optString("goal", "").trim().isNotBlank() && t.optString("next_step", "").trim().isNotBlank()) {
                secondaries.put(track(t))
                if (secondaries.length() >= 2) break  // 最多 2 条次线，超出丢弃
            }
        }

        val out = JSONObject().apply {
            put("primary", track(primary))
            put("secondary", secondaries)
            json.optString("self_check", "").trim().take(120).takeIf { it.isNotBlank() }?.let { put("self_check", it) }
        }.toString()
        return goal to out
    }

    /**
     * 主线目标变更证据判定：用户/世界信号可换主轴，导演自编剧情不算依据。
     */
    private fun hasPrimaryChangeEvidence(
        userMessage: String,
        tasksCompletedNames: List<String>,
        worldChanges: RoomAdventureCallService.WorldStateChanges?
    ): Boolean {
        // 1) 用户消息给出明确新方向（排除"继续/接下来呢"式纯续接指令）
        if (userMessage.isNotBlank()) {
            val t = userMessage.trim()
            val continuationOnly = t.length <= 12 && PLAN_CONTINUATION_MARKERS.any { t.contains(it) }
            if (!continuationOnly) return true
        }
        // 2) 本轮有任务完成（世界事实，非导演自编）
        if (tasksCompletedNames.isNotEmpty()) return true
        // 3) 玩家实力/财富描述变化（owner 为空 = 玩家，见 applyWorldUpdate 语义）
        val powerChanged = worldChanges?.powerDescriptionUpdates?.any { it.owner.isNullOrBlank() } == true
        val wealthChanged = worldChanges?.wealthDescriptionUpdates?.any { it.owner.isNullOrBlank() } == true
        return powerChanged || wealthChanged
    }

    /** 用户纯续接指令标记（命中且消息≤12字时不算方向变更证据） */
    private val PLAN_CONTINUATION_MARKERS = listOf("继续", "接下来", "之后呢", "然后", "接着", "下一步")

    /**
     * 角色/势力独立谋划合并门禁（**连续性门禁**，与 [mergePlayerPlan] 的证据门禁有意分歧）。
     *
     * 世界独立运转的核心前提：主角不在场时角色/势力的谋划照常推进——所以**已有 ACTIVE 谋划的推进**
     * （next_move/current_step/timeline 前移）无条件信任，不做证据校验（那是 player_plan 的门禁语义）。
     *
     * 门禁职责拆分：
     * - **并集保全（强制）**：上一轮 ACTIVE 谋划缺 D 输出且未标 RESOLVED/DROPPED → 原样回退保全
     *   （防 D 遗忘离线势力致世界失忆）。
     * - **新进入口**：D 新增 actor 须锚定既有素材（sceneNpcSummary/组织地图/记忆/伏笔）——代码弱校验 +
     *   提示词自检双把关（防凭空发明新势力阴谋）。
     * - **推进信任**：已有谋划的 next_move/timeline 前移不做证据门禁。
     * - **卫生 + 上限**：goal/next_move 过短视为不可信（防退化输出抹掉真实谋划）；ACTIVE 总数 ≤ [maxActive]。
     *
     * @param previous 上一轮持久化的 ACTIVE 谋划（来自 actor_scheme 表）
     * @param new 导演调用 D 本轮输出的谋划
     * @param anchorTexts 锚定素材（场景NPC摘要/组织地图/记忆/伏笔），新谋划进入的弱校验依据
     * @param maxActive ACTIVE 谋划数量上限（超出按输出顺序保前，其余标 DROPPED 收束）
     */
    internal fun mergeActorSchemes(
        previous: List<ActorSchemeEntity>,
        new: List<RoomAdventureCallService.ActorScheme>,
        anchorTexts: List<String>,
        maxActive: Int = 4
    ): List<RoomAdventureCallService.ActorScheme> {
        val anchor = anchorTexts.filter { it.isNotBlank() }.joinToString("\n")
        val prevByActor = previous.associateBy { it.actorName.trim() }
        val result = linkedMapOf<String, RoomAdventureCallService.ActorScheme>()

        // 1. D 输出处理：信任推进；RESOLVED/DROPPED 终结；新 ACTIVE 须锚定
        for (scheme in new) {
            val name = scheme.actor.trim()
            if (name.isBlank()) continue
            val status = if (scheme.status == "RESOLVED" || scheme.status == "DROPPED") scheme.status else "ACTIVE"
            val prev = prevByActor[name]
            when {
                status != "ACTIVE" -> result[name] = scheme.copy(status = status)
                prev == null -> {
                    // 新进入口：弱锚定校验（actor 名须在素材文本中出现）；素材缺失时放行（无法验证不阻塞世界起步）
                    if (anchor.isNotBlank() && !anchor.contains(name)) continue
                    if (!isSchemeCredible(scheme.goal, scheme.nextMove)) continue
                    result[name] = scheme.copy(status = status)
                }
                else -> {
                    // 已有谋划：D 的推进版本若字段退化（过短）则保留上一轮（防抹掉真实推进）
                    result[name] = if (isSchemeCredible(scheme.goal, scheme.nextMove)) {
                        scheme.copy(status = status)
                    } else {
                        RoomAdventureCallService.ActorScheme(
                            actor = name, goal = prev.goal, motive = prev.motive.orEmpty(),
                            currentStep = prev.currentStep, nextMove = prev.nextMove,
                            conflictWithPlayer = prev.conflictWithPlayer, timeline = prev.timeline,
                            status = "ACTIVE"
                        )
                    }
                }
            }
        }

        // 2. 并集保全：上一轮 ACTIVE 谋划缺 D 输出且未标终结 → 原样回退保全（世界不失忆）
        for (prev in previous) {
            if (prev.status != "ACTIVE") continue
            val name = prev.actorName.trim()
            if (name.isBlank() || name in result) continue
            result[name] = RoomAdventureCallService.ActorScheme(
                actor = name, goal = prev.goal, motive = prev.motive.orEmpty(),
                currentStep = prev.currentStep, nextMove = prev.nextMove,
                conflictWithPlayer = prev.conflictWithPlayer, timeline = prev.timeline,
                status = "ACTIVE"
            )
        }

        // 3. 上限：ACTIVE ≤ maxActive，**既有 actor 优先于新进入者**（连续性保全优先——
        //    并集保全的离线势力不能被新势力挤掉；组内稳定排序保持 D 输出顺序）
        val activeOrder = result.values.filter { it.status == "ACTIVE" }
        val closed = result.values.filter { it.status != "ACTIVE" }
        val preservedNames = previous.filter { it.status == "ACTIVE" }.map { it.actorName.trim() }.toSet()
        val ordered = activeOrder.sortedBy { if (it.actor in preservedNames) 0 else 1 }
        val cappedActive = if (ordered.size <= maxActive) ordered
        else ordered.take(maxActive) + ordered.drop(maxActive).map { it.copy(status = "DROPPED") }
        return cappedActive + closed
    }

    /** goal/next_move 过短视为不可信（组合长度 < 12 字，防退化输出抹掉真实谋划）。 */
    private fun isSchemeCredible(goal: String, nextMove: String): Boolean {
        val g = goal.trim()
        val n = nextMove.trim()
        if (g.isEmpty() || n.isEmpty()) return false
        return g.length + n.length >= 12
    }

    // ==================== 辅助方法 ====================

    /**
     * 构建导演/记忆路的任务线摘要（主线优先标注），供 A1/A2 判定主线与支线优先级。
     *
     * 与 [buildPlayerSnapshotFromCache] 的任务展示同源过滤（排除事件日志 + DORMANT），
     * 但分组展示主线/支线，避免平铺导致主线淹没在支线列表中。
     */
    private suspend fun buildTaskLinesSummary(roomId: String, sceneId: String, userId: String): String {
        val tasks = try {
            roomAdventureService.getTasksByRoomAndScene(roomId, sceneId)
                .filter {
                    it.roleId == userId && it.taskType != "事件日志"
                            && it.taskStatus != "DORMANT" && !it.taskStatus.equals("completed", ignoreCase = true)
                }
        } catch (_: Exception) { emptyList() }
        if (tasks.isEmpty()) return ""
        // 展示前去重（近重复约定折叠，兜底历史脏数据，见 dedupeTasks）
        val tasksDeduped = dedupeTasks(tasks)
        val mainline = tasksDeduped.filter { it.taskType == "主线" }
        val side = tasksDeduped.filter { it.taskType != "主线" }
        return buildString {
            if (mainline.isNotEmpty()) {
                append("主线任务：\n")
                mainline.forEach { t ->
                    append("- ${t.taskName?.takeIf { it.isNotBlank() } ?: "未命名"}")
                    t.taskDesc?.takeIf { it.isNotBlank() }?.let { append("：$it") }
                    append("\n")
                }
            }
            if (side.isNotEmpty()) {
                append(if (mainline.isNotEmpty()) "支线任务（约定/委托/目标）：\n" else "任务：\n")
                side.forEach { t ->
                    append("- ${t.taskName?.takeIf { it.isNotBlank() } ?: "未命名"}")
                    t.taskDesc?.takeIf { it.isNotBlank() }?.let { append("：$it") }
                    append("\n")
                }
            }
        }.trimEnd()
    }

    /**
     * 幂等注册 A-GOLD 金手指来历伏笔（回收通道锚）。
     *
     * 双调用方：金手指就绪检查（ACTIVE 态每轮 ensure，防撤回级联删除后回收通道断链）与
     * 6.5d golden_finger_complete 应用（SEED→ACTIVE 后首次注册）。已有活跃 A-GOLD 时跳过（幂等）。
     *
     * full_text 用安全表设定（GoldenFingerPromptBuilder.buildSafeFullText，不含任何隐藏层真相）——
     * 旁白主 LLM system prompt 可见伏笔 full_text，隐藏来历只能走导演专属注入。
     */
    private suspend fun ensureGoldenFingerForeshadowing(
        roomId: String,
        sceneId: String,
        gf: AdventureGoldenFingerEntity,
        roomHistoryId: Int
    ) {
        val repo = foreshadowingRepo ?: return
        try {
            val hasActiveGold = repo.getActiveForeshadowings(roomId, sceneId)
                .any { it.foreshadowType == "A-GOLD" }
            if (hasActiveGold) return
            val hook = gf.hook?.takeIf { it.isNotBlank() }?.take(40) ?: "${gf.name}的来历成谜"
            repo.saveForeshadowings(listOf(
                ForeshadowingEntity(
                    foreshadowId = snowflakeIdGenerator.nextIdString(),
                    roomId = roomId,
                    sceneId = sceneId,
                    content = hook,
                    fullText = com.ai.stargglechat.data.util.GoldenFingerPromptBuilder.buildSafeFullText(gf),
                    foreshadowType = "A-GOLD",
                    plantedRound = roomHistoryId.toLong(),
                    roomHistoryId = roomHistoryId,
                    urgencyLevel = 3
                )
            ))
            AppLogger.d(TAG, "[金手指] A-GOLD 来历伏笔已注册(幂等ensure): ${gf.name}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[金手指] A-GOLD 注册失败（回收通道空窗）: ${e.message}")
        }
    }

    /**
     * 应用导演 B 的 golden_finger_complete：SEED → ACTIVE 落全字段 + 注册 A-GOLD 回收通道。
     * 幂等：仅 SEED 态消费；已有活跃 A-GOLD 时不重复注册（ensure 内部判重）。
     *
     * @return 应用后的最新金手指行（未应用/失败时返回原行）
     */
    private suspend fun applyGoldenFingerComplete(
        roomId: String,
        sceneId: String,
        roomHistoryId: Int,
        complete: JSONObject
    ): AdventureGoldenFingerEntity? {
        val repo = goldenFingerRepo ?: return null
        return try {
            val gf = repo.getByRoom(roomId) ?: return null
            if (gf.status != "SEED") return gf
            val completed = gf.copy(
                form = complete.optString("form", "").trim().take(20).ifBlank { gf.form },
                mechanism = complete.optString("mechanism", "").trim().takeIf { it.isNotBlank() },
                uniqueness = complete.optString("uniqueness", "").trim().takeIf { it.isNotBlank() },
                limits = complete.optString("limits", "").trim().takeIf { it.isNotBlank() },
                growthPath = complete.optString("growth_path", "").trim().takeIf { it.isNotBlank() },
                hook = complete.optString("hook", "").trim().takeIf { it.isNotBlank() },
                layersJson = AdventureGoldenFingerEntity.serializeLayers(
                    parseGoldenFingerLayers(complete.optJSONArray("layers"))
                ),
                status = "ACTIVE",
                updatedAt = System.currentTimeMillis()
            )
            repo.updateComplete(completed)
            AppLogger.d(TAG, "[金手指] golden_finger_complete 已应用: ${completed.name}, 分层=${completed.layerList().size}")
            ensureGoldenFingerForeshadowing(roomId, sceneId, completed, roomHistoryId)
            completed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[金手指] golden_finger_complete 应用失败（保持 SEED 下轮重试）: ${e.message}")
            null
        }
    }

    /** 解析导演 B 的金手指来历分层（轻过滤：title/content 均空白的层丢弃，layer 序号缺失按位置补 1 起）。 */
    private fun parseGoldenFingerLayers(array: JSONArray?): List<com.ai.stargglechat.data.local.entity.adventure.GoldenFingerLayer> {
        if (array == null) return emptyList()
        val result = mutableListOf<com.ai.stargglechat.data.local.entity.adventure.GoldenFingerLayer>()
        for (i in 0 until array.length()) {
            val o = array.optJSONObject(i) ?: continue
            val title = o.optString("title", "").trim()
            val content = o.optString("content", "").trim()
            if (title.isBlank() && content.isBlank()) continue
            result.add(com.ai.stargglechat.data.local.entity.adventure.GoldenFingerLayer(
                layer = if (o.has("layer")) o.optInt("layer", i + 1) else i + 1,
                title = title,
                content = content,
                unlock = o.optString("unlock", "").trim()
            ))
        }
        return result
    }

    /**
     * 金手指来历线回收解锁：本轮 foreshadowing_recycle 命中活跃 A-GOLD 且带 unlock 载荷时推进揭露进度。
     *
     * 命中判定：条目带非空 unlock 且 content 与 A-GOLD 勾子互含（导演下发的回收通道口径，content
     * 本就是「活跃伏笔关键词」）。揭露层数取 unlock_layer（缺省=下一未揭露层），以表行分层为真源；
     * 进度推进后刷新玩家资产 desc（「已揭露N/M层；功能:...」，功能清单取表行已揭露层 unlock，
     * 不采信 B 文本——表行为准防口径漂移）。终层揭露后 A-GOLD 代码侧置 RESOLVED
     * （金手指表行保持 ACTIVE：功能常驻，来历线完结）。
     *
     * 注意：撤回路径不走快照恢复，本进度可能超前一轮（多揭露一层）——已知取舍，可接受。
     */
    private suspend fun applyGoldenFingerUnlockIfRecycled(
        roomId: String,
        sceneId: String,
        roomHistoryId: Int,
        recycleArray: JSONArray?
    ) {
        val repo = goldenFingerRepo ?: return
        if (recycleArray == null || recycleArray.length() == 0) return
        try {
            val gf = repo.getByRoom(roomId) ?: return
            if (!gf.isActive()) return
            val layers = gf.layerList()
            if (layers.isEmpty() || gf.revealedLayers >= layers.size) return
            val goldRow = foreshadowingRepo?.getActiveForeshadowings(roomId, sceneId)
                ?.find { it.foreshadowType == "A-GOLD" } ?: return

            var hitItem: JSONObject? = null
            for (i in 0 until recycleArray.length()) {
                val item = recycleArray.optJSONObject(i) ?: continue
                val unlock = item.optString("unlock", "").trim()
                val content = item.optString("content", "").trim()
                if (unlock.isBlank() || content.isBlank()) continue
                if (content.contains(goldRow.content, ignoreCase = true) ||
                    goldRow.content.contains(content, ignoreCase = true)
                ) {
                    hitItem = item
                    break
                }
            }
            val item = hitItem ?: return

            val targetLayer = (item.optString("unlock_layer", "").trim().toIntOrNull()
                ?: (gf.revealedLayers + 1))
                .coerceIn(gf.revealedLayers + 1, layers.size)
            val updated = gf.copy(revealedLayers = targetLayer, updatedAt = System.currentTimeMillis())
            repo.update(updated)

            // 玩家资产 desc 刷新（功能真源同步到用户状态；功能清单取表行已揭露层，不采信 B 文本）
            val unlockedFeatures = layers.filter { it.layer <= targetLayer }
                .mapNotNull { it.unlock.takeIf { u -> u.isNotBlank() } }
            val desc = "已揭露$targetLayer/${layers.size}层" +
                    (if (unlockedFeatures.isNotEmpty()) "；功能:${unlockedFeatures.joinToString("/")}" else "")
            roomAdventureService.playerCache?.updateAssetDesc(gf.name, desc)
            AppLogger.d(TAG, "[金手指] 来历线揭露推进: ${gf.name} 第${targetLayer}/${layers.size}层, desc=$desc")

            // 终层揭露 → A-GOLD 来历线完结（代码侧 RESOLVED，不依赖 C 复盘判定）
            if (targetLayer >= layers.size) {
                foreshadowingRepo?.updateStatus(
                    goldRow.foreshadowId, "RESOLVED",
                    resolvedRound = roomHistoryId.toLong(),
                    resolveType = "FULL",
                    resolveSummary = "金手指来历完全揭露"
                )
                AppLogger.d(TAG, "[金手指] 来历线终层揭露，A-GOLD 已 RESOLVED: ${gf.name}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[金手指] 来历线解锁推进失败（下轮重试）: ${e.message}")
        }
    }

    /** 从 cache + 任务表构建 playerSnapshot（替代旧的 buildPlayerSnapshot） */
    private suspend fun buildPlayerSnapshotFromCache(
        cache: PlayerStateCache,
        userId: String,
        roomId: String,
        sceneId: String,
        activatedTaskIds: Set<String> = emptySet()
    ): String {
        // 仅提取真实玩家任务（排除"事件日志"内部记录 + DORMANT 休眠任务）
        val realTasks = try {
            roomAdventureService.getTasksByRoomAndScene(roomId, sceneId)
                .filter {
                    it.roleId == userId && it.taskType != "事件日志"
                            && it.taskStatus != "DORMANT" && !it.taskStatus.equals("completed", ignoreCase = true)
                }
        } catch (_: Exception) { emptyList() }
        return if (realTasks.isNotEmpty()) {
            // 展示前去重（近重复约定折叠，兜底历史脏数据，见 dedupeTasks）
            val realTasksDeduped = dedupeTasks(realTasks)
            val newlyActivated = realTasksDeduped.filter { it.taskId in activatedTaskIds }
            val inProgress = realTasksDeduped.filter { it.taskId !in activatedTaskIds }
            val mainTasks = inProgress.filter { it.taskType == "主线" }
            val sideTasks = inProgress.filter { it.taskType != "主线" }
            buildString {
                append(cache.toSnapshot())
                // 刚激活的任务 → 高亮
                if (newlyActivated.isNotEmpty()) {
                    append("\n**新任务触发**：")
                    newlyActivated.forEach { task ->
                        val name = task.taskName?.takeIf { it.isNotBlank() } ?: "未命名"
                        val desc = task.taskDesc?.takeIf { it.isNotBlank() }
                        append("\n- $name" + if (desc != null) "：$desc" else "")
                    }
                }
                // 主线任务 → 高亮置顶（注意力锚：主线优先，正文围绕主线推进）
                if (mainTasks.isNotEmpty()) {
                    append("\n**主线任务**：")
                    append(mainTasks.joinToString(", ") { task ->
                        val name = task.taskName?.takeIf { it.isNotBlank() } ?: "未命名"
                        val desc = task.taskDesc?.takeIf { it.isNotBlank() }
                        if (desc != null) "$name：$desc" else name
                    })
                }
                // 支线任务 → 平铺展示，最多 3 条，其余背景化待命
                if (sideTasks.isNotEmpty()) {
                    append("\n任务[支线]: ")
                    append(sideTasks.take(3).joinToString(", ") { task ->
                        val name = task.taskName?.takeIf { it.isNotBlank() } ?: "未命名"
                        val desc = task.taskDesc?.takeIf { it.isNotBlank() }
                        if (desc != null) "$name：$desc" else name
                    })
                    if (sideTasks.size > 3) append(" (+${sideTasks.size - 3} 条在背景中待命)")
                }
            }
        } else {
            cache.toSnapshot()
        }
    }

    /**
     * 首轮前置提取产物落库（Phase 3.5b，2026-09-08）：四段写入 + playerCache 更新。
     * - 金手指种子 → golden_finger（room 级唯一闸，与 6.5c-0 同闸幂等）
     * - 开场白 NPC → room_map_role_info（复用 6.5c-3 链路；已注册后正式链 6.5c-3 幂等跳过）
     * - 实力/财富 → playerCache（Phase 4d 主 LLM 快照随取随新；实力仅在 LLM 给出确切坐标时
     *   设置，「初入此界」默认兜底由 6.5c-fallback 统一负责，此处不预设默认值）
     * - playerCache 快照 → 开场白记录 playerSnapshot（第 2 轮 Phase 2「最新非空快照」恢复真源，
     *   开场白记录首轮必为最新故天然命中；后续被 AI 回复记录的更全快照覆盖亦为正确语义）
     *
     * 主线/资产不在此落库——待首轮正文由 6.5c 正式链基于真实正文提取（质量更高）。
     * 各段独立 try-catch，失败不影响其余段（对齐 6.5c 各段隔离纪律）。
     *
     * @return 是否注册了开场白 NPC（供正式链 6.5c-3 幂等跳过，省一次 LLM 查重调用）
     */
    private suspend fun applyFirstTurnOpeningFoundation(
        foundation: RoomAdventureCallService.WorldFoundationResult,
        roomId: String,
        sceneId: String,
        userId: String,
        playerCache: PlayerStateCache,
        userInfo: UserInfoEntity,
        openingLine: String,
        roomPowerDesc: String?
    ): Boolean {
        // 1. 金手指种子（room 级唯一闸：仅首条落库，防场景重跑/二次提取反复改写）
        foundation.goldenFinger?.let { seed ->
            try {
                val existingGf = goldenFingerRepo?.getByRoom(roomId)
                if (existingGf == null) {
                    goldenFingerRepo?.upsertSeed(AdventureGoldenFingerEntity(
                        goldenFingerId = goldenFingerRepo.nextId(),
                        roomId = roomId,
                        sceneId = sceneId,
                        name = seed.name,
                        form = seed.form,
                        functionBrief = seed.functionBrief,
                        sourceQuote = seed.sourceQuote,
                        status = "SEED"
                    ))
                    AppLogger.d(TAG, "[Phase 3.5b] 金手指种子已落库: ${seed.name} (${seed.form})")
                } else {
                    AppLogger.d(TAG, "[Phase 3.5b] 金手指已存在(${existingGf.status}: ${existingGf.name})，跳过重复种子")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 3.5b] 金手指种子落库失败（不影响其余段）: ${e.message}")
            }
        }

        // 2. 开场白 NPC 注册（aiReply=openingLine——开场白即 round 0 叙事；正式链 6.5c-3 基于正文
        // 的注册在已注册清单查重后会 SKIP，此处已做则正式链跳过整段省一次 LLM 调用）
        var npcRegistered = false
        if (foundation.npcs.isNotEmpty()) {
            try {
                val inputs = foundation.npcs.map { npc ->
                    RoomAdventureCallService.NpcReconciliationInput(
                        name = npc.name,
                        codeName = npc.codeName,
                        interaction = npc.interaction,
                        dbSnapshot = null  // 首轮 DB 中无记录
                    )
                }
                val currentNpcSummary = try {
                    // includeWithoutMemory=true：重跑路径（FULL_RERUN）DB 可能已有注册NPC而交互记忆
                    // 必空，给 reconcile LLM 真实的已注册清单辅助 SKIP/UPDATE 判定（重复创建仍有
                    // reconcileNpcs 的 matchNpc 防御兜底）
                    roomAdventureService.buildSceneNpcSummary(
                        roomId, sceneId, includeOmittedHint = false, includeWithoutMemory = true
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    ""
                }
                val decisions = roomAdventureCallService.reconcileNpcInfo(
                    inputs = inputs,
                    sceneNpcSummary = currentNpcSummary,
                    allNpcNameList = "",  // 首轮：尚无已注册 NPC
                    userInfo = userInfo,
                    aiReply = openingLine,
                    roomPowerDesc = roomPowerDesc
                )
                if (decisions.isNotEmpty()) {
                    roomAdventureService.reconcileNpcs(decisions, roomId, sceneId)
                    val createCount = decisions.count { it.action == "CREATE" }
                    npcRegistered = createCount > 0
                    AppLogger.d(TAG, "[Phase 3.5b] 开场白NPC注册完成: 提取=${foundation.npcs.size}, 创建=$createCount, 跳过=${decisions.count { it.action == "SKIP" }}")
                    // 创建后立即回填空 roleDesc（从 role_card 降级），对齐 6.5c-3 的补填时序
                    if (createCount > 0) {
                        try {
                            val filled = roomAdventureService.fillEmptyRoleDescs(roomId, sceneId)
                            if (filled > 0) AppLogger.d(TAG, "[Phase 3.5b] 补填空 roleDesc: $filled 个")
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "[Phase 3.5b] 补填 roleDesc 失败: ${e.message}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 3.5b] 开场白NPC注册失败（不影响其余段）: ${e.message}")
            }
        }

        // 3. 实力/财富 → playerCache
        foundation.powerDescription?.takeIf { it.isNotBlank() }?.let {
            playerCache.updatePowerDescription(it)
            AppLogger.d(TAG, "[Phase 3.5b] 实力描述已设置: ${it.take(60)}...")
        }
        foundation.wealthDescription?.takeIf { it.isNotBlank() }?.let {
            playerCache.updateWealthDescription(it)
            AppLogger.d(TAG, "[Phase 3.5b] 财富描述已设置: ${it.take(60)}...")
        }

        // 4. playerCache 快照 → 开场白记录 playerSnapshot
        if (!playerCache.powerDescription.isNullOrBlank() || !playerCache.wealthDescription.isNullOrBlank()) {
            try {
                val openingSnapshot = playerCache.toSnapshot()
                val openingHistoryId = roomDialogueHistoryRepository.getMinHistoryIdByRoomScene(roomId, sceneId, userId)
                if (openingHistoryId != null) {
                    roomDialogueHistoryRepository.getById(openingHistoryId)?.let { record ->
                        roomDialogueHistoryRepository.update(record.copy(playerSnapshot = openingSnapshot))
                        AppLogger.d(TAG, "[Phase 3.5b] 开场白记录快照已写入: historyId=$openingHistoryId, len=${openingSnapshot.length}")
                    }
                } else {
                    AppLogger.w(TAG, "[Phase 3.5b] 未找到开场白记录，跳过快照写入")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLogger.w(TAG, "[Phase 3.5b] 开场白记录快照写入失败（不影响其余段）: ${e.message}")
            }
        }
        return npcRegistered
    }

    /**
     * Phase 3.5d：首轮前置导演B产物落库到开场白记录 plot_preview_state。
     * 与主角快照（player_snapshot，3.5b）同生命周期——仅重置对话清除：撤回/重回首条回复时
     * 经 Phase 3.5 复用闸回放，方向不重骰。
     * 坐标约定（2026-09-11）：record k 的 preview = 第 k+1 轮的指导，开场白=round 0 恰是首轮的 N-1。
     * 正式链 6.5 关模式下 merge+富集版同样落此记录（覆盖本前置版）；开模式仍落当轮 AI 记录。
     */
    private suspend fun persistFirstTurnPreviewState(roomId: String, sceneId: String, userId: String, previewState: String) {
        try {
            val openingHistoryId = roomDialogueHistoryRepository.getMinHistoryIdByRoomScene(roomId, sceneId, userId)
            if (openingHistoryId != null) {
                roomDialogueHistoryRepository.getById(openingHistoryId)?.let { record ->
                    roomDialogueHistoryRepository.update(record.copy(plotPreviewState = previewState))
                    AppLogger.d(TAG, "[Phase 3.5d] 前置导演B产物已落库: historyId=$openingHistoryId, len=${previewState.length}")
                }
            } else {
                AppLogger.w(TAG, "[Phase 3.5d] 未找到开场白记录，跳过前置导演B产物落库")
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[Phase 3.5d] 前置导演B产物落库失败（不影响首轮回复）: ${e.message}")
        }
    }

    /**
     *
     * 废弃代码，以后清理
     * 条件型任务激活检查（Phase 2.11，纯代码，不依赖 LLM）。
     *
     * 扫描 DORMANT 状态的任务，根据 triggerCondition 判断是否满足激活条件：
     * - POWER_LEVEL: playerCache.powerDescription 包含条件值（字符串匹配）
     * - ITEM_ACQUIRE: 资产列表包含指定物品名
     * - LOCATION_REACH: 当前位置包含指定地名
     * - IDENTITY: 身份标签包含指定字符串
     *
     * 同时检查 parentTaskId 依赖链：父任务完成 → 子任务 DORMANT→ACTIVE。
     *
     * @return 本轮新激活的任务列表
     */
    private suspend fun evaluateAndActivateTasks(
        roomId: String,
        sceneId: String,
        playerCache: PlayerStateCache,
        allTasks: List<RoomRoleTaskEntity>
    ): List<RoomRoleTaskEntity> {
        val dormantTasks = allTasks.filter { it.taskStatus == "DORMANT" }
        if (dormantTasks.isEmpty()) return emptyList()

        val activated = mutableListOf<RoomRoleTaskEntity>()

        // 条件评估：逐条检查 triggerCondition
        for (task in dormantTasks) {
            val condition = task.triggerCondition?.takeIf { it.isNotBlank() } ?: continue
            val met = try {
                val cond = org.json.JSONObject(condition)
                cond.keys().asSequence().all { key ->
                    when (key) {
                        "powerLevel" -> playerCache.powerDescription?.contains(
                            cond.getString(key), ignoreCase = true
                        ) == true
                        "item" -> playerCache.assets.any {
                            it.name.contains(cond.getString(key), ignoreCase = true)
                        }
                        "location" -> playerCache.nowMapName?.contains(
                            cond.getString(key), ignoreCase = true
                        ) == true
                        "identity" -> playerCache.identity?.contains(
                            cond.getString(key), ignoreCase = true
                        ) == true
                        "codeName" -> playerCache.codeName?.contains(
                            cond.getString(key), ignoreCase = true
                        ) == true
                        else -> false
                    }
                }
            } catch (_: Exception) { false }

            if (met) {
                try {
                    val updated = task.copy(taskStatus = "ACTIVE", updatedAt = System.currentTimeMillis())
                    roomAdventureService.updateTask(updated)
                    activated.add(updated)
                    AppLogger.d(TAG, "[Phase 2.11] 条件满足: ${task.taskName} (trigger=${task.triggerCondition})")
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 2.11] 激活任务失败: ${task.taskName}, ${e.message}")
                }
            }
        }

        // 链式激活：parentTaskId 指向的任务已完成 → 子任务 DORMANT→ACTIVE
        val completedIds = allTasks.filter { it.taskStatus == "COMPLETED" }.map { it.taskId }.toSet()
        val childTasks = allTasks.filter { it.parentTaskId != null && it.taskStatus == "DORMANT" && it !in activated }
        for (child in childTasks) {
            if (child.parentTaskId in completedIds) {
                try {
                    val updated = child.copy(taskStatus = "ACTIVE", updatedAt = System.currentTimeMillis())
                    roomAdventureService.updateTask(updated)
                    activated.add(updated)
                    AppLogger.d(TAG, "[Phase 2.11] 依赖链激活: ${child.taskName} (parent completed)")
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "[Phase 2.11] 链式激活失败: ${child.taskName}, ${e.message}")
                }
            }
        }

        return activated
    }

    /**
     * 清洗冒险模式回复（旁白/角色点名共用）
     *
     * 步骤顺序说明（不可调换）：
     * 1. 先去除 <think>...</think> 标签 —— 必须在 dealOutMsg 之前执行，
     *    因为 dealOutMsg 会将 "<" ">" 替换为 "(" ")"，破坏 XML 标签结构，
     *    导致正则匹配失败。
     * 2. 显式去除 "Mark：" 前缀（模型可能在角色发言中误加此前缀）
     * 3. 再调用 dealOutMsg 做引号统一、角色名前缀去除等通用清洗。
     * 4. 最后遍历所有房间成员名，去除可能的前缀（对齐非冒险模式行为）。
     *
     * @param text 原始回复文本
     * @param roleName 发言角色名称，用于去除 "角色名：" 前缀
     * @param memberNames 所有房间成员名称，用于兜底去除其他角色名前缀
     */
    private fun cleanAdventureReply(text: String, roleName: String, memberNames: List<String> = emptyList()): String {
        if (text.isBlank()) return text

        // 步骤 1：去除 <think>...</think> 思考标签（必须在 dealOutMsg 之前）
        var cleaned = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL).replace(text, "")

        // 步骤 1.5：剥离模型可能在正文中输出的原始 XML function call 标签
        // （如 <function_calls>、<invoke name="...">、<parameter ...> 等）
        // 必须在 dealOutMsg 之前执行，否则 < > 被转为 ( ) 后无法匹配
        cleaned = XML_TAG_REGEX.replace(cleaned, "")

        // 步骤 2：先去除 "旁白：" 前缀（模型可能在任何发言中误加此前缀）
        for (prefix in listOf("Mark：", "Mark:")) {
            if (cleaned.startsWith(prefix)) {
                cleaned = cleaned.removePrefix(prefix).trimStart()
                break
            }
        }

        // 步骤 3：应用 dealOutMsg 通用清洗规则，使用实际发言角色名去除前缀
        cleaned = RoomAIService.dealOutMsg(cleaned, roleName)

        // 步骤 4：兜底去除所有房间成员的角色名前缀（对齐非冒险模式 RoomAIService 行为）
        for (mn in memberNames) {
            cleaned = cleaned.removePrefix("$mn：").removePrefix("$mn:")
        }

        return cleaned
    }

    // ==================== RAG 语义检索（统一检索） ====================

    /**
     * 检测用户设定中是否存在"真实身份 vs 伪装身份"的双重性。
     * 扫描用户描述、场景特殊补充、玩家身份标签。
     * 检测到双重性时返回注入文本，否则返回 null。
     */
    private fun detectCoverIdentity(
        userDescription: String?,
        specialContent: String?,
        playerIdentity: String?
    ): String? {
        val combined = "${userDescription ?: ""} ${specialContent ?: ""} ${playerIdentity ?: ""}"
        if (combined.isBlank()) return null

        val coverKeywords = listOf(
            "伪装身份", "隐藏身份", "真实身份", "扮猪吃虎",
            "低调隐藏", "隐藏实力", "双重身份", "表面身份", "伪装", "潜伏"
        )
        val hasDuality = coverKeywords.any { combined.contains(it) }
        if (!hasDuality) return null

        // 使用 GenrePromptConfig 中的完整规则
        return GenrePromptConfig.COVER_IDENTITY_AWARENESS
    }

    /**
     * 构建高潮优先级追踪状态摘要文本，供 extractNarrativeInfo 的 LLM prompt 使用。
     */
    /**
     * RAG语义索引：为对话记录生成并存储向量嵌入
     *
     * 在AI回复成功后调用，为后续语义检索提供索引数据。
     * 嵌入策略：优先使用 summaryContent（已提炼），否则截取前150字。
     * 使用 EmbeddingGemma-300M 本地模型，零API费用。
     */
    private suspend fun saveDialogueEmbedding(
        roomHistoryId: Int,
        userMessage: String?,
        systemResponse: String?,
        summaryContent: String?
    ) {
        val es = embeddingService ?: return
        val record = roomDialogueHistoryRepository.getById(roomHistoryId) ?: return

        val userText = userMessage ?: ""
        val systemText = summaryContent?.takeIf { it.isNotBlank() } ?: systemResponse ?: ""
        val combined = "用户：$userText。角色：$systemText"
        if (combined.length < 2) return

        // 长文本截断（300字，在精度与向量维度间取平衡）
        val textForEmbedding = if (combined.length > 300) combined.take(300) else combined

        val vector = try {
            es.embedDocument(textForEmbedding)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "RAG Embedding计算失败: roomHistoryId=$roomHistoryId, ${e.message}")
            return
        }

        val vectorStr = vector.joinToString(",") { String.format("%.8f", it) }
        roomDialogueHistoryRepository.update(record.copy(embeddingVector = vectorStr))
        AppLogger.d(TAG, "RAG向量已存储: roomHistoryId=$roomHistoryId, 维度=${vector.size}, textLen=${textForEmbedding.length}")
    }

    /**
     * 统一 RAG 语义检索（合并原被动+锚定两条路径为单次扫描）。
     *
     * 查询向量 = 用户消息 + 场景描述（前200字锚点），一次检索覆盖 "当前话题" + "场景根基"。
     * 无关键词过滤时使用 getRagCandidatesRecent 截取最近 100 条候选，防止全表扫描。
     *
     * @param userMessage 用户当前输入
     * @param sceneDescription 场景描述（作为锚定补充）
     * @param parsedQuery 从用户输入提取的实体标签
     * @param excludeHistoryIds 已出现在 sceneMemory/recentHistory 中的 historyId
     * @param maxResults 最大返回条数（默认 5）
     * @param minSimilarity 最低相似度阈值
     */
    private suspend fun retrieveSimilarDialogues(
        userMessage: String,
        userId: String,
        roomId: String,
        sceneId: String,
        sceneDescription: String,
        parsedQuery: RoomAdventureService.ParsedQuery,
        excludeHistoryIds: Set<Int> = emptySet(),
        maxResults: Int = 5,
        minSimilarity: Float = RAG_PASSIVE_MIN_SIMILARITY,
        // A1: 短查询（≤4字，如"继续/然后呢"）时用作查询基的最近一轮剧情上下文（纯代码，非 LLM）
        fallbackQueryContext: String? = null
    ): RagResult {
        val es = embeddingService ?: return RagResult("", emptySet())

        // A1: 短查询（≤4字）且无实体命中（"继续/然后呢"等纯指代）→ 用最近一轮剧情作为查询基；
        //     有实体命中的短查询（"铁匠在哪"）直接用原消息，避免真实问题被剧情上下文淹没。
        //     无上下文时保持原降级（直接跳过）。excludeHistoryIds 已排除滑窗内记录，不会自我命中。
        val hasEntityHits = parsedQuery.npcFilter.isNotBlank()
                || parsedQuery.itemFilter.isNotBlank()
                || parsedQuery.locationFilter.isNotBlank()
        val queryBase = if (userMessage.length <= 4 && !hasEntityHits) {
            fallbackQueryContext?.takeIf { it.isNotBlank() } ?: return RagResult("", emptySet())
        } else {
            userMessage
        }

        // A2: parseQueryEntities 为纯代码匹配（NPC/物品名子串 + 地名后缀正则，非 LLM），
        //     将其命中的实体标签并入查询向量，提升实体类查询（"铁匠老王现在在哪"）的稠密召回。
        //     实体标签置于场景描述之前：embedding 有 256 token 截断，场景描述过长会挤掉尾部实体。
        val entityTags = listOf(parsedQuery.npcFilter, parsedQuery.itemFilter, parsedQuery.locationFilter)
            .filter { it.isNotBlank() }
            .joinToString(" ")

        // 1. 统一查询向量：查询基 + 实体标签（优先，防截断）+ 场景描述锚点（靠后）
        val unifiedQuery = buildString {
            append(queryBase)
            if (entityTags.isNotBlank()) {
                append(" ")
                append(entityTags)
            }
            if (sceneDescription.isNotBlank()) {
                append(" ")
                append(sceneDescription.take(200))
            }
        }
        AppLogger.d(TAG, "[RAG] 统一查询: queryBase=${queryBase.take(30)} + entities=${entityTags.length} + sceneDesc=${sceneDescription.take(200).length} chars")

        val queryVector: FloatArray
        try {
            queryVector = es.embedQuery(unifiedQuery)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[RAG] 向量化查询失败: ${e.message}")
            return RagResult("", emptySet())
        }

        // 2. 优先使用 room_rag_index 多粒度索引
        val hasKeywordFilter = parsedQuery.npcFilter.isNotBlank() ||
                parsedQuery.itemFilter.isNotBlank() ||
                parsedQuery.locationFilter.isNotBlank() ||
                parsedQuery.keywordFilter.isNotBlank()

        val multiHits = try {
            // 2a. 加载候选集（关键词预筛 → 80；无关键词 → 最近 100 条截断）
            val candidates = if (hasKeywordFilter) {
                roomAdventureService.getRagCandidatesByKeyword(
                    roomId = roomId, sceneId = sceneId,
                    npcFilter = parsedQuery.npcFilter,
                    itemFilter = parsedQuery.itemFilter,
                    locationFilter = parsedQuery.locationFilter,
                    keywordFilter = parsedQuery.keywordFilter,
                    limit = 80
                )
            } else {
                roomAdventureService.getRagCandidatesRecent(roomId, sceneId, limit = 100)
            }

            if (candidates.isEmpty()) {
                AppLogger.d(TAG, "[RAG] room_rag_index 无候选 (keywordPreFilter=$hasKeywordFilter)")
                emptyList()
            } else {
                AppLogger.d(TAG, "[RAG] room_rag_index 候选集=${candidates.size} (keywordPreFilter=$hasKeywordFilter)")
                // 2b. Dense 语义匹配 + 混合打分
                data class MultiHit(val chunk: RoomRagIndexEntity, val hybridScore: Float)
                val hits = mutableListOf<MultiHit>()
                for (chunk in candidates) {
                    // 排除已出现在 sceneMemory/recentHistory 中的记录
                    if (chunk.roomHistoryId in excludeHistoryIds) continue
                    val vectorStr = chunk.embeddingVector ?: continue
                    val vector = try {
                        vectorStr.split(",").map { it.toFloat() }.toFloatArray()
                    } catch (e: Exception) { continue }
                    if (vector.size != EmbeddingService.EMBEDDING_DIM) continue

                    val cosineSim = es.cosineSimilarity(queryVector, vector)
                    val keywordBonus = computeKeywordBonus(
                        unifiedQuery, chunk.npcNames, chunk.itemTags, chunk.locationTags, chunk.keywords
                    )
                    val hybridScore = HYBRID_DENSE_WEIGHT * cosineSim + HYBRID_KEYWORD_WEIGHT * keywordBonus
                    if (hybridScore >= minSimilarity) {
                        hits.add(MultiHit(chunk, hybridScore))
                    }
                }
                hits.sortedByDescending { it.hybridScore }.take(maxResults * 2)
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "[RAG] 多粒度索引查询失败，回退到旧版: ${e.message}")
            emptyList()
        }

        // 3. 多粒度索引有结果时，应用时间衰减后取 Top-K
        if (multiHits.isNotEmpty()) {
            val now = System.currentTimeMillis()
            val decayedHits = multiHits.map { hit ->
                val hoursAgo = ((now - hit.chunk.dialogueTime) / 3_600_000f).coerceAtLeast(0f)
                val decayedScore = hit.hybridScore * computeTemporalWeight(hoursAgo)
                Pair(hit.chunk, decayedScore)
            }.sortedByDescending { it.second }.take(maxResults)

            AppLogger.d(TAG, "[RAG] 统一检索完成: ${decayedHits.size} 条 (候选=${multiHits.size}, 最高分=${"%.4f".format(decayedHits.firstOrNull()?.second ?: 0f)})")

            val contextText = formatRagContext("语义记忆检索（RAG）", decayedHits.map { it.first.chunkText to it.second })
            val hitIds = decayedHits.map { it.first.roomHistoryId }.toSet()
            return RagResult(contextText, hitIds)
        }

        // 4. 回退到旧版 room_dialogue_history 单向量检索
        AppLogger.d(TAG, "[RAG] 回退到旧版单向量检索")
        val records = roomDialogueHistoryRepository.getAllWithEmbeddingVector(
            roomId = roomId, userId = userId, sceneId = sceneId
        )
        if (records.isEmpty()) {
            AppLogger.d(TAG, "[RAG] 无已索引记录，跳过")
            return RagResult("", emptySet())
        }

        data class Hit(val record: RoomDialogueHistoryEntity, val similarity: Float)
        val oldHits = mutableListOf<Hit>()
        for (record in records) {
            if (record.roomHistoryId in excludeHistoryIds) continue
            val vectorStr = record.embeddingVector ?: continue
            val vector = try {
                vectorStr.split(",").map { it.toFloat() }.toFloatArray()
            } catch (e: Exception) { continue }
            if (vector.size != EmbeddingService.EMBEDDING_DIM) continue
            val similarity = es.cosineSimilarity(queryVector, vector)
            if (similarity >= minSimilarity) {
                oldHits.add(Hit(record, similarity))
            }
        }
        if (oldHits.isEmpty()) {
            AppLogger.d(TAG, "[RAG] 无匹配结果 (minSimilarity=$minSimilarity)")
            return RagResult("", emptySet())
        }

        val topHits = oldHits.sortedByDescending { it.similarity }.take(maxResults)
        AppLogger.d(TAG, "[RAG] 旧版检索完成: ${topHits.size} 条 (总索引=${records.size})")

        val contextText = buildString {
            append("\n## 语义记忆检索（RAG）\n")
            append("以下是从历史对话中检索到的与当前话题最相关的记忆片段，供叙事连续性参考：\n")
            topHits.forEach { hit ->
                val r = hit.record
                // 「继续下一章」等旁白控制指令为 UI 触发残留，非剧情内容，不进入 RAG 记忆
                if (r.systemDialogue.isNullOrBlank() && isContinueNextChapterCommand(r.userDialogue)) return@forEach
                val speaker = r.roleName.ifBlank { "旁白" }
                val dialogue = r.systemDialogue?.take(150)
                    ?: r.summaryContent?.take(150)
                    ?: r.userDialogue?.take(150) ?: ""
                if (dialogue.isNotBlank()) {
                    // 旁白记录（AI 记录且 roleName 为 Mark/旧版"旁白"）不加 speaker 前缀，与历史注入同口径
                    val isAiRecord = !r.systemDialogue.isNullOrBlank() || !r.summaryContent.isNullOrBlank()
                    val line = if (isAiRecord && RoomAdventureCallService.isNarratorSpeaker(r.roleName)) dialogue
                    else "$speaker：$dialogue"
                    append("- [相似度:${"%.2f".format(hit.similarity)}] $line\n")
                }
            }
            append("**注意：以上为语义检索的历史记忆，仅用于保持叙事一致性，不要逐字重复历史内容，也不要在这些记录的基础上凭空编造事实。**\n")
        }
        return RagResult(contextText, topHits.map { it.record.roomHistoryId }.toSet())
    }

    /**
     * 计算关键词匹配加分。
     * 根据查询文本与 chunk 实体标签的重叠程度计算 [0.0, 1.0] 的加分值。
     *
     * @param query 统一查询文本（即 retrieveSimilarDialogues 的 unifiedQuery，
     *              含用户消息 + 实体标签 + 场景锚点，非仅原始用户输入）
     */
    private fun computeKeywordBonus(
        query: String,
        npcNames: String?,
        itemTags: String?,
        locationTags: String?,
        keywords: String?
    ): Float {
        var bonus = 0f
        npcNames?.split(",")?.forEach { name ->
            val trimmed = name.trim()
            if (trimmed.isNotBlank() && query.contains(trimmed)) {
                bonus += KEYWORD_BONUS_NPC
            }
        }
        itemTags?.split(",")?.forEach { item ->
            val trimmed = item.trim()
            if (trimmed.isNotBlank() && query.contains(trimmed)) {
                bonus += KEYWORD_BONUS_ITEM
            }
        }
        locationTags?.split(",")?.forEach { loc ->
            val trimmed = loc.trim()
            if (trimmed.isNotBlank() && query.contains(trimmed)) {
                bonus += KEYWORD_BONUS_LOCATION
            }
        }
        keywords?.split(",")?.forEach { kw ->
            val trimmed = kw.trim()
            if (trimmed.isNotBlank() && query.contains(trimmed)) {
                bonus += KEYWORD_BONUS_KEYWORD
            }
        }
        return bonus.coerceAtMost(1.0f)
    }

    /**
     * 计算时间衰减权重。
     * weight = max(TEMPORAL_DECAY_MIN_WEIGHT, 1.0 - TEMPORAL_DECAY_PER_HOUR * hoursAgo)
     */
    private fun computeTemporalWeight(hoursAgo: Float): Float {
        return maxOf(TEMPORAL_DECAY_MIN_WEIGHT, 1.0f - TEMPORAL_DECAY_PER_HOUR * hoursAgo)
    }

    /**
     * search_role 工具的 L2 RAG 语义兜底：对场景全量 NPC 的 identity + roleDesc 做向量匹配。
     *
     * L1 SQL（关键词LIKE匹配）无结果时调用，用于覆盖同义词/语义近似的场景。
     * 例：keyword="做兵器的人" → identity="锻造大师"（LIKE不命中，但语义相近）。
     *
     * @return 含 "roles" 列表的 Map，无匹配时返回含 "hint" 的 Map
     */

    /**
     * 将 RAG 检索结果格式化为可注入 system prompt 的文本。
     */
    private fun formatRagContext(title: String, hits: List<Pair<String, Float>>): String {
        if (hits.isEmpty()) return ""
        return buildString {
            append("\n## $title\n")
            append("以下是从历史对话中检索到的与当前话题最相关的记忆片段，供叙事连续性参考：\n")
            hits.forEach { (text, score) ->
                append("- [得分:${"%.2f".format(score)}] ${text.take(200)}\n")
            }
            append("**注意：以上为语义检索的历史记忆，仅用于保持叙事一致性，不要逐字重复历史内容，也不要在这些记录的基础上凭空编造事实。**\n")
        }
    }

    /**
     * 构建 NPC 交互记忆注入片段（滑动窗口机制）
     *
     * 窗口策略：取所有 AI 回复（systemDialogue 非空），跳过最新 5 轮（已在完整历史中），
     * 取前 3 轮的 historyId，从 room_map_role_memory 加载对应的交互记忆。
     *
     * @return 格式化的记忆文本，无数据时返回空字符串
     */
    private suspend fun buildNpcMemorySection(roomId: String, sceneId: String, userId: String): String {
        return try {
            val allDialogues = roomDialogueHistoryRepository.getDialoguesByRoomAndUser(
                roomId = roomId,
                userId = userId,
                onlySuccess = true,
                sceneId = sceneId,
                limit = 50  // 滑动窗口仅需最近约 20 轮，限制查询防止全表扫描
            )
            // DAO 返回 DESC 排序（最新在前），转为升序（最早在前）再应用滑动窗口
            val aiHistoryIds = allDialogues
                .filter { !it.systemDialogue.isNullOrBlank() }
                .map { it.roomHistoryId }
                .reversed()  // 升序：最早在前，最新在后
            // 滑动窗口：去掉最新5轮 → 取前3轮
            val targetIds = aiHistoryIds.dropLast(5).takeLast(3)
            if (targetIds.isEmpty()) return ""
            roomAdventureService.loadNpcMemoriesForPrompt(targetIds)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "构建 NPC 记忆注入片段失败: ${e.message}")
            ""
        }
    }
}

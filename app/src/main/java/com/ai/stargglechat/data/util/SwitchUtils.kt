package com.ai.stargglechat.data.util

/**
 * 死常量开关集（编译期写定，改值需重新构建；后续按需接 AiSwitchRepository 热开关）。
 *
 * 取值口径沿用全库 String "0"/"1"（对齐 SUCCESS="1"/FAILURE="0" 与 DB 开关表 switch_value）：
 * **"0"=开（启用）/ "1"=关（停用）**。
 */
object SwitchUtils {

    /**
     * 导演A+B 后台链开关：主LLM回复完成后是否调用导演A+B（async LLM）。
     *
     * - "0"（开，现状）：回复完成后 Phase 6.5 后台链照常跑导演A+B（预取下一轮剧情建议，
     *   回复前由门禁/Phase 4r 兜底重跑）。
     * - "1"（关，2026-09-10 用户裁决新行为）：主LLM结束后**不再调用导演A+B**——剧情建议改为
     *   每轮用户触发（发消息/点名旁白）时在主LLM前同步执行（复用 Phase 4r 通路，240s 有界；
     *   首轮沿用 3.5 前置链）。C/D/快照/记忆/世界对账/副本/大纲等其余后台提取不受影响。
     *   代价：每轮回复前多等 A→B 串行耗时（临界路径 2 跳）；B 报告描述上一轮正文，
     *   计数器/副本推进等代码侧消费相对"开"滞后一轮。
     */
    const val DIRECTOR_ASYNC_AFTER_MAIN_LLM = "1"

    /** 导演A+B 后台链是否启用（true=现状预取模式；false=每轮回复前同步执行模式）。 */
    val directorAsyncAfterMainEnabled: Boolean
        get() = DIRECTOR_ASYNC_AFTER_MAIN_LLM == "0"

    /**
     * 重回/终止 复用导演指导开关（2026-09-11 重回裁决 + 2026-09-12 扩终止场景；原「重回复用开关」）。
     *
     * - "0"（开，默认）：
     *   - 重回：ViewModel 在删除前把被删 AI 记录的 plot_preview_state（+细纲两列）随请求传入，
     *     服务端直接复用 → 跳过 Phase 4r 的导演A+B，并让 Phase 6.5 后台链也跳过 A/B。
     *   - 终止：用户主动终止 AI 流式回复后，再次发消息/触发旁白时复用上一轮终止时已写入
     *     N-1 的未消费剧情指导（4r 不受停止取消，停止退出时 DB 锚点恒为已产出未消费态），
     *     锚点为空才重跑。一次重发/重回省下 2 跳异步 LLM（用户实测一条能看的正文常要重回四五次）。
     * - "1"（关，回滚）：完全回到现状——重回不读锚点、终止后照常每轮前置重跑 A+B。
     *
     * 判定只发生在服务层一处；ViewModel 无条件读并传参，服务层忽略即为「关」，
     * 因此回滚语义单一：改本常量即下游全不生效。
     */
    const val REVISIT_OR_STOP_REUSE_DIRECTOR_PREVIEW = "0"

    /** 重回/终止复用导演指导是否启用（true=复用既有指导；false=一律重跑A+B）。 */
    val revisitOrStopReuseDirectorPreviewEnabled: Boolean
        get() = REVISIT_OR_STOP_REUSE_DIRECTOR_PREVIEW == "0"

    /**
     * 自由冒险模式：关闭小说化编排，改为每轮 2 跳。
     *
     * - "0"（开，默认）：前置 B-lite（上轮结算 + 本轮轻锚点）→ 主叙事；
     *   跳过导演 A/C、D 独立调用、章节/弧线/step、副本、B 硬门禁与后台提取链。
     * - "1"（关，回滚）：完全回到旧小说链。
     *
     * 判定只在服务层一处；回滚改本常量即可，不动调用方。
     */
    const val FREE_ADVENTURE_MODE = "0"

    /** 是否启用自由冒险模式。 */
    val freeAdventureModeEnabled: Boolean
        get() = FREE_ADVENTURE_MODE == "0"
}

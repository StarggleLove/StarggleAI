package com.ai.stargglechat.data.util

/**
 * 「续写下一章」控制指令。
 *
 * 旁白触发（roleId=999）时由 [com.ai.stargglechat.ui.airoom.AIRoomViewModel] 构造，仅是推进剧情的
 * UI 控制指令，不是用户实际输入的剧情内容；两类场景必须能识别出来：
 * - 用户频繁终止 AI 回复会遗留该指令的孤儿触发记录（userContentVisible=0，UI 不展示），
 *   构建 LLM 请求报文时须剔除，避免污染模型上下文；
 * - 该指令无语义，旁白轮的 RAG 检索须跳过（查询键无检索方向，见 AdventureAgentService Phase 2.7）。
 *
 * 章节名由服务端补全：关模式（[SwitchUtils.DIRECTOR_ASYNC_AFTER_MAIN_LLM]="1"）下本轮导演B报告
 * 在回复前（Phase 4r）才产出，ViewModel 拿不到本轮章节名，故只发指令前缀；服务端拿到本轮指导后
 * 用 [buildContinueNextChapterCommand] 补名并回写触发记录（见 AdventureAgentService Phase 4/5）。
 *
 * 判定口径：允许尾随中文标点（。！…）/英文句点等，但必须整体等于指令本体
 * （`续写下一章` 或 `续写下一章《章节名》`），含多余剧情文字（如"续写下一章《X》，我要去城门"）不算，
 * 避免误伤真实输入。另兼容改造前的两版 `保证角色立体…` 触发语——存量触发记录须继续参与孤儿剔除。
 * 更早版本（bea5775）发过的裸「继续下一章。」不在兼容集内：它同样是用户可能手打的短句，
 * 收进兼容集会把真实用户输入误判成旁白触发（改造前也不识别，非回归）。
 */

/** 旁白触发语前缀。章节名由服务端追加（[buildContinueNextChapterCommand]），拿不到时退化为纯前缀。 */
const val CONTINUE_NEXT_CHAPTER_PREFIX = "续写下一章"

/** 指令本体：`续写下一章` 或 `续写下一章《章节名》（书名号内允许为空，服务端未补名时不至于漏判） */
private val CONTINUE_NEXT_CHAPTER_PATTERN = Regex("""^续写下一章(《[^》]*》)?""")

/** 改造前的两版触发语（已在库的存量触发记录仍须被识别） */
private val LEGACY_CONTINUE_COMMANDS = setOf(
    "保证角色立体，情绪真实，继续下一章",
    "保证角色立体，情绪真实，优先参考本章剧情指导规则续写下一章"
)

private const val TRAILING_PUNCTUATION = "。！!．.… \t\n\r"

/**
 * 构造旁白触发语：`续写下一章《章节名》`；[chapterName] 为空/空白时退化为 [CONTINUE_NEXT_CHAPTER_PREFIX]。
 */
fun buildContinueNextChapterCommand(chapterName: String?): String {
    val name = chapterName?.trim()?.trim('《', '》')?.trim()
    return if (name.isNullOrBlank()) {
        CONTINUE_NEXT_CHAPTER_PREFIX
    } else {
        "$CONTINUE_NEXT_CHAPTER_PREFIX《$name》"
    }
}

fun isContinueNextChapterCommand(text: String?): Boolean {
    if (text.isNullOrBlank()) return false
    val body = text.trim().trimEnd(*TRAILING_PUNCTUATION.toCharArray())
    if (body in LEGACY_CONTINUE_COMMANDS) return true
    return CONTINUE_NEXT_CHAPTER_PATTERN.matches(body)
}

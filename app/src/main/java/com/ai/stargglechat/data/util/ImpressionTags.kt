package com.ai.stargglechat.data.util

/**
 * NPC 对主角的印象标签归一化。
 *
 * impression（对用户/主角的印象）由异步 LLM 从正文提取，规范为「对主角的印象标签叙述」：
 * 逗号分隔的短描述标签（示例→「京都人,很帅,单人,喜欢吃鱼,火灵根,练气三层,能打练气五层,天马武馆教练,持有东皇钟」）。
 * flash 类模型常输出全角逗号/空片段/重复/超限，这里做兜底归一化保证字段格式统一：
 * 1. 全角逗号「，」统一转半角「,」；
 * 2. 逐段 trim、剔除空白段（LLM 偶发输出的 `,,` / 空格段）；
 * 3. 精确重复标签去重（保留首次出现）；
 * 4. 硬上限截断到 [MAX_IMPRESSION_TAGS] 个标签。
 */
const val MAX_IMPRESSION_TAGS = 50

fun normalizeImpressionTags(raw: String): String {
    if (raw.isBlank()) return raw.trim()
    return raw
        .replace('，', ',')
        .split(',')
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
        .take(MAX_IMPRESSION_TAGS)
        .joinToString(",")
}

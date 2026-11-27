// data/service/LorebookMatcher.kt
package com.ai.stargglechat.data.service

/**
 * 世界书条目的匹配输入（与实体解耦的纯数据，便于 JVM 单测）。
 */
data class LorebookEntryData(
    val entryId: String,
    val keys: List<String>,
    val secondaryKeys: List<String>,
    val content: String,
    val enabled: Boolean,
    val insertionOrder: Int,
    val priority: Int,
    val constant: Boolean,
    val selective: Boolean,
    val caseSensitive: Boolean,
    val position: String
)

/**
 * 世界书条目匹配与渲染的纯逻辑（零 Android 依赖，可 JVM 单测）。
 *
 * 条目选择语义（对齐 SillyTavern 常用子集）：
 * 1. enabled=false 一律不选
 * 2. constant=true 直接入选（无需关键词命中）
 * 3. 其余条目：任一主键对扫描文本做子串包含即命中——默认忽略大小写，
 *    caseSensitive=true 时精确匹配。CJK 无词边界，统一用子串匹配
 * 4. selective=true 且次键非空时，需至少一个次键也命中（对 ST selectiveLogic 的有意简化）
 * 5. 排序：priority 降序 → insertionOrder 升序 → entryId 升序（保证确定性）
 * 6. 预算裁剪：按排序贪心装填，某条装不下则跳过并继续尝试更小的条目
 */
object LorebookMatcher {

    const val DEFAULT_CHAR_BUDGET = 3000
    const val MAX_SCAN_TEXT_LENGTH = 6000

    fun select(
        entries: List<LorebookEntryData>,
        scanText: String,
        charBudget: Int = DEFAULT_CHAR_BUDGET
    ): List<LorebookEntryData> {
        if (charBudget <= 0) return emptyList()
        val matched = entries.asSequence()
            .filter { it.enabled }
            .filter { it.constant || matchesKeys(it, scanText) }
            .sortedWith(
                compareByDescending<LorebookEntryData> { it.priority }
                    .thenBy { it.insertionOrder }
                    .thenBy { it.entryId }
            )
        val selected = mutableListOf<LorebookEntryData>()
        var used = 0
        for (entry in matched) {
            val cost = entry.content.length + 1
            if (used + cost > charBudget) continue
            selected.add(entry)
            used += cost
        }
        return selected
    }

    /** 渲染为注入块（含 <lorebook> 标签的成品文本）；无条目返回空串 */
    fun renderBlock(entries: List<LorebookEntryData>): String {
        if (entries.isEmpty()) return ""
        return buildString {
            append("<lorebook>\n")
            entries.forEachIndexed { index, entry ->
                append(entry.content.trim())
                if (index != entries.lastIndex) append("\n")
            }
            append("\n</lorebook>")
        }
    }

    private fun matchesKeys(entry: LorebookEntryData, scanText: String): Boolean {
        if (entry.keys.isEmpty()) return false
        if (entry.keys.none { key -> containsKey(scanText, key, entry.caseSensitive) }) return false
        if (entry.selective && entry.secondaryKeys.isNotEmpty()) {
            return entry.secondaryKeys.any { key -> containsKey(scanText, key, entry.caseSensitive) }
        }
        return true
    }

    private fun containsKey(scanText: String, key: String, caseSensitive: Boolean): Boolean {
        val trimmed = key.trim()
        if (trimmed.isEmpty()) return false
        return if (caseSensitive) {
            scanText.contains(trimmed)
        } else {
            scanText.lowercase().contains(trimmed.lowercase())
        }
    }
}

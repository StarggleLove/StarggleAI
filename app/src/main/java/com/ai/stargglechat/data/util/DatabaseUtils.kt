package com.ai.stargglechat.data.util

/**
 * 数据库正则/关键词工具类
 * 对应 Python 的 database_utils.py
 */
object DatabaseUtils {

    /**
     * 构建 SQLite 正则表达式模式
     * 将多个关键词转义后用 "|" 连接
     * 可用于 Room 的 @Query 中自行注册 regexp 函数或原生查询
     *
     * @param keywords 关键词列表
     * @return 正则模式字符串，关键词为空时返回 null
     */
    fun buildSqliteRegexPattern(keywords: List<String>?): String? {
        if (keywords.isNullOrEmpty()) return null

        val patterns = keywords
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .map { Regex.escape(it) }   // 转义正则特殊字符 (Kotlin 1.4+)
        if (patterns.isEmpty()) return null
        return patterns.joinToString("|")
    }

    /**
     * 构建 LIKE 条件模式列表
     * 转义 % 和 _，并包裹以 % 实现模糊匹配
     * 可用于 Room 的 LIKE 查询
     *
     * @param keywords 关键词列表
     * @return 形如 ["%keyword1%", "%keyword2%"] 的列表
     */
    fun buildLikeConditions(keywords: List<String>?): List<String> {
        if (keywords.isNullOrEmpty()) return emptyList()

        return keywords
            .mapNotNull { it.trim().takeIf(String::isNotEmpty) }
            .map { keyword ->
                // 先转义 LIKE 特殊字符 % 和 _
                val safe = keyword
                    .replace("\\", "\\\\")
                    .replace("%", "\\%")
                    .replace("_", "\\_")
                "%$safe%"
            }
    }

    /**
     * 转义 SQLite LIKE 模式中的特殊字符
     * @param pattern 原始模式
     * @return 转义后的字符串
     */
    fun escapeSqliteLikePattern(pattern: String?): String {
        if (pattern.isNullOrEmpty()) return ""
        return pattern
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_")
    }

    /**
     * 清理关键词列表（去空白、去重）
     * @param keywords 原始关键词列表
     * @return 有效关键词列表
     */
    fun buildKeywordConditions(keywords: List<String>?): List<String> {
        if (keywords.isNullOrEmpty()) return emptyList()
        return keywords.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
    }
}
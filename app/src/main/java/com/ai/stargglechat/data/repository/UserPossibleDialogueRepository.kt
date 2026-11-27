// data/repository/UserPossibleDialogueRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.UserPossibleDialogueDao
import com.ai.stargglechat.data.local.entity.UserPossibleDialogueEntity
import java.util.concurrent.TimeUnit

class UserPossibleDialogueRepository(private val dao: UserPossibleDialogueDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)
    suspend fun getById(id: String) = dao.getById(id)
    suspend fun getByHistoryId(historyId: String) = dao.getByHistoryId(historyId)
    suspend fun getLatestByRoleAndUser(roleId: String, userId: String) =
        dao.getByRoleAndUser(roleId, userId)

    suspend fun create(entity: UserPossibleDialogueEntity): UserPossibleDialogueEntity {
        val final = if (entity.userPossibleDialogueId.isBlank()) {
            entity.copy(userPossibleDialogueId = snowflakeIdGenerator.nextIdString(),)
        } else entity
        dao.insert(final)
        return final
    }

    suspend fun update(entity: UserPossibleDialogueEntity) = dao.update(entity)

    suspend fun delete(id: String): Boolean = dao.deleteById(id) > 0

    /**
     * 检查记录是否超时
     * @param id 记录 ID
     * @param timeoutMinutes 超时分钟数，默认 1 分钟
     * @return true 表示已超时，false 表示未超时
     */
    suspend fun checkTimeout(id: String, timeoutMinutes: Int = 1): Boolean {
        val dialogue = dao.getById(id) ?: return true
        val elapsed = System.currentTimeMillis() - dialogue.updatedAt
        return elapsed > TimeUnit.MINUTES.toMillis(timeoutMinutes.toLong())
    }

    companion object {
        /**
         * 按数字编号前缀分割字符串，提取建议列表。
         * 支持的分隔符号：顿号、点号、逗号。
         */
        fun splitByNumberedPrefix(inputText: String?): List<String> {
            if (inputText.isNullOrBlank()) return emptyList()

            val text = inputText.trim()

            // 模式：数字 + 分隔符 + 内容，直到下一个数字前缀或结束
            val pattern = Regex("""(\d+)[、.，]\s*(.*?)(?=\s*\d+[、.，]\s*|$)""", RegexOption.DOT_MATCHES_ALL)
            val matches = pattern.findAll(text)
            val suggestions = matches.mapNotNull { matchResult ->
                val content = matchResult.groupValues[2].trim()
                if (content.isNotEmpty()) content else null
            }.toList()

            if (suggestions.isNotEmpty()) return suggestions

            // 备选方案：按行分割后再匹配每行
            val lines = text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
            val lineSuggestions = lines.mapNotNull { line ->
                val match = Regex("""^\s*(\d+)[、.，]\s*(.+)$""").find(line)
                match?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }
            }
            return lineSuggestions
        }
    }
}
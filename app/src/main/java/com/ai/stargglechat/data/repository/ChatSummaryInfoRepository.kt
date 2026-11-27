// data/repository/ChatSummaryInfoRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.ChatSummaryInfoDao
import com.ai.stargglechat.data.local.entity.ChatSummaryInfoEntity
import java.util.*

class ChatSummaryInfoRepository(private val dao: ChatSummaryInfoDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(id: String) = dao.getById(id)
    suspend fun getByHistoryId(historyId: String) = dao.getByHistoryId(historyId)
    suspend fun getByRoleAndUser(roleId: String, userId: String) = dao.getByRoleAndUser(roleId, userId)
    suspend fun getChatSummaryFlag(roleId: String, userId: String, sceneId: String) = dao.getChatSummaryFlag(roleId, userId, sceneId)
    suspend fun getAll(limit: Int = 100, offset: Int = 0) = dao.getAll(limit, offset)
    suspend fun getPendingSummaries() = dao.getPendingSummaries()
    suspend fun getInProgressSummaries() = dao.getInProgressSummaries()
    suspend fun getCompletedSummaries() = dao.getCompletedSummaries()

    /**
     * 创建总结信息，若 chatSummaryId 为空则自动生成snowflakeIdGenerator
     */
    suspend fun createSummary(entity: ChatSummaryInfoEntity): ChatSummaryInfoEntity {
        val finalEntity = if (entity.chatSummaryId.isBlank()) {
            entity.copy(chatSummaryId = snowflakeIdGenerator.nextIdString())
        } else entity
        dao.insert(finalEntity)
        return finalEntity
    }

    suspend fun updateSummary(entity: ChatSummaryInfoEntity) = dao.update(entity)

    suspend fun deleteById(id: String): Boolean = dao.deleteById(id) > 0

    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Int =
        dao.deleteByRoleUserScene(roleId, userId, sceneId)

    suspend fun deleteByHistoryId(historyId: String): Boolean = dao.deleteByHistoryId(historyId) > 0

    suspend fun countByRoleAndUser(roleId: String, userId: String) = dao.countByRoleAndUser(roleId, userId)

    /**
     * 更新精炼对话内容，并设置为已精炼状态
     */
    suspend fun updateRefinedDialogue(chatSummaryId: String, refiningDialogue: String): ChatSummaryInfoEntity? {
        val existing = dao.getById(chatSummaryId) ?: return null
        val updated = existing.copy(
            refiningDialogue = refiningDialogue,
            refinedFlag = "1",
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updated)
        return updated
    }

    /**
     * 标记为“精炼中”
     */
    suspend fun markAsInProgress(chatSummaryId: String): ChatSummaryInfoEntity? {
        val existing = dao.getById(chatSummaryId) ?: return null
        val updated = existing.copy(refinedFlag = "2", updatedAt = System.currentTimeMillis())
        dao.update(updated)
        return updated
    }

    /**
     * 批量更新精炼标志
     */
    suspend fun batchUpdateRefinedFlag(ids: List<String>, flag: String): Int {
        var count = 0
        for (id in ids) {
            val existing = dao.getById(id) ?: continue
            dao.update(existing.copy(refinedFlag = flag, updatedAt = System.currentTimeMillis()))
            count++
        }
        return count
    }
}
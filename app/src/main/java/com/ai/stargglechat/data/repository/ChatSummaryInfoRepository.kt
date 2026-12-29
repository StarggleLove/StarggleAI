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

    /**
     * 定向更新精炼结果（refined_flag + refining_dialogue），
     * 避免 get→copy→update 整实体写回覆盖并发写入的其他字段。
     * @return 是否有命中的行（行被删除时返回 false）
     */
    suspend fun updateRefineResult(
        chatSummaryId: String,
        refinedFlag: String,
        refiningDialogue: String?
    ): Boolean = dao.updateRefineResult(
        chatSummaryId = chatSummaryId,
        refinedFlag = refinedFlag,
        refiningDialogue = refiningDialogue,
        updatedAt = System.currentTimeMillis()
    ) > 0

    /**
     * 条件定向更新（仅当当前 flag == expectedFlag 时生效）。
     * 用于异步总结的晚到丢弃/失败回退，避免覆盖更新任务的状态。
     * @return 是否有命中的行
     */
    suspend fun updateRefineResultIfCurrent(
        chatSummaryId: String,
        expectedFlag: String,
        newFlag: String,
        refiningDialogue: String?
    ): Boolean = dao.updateRefineResultIfCurrent(
        chatSummaryId = chatSummaryId,
        expectedFlag = expectedFlag,
        newFlag = newFlag,
        refiningDialogue = refiningDialogue,
        updatedAt = System.currentTimeMillis()
    ) > 0

    suspend fun deleteById(id: String): Boolean = dao.deleteById(id) > 0

    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Int =
        dao.deleteByRoleUserScene(roleId, userId, sceneId)

    suspend fun deleteByHistoryId(historyId: String): Boolean = dao.deleteByHistoryId(historyId) > 0

    suspend fun countByRoleAndUser(roleId: String, userId: String) = dao.countByRoleAndUser(roleId, userId)
}
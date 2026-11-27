// data/repository/UserDialogueHistorySummaryRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.UserDialogueHistorySummaryDao
import com.ai.stargglechat.data.local.entity.UserDialogueHistorySummaryEntity

class UserDialogueHistorySummaryRepository(private val dao: UserDialogueHistorySummaryDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getById(id: String) = dao.getById(id)
    suspend fun getByHistoryId(historyId: String) = dao.getByHistoryId(historyId)

    suspend fun getByRoleAndUser(roleId: String, userId: String, sceneId: String) =
        dao.getByRoleAndUser(roleId, userId, sceneId)

    suspend fun getByRoleUserAndType(roleId: String, userId: String, sceneId: String, summaryType: String) =
        dao.getByRoleUserAndType(roleId, userId, sceneId, summaryType)

    suspend fun getAll(limit: Int = 100, offset: Int = 0) = dao.getAll(limit, offset)

    suspend fun createSummary(entity: UserDialogueHistorySummaryEntity): UserDialogueHistorySummaryEntity {
        val final = if (entity.userSummaryId.isBlank()) {
            entity.copy(userSummaryId = snowflakeIdGenerator.nextIdString())
        } else entity
        dao.insert(final)
        return final
    }

    suspend fun updateSummary(entity: UserDialogueHistorySummaryEntity) = dao.update(entity)

    suspend fun delete(id: String): Boolean = dao.deleteById(id) > 0

    suspend fun deleteByRoleIdAndUserId(roleId: String, userId: String, sceneId: String): Int =
        dao.deleteByRoleIdAndUserId(roleId, userId, sceneId)

    suspend fun deleteMaxInfoByRoleIdAndUserId(roleId: String, userId: String, sceneId: String): Int =
        dao.deleteMaxInfoByRoleIdAndUserId(roleId, userId, sceneId)

    suspend fun getLatestByRoleAndUser(
        roleId: String,
        userId: String,
        sceneId: String,
        summaryType: String? = null
    ) = dao.getLatestByRoleAndUser(roleId, userId, sceneId, summaryType)

    suspend fun countByRoleAndUser(roleId: String, userId: String, sceneId: String) =
        dao.countByRoleAndUser(roleId, userId, sceneId)

    /**
     * 更新精炼对话内容
     */
    suspend fun updateUserRefiningDialogue(
        userSummaryId: String,
        userRefiningDialogue: String
    ): UserDialogueHistorySummaryEntity? {
        val existing = dao.getById(userSummaryId) ?: return null
        val updated = existing.copy(
            userRefiningDialogue = userRefiningDialogue,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updated)
        return updated
    }

    suspend fun getBySummaryType(summaryType: String) = dao.getBySummaryType(summaryType)

    /**
     * 根据多个关键词查询（逐个查询后合并去重）
     */
    suspend fun getByKeywords(keywords: List<String>): List<UserDialogueHistorySummaryEntity> {
        val resultSet = mutableListOf<UserDialogueHistorySummaryEntity>()
        val seen = mutableSetOf<String>()
        for (kw in keywords) {
            if (kw.isNotBlank()) {
                val list = dao.getByKeyword(kw)
                for (item in list) {
                    if (seen.add(item.userSummaryId)) {
                        resultSet.add(item)
                    }
                }
            }
        }
        return resultSet.sortedByDescending { it.createdAt }
    }

    suspend fun deleteByHistoryId(historyId: String): Boolean = dao.deleteByHistoryId(historyId) > 0

    /**
     * 创建或更新总结（根据是否存在记录）
     */
    suspend fun createOrUpdateSummary(
        roleId: String,
        userId: String,
        sceneId: String,
        historyId: String,
        summaryType: String,
        userRefiningDialogue: String
    ): UserDialogueHistorySummaryEntity {
        val existingList = dao.getByRoleUserAndType(roleId, userId, sceneId, summaryType)
        return if (existingList.isNotEmpty()) {
            val latest = existingList.first()
            val updated = latest.copy(userRefiningDialogue = userRefiningDialogue, updatedAt = System.currentTimeMillis())
            dao.update(updated)
            updated
        } else {
            val newEntity = UserDialogueHistorySummaryEntity(
                userSummaryId = snowflakeIdGenerator.nextIdString(),
                summaryType = summaryType,
                historyId = historyId,
                userId = userId,
                roleId = roleId,
                userRefiningDialogue = userRefiningDialogue,
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
            dao.insert(newEntity)
            newEntity
        }
    }
}
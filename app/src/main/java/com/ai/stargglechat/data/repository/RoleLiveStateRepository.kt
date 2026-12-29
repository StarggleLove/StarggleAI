// data/repository/RoleLiveStateRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.RoleLiveStateDao
import com.ai.stargglechat.data.local.entity.RoleLiveStateEntity
import com.ai.stargglechat.data.util.SnowflakeIdGenerator

/**
 * 单聊角色实时状态仓库（每 scene 一行当前态）。
 * 历史版本写入 memory_change_log；本仓库只负责当前态读写与级联删除。
 */
class RoleLiveStateRepository(private val dao: RoleLiveStateDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getByScope(roleId: String, userId: String, sceneId: String): RoleLiveStateEntity? =
        dao.getByScope(roleId, userId, sceneId)

    suspend fun insert(state: RoleLiveStateEntity) = dao.insert(state)

    suspend fun updateFields(
        stateId: String,
        fieldsJson: String,
        batchId: String?,
        sourceHistoryId: String?
    ): Boolean = dao.updateFields(
        stateId = stateId,
        fieldsJson = fieldsJson,
        batchId = batchId,
        sourceHistoryId = sourceHistoryId,
        updatedAt = System.currentTimeMillis()
    ) > 0

    suspend fun deleteById(stateId: String): Boolean = dao.deleteById(stateId) > 0

    /** 删除场景状态（删除单个会话场景时级联清理） */
    suspend fun deleteByScope(roleId: String, userId: String, sceneId: String): Boolean =
        dao.deleteByScope(roleId, userId, sceneId) > 0

    /** 删除角色+用户全部场景的状态（清空记忆） */
    suspend fun deleteByRoleAndUser(roleId: String, userId: String): Boolean =
        dao.deleteByRoleAndUser(roleId, userId) > 0

    /** 生成雪花 ID */
    fun nextId(): String = snowflakeIdGenerator.nextIdString()
}

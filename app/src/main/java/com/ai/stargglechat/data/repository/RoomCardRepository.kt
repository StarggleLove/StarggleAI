// data/repository/RoomCardRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.RoomCardDao
import com.ai.stargglechat.data.local.entity.RoomCardEntity

class RoomCardRepository(private val dao: RoomCardDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // ========== 基础查询 ==========
    suspend fun getByRoomId(roomId: String) = dao.getByRoomId(roomId)
    suspend fun getByUserAndRoomId(userId: String, roomId: String) = dao.getByUserAndRoomId(userId, roomId)

    suspend fun getAll(
        userId: String? = null,
        roomId: String? = null,
        sceneType: String? = null,
        roomName: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomCardEntity> = dao.getAll(userId, roomId, sceneType, roomName, limit, offset)

    // ========== 增删改 ==========
    suspend fun createRoom(entity: RoomCardEntity): RoomCardEntity {
        val final = if (entity.roomId.isBlank()) entity.copy(roomId = snowflakeIdGenerator.nextIdString()) else entity
        dao.insert(final)
        return final
    }

    suspend fun updateRoom(entity: RoomCardEntity) = dao.update(entity)

    suspend fun deleteRoom(roomId: String): Boolean = dao.deleteByRoomId(roomId) > 0

    suspend fun deleteByUserAndRoom(userId: String, roomId: String): Boolean = dao.deleteByUserAndRoom(userId, roomId) > 0

    suspend fun countRooms(userId: String? = null, sceneType: String? = null) = dao.count(userId, sceneType)

    // ========== 业务功能 ==========

    /** 获取用户的聊天室卡片列表（用于聊天列表） */
    suspend fun getChatRoomCards(userId: String) = dao.getChatRoomCards(userId)

    /** 动态条件查询 */
    suspend fun getByConditions(
        roomId: String? = null,
        userId: String? = null,
        roomName: String? = null,
        sceneType: String? = null
    ) = dao.getByComplexConditions(roomId, userId, roomName, sceneType)

    /** 搜索聊天室（按名称） */
    suspend fun searchRooms(roomName: String?, limit: Int = 100, offset: Int = 0): List<RoomCardEntity> {
        return dao.getAll(roomName = roomName, limit = limit, offset = offset)
    }

    /** 搜索聊天室（按标签） */
    suspend fun searchRoomsByTag(
        sceneType: String? = null,
        roomName: String? = null,
        tagFilter: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomCardEntity> = dao.searchByTag(sceneType, roomName, tagFilter, limit, offset)

    /** 更新聊天室信息并校验权限 */
    suspend fun updateRoomWithAuth(userId: String, roomId: String, updateData: RoomCardEntity): RoomCardEntity? {
        val existing = dao.getByUserAndRoomId(userId, roomId) ?: return null
        // 仅更新允许的字段（除userId, roomId, createdAt不可变）
        val updated = existing.copy(
            roomName = updateData.roomName,
            roleContent = updateData.roleContent,
            roomHeadImg = updateData.roomHeadImg,
            roomContent = updateData.roomContent,
            roomOpeningLine = updateData.roomOpeningLine,
            sceneType = updateData.sceneType,
            sceneSummary = updateData.sceneSummary,
            specialContentSupplement = updateData.specialContentSupplement,
            tagList = updateData.tagList,
            userMainSettings = updateData.userMainSettings,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updated)
        return updated
    }

    /** 验证聊天室归属 */
    suspend fun isOwner(userId: String, roomId: String): Boolean {
        val room = dao.getByRoomId(roomId) ?: return false
        return room.userId == userId
    }
}
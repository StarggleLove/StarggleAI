// data/repository/RoomCardSceneRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.RoomCardSceneDao
import com.ai.stargglechat.data.local.entity.RoomCardSceneEntity

class RoomCardSceneRepository(private val dao: RoomCardSceneDao) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    suspend fun getSceneById(sceneId: String): RoomCardSceneEntity? =
        dao.getById(sceneId)

    suspend fun getByUserAndRoom(userId: String, roomId: String): RoomCardSceneEntity? =
        dao.getByUserAndRoom(userId, roomId)

    suspend fun getMinSceneId(userId: String, roomId: String): String? =
        dao.getMinSceneId(userId, roomId)

    suspend fun createSceneFromRoom(
        userId: String,
        roomId: String,
        dialogueScene: String? = null,
        openingLine: String? = null,
        sceneType: String = "private",
        sceneSummary: String? = null,
        specialContentSupplement: String? = null,
        roomHeadImg: String? = null,
        roleBackImg: String? = null,
        sceneBotReplyLength: Int? = null,
        roleReplyLength: Int? = null,
        brainstormSwitch: Int = 0,
        tagList: String? = null,
        roleDesc: String? = null,
        roomPowerDesc: String? = null,
        userMainSettings: String? = null
    ): RoomCardSceneEntity {
        val sceneId = snowflakeIdGenerator.nextIdString()
        val entity = RoomCardSceneEntity(
            sceneId = sceneId,
            userId = userId,
            roomId = roomId,
            dialogueScene = dialogueScene,
            openingLine = openingLine,
            sceneType = sceneType,
            sceneSummary = sceneSummary,
            specialContentSupplement = specialContentSupplement,
            roomHeadImg = roomHeadImg,
            roleBackImg = roleBackImg,
            sceneBotReplyLength = sceneBotReplyLength,
            roleReplyLength = roleReplyLength,
            brainstormSwitch = brainstormSwitch,
            tagList = tagList,
            roleDesc = roleDesc,
            roomPowerDesc = roomPowerDesc,
            userMainSettings = userMainSettings,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        dao.insert(entity)
        return entity
    }

    suspend fun saveScene(
        sceneId: String,
        userId: String,
        roomId: String,
        dialogueScene: String? = null,
        openingLine: String? = null,
        specialContentSupplement: String? = null,
        sceneSummary: String? = null,
        sceneBotReplyLength: Int? = null,
        roleReplyLength: Int? = null,
        brainstormSwitch: Int? = null,
        tagList: String? = null,
        roleDesc: String? = null,
        foundationMemory: String? = null,
        foreshadowing: String? = null,
        characterSnapshot: String? = null,
        plotPreviewState: String? = null,
        roomPowerDesc: String? = null,
        userMainSettings: String? = null
    ): Boolean {
        val existing = dao.getById(sceneId) ?: return false
        if (existing.userId != userId || existing.roomId != roomId) return false
        val updated = existing.copy(
            dialogueScene = dialogueScene ?: existing.dialogueScene,
            openingLine = openingLine ?: existing.openingLine,
            specialContentSupplement = specialContentSupplement ?: existing.specialContentSupplement,
            sceneSummary = sceneSummary ?: existing.sceneSummary,
            sceneBotReplyLength = sceneBotReplyLength ?: existing.sceneBotReplyLength,
            roleReplyLength = roleReplyLength ?: existing.roleReplyLength,
            brainstormSwitch = brainstormSwitch ?: existing.brainstormSwitch,
            tagList = tagList ?: existing.tagList,
            roleDesc = roleDesc ?: existing.roleDesc,
            foundationMemory = foundationMemory ?: existing.foundationMemory,
            foreshadowing = foreshadowing ?: existing.foreshadowing,
            characterSnapshot = characterSnapshot ?: existing.characterSnapshot,
            plotPreviewState = plotPreviewState ?: existing.plotPreviewState,
            roomPowerDesc = roomPowerDesc ?: existing.roomPowerDesc,
            userMainSettings = userMainSettings ?: existing.userMainSettings,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updated)
        return true
    }

    suspend fun deleteScene(sceneId: String, userId: String, roomId: String): Boolean {
        val scene = dao.getById(sceneId) ?: return false
        if (scene.userId != userId || scene.roomId != roomId) return false
        return dao.deleteById(sceneId) > 0
    }

    suspend fun deleteBySceneUserRoom(sceneId: String, userId: String, roomId: String): Boolean =
        dao.deleteBySceneUserRoom(sceneId, userId, roomId) > 0

    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Int =
        dao.deleteByRoomAndUser(roomId, userId)

    suspend fun getByRoomId(roomId: String): List<RoomCardSceneEntity> =
        dao.getByRoomId(roomId)

    suspend fun updateRoomBackImg(sceneId: String, userId: String, roomId: String, roleBackImg: String): Boolean {
        val existing = dao.getById(sceneId) ?: return false
        if (existing.userId != userId || existing.roomId != roomId) return false
        val updated = existing.copy(
            roleBackImg = roleBackImg,
            updatedAt = System.currentTimeMillis()
        )
        dao.update(updated)
        return true
    }
}

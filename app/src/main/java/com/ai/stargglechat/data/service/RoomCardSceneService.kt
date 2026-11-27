// data/service/RoomCardSceneService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.repository.RoomCardRepository
import com.ai.stargglechat.data.repository.RoomCardSceneRepository
import com.ai.stargglechat.data.repository.RoomDialogueEventRepository
import com.ai.stargglechat.data.repository.RoomDialogueHistoryRepository
import com.ai.stargglechat.data.repository.RoomDialogueHistorySummaryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import kotlinx.coroutines.CancellationException

/**
 * 群聊模式独立场景处理服务
 */
class RoomCardSceneService(
    private val sceneRepository: RoomCardSceneRepository,
    private val roomCardRepository: RoomCardRepository,
    private val dialogueHistoryRepository: RoomDialogueHistoryRepository,
    private val dialogueHistorySummaryRepository: RoomDialogueHistorySummaryRepository,
    private val dialogueEventRepository: RoomDialogueEventRepository,
    private val userInfoRepository: UserInfoRepository,
    private val roomAdventureService: RoomAdventureService? = null  // 可空：非冒险场景不需要
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "RoomCardSceneService"
    }

    /**
     * 获取聊天室独立场景副本数据
     * 对应 Python: POST /getScene
     */
    suspend fun getScene(
        sceneId: String,
        userId: String,
        roomId: String
    ): Result<SceneData> = runCatching {
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roomId != roomId) {
            throw SecurityException("无权访问该场景")
        }

        val room = roomCardRepository.getByRoomId(roomId)
            ?: throw NoSuchElementException("聊天室不存在")

        SceneData(
            roomName = room.roomName,
            roomHeadImg = room.roomHeadImg ?: "",
            dialogueScene = scene.dialogueScene ?: "",
            openingLine = scene.openingLine ?: "",
            specialContent = scene.specialContentSupplement ?: "",
            userMainSettings = scene.userMainSettings ?: "",
            sceneBotReplyLength = scene.sceneBotReplyLength,
            roleReplyLength = scene.roleReplyLength,
            brainstormSwitch = scene.brainstormSwitch,
            tagList = scene.tagList ?: ""
        )
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取场景失败: sceneId=$sceneId, userId=$userId, roomId=$roomId", e)
    }

    /**
     * 保存聊天室独立场景副本
     * 对应 Python: POST /saveScene
     */
    suspend fun saveScene(
        sceneId: String,
        userId: String,
        roomId: String,
        dialogueScene: String,
        openingLine: String,
        specialContent: String,
        tagList: String? = null,
        userMainSettings: String? = null
    ): Result<Boolean> = runCatching {
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roomId != roomId) {
            throw SecurityException("无权修改该场景")
        }

        sceneRepository.saveScene(
            sceneId = sceneId,
            userId = userId,
            roomId = roomId,
            dialogueScene = dialogueScene,
            openingLine = openingLine,
            specialContentSupplement = specialContent,
            tagList = tagList,
            userMainSettings = userMainSettings
        )
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "保存场景失败: sceneId=$sceneId, userId=$userId, roomId=$roomId", e)
    }

    /**
     * 删除场景及其所有关联数据
     * 对应 Python: POST /deleteScene
     */
    suspend fun deleteScene(
        sceneId: String,
        userId: String,
        roomId: String
    ): Result<Boolean> = runCatching {
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roomId != roomId) {
            throw SecurityException("无权删除该场景")
        }

        // 1. 删除场景关联的冒险运行时数据（任务/资产/快照/NPC/RAG索引等 8 张表）
        try {
            roomAdventureService?.cleanupSceneAdventureData(userId, roomId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除冒险数据失败", e)
        }

        // 2. 删除事件时间线（FIFO 事件日志，按 room+user 清空以确保新场景不从旧事件恢复状态）
        try {
            dialogueEventRepository.deleteByRoomAndUser(roomId, userId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除事件时间线失败", e)
        }

        // 3. 删除该场景的对话总结（通过 room_history_id 精准关联，不影响同 room 其他场景）
        try {
            dialogueHistorySummaryRepository.deleteBySceneId(sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除聊天室对话总结失败", e)
        }

        // 4. 删除聊天室对话历史记录（仅删除该场景的记录）
        try {
            dialogueHistoryRepository.deleteByRoomUserAndScene(roomId, userId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除聊天室对话历史失败", e)
        }

        // 5. 删除场景记录本身
        val success = sceneRepository.deleteScene(sceneId, userId, roomId)
        if (!success) {
            throw Exception("删除场景失败")
        }
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "删除场景操作失败: sceneId=$sceneId, userId=$userId, roomId=$roomId", e)
    }

    /**
     * 初始化聊天室场景
     * 对应 Python: POST /initRoomSceneInfo
     *
     * - 如果 sceneId 为空，则从 RoomCard 创建新的 room_card_scene，并创建开场白历史记录
     * - 如果 sceneId 不为空，则加载已有场景的历史记录
     */
    suspend fun initRoomSceneInfo(
        sceneId: String?,
        userId: String,
        roomId: String
    ): Result<InitSceneResult> = runCatching {
        if (sceneId.isNullOrBlank() || sceneId == "null") {
            initNewScene(userId, roomId)
        } else {
            loadExistingScene(sceneId, userId, roomId)
        }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "初始化聊天室场景失败: sceneId=$sceneId, userId=$userId, roomId=$roomId", e)
    }

    private suspend fun initNewScene(userId: String, roomId: String): InitSceneResult {
        val room = roomCardRepository.getByRoomId(roomId)
            ?: throw NoSuchElementException("聊天室不存在")

        val user = userInfoRepository.getByUserId(userId)
        val userName = user?.userName ?: "用户"

        // room_card 的 room_content、room_opening_line、special_content_supplement
        // 可能包含 <user_name> 占位符，复制到 room_card_scene 时替换为实际用户名
        val resolvedRoomContent = room.roomContent?.replace("<user_name>", userName)
        val resolvedOpeningLine = room.roomOpeningLine?.replace("<user_name>", userName)
        val resolvedSpecialSupplement = room.specialContentSupplement?.replace("<user_name>", userName)

        val scene = sceneRepository.createSceneFromRoom(
            userId = userId,
            roomId = roomId,
            dialogueScene = resolvedRoomContent,
            openingLine = resolvedOpeningLine,
            sceneType = room.sceneType,
            sceneSummary = room.sceneSummary,
            specialContentSupplement = resolvedSpecialSupplement,
            roomHeadImg = room.roomHeadImg,
            sceneBotReplyLength = 2000,
            roleReplyLength = 200,
            tagList = room.tagList,
            roleDesc = user?.userBasicInfo,
            roomPowerDesc = room.roomPowerDesc,
            userMainSettings = room.userMainSettings
        )

        // 处理开场白变量替换
        val openingLine = scene.openingLine?.replace("{{user}}", userName) ?: ""

        // 创建一条历史记录（系统开场白）
        val historyEntity = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = null,
            roleName = "",
            roleHeadImg = room.roomHeadImg ?: "",
            sceneId = scene.sceneId,
            chatNo = snowflakeIdGenerator.nextIdString(),
            userDialogue = "",
            systemDialogue = openingLine,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0
        )
        dialogueHistoryRepository.create(historyEntity)

        val dialogueList = listOf(
            DialogueItem(
                roomHistoryId = historyEntity.roomHistoryId.toString(),
                roomId = historyEntity.roomId,
                userId = historyEntity.userId,
                sceneId = historyEntity.sceneId,
                roleId = historyEntity.roleId,
                roleName = historyEntity.roleName,
                roleHeadImg = historyEntity.roleHeadImg,
                chatNo = historyEntity.chatNo,
                userDialogue = historyEntity.userDialogue,
                systemDialogue = historyEntity.systemDialogue,
                dialogueTime = historyEntity.dialogueTime,
                isSensitive = historyEntity.isSensitive
            )
        )

        return InitSceneResult(sceneId = scene.sceneId, dialogueList = dialogueList)
    }

    private suspend fun loadExistingScene(
        sceneId: String,
        userId: String,
        roomId: String
    ): InitSceneResult {
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roomId != roomId) {
            throw SecurityException("无权访问该场景")
        }

        val histories = dialogueHistoryRepository.getHistoryByPage(
            roomId = roomId,
            userId = userId,
            onlySuccess = true,
            sceneId = sceneId,
            beforeId = null,
            limit = 20,
            visibleOnly = true
        )

        val dialogueList = histories.map { h ->
            DialogueItem(
                roomHistoryId = h.roomHistoryId.toString(),
                roomId = h.roomId,
                userId = h.userId,
                sceneId = h.sceneId,
                roleId = h.roleId,
                roleName = h.roleName,
                roleHeadImg = h.roleHeadImg,
                chatNo = h.chatNo,
                userDialogue = h.userDialogue,
                systemDialogue = h.systemDialogue,
                dialogueTime = h.dialogueTime,
                isSensitive = h.isSensitive
            )
        }

        return InitSceneResult(sceneId = sceneId, dialogueList = dialogueList)
    }

    /**
     * 清除记忆：根据 scene_id 删除 room_dialogue_history 数据，
     * 并通过 room_card_scene 的 scene_id 和开场白重新创建一条历史记录
     */
    suspend fun clearMemory(
        sceneId: String,
        userId: String,
        roomId: String
    ): Result<String?> = runCatching {
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roomId != roomId) {
            throw SecurityException("无权操作该场景")
        }

        // 删除该场景的所有对话历史
        dialogueHistoryRepository.deleteByRoomUserAndScene(roomId, userId, sceneId)

        // 删除总结（按 scene_id 列精准删除，不依赖已删除的对话记录子查询）
        try {
            dialogueHistorySummaryRepository.deleteBySceneIdColumn(sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除聊天室总结失败", e)
        }

        // 删除事件日志
        try {
            dialogueEventRepository.deleteByRoomAndUser(roomId, userId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除事件日志失败", e)
        }

        // 重新创建开场白历史记录
        val user = userInfoRepository.getByUserId(userId)
        val userName = user?.userName ?: "用户"
        val openingLine = scene.openingLine?.replace("{{user}}", userName) ?: ""

        val historyEntity = RoomDialogueHistoryEntity(
            roomHistoryId = 0,
            roomId = roomId,
            userId = userId,
            roleId = null,
            roleName = "",
            roleHeadImg = scene.roomHeadImg ?: "",
            sceneId = scene.sceneId,
            chatNo = snowflakeIdGenerator.nextIdString(),
            userDialogue = "",
            systemDialogue = openingLine,
            isSuccess = "1",
            dialogueTime = System.currentTimeMillis(),
            isSensitive = 0
        )
        dialogueHistoryRepository.create(historyEntity)
        openingLine
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "清除记忆失败: sceneId=$sceneId, userId=$userId, roomId=$roomId", e)
    }

    /**
     * 更新场景旁白回复长度建议
     */
    suspend fun updateBotReplyLength(
        sceneId: String,
        userId: String,
        roomId: String,
        sceneBotReplyLength: Int
    ): Result<Boolean> = runCatching {
        sceneRepository.saveScene(
            sceneId = sceneId,
            userId = userId,
            roomId = roomId,
            sceneBotReplyLength = sceneBotReplyLength
        )
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "更新旁白回复长度失败: sceneId=$sceneId", e)
    }

    suspend fun updateRoleReplyLength(
        sceneId: String,
        userId: String,
        roomId: String,
        roleReplyLength: Int
    ): Result<Boolean> = runCatching {
        sceneRepository.saveScene(
            sceneId = sceneId,
            userId = userId,
            roomId = roomId,
            roleReplyLength = roleReplyLength
        )
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "更新角色回复长度失败: sceneId=$sceneId", e)
    }

    /**
     * 更新场景背景图片路径
     */
    suspend fun updateRoomBackImg(
        sceneId: String,
        userId: String,
        roomId: String,
        roleBackImg: String
    ): Result<Boolean> = runCatching {
        val success = sceneRepository.updateRoomBackImg(sceneId, userId, roomId, roleBackImg)
        if (!success) throw Exception("更新背景图失败")
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "更新场景背景图失败: sceneId=$sceneId, userId=$userId, roomId=$roomId", e)
    }

    data class SceneData(
        val roomName: String,
        val roomHeadImg: String,
        val dialogueScene: String,
        val openingLine: String,
        val specialContent: String,
        val userMainSettings: String = "",
        val sceneBotReplyLength: Int? = null,
        val roleReplyLength: Int? = null,
        val brainstormSwitch: Int = 0,
        val tagList: String = ""
    )

    data class InitSceneResult(
        val sceneId: String,
        val dialogueList: List<DialogueItem>
    )

    data class DialogueItem(
        val roomHistoryId: String?,
        val roomId: String,
        val userId: String,
        val sceneId: String?,
        val roleId: String?,
        val roleName: String,
        val roleHeadImg: String,
        val chatNo: String?,
        val userDialogue: String?,
        val systemDialogue: String?,
        val dialogueTime: Long?,
        val isSensitive: Int?
    )
}

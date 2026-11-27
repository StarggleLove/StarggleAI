// data/service/RoomCardService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity
import com.ai.stargglechat.data.local.entity.RoomMemberEntity
import com.ai.stargglechat.data.repository.*
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.network.service.RoomAIService
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * 聊天室业务服务（对应原 room_controller.py 的复杂逻辑）
 */
class RoomCardService(
    private val roomCardRepo: RoomCardRepository,
    private val roomMemberRepo: RoomMemberRepository,
    private val roomDialogueHistoryRepo: RoomDialogueHistoryRepository,
    private val roomDialogueHistorySummaryRepo: RoomDialogueHistorySummaryRepository,
    private val roomDialogueEventRepo: RoomDialogueEventRepository,
    private val userInfoRepo: UserInfoRepository,
    private val roleCardRepo: RoleCardRepository,
    private val roomAIService: RoomAIService           // 依赖 RoomAIService
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "RoomCardService"
    }

    // ==================== 获取聊天室信息 ====================
    suspend fun getRoomInfo(
        roomId: String?,
        userId: String?,
        sceneType: String?
    ): List<Map<String, Any?>> {

        val rooms = roomCardRepo.getAll(
            roomId = roomId,
            userId = null,
            sceneType = sceneType,
            limit = 100,
            offset = 0
        )

        if (rooms.isEmpty()) return emptyList()

        return rooms.map { room ->
            val roomMap = roomToMap(room)
            roomMap["userId"] = room.userId
            val members = roomMemberRepo.getMembersByRoom(room.roomId)
            val memberList = members.map { member ->
                mutableMapOf(
                    "roleId" to member.roleId,
                    "roleName" to member.roleName,
                    "roleHeadImg" to member.roleHeadImg,
                    "roomId" to member.roomId,
                    "userId" to member.userId,
                    "createdAt" to member.createdAt,
                    "updatedAt" to member.updatedAt
                )
            }
            roomMap["members"] = memberList
            roomMap
        }
    }

    // ==================== 获取聊天室开场白 ====================
    suspend fun getRoomOpeningLine(roomId: String, userId: String): String? {
        val room = roomCardRepo.getByRoomId(roomId) ?: throw NoSuchElementException("聊天室不存在")
        return room.roomOpeningLine
    }

    // ==================== 获取聊天室初始记录 ====================
    suspend fun getRoomStart(
        roomId: String,
        userIdEnc: String?,
        sceneId: String? = null
    ): List<Map<String, Any?>> {
        val userId = if (!userIdEnc.isNullOrBlank()) userIdEnc else null

        val dialogues = roomDialogueHistoryRepo.getHistoryByPage(
            roomId = roomId,
            userId = userId ?: "",
            onlySuccess = true,
            sceneId = sceneId,
            beforeId = null,
            limit = 20,
            visibleOnly = true
        )

        // 按 chat_no 分组，保留每组第一条 user_dialogue
        val processedDialogues = dialogues
            .groupBy { it.chatNo }
            .flatMap { (_, items) ->
                val sorted = items.sortedBy { it.dialogueTime }
                var userShown = false
                sorted.map { item ->
                    if (!userShown && !item.userDialogue.isNullOrBlank()) {
                        userShown = true
                        item
                    } else {
                        item.copy(userDialogue = null)
                    }
                }
            }
            .sortedBy { it.dialogueTime }

        return processedDialogues.map { dialogue ->
            mutableMapOf(
                "roomHistoryId" to dialogue.roomHistoryId.toString(),
                "roomId" to dialogue.roomId,
                "userId" to if (dialogue.userId != null) dialogue.userId else null,
                "roleId" to dialogue.roleId,
                "roleName" to dialogue.roleName,
                "roleHeadImg" to dialogue.roleHeadImg,
                "chatNo" to dialogue.chatNo,
                "userDialogue" to dialogue.userDialogue,
                "systemDialogue" to dialogue.systemDialogue,
                "dialogueTime" to dialogue.dialogueTime,
                "isSensitive" to dialogue.isSensitive
            )
        }
    }

    // ==================== 保存聊天室数据 ====================
    suspend fun saveRoomData(
        userId: String,
        roomId: String?,
        roomName: String,
        sceneType: String,
        roleContent: String?,
        roomContent: String?,
        roomOpeningLine: String?,
        sceneSummary: String?,
        specialContentSupplement: String?,
        tagList: String? = null,
        members: List<Map<String, String>>?,
        userMainSettings: String? = null
    ): Map<String, Any?> {
        if (!roomId.isNullOrBlank()) {
            val room = roomCardRepo.getByUserAndRoomId(userId, roomId)
                ?: run {
                    AppLogger.e(TAG, "无权更新聊天室: roomId=$roomId, userId=$userId")
                    throw SecurityException("无权更新该聊天室")
                }

            roomCardRepo.updateRoomWithAuth(
                userId = userId,
                roomId = roomId,
                updateData = RoomCardEntity(
                    roomId = roomId,
                    userId = userId,
                    roomName = roomName,
                    roleContent = roleContent,
                    roomHeadImg = room.roomHeadImg,
                    roomContent = roomContent,
                    roomOpeningLine = roomOpeningLine,
                    sceneType = sceneType,
                    sceneSummary = sceneSummary,
                    specialContentSupplement = specialContentSupplement,
                    tagList = tagList,
                    userMainSettings = userMainSettings ?: room.userMainSettings
                )
            )

            if (members != null) {
                roomMemberRepo.deleteMembersByRoom(roomId)
                if (members.isNotEmpty()) {
                    val membersEntities = members.map { m ->
                        RoomMemberEntity(
                            roleId = m["roleId"] ?: "",
                            roomId = roomId,
                            roleName = m["roleName"] ?: "",
                            roleHeadImg = m["roleHeadImg"] ?: "",
                            userId = userId
                        )
                    }
                    roomMemberRepo.addMembers(membersEntities)
                }
            }
            return mapOf("success" to true, "roomId" to roomId)
        } else {
            val newRoomId = snowflakeIdGenerator.nextIdString()
            val roomEntity = RoomCardEntity(
                roomId = newRoomId,
                userId = userId,
                roomName = roomName,
                roleContent = roleContent,
                roomContent = roomContent,
                roomOpeningLine = roomOpeningLine,
                sceneType = sceneType,
                sceneSummary = sceneSummary,
                specialContentSupplement = specialContentSupplement,
                tagList = tagList,
                userMainSettings = userMainSettings
            )
            roomCardRepo.createRoom(roomEntity)

            if (!members.isNullOrEmpty()) {
                val membersEntities = members.map { m ->
                    RoomMemberEntity(
                        roleId = m["roleId"] ?: "",
                        roomId = newRoomId,
                        roleName = m["roleName"] ?: "",
                        roleHeadImg = m["roleHeadImg"] ?: "",
                        userId = userId
                    )
                }
                roomMemberRepo.addMembers(membersEntities)
            }
            return mapOf("success" to true, "roomId" to newRoomId)
        }
    }

    // ==================== 删除聊天室 ====================
    suspend fun deleteRoomCard(userId: String, roomId: String): Map<String, Any?> {
        val success = roomCardRepo.deleteByUserAndRoom(userId, roomId)
        if (!success) {
            AppLogger.e(TAG, "无权删除聊天室: roomId=$roomId, userId=$userId")
            throw SecurityException("无权删除该聊天室")
        }
        val deletedDialogues = roomDialogueHistoryRepo.deleteByRoomAndUser(roomId, userId)
        roomMemberRepo.deleteMembersByRoom(roomId)
        return mapOf(
            "code" to 200,
            "message" to "success",
            "deletedDialogues" to deletedDialogues
        )
    }

    // ==================== 搜索聊天室 ====================
    suspend fun searchRoomCardList(roomName: String? = null, tagFilter: String? = null): List<Map<String, Any?>> {
        val rooms = if (tagFilter != null) {
            roomCardRepo.searchRoomsByTag(sceneType = "public", roomName = roomName, tagFilter = tagFilter)
        } else {
            roomCardRepo.searchRooms(roomName = roomName)
        }
        return rooms.map { room ->
            val map = roomToMap(room)
            map["userId"] = room.userId
            map
        }
    }

    // ==================== 重置聊天室记忆 ====================
    suspend fun resetRoom(userId: String, roomId: String): Map<String, Any?> {
        val room = roomCardRepo.getByUserAndRoomId(userId, roomId)
            ?: run {
                AppLogger.e(TAG, "无权重置聊天室: roomId=$roomId, userId=$userId")
                throw SecurityException("无权重置该聊天室")
            }

        // 替换开场白中的 {{user}} 占位符
        val user = userInfoRepo.getByUserId(userId)
        val userName = user?.userName ?: "用户"
        var openingLine = room.roomOpeningLine?.replace("{{user}}", userName) ?: ""

        val deletedDialogues = roomDialogueHistoryRepo.deleteByRoomAndUser(roomId, userId)
        val deletedSummaries = try {
            roomDialogueHistorySummaryRepo.deleteByRoomAndUser(roomId, userId)
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除聊天室总结失败", e)
            0
        }

        try {
            roomDialogueEventRepo.deleteByRoomAndUser(roomId, userId)
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除事件日志失败", e)
        }

        roomCardRepo.updateRoom(
            room.copy(sceneSummary = null)
        )

        // 创建初始对话记录（开场白）
        var initialDialogue: Map<String, Any?>? = null
        if (openingLine.isNotBlank()) {
            val historyEntity = RoomDialogueHistoryEntity(
                roomHistoryId = 0,
                roomId = roomId,
                userId = userId,
                roleId = null,
                roleName = "",
                roleHeadImg = room.roomHeadImg ?: "",
                sceneId = null,
                chatNo = snowflakeIdGenerator.nextIdString(),
                userDialogue = "",
                systemDialogue = openingLine,
                isSuccess = "1",
                dialogueTime = System.currentTimeMillis(),
                isSensitive = 0
            )
            val created = roomDialogueHistoryRepo.create(historyEntity)
            initialDialogue = mapOf(
                "roomHistoryId" to created.roomHistoryId.toString(),
                "roomId" to created.roomId,
                "userId" to created.userId,
                "sceneId" to created.sceneId,
                "roleId" to created.roleId,
                "roleName" to created.roleName,
                "roleHeadImg" to created.roleHeadImg,
                "chatNo" to created.chatNo,
                "userDialogue" to created.userDialogue,
                "systemDialogue" to created.systemDialogue,
                "dialogueTime" to created.dialogueTime,
                "isSensitive" to created.isSensitive
            )
        }

        val result = mutableMapOf<String, Any?>(
            "data" to openingLine,
            "reply" to "执行成功",
            "deletedDialogues" to deletedDialogues,
            "deletedSummaries" to deletedSummaries
        )
        if (initialDialogue != null) {
            result["initialDialogue"] = initialDialogue
        }
        return result
    }

    // ==================== 获取房间成员 ====================
    suspend fun getRoomMembers(roomId: String, userIdEnc: String): List<Map<String, Any?>> {
        val members = roomMemberRepo.getMembersByRoom(roomId)
        return members.map { member ->
            mutableMapOf(
                "roleId" to member.roleId,
                "roleName" to member.roleName,
                "roleHeadImg" to member.roleHeadImg,
                "roomId" to member.roomId,
                "userId" to member.userId,
                "createdAt" to member.createdAt,
                "updatedAt" to member.updatedAt
            )
        }
    }

    // ==================== 删除单条对话记录 ====================
    suspend fun deleteRoomMessage(
        roomHistoryId: Int,
        userId: String,
        roomId: String
    ): Boolean {
        val dialogue = roomDialogueHistoryRepo.getById(roomHistoryId)
            ?: throw NoSuchElementException("对话记录不存在").also {
                AppLogger.e(TAG, "对话记录不存在: roomHistoryId=$roomHistoryId")
            }
        if (dialogue.userId != userId || dialogue.roomId != roomId) {
            AppLogger.e(TAG, "无权删除此记录: roomHistoryId=$roomHistoryId, userId=$userId, roomId=$roomId")
            throw SecurityException("无权删除此记录")
        }
        return roomDialogueHistoryRepo.deleteByHistoryId(roomHistoryId, userId, roomId)
    }

    // ==================== 更新消息内容 ====================
    suspend fun updateRoomMessage(
        roomHistoryId: Int,
        userId: String,
        roomId: String,
        newContent: String
    ): Boolean {
        val dialogue = roomDialogueHistoryRepo.getById(roomHistoryId)
            ?: throw NoSuchElementException("对话记录不存在").also {
                AppLogger.e(TAG, "对话记录不存在: roomHistoryId=$roomHistoryId")
            }
        if (dialogue.userId != userId || dialogue.roomId != roomId) {
            AppLogger.e(TAG, "无权更新此记录: roomHistoryId=$roomHistoryId, userId=$userId, roomId=$roomId")
            throw SecurityException("无权更新此记录")
        }
        val updateEntity = if (!dialogue.userDialogue.isNullOrBlank()) {
            dialogue.copy(userDialogue = newContent)
        } else {
            dialogue.copy(systemDialogue = newContent)
        }
        roomDialogueHistoryRepo.update(updateEntity)
        return true
    }

    // ==================== 撤回AI消息 ====================
    suspend fun revokeAiMessage(
        roomHistoryId: Int,
        userId: String,
        roomId: String
    ): Boolean {
        return roomDialogueHistoryRepo.revokeAiMessage(roomHistoryId, userId, roomId)
    }

    // ==================== 撤回用户消息 ====================
    suspend fun revokeUserMessage(
        roomHistoryId: Int,
        userId: String,
        roomId: String
    ): Boolean {
        return roomDialogueHistoryRepo.revokeUserMessage(roomHistoryId, userId, roomId)
    }

    // ==================== 获取历史记录（分页） ====================
    suspend fun getRoomHistory(
        roomId: String,
        userId: String,
        limit: Int = 10,
        beforeId: Int? = null,
        sceneId: String? = null
    ): List<Map<String, Any?>> {
        val dialogues = roomDialogueHistoryRepo.getHistoryByPage(
            roomId = roomId,
            userId = userId,
            onlySuccess = true,
            sceneId = sceneId,
            beforeId = beforeId,
            limit = limit,
            visibleOnly = true
        )

        val dialogueList = dialogues.map { dialogue ->
            mutableMapOf(
                "roomHistoryId" to dialogue.roomHistoryId.toString(),
                "roomId" to dialogue.roomId,
                "userId" to if (dialogue.userId != null) dialogue.userId else null,
                "roleId" to dialogue.roleId,
                "roleName" to dialogue.roleName,
                "roleHeadImg" to dialogue.roleHeadImg,
                "chatNo" to dialogue.chatNo,
                "userDialogue" to dialogue.userDialogue,
                "systemDialogue" to dialogue.systemDialogue,
                "dialogueTime" to dialogue.dialogueTime,
                "isSensitive" to dialogue.isSensitive
            )
        }.toMutableList()

        if (beforeId == null && dialogues.size < limit) {
            val totalCount = roomDialogueHistoryRepo.countByConditions(
                roomId = roomId,
                userId = userId,
                isSuccess = "1"
            )
            if (totalCount > 20) {
                val room = roomCardRepo.getByUserAndRoomId(userId, roomId)
                if (room != null && !room.roomOpeningLine.isNullOrBlank()) {
                    val openingRecord = mutableMapOf(
                        "roomHistoryId" to null,
                        "roomId" to roomId,
                        "userId" to userId,
                        "roleId" to "default",
                        "roleName" to null,
                        "roleHeadImg" to room.roomHeadImg,
                        "chatNo" to "0",
                        "userDialogue" to null,
                        "systemDialogue" to room.roomOpeningLine,
                        "dialogueTime" to null,
                        "isSensitive" to 0
                    )
                    dialogueList.add(0, openingRecord)
                }
            }
        }

        return dialogueList
    }

    // ==================== 流式发送消息到聊天室 ====================
    fun sendToRoomStream(
        userMessage: String,
        userId: String,
        roomId: String,
        sceneId: String? = null
    ): Flow<Map<String, Any?>> = flow {
        val room = roomCardRepo.getByRoomId(roomId)
            ?: throw NoSuchElementException("获取聊天室信息失败").also {
                AppLogger.e(TAG, "聊天室不存在: roomId=$roomId")
            }
        val members = roomMemberRepo.getMembersByRoom(roomId)
        if (members.size < 2) {
            AppLogger.e(TAG, "聊天室成员数量不足: roomId=$roomId, memberCount=${members.size}")
            throw IllegalArgumentException("请添加至少两个角色")
        }

        roomAIService.aiRoomReplyStream(
            userMessage = userMessage,
            userId = userId,
            roomId = roomId,
            roomCard = room,
            members = members,
            sceneId = sceneId
        ).collect { item ->
            emit(item)
        }

        // 流式对话完成后触发后台总结任务
        try {
            val userInfo = userInfoRepo.getByUserId(userId)
            if (userInfo != null) {
                roomAIService.summarizeConversation(
                    roomId = roomId,
                    userId = userId,
                    userInfo = userInfo,
                    roomCard = room,
                    sceneId = sceneId
                )
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "对话总结失败", e)
        }
    }

    // ==================== 重新生成回复 ====================
    suspend fun roomRereply(
        userId: String,
        roomId: String,
        sceneId: String? = null,
        onSummary: suspend (String, String) -> Unit = { _, _ -> }
    ): Flow<Map<String, Any?>> = flow {
        val room = roomCardRepo.getByRoomId(roomId)
            ?: throw NoSuchElementException("获取聊天室信息失败").also {
                AppLogger.e(TAG, "聊天室不存在: roomId=$roomId")
            }
        val members = roomMemberRepo.getMembersByRoom(roomId)
        if (members.size < 2) {
            AppLogger.e(TAG, "聊天室成员数量不足: roomId=$roomId, memberCount=${members.size}")
            throw IllegalArgumentException("请添加至少两个角色")
        }

        val recentDialogues = roomDialogueHistoryRepo.getRecentDialogues(
            userId = userId,
            roomId = roomId,
            onlySuccess = true,
            limit = 1
        )
        if (recentDialogues.isEmpty()) throw NoSuchElementException("无记录可重新生成")
        val latest = recentDialogues.first()
        val chatNo = latest.chatNo

        roomDialogueHistoryRepo.deleteByChatNo(roomId, userId, chatNo)

        roomAIService.aiRoomReplyStream(
            userMessage = latest.userDialogue ?: "",
            userId = userId,
            roomId = roomId,
            roomCard = room,
            members = members,
            sceneId = sceneId
        ).collect { item ->
            emit(item)
        }
    }

    // ==================== 指定角色主动发言 ====================
    suspend fun sendByRole(
        roomId: String,
        roleId: String,
        userId: String,
        systemDialogue: String? = null,
        sceneId: String? = null
    ): Map<String, Any?> {
        val room = roomCardRepo.getByRoomId(roomId)
            ?: throw NoSuchElementException("获取聊天室信息失败").also {
                AppLogger.e(TAG, "聊天室不存在: roomId=$roomId")
            }
        val members = roomMemberRepo.getMembersByRoom(roomId)

        // 旁白场景回复 (roleId=999)：无需校验角色成员身份
        if (roleId == "999") {
            val result = roomAIService.generateSceneReply(
                userId = userId,
                roomId = roomId,
                roomCard = room,
                members = members,
                systemInstruction = systemDialogue,
                sceneId = sceneId
            )
            return mapOf(
                "reply" to result["system_dialogue"],
                "roleHeadImg" to result["role_head_img"],
                "roleId" to result["role_id"],
                "roleName" to result["role_name"],
                "chatNo" to result["chat_no"],
                "roomHistoryId" to result["room_history_id"]
            )
        }

        val targetMember = members.find { it.roleId == roleId }
            ?: throw IllegalArgumentException("该角色不属于当前房间").also {
                AppLogger.e(TAG, "角色不属于房间: roleId=$roleId, roomId=$roomId")
            }

        val result = roomAIService.generateSpecifiedRoleReply(
            userId = userId,
            roomId = roomId,
            roleId = roleId,
            roomCard = room,
            members = members,
            systemInstruction = systemDialogue,
            sceneId = sceneId
        )

        return mapOf(
            "reply" to result["system_dialogue"],
            "roleHeadImg" to result["role_head_img"],
            "roleId" to result["role_id"],
            "chatNo" to result["chat_no"],
            "roomHistoryId" to result["room_history_id"]
        )
    }

    // ==================== 指定角色主动发言（流式） ====================
    fun sendByRoleStream(
        roomId: String,
        roleId: String,
        userId: String,
        systemDialogue: String? = null,
        sceneId: String? = null
    ): Flow<Map<String, Any?>> = flow {
        val room = roomCardRepo.getByRoomId(roomId)
            ?: throw NoSuchElementException("获取聊天室信息失败").also {
                AppLogger.e(TAG, "聊天室不存在: roomId=$roomId")
            }
        val members = roomMemberRepo.getMembersByRoom(roomId)

        if (roleId == "999") {
            emitAll(roomAIService.generateSceneReplyStream(
                userId = userId,
                roomId = roomId,
                roomCard = room,
                members = members,
                systemInstruction = systemDialogue,
                sceneId = sceneId
            ))
        } else {
            val targetMember = members.find { it.roleId == roleId }
                ?: throw IllegalArgumentException("该角色不属于当前房间").also {
                    AppLogger.e(TAG, "角色不属于房间: roleId=$roleId, roomId=$roomId")
                }

            emitAll(roomAIService.generateSpecifiedRoleReplyStream(
                userId = userId,
                roomId = roomId,
                roleId = roleId,
                roomCard = room,
                members = members,
                systemInstruction = systemDialogue,
                sceneId = sceneId
            ))
        }
    }

    // ==================== 批量清除非首条用户对话 ====================
    /**
     * 批量更新历史记录中的用户对话为 null（仅保留每个 chat_no 的第一条）
     * 对应 Python: POST /updateUserDialogue
     */
    suspend fun updateUserDialogue(roomId: String): Int {
        return roomDialogueHistoryRepo.updateHisUserDialogue(roomId)
    }

    // ==================== 工具方法 ====================
    private fun roomToMap(room: RoomCardEntity): MutableMap<String, Any?> {
        return mutableMapOf(
            "roomId" to room.roomId,
            "userId" to room.userId,
            "roomName" to room.roomName,
            "roomType" to room.roomType,
            "roleContent" to room.roleContent,
            "roomHeadImg" to room.roomHeadImg,
            "roomContent" to room.roomContent,
            "roomOpeningLine" to room.roomOpeningLine,
            "sceneType" to room.sceneType,
            "sceneSummary" to room.sceneSummary,
            "specialContentSupplement" to room.specialContentSupplement,
            "tagList" to room.tagList,
            "userMainSettings" to room.userMainSettings,
            "createdAt" to room.createdAt,
            "updatedAt" to room.updatedAt
        )
    }
}
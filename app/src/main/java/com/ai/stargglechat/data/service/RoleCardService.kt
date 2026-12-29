// data/service/RoleCardService.kt
package com.ai.stargglechat.data.service

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.RoomCardEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.RoomCardRepository
import com.ai.stargglechat.data.repository.RoomMemberRepository
import com.ai.stargglechat.data.repository.UserDialogueEventRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserDialogueHistorySummaryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool

/**
 * 角色卡业务服务（对应原 role_card_controller.py 的复杂逻辑）
 */
class RoleCardService(
    private val roleCardRepo: RoleCardRepository,
    private val userInfoRepo: UserInfoRepository,
    private val roleCardSceneRepo: RoleCardSceneRepository,
    private val userDialogueHistoryRepo: UserDialogueHistoryRepository,
    private val userDialogueHistorySummaryRepo: UserDialogueHistorySummaryRepository,
    private val chatSummaryInfoRepo: ChatSummaryInfoRepository,
    private val roomCardRepo: RoomCardRepository,
    private val roomMemberRepo: RoomMemberRepository,
    // 单聊事件时间线级联清理（可空默认：既有构造点无需同步改动）
    private val userDialogueEventRepository: UserDialogueEventRepository? = null,
    // 角色实时状态级联清理
    private val roleLiveStateRepository: com.ai.stargglechat.data.repository.RoleLiveStateRepository? = null
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    companion object {
        private const val TAG = "RoleCardService"
    }

    // ==================== 初始化场景 ====================
    /**
     * 初始化聊天场景（对应 init_scene_info）
     * 返回 Pair<sceneId, dialogueList>，其中 dialogueList 是 Map 列表（开场白或历史记录）
     */
    suspend fun initSceneInfo(
        userId: String,
        roleId: String,
        sceneId: String?
    ): Pair<String, List<Map<String, Any?>>> {
        if (userId.isBlank()) {
            AppLogger.e(TAG, "用户ID无效: userIdEnc=$userId")
            throw IllegalArgumentException("用户ID无效")
        }

        // 获取用户信息
        val user = userInfoRepo.getByUserId(userId)
            ?: throw NoSuchElementException("用户不存在").also {
                AppLogger.e(TAG, "用户不存在: userId=$userId")
            }

        // 获取角色信息
        val role = roleCardRepo.getByRoleId(roleId)
            ?: throw NoSuchElementException("角色不存在").also {
                AppLogger.e(TAG, "角色不存在: roleId=$roleId")
            }

        // sceneId 为空或 "null"，创建新场景
        if (sceneId.isNullOrBlank() || sceneId == "null") {
            // 1. 创建场景记录
            val sceneEntity = roleCardSceneRepo.createSceneFromRole(
                userId = userId,
                roleId = role.roleId,
                dialogueScene = role.dialogueScene,
                openingLine = role.openingLine,
                userPerception = role.userPerception,
                sceneType = role.sceneType,
                sceneSummary = role.sceneSummary,
                specialContentSupplement = role.specialContentSupplement,
                roleBackImg = role.roleBackImg
            )

            // 2. 开场白变量替换
            var openingLine = sceneEntity.openingLine.orEmpty()
            openingLine = openingLine.replace("{{user}}", user.userName.ifEmpty { "用户" })
            openingLine = openingLine.replace("{{char}}", role.roleName.ifEmpty { "角色" })

            // 3. 创建开场白历史记录
            val historyEntity = userDialogueHistoryRepo.create(
                UserDialogueHistoryEntity(
                    historyId = snowflakeIdGenerator.nextIdString(),
                    roleId = roleId,
                    userId = userId,
                    sceneId = sceneEntity.sceneId,
                    userDialogue = "",
                    systemDialogue = openingLine,
                    isSuccess = "1",
                    isRefined = "0",
                    isRefinedSummary = "0",
                    isSensitive = 0
                )
            )

            val dialogueList = listOf(
                mapOf(
                    "historyId" to historyEntity.historyId,
                    "roleId" to historyEntity.roleId,
                    "userId" to historyEntity.userId,
                    "sceneId" to historyEntity.sceneId,
                    "userDialogue" to historyEntity.userDialogue,
                    "systemDialogue" to historyEntity.systemDialogue,
                    "dialogueTime" to historyEntity.dialogueTime.toString(),
                    "isSensitive" to (historyEntity.isSensitive == 1)
                )
            )

            return Pair(sceneEntity.sceneId, dialogueList)
        } else {
            // sceneId 不为空，验证权限并获取历史记录
            val scene = roleCardSceneRepo.getSceneById(sceneId)
            if (scene == null || scene.userId != userId || scene.roleId != roleId) {
                AppLogger.e(TAG, "场景不存在或无权访问: sceneId=$sceneId, userId=$userId, roleId=$roleId")
                throw SecurityException("场景不存在或无权访问")
            }

            val histories = userDialogueHistoryRepo.getHistoryByPage(
                roleId = roleId,
                userId = userId,
                sceneId = sceneId,
                limit = 10,
                beforeId = null
            )

            val dialogueList = histories.map { h ->
                mapOf(
                    "historyId" to h.historyId,
                    "roleId" to h.roleId,
                    "userId" to h.userId,
                    "sceneId" to h.sceneId,
                    "userDialogue" to h.userDialogue,
                    "systemDialogue" to h.systemDialogue,
                    "dialogueTime" to h.dialogueTime.toString(),
                    "isSensitive" to (h.isSensitive == 1)
                )
            }
            return Pair(sceneId, dialogueList)
        }
    }

    // ==================== 获取角色信息 ====================
    /**
     * 获取角色卡片信息（对应 getRoleCard）
     */
    suspend fun getRoleCard(userId: String, roleId: String): Map<String, Any?> {

        if (roleId.isBlank()) {
            AppLogger.e(TAG, "角色ID不能为空")
            throw IllegalArgumentException("角色ID不能为空")
        }

        val role = roleCardRepo.getByRoleId(roleId)
            ?: throw NoSuchElementException("角色不存在").also {
                AppLogger.e(TAG, "角色不存在: roleId=$roleId")
            }

        // 转换为可序列化的 Map（原控制器是 model_dump(by_alias=True)）
        val roleMap = roleToMap(role)

        // 加密用户ID
        roleMap["userId"] = role.userId

        // 获取开场白并进行变量替换
        val user = if (userId.isNotBlank()) userInfoRepo.getByUserId(userId) else null
        val openingLine = role.openingLine
        if (!openingLine.isNullOrBlank() && user != null) {
            var processedOpening = openingLine
            processedOpening = processedOpening.replace("{{user}}", user.userName.ifEmpty { "用户" })
            processedOpening = processedOpening.replace("{{char}}", role.roleName.ifEmpty { "角色" })
            roleMap["openingLine"] = processedOpening
        }

        return roleMap
    }

    // ==================== 获取我的角色和聊天室 ====================
    /**
     * 获取我的角色和聊天室（对应 getMyRolesAndRooms）
     */
    suspend fun getMyRolesAndRooms(userId: String): Map<String, Any> {
        if (userId.isBlank()) {
            AppLogger.e(TAG, "用户ID无效: userIdEnc=$userId")
            throw IllegalArgumentException("用户ID无效")
        }

        val response = mutableMapOf<String, Any>()

        // 1. 获取最近聊过天的角色
        val roleChatItems = roleCardRepo.getRoleChatList(userId)
        val roleChatList = roleChatItems.map { item ->
            mutableMapOf<String, Any?>(
                "roleId" to item.roleId,
                "userId" to item.userId,
                "roleName" to item.roleName,
                "roleSex" to item.roleSex,
                "roleAge" to item.roleAge,
                "roleHeadImg" to item.roleHeadImg,
                "customContent" to item.customContent,
                "dialogueScene" to item.dialogueScene,
                "sceneId" to item.sceneId,
                "lastChatTime" to item.lastChatTime,
                "chatCount" to item.chatCount,
                "lastMessage" to item.lastMessage,
                "type" to "role"
            )
        }

        // 2. 获取聊天室的聊天列表
        val roomChatCards = try {
            roomCardRepo.getChatRoomCards(userId)
        } catch (e: Exception) {
            AppLogger.e(TAG, "获取聊天室卡片失败", e)
            emptyList()
        }
        val roomChatList = roomChatCards.map { card ->
            mutableMapOf<String, Any?>(
                "roomId" to card.roomId,
                "userId" to card.userId,
                "roomHeadImg" to card.roomHeadImg,
                "roomName" to card.roomName,
                "lastChatTime" to card.lastChatTime,
                "memberCount" to card.memberCount,
                "lastMessage" to card.lastMessage,
                "sceneId" to card.sceneId,
                "type" to "room"
            )
        }

        // 3. 获取我的所有角色
        val allRoles = roleCardRepo.getUserRoles(userId)
        val roleDataList = allRoles.map { role ->
            val map = roleToMap(role)
            map["userId"] = role.userId
            map["type"] = "role"
            map
        }

        // 4. 获取我的所有聊天室
        val allRooms = try {
            roomCardRepo.getAll(userId = userId)
        } catch (e: Exception) {
            AppLogger.e(TAG, "获取所有聊天室失败", e)
            emptyList()
        }
        val roomDataList = allRooms.map { room ->
            val map = roomToMap(room)
            map["userId"] = room.userId
            map["type"] = "room"
            map
        }

        response["code"] = 200
        response["roleChatData"] = roleChatList
        response["roomChatData"] = roomChatList
        response["roleData"] = roleDataList
        response["roomData"] = roomDataList

        return response
    }

    // ==================== 删除角色 ====================
    suspend fun deleteRoleCard(userId: String, roleId: String): Boolean {
        // 验证所有权
        val role = roleCardRepo.getByRoleId(roleId) ?: return false
        if (role.userId != userId) {
            AppLogger.e(TAG, "无权删除角色: roleId=$roleId, userId=$userId")
            return false
        }
        return roleCardRepo.deleteRole(roleId)
    }

    // ==================== 保存角色 ====================
    suspend fun saveRoleData(
        userId: String,
        roleId: String?,
        roleName: String,
        roleSex: String,
        roleAge: String,
        roleHeadImg: String,
        sceneType: String,
        customContent: String,
        dialogueScene: String,
        openingLine: String,
        userPerception: String,
        sceneSummary: String,
        specialContentSupplement: String,
        personality: String?,
        mesExample: String?,
        postHistoryInstructions: String?,
        voiceType: String
    ): Map<String, Any> {
        // 构建角色实体
        val entity = RoleCardEntity(
            roleId = roleId ?: snowflakeIdGenerator.nextIdString(),
            userId = userId,
            roleName = roleName,
            roleSex = roleSex,
            roleAge = roleAge,
            roleHeadImg = roleHeadImg.ifBlank { "static/img/default-avatar.png" },
            sceneType = sceneType.ifBlank { "private" },
            customContent = customContent,
            dialogueScene = dialogueScene,
            openingLine = openingLine,
            userPerception = userPerception,
            sceneSummary = sceneSummary,
            specialContentSupplement = specialContentSupplement,
            personality = personality?.takeIf { it.isNotBlank() },
            mesExample = mesExample?.takeIf { it.isNotBlank() },
            postHistoryInstructions = postHistoryInstructions?.takeIf { it.isNotBlank() },
            voiceType = voiceType
        )

        if (roleId != null && roleId != "null") {
            // 更新
            val existing = roleCardRepo.getByRoleId(roleId)
            if (existing == null || existing.userId != userId) {
                AppLogger.e(TAG, "无权更新角色: roleId=$roleId, userId=$userId")
                throw SecurityException("无权更新该角色")
            }
            roleCardRepo.updateRole(entity)
            // 同步更新所有房间成员中该角色的名称
            roomMemberRepo.updateRoleNameByRoleId(roleId, roleName)
            return mapOf("success" to true, "roleId" to roleId)
        } else {
            // 创建
            val created = roleCardRepo.createRole(entity)
            return mapOf("success" to true, "roleId" to created.roleId)
        }
    }

    // ==================== 搜索角色 ====================
    suspend fun searchRoleCardList(
        roleName: String?,
        userId: String?,
        searchParams: List<String>?,
        sceneType: String = "public"
    ): List<Map<String, Any?>> {
        val roles = roleCardRepo.advancedSearch(
            roleName = roleName,
            userId = userId,
            sceneType = sceneType,
            searchParams = searchParams
        )

        return roles.map { role ->
            val map = roleToMap(role)
            map["userId"] = role.userId
            map
        }
    }

    // ==================== 获取所有公开角色 ====================
    suspend fun getAllCharacter(sceneType: String = "public"): List<Map<String, Any?>> {
        val roles = roleCardRepo.getPublicRoles(sceneType)
        return roles.map { role ->
            val map = roleToMap(role)
            map["userId"] = role.userId
            map
        }
    }

    // ==================== 获取开场白 ====================
    suspend fun getOpeningLine(userId: String, roleId: String): String? {
        val role = roleCardRepo.getByRoleId(roleId)
            ?: return null
        if (role.userId != userId) return null
        return role.openingLine
    }

    // ==================== 重置记忆 ====================
    suspend fun resetRoleMemory(
        userId: String,
        roleId: String,
        sceneId: String
    ): Map<String, Any> {
        // 基础数据校验
        val role = roleCardRepo.getByRoleId(roleId)
            ?: throw NoSuchElementException("角色不存在").also {
                AppLogger.e(TAG, "角色不存在: roleId=$roleId")
            }
        val user = userInfoRepo.getByUserId(userId)
            ?: throw NoSuchElementException("用户不存在").also {
                AppLogger.e(TAG, "用户不存在: userId=$userId")
            }
        val scene = roleCardSceneRepo.getSceneById(sceneId)
        if (scene == null || scene.userId != userId || scene.roleId != roleId) {
            AppLogger.e(TAG, "场景不存在或无权访问: sceneId=$sceneId")
            throw SecurityException("场景不存在或无权访问")
        }

        val response = mutableMapOf<String, Any>()

        // 1. 删除聊天总结信息
        try {
            val deleted = chatSummaryInfoRepo.deleteByRoleUserScene(roleId, userId, sceneId)
            response["chatSummaryDeleted"] = deleted
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除聊天总结信息失败", e)
        }

        // 2. 删除聊天记录
        try {
            val success = userDialogueHistoryRepo.deleteByRoleUserScene(roleId, userId, sceneId)
            response["dialogueHistoryDeleted"] = success
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除聊天记录失败", e)
        }

        // 3. 删除用户对话历史总结
        try {
            val deleted = userDialogueHistorySummaryRepo.deleteByRoleIdAndUserId(roleId, userId, sceneId)
            response["dialogueSummaryDeleted"] = deleted
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除对话历史总结失败", e)
        }

        // 3.5 删除单聊事件时间线（三层记忆 Tier 1，注入按 role+user 维度，跨场景整体清空）
        try {
            val deleted = userDialogueEventRepository?.deleteByRoleAndUser(roleId, userId) ?: false
            response["dialogueEventsDeleted"] = deleted
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除事件时间线失败", e)
        }

        // 3.6 删除角色实时状态（强状态当前态，按 role+user 跨场景整体清空）
        try {
            val deleted = roleLiveStateRepository?.deleteByRoleAndUser(roleId, userId) ?: false
            response["liveStateDeleted"] = deleted
        } catch (e: Exception) {
            AppLogger.e(TAG, "删除角色实时状态失败", e)
        }

        // 4. 重置场景记忆（清空用户感知和场景摘要）
        try {
            roleCardSceneRepo.saveScene(
                sceneId = sceneId,
                userId = userId,
                roleId = roleId,
                dialogueScene = scene.dialogueScene,
                openingLine = scene.openingLine,
                specialContentSupplement = scene.specialContentSupplement,
                userPerception = "",      // 显式清空
                sceneSummary = ""         // 显式清空
            )
            response["sceneMemoryReset"] = true
        } catch (e: Exception) {
            AppLogger.e(TAG, "重置角色独立场景记忆失败", e)
            response["sceneMemoryReset"] = false
        }

        // 5. 添加新开场白记录（优先使用场景自己的开场白）
        try {
            val preferredOpening = if (!scene.openingLine.isNullOrBlank()) {
                scene.openingLine
            } else {
                role.openingLine
            }

            val openingLine = (preferredOpening ?: "")
                .replace("{{user}}", user.userName.ifEmpty { "用户" })
                .replace("{{char}}", role.roleName.ifEmpty { "角色" })


            val historyEntity = userDialogueHistoryRepo.create(
                UserDialogueHistoryEntity(
                    historyId = snowflakeIdGenerator.nextIdString(),
                    roleId = roleId,
                    userId = userId,
                    sceneId = sceneId,
                    userDialogue = "",
                    systemDialogue = openingLine,
                    isSuccess = "1",
                    isRefined = "0",
                    isRefinedSummary = "0",
                    isSensitive = 0
                )
            )
            response["initialDialogue"] = mapOf(
                "historyId" to historyEntity.historyId,
                "roleId" to historyEntity.roleId,
                "userId" to historyEntity.userId,
                "sceneId" to historyEntity.sceneId,
                "userDialogue" to historyEntity.userDialogue,
                "systemDialogue" to historyEntity.systemDialogue,
                "dialogueTime" to historyEntity.dialogueTime.toString(),
                "isSensitive" to (historyEntity.isSensitive == 1)
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "添加新开场白记录失败", e)
        }

        response["reply"] = "执行成功"
        return response
    }

    // ==================== 工具方法 ====================
    private fun roleToMap(role: RoleCardEntity): MutableMap<String, Any?> {
        return mutableMapOf(
            "roleId" to role.roleId,
            "userId" to role.userId,
            "roleName" to role.roleName,
            "roleSex" to role.roleSex,
            "roleAge" to role.roleAge,
            "roleHeadImg" to role.roleHeadImg,
            "roleBackImg" to role.roleBackImg,
            "customContent" to role.customContent,
            "dialogueScene" to role.dialogueScene,
            "openingLine" to role.openingLine,
            "userPerception" to role.userPerception,
            "sceneType" to role.sceneType,
            "sceneSummary" to role.sceneSummary,
            "specialContentSupplement" to role.specialContentSupplement,
            "personality" to role.personality,
            "mesExample" to role.mesExample,
            "postHistoryInstructions" to role.postHistoryInstructions,
            "voiceType" to role.voiceType,
            "createdAt" to role.createdAt,
            "updatedAt" to role.updatedAt
        )
    }

    private fun roomToMap(room: RoomCardEntity): MutableMap<String, Any?> {
        return mutableMapOf(
            "roomId" to room.roomId,
            "userId" to room.userId,
            "roomName" to room.roomName,
            "roleContent" to room.roleContent,
            "roomHeadImg" to room.roomHeadImg,
            "roomContent" to room.roomContent,
            "roomOpeningLine" to room.roomOpeningLine,
            "sceneType" to room.sceneType,
            "sceneSummary" to room.sceneSummary,
            "specialContentSupplement" to room.specialContentSupplement,
            "roomPowerDesc" to room.roomPowerDesc,
            "createdAt" to room.createdAt,
            "updatedAt" to room.updatedAt
        )
    }
}
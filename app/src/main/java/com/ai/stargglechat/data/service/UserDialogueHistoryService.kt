// services/UserDialogueHistoryService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.RoleCardEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool
import kotlinx.coroutines.CancellationException

/**
 * chatScree个人1v1聊天历史记录处理服务
 */
class UserDialogueHistoryService(
    private val dialogueHistoryRepo: UserDialogueHistoryRepository,
    private val roleCardRepo: RoleCardRepository,
    private val userInfoRepo: UserInfoRepository
) {
    companion object {
        private const val TAG = "UserDialogueHistoryService"
    }

    // ========== 实体转 Map（UI 展示用） ==========
    private fun UserDialogueHistoryEntity.toMap(roleCard: RoleCardEntity?): Map<String, Any?> {
        val map = mutableMapOf<String, Any?>(
            "historyId" to historyId,
            "roleId" to roleId,
            "userId" to userId,
            "sceneId" to sceneId,
            "userDialogue" to userDialogue,
            "systemDialogue" to systemDialogue,
            "refiningDialogue" to refiningDialogue,
            "dialogueKeywords" to dialogueKeywords,
            "isSuccess" to isSuccess,
            "isRefined" to isRefined,
            "isRefinedSummary" to isRefinedSummary,
            "dialogueTime" to dialogueTime,   // Long 毫秒
            "isSensitive" to (isSensitive == 1),
            "systemDialogueVariants" to systemDialogueVariants,
            "systemDialogueVariantIndex" to systemDialogueVariantIndex
        )
        if (roleCard != null) {
            map["roleName"] = roleCard.roleName
            map["roleHeadImg"] = roleCard.roleHeadImg
        }
        return map
    }

    // ========== 获取初始化聊天记录（包含开场白逻辑） ==========
    suspend fun getStart(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int = 10
    ): Result<List<Map<String, Any?>>> = kotlin.runCatching {
        val dialogues = dialogueHistoryRepo.getRecentDialogues(roleId, userId, sceneId, limit)
        val result = mutableListOf<Map<String, Any?>>()

        if (dialogues.size < limit) {
            // 获取角色卡与用户信息，用于构建开场白
            val roleCard = roleCardRepo.getByRoleId(roleId)
            val userInfo = userInfoRepo.getByUserId(userId)
            val openingLine = roleCard?.openingLine
            if (roleCard != null && !openingLine.isNullOrBlank()) {
                val safeUserName = userInfo?.userName ?: "用户"
                val safeRoleName = roleCard.roleName

                val processedOpening = DataTool.setUserAndChar(openingLine, safeUserName, safeRoleName)
                    ?: openingLine
                result.add(mapOf(
                    "systemDialogue" to processedOpening,
                    "dialogueTime" to null,
                    "isArtificial" to true   // 标记为人工插入的开场白
                ))
            }
        }

        // 将已有的对话记录转换为 Map（需要角色信息以补充头像等）
        val roleCardForMapping = if (dialogues.isNotEmpty()) {
            roleCardRepo.getByRoleId(roleId) // 对话历史角色固定
        } else null

        result.addAll(dialogues.map { it.toMap(roleCardForMapping) })
        result
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取初始化聊天记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
    }

    // ========== 获取最近对话记录（可过滤） ==========
    suspend fun getRecentDialogues(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int = 10,
        isSuccess: String? = null,
        isRefined: String? = null
    ): Result<List<Map<String, Any?>>> = kotlin.runCatching {
        val list = dialogueHistoryRepo.getRecentDialogues(roleId, userId, sceneId, limit, isSuccess, isRefined)
        val roleCard = if (list.isNotEmpty()) roleCardRepo.getByRoleId(roleId) else null
        list.map { it.toMap(roleCard) }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取最近对话记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
    }

    // ========== 删除所有指定场景的对话记录 ==========
    suspend fun deleteByRoleUserScene(
        roleId: String,
        userId: String,
        sceneId: String
    ): Result<Boolean> = kotlin.runCatching {
        val success = dialogueHistoryRepo.deleteByRoleUserScene(roleId, userId, sceneId)
        if (!success) throw Exception("未找到要删除的记录")
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "删除场景对话记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
    }

    // ========== 删除最新一条对话记录 ==========
    suspend fun deleteMaxByRoleUserScene(
        roleId: String,
        userId: String,
        sceneId: String
    ): Result<Boolean> = kotlin.runCatching {
        val success = dialogueHistoryRepo.deleteMaxByRoleUserScene(roleId, userId, sceneId)
        if (!success) throw Exception("未找到要删除的记录")
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "删除最新一条对话记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
    }

    // ========== 获取最近失败的对话记录 ==========
    suspend fun getRecentFailedDialogue(
        roleId: String,
        userId: String,
        sceneId: String
    ): Result<Map<String, Any?>?> = kotlin.runCatching {
        val entity = dialogueHistoryRepo.getRecentFailedDialogue(roleId, userId, sceneId)
        if (entity == null) {
            null
        } else {
            val roleCard = roleCardRepo.getByRoleId(roleId)
            entity.toMap(roleCard)
        }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取最近失败对话记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
    }

    // ========== 获取所有未精炼的总结信息 ==========
    suspend fun getAllUnrefinedSummary(
        roleId: String,
        userId: String,
        sceneId: String
    ): Result<List<Map<String, Any?>>> = kotlin.runCatching {
        val list = dialogueHistoryRepo.getAllUnrefinedSummary(roleId, userId, sceneId)
        val roleCard = if (list.isNotEmpty()) roleCardRepo.getByRoleId(roleId) else null
        list.map { it.toMap(roleCard) }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取未精炼总结信息失败: roleId=$roleId, userId=$userId, sceneId=$sceneId", e)
    }

    // ========== 分页获取历史记录（上滑加载更多） ==========
    suspend fun getHistoryByPage(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int = 10,
        beforeId: String? = null
    ): Result<List<Map<String, Any?>>> = kotlin.runCatching {
        val list = dialogueHistoryRepo.getHistoryByPage(roleId, userId, sceneId, limit, beforeId)
        val roleCard = if (list.isNotEmpty()) roleCardRepo.getByRoleId(roleId) else null
        list.map { it.toMap(roleCard) }
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "分页获取历史记录失败: roleId=$roleId, userId=$userId, sceneId=$sceneId, beforeId=$beforeId", e)
    }
}
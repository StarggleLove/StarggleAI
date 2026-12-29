// services/RoleCardSceneService.kt
package com.ai.stargglechat.services

import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserDialogueHistorySummaryRepository
import kotlinx.coroutines.CancellationException

/**
 * chatScree个人聊天独立场景处理
 */
class RoleCardSceneService(
    private val sceneRepository: RoleCardSceneRepository,
    private val roleCardRepository: RoleCardRepository,
    private val chatSummaryRepository: ChatSummaryInfoRepository,
    private val dialogueHistoryRepository: UserDialogueHistoryRepository,
    private val dialogueHistorySummaryRepository: UserDialogueHistorySummaryRepository,
    // 单聊事件时间线级联清理（可空默认：既有构造点无需同步改动）
    private val userDialogueEventRepository: com.ai.stargglechat.data.repository.UserDialogueEventRepository? = null,
    // 角色实时状态级联清理
    private val roleLiveStateRepository: com.ai.stargglechat.data.repository.RoleLiveStateRepository? = null
) {

    companion object {
        private const val TAG = "RoleCardSceneService"
    }

    /**
     * 获取独立场景副本数据
     * 对应 Python: POST /getScene
     */
    suspend fun getScene(
        sceneId: String,
        userId: String,
        roleId: String
    ): Result<SceneData> = runCatching {
        // 验证场景存在且权限
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roleId != roleId) {
            throw SecurityException("无权访问该场景")
        }

        // 获取角色信息
        val role = roleCardRepository.getByRoleId(roleId)
            ?: throw NoSuchElementException("角色不存在")

        SceneData(
            roleName = role.roleName,
            roleHeadImg = role.roleHeadImg ?: "",
            dialogueScene = scene.dialogueScene ?: "",
            openingLine = scene.openingLine ?: "",
            specialContent = scene.specialContentSupplement ?: ""
        )
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "获取场景失败: sceneId=$sceneId, userId=$userId, roleId=$roleId", e)
    }

    /**
     * 保存独立场景副本
     * 对应 Python: POST /saveScene
     */
    suspend fun saveScene(
        sceneId: String,
        userId: String,
        roleId: String,
        dialogueScene: String,
        openingLine: String,
        specialContent: String,
        alternateGreetings: String? = null
    ): Result<Boolean> = runCatching {
        // 验证场景存在且权限
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roleId != roleId) {
            throw SecurityException("无权修改该场景")
        }

        // 更新场景（Repository 内部 upsert；alternateGreetings 为 null 时保留原值）
        sceneRepository.saveScene(
            sceneId = sceneId,
            userId = userId,
            roleId = roleId,
            dialogueScene = dialogueScene,
            openingLine = openingLine,
            alternateGreetings = alternateGreetings,
            specialContentSupplement = specialContent
        )
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "保存场景失败: sceneId=$sceneId, userId=$userId, roleId=$roleId", e)
    }

    /**
     * 删除场景及其所有关联数据
     * 对应 Python: POST /deleteScene
     */
    suspend fun deleteScene(
        sceneId: String,
        userId: String,
        roleId: String
    ): Result<Boolean> = runCatching {
        // 验证场景存在且权限
        val scene = sceneRepository.getSceneById(sceneId)
            ?: throw NoSuchElementException("场景不存在")
        if (scene.userId != userId || scene.roleId != roleId) {
            throw SecurityException("无权删除该场景")
        }

        // 1. 删除聊天总结信息
        try {
            chatSummaryRepository.deleteByRoleUserScene(roleId, userId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除聊天总结失败", e)
        }

        // 2. 删除对话历史记录
        try {
            dialogueHistoryRepository.deleteByRoleUserScene(roleId, userId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除对话历史失败", e)
        }

        // 3. 删除用户对话历史总结
        try {
            dialogueHistorySummaryRepository.deleteByRoleIdAndUserId(roleId, userId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除对话总结失败", e)
        }

        // 3.5 删除该场景的事件时间线（三层记忆 Tier 1 级联清理）
        try {
            userDialogueEventRepository?.deleteByRoleUserScene(roleId, userId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除事件时间线失败", e)
        }

        // 3.6 删除该场景的角色实时状态（强状态当前态级联清理）
        try {
            roleLiveStateRepository?.deleteByScope(roleId, userId, sceneId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            AppLogger.e(TAG, "删除角色实时状态失败", e)
        }

        // 4. 删除场景记录本身
        val success = sceneRepository.deleteScene(sceneId, userId, roleId)
        if (!success) {
            throw Exception("删除场景失败")
        }
        true
    }.onFailure { e ->
        if (e is CancellationException) throw e
        AppLogger.e(TAG, "删除场景操作失败: sceneId=$sceneId, userId=$userId, roleId=$roleId", e)
    }

    /**
     * 场景数据类（用于UI展示）
     */
    data class SceneData(
        val roleName: String,
        val roleHeadImg: String,
        val dialogueScene: String,
        val openingLine: String,
        val specialContent: String
    )
}
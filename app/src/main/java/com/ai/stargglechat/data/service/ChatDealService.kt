// data/service/ChatDealService.kt
package com.ai.stargglechat.data.service

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.config.AppLogger
import com.ai.stargglechat.data.local.entity.MemoryChangeLogEntity
import com.ai.stargglechat.data.local.entity.UserDialogueEventEntity
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import com.ai.stargglechat.data.repository.ChatSummaryInfoRepository
import com.ai.stargglechat.data.repository.MemoryChangeLogRepository
import com.ai.stargglechat.data.repository.RoleCardRepository
import com.ai.stargglechat.data.repository.RoleCardSceneRepository
import com.ai.stargglechat.data.repository.RoleLiveStateRepository
import com.ai.stargglechat.data.repository.UserDialogueEventRepository
import com.ai.stargglechat.data.repository.UserDialogueHistoryRepository
import com.ai.stargglechat.data.repository.UserDialogueHistorySummaryRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.util.DataTool
import com.ai.stargglechat.data.util.MessageVariants

/**
 * chatScree个人聊天数据处理服务（对应原 ai_data_controller.py 逻辑）
 * 负责消息编辑、撤回等操作。
 *
 * @param memoryChangeLogRepository 记忆变更日志（append-only）：撤回时按旧值回滚场景认知、
 *           并为软失效事件补 DEL 审计记录
 * @param db 可选注入 RoomDatabase：注入后跨表写（撤回/切换变体）在事务内执行，
 *           中途失败整体回滚；为 null 时维持逐条写的历史行为
 */
class ChatDealService(
    private val userDialogueHistoryRepo: UserDialogueHistoryRepository,
    private val roleCardRepo: RoleCardRepository,
    private val roleCardSceneRepo: RoleCardSceneRepository,
    private val userInfoRepo: UserInfoRepository,
    private val chatSummaryInfoRepo: ChatSummaryInfoRepository,
    private val userDialogueHistorySummaryRepo: UserDialogueHistorySummaryRepository,
    private val memoryChangeLogRepository: MemoryChangeLogRepository,
    // 角色实时状态（撤回整条时按旧值日志回滚）
    private val roleLiveStateRepository: RoleLiveStateRepository,
    // 单聊事件时间线级联清理（可空默认：既有构造点/测试无需同步改动）
    private val userDialogueEventRepository: UserDialogueEventRepository? = null,
    private val db: RoomDatabase? = null
) {

    companion object {
        private const val TAG = "ChatDealService"
    }

    /**
     * 更新消息（开场白或历史记录）
     * @param encryptedUserId 加密的用户ID
     * @param roleId 角色ID
     * @param sceneId 场景ID（仅在更新开场白时使用）
     * @param newContent 新内容
     * @param historyId 历史记录ID，为空则更新开场白
     * @param type 更新类型，"system" 或 "user"，默认为 "system"
     */
    suspend fun updateMessage(
        userId: String,
        roleId: String,
        sceneId: String,
        newContent: String,
        historyId: String?,
        type: String = "system"
    ): Result<Map<String, Any?>> {
        if (userId.isBlank()) {
            AppLogger.e(TAG, "更新消息失败：用户ID为空或解密失败")
            return Result.failure(IllegalArgumentException("用户ID不能为空或解密失败"))
        }

        if (roleId.isBlank() || newContent.isBlank()) {
            AppLogger.e(TAG, "更新消息失败：角色ID或新内容为空")
            return Result.failure(IllegalArgumentException("角色ID和新内容不能为空"))
        }

        return try {
            if (historyId.isNullOrBlank()) {
                // 更新开场白
                val roleCard = roleCardRepo.getByRoleId(roleId)
                    ?: run {
                        AppLogger.e(TAG, "更新开场白失败：角色不存在, roleId=$roleId")
                        return Result.failure(IllegalArgumentException("角色不存在"))
                    }
                val scene = roleCardSceneRepo.getSceneById(sceneId)
                    ?: run {
                        AppLogger.e(TAG, "更新开场白失败：场景不存在, sceneId=$sceneId")
                        return Result.failure(IllegalArgumentException("角色场景获取失败"))
                    }
                val userInfo = userInfoRepo.getByUserId(userId)
                    ?: run {
                        AppLogger.e(TAG, "更新开场白失败：用户不存在, userId=$userId")
                        return Result.failure(IllegalArgumentException("用户信息不存在"))
                    }

                // 将用户名和角色名替换为占位符
                var updatedContent = newContent
                userInfo.userName?.let { updatedContent = updatedContent.replace(it, "{{user}}") }
                roleCard.roleName.let { updatedContent = updatedContent.replace(it, "{{char}}") }

                // 更新场景开场白
                roleCardSceneRepo.saveScene(
                    sceneId = sceneId,
                    userId = userId,
                    roleId = roleId,
                    dialogueScene = scene.dialogueScene,
                    openingLine = updatedContent,
                    specialContentSupplement = scene.specialContentSupplement
                )

                val resultMap = mapOf(
                    "success" to true,
                    "message" to "开场白保存成功！"
                )
                Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
            } else {
                // 更新历史记录
                val history = userDialogueHistoryRepo.getById(historyId)
                    ?: run {
                        AppLogger.e(TAG, "更新历史消息失败：记录不存在, historyId=$historyId")
                        return Result.failure(IllegalArgumentException("历史消息不存在"))
                    }
                if (history.userId != userId) {
                    AppLogger.e(TAG, "更新历史消息失败：无权操作, historyId=$historyId, userId=$userId")
                    return Result.failure(SecurityException("无权更新此消息"))
                }

                val updateEntity = when (type) {
                    "user" -> history.copy(userDialogue = newContent)
                    // 编辑同步写回活跃变体位，保证「切走再切回」编辑仍在
                    else -> MessageVariants.editedActive(history, newContent)
                        ?: history.copy(systemDialogue = newContent)
                }
                userDialogueHistoryRepo.update(updateEntity)

                val resultMap = mapOf(
                    "historyId" to historyId,
                    "success" to true,
                    "message" to "消息保存成功！"
                )
                Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "更新消息时发生异常", e)
            Result.failure(e)
        }
    }

    /**
     * 切换消息的活跃候选变体（左右滑/箭头切换 AI 回复候选）。
     * 同时同步事件记忆归属：非活跃变体产生的事件置 SUPERSEDED、切回的变体事件恢复 ACTIVE。
     * @param newIndex 目标变体下标（0 起），越界按失败处理
     */
    suspend fun switchVariant(
        userId: String,
        roleId: String,
        historyId: String,
        newIndex: Int
    ): Result<Map<String, Any?>> {
        if (userId.isBlank() || roleId.isBlank()) {
            AppLogger.e(TAG, "切换变体失败：用户ID或角色ID为空")
            return Result.failure(IllegalArgumentException("用户ID或角色ID不能为空"))
        }

        return try {
            val history = userDialogueHistoryRepo.getById(historyId)
                ?: run {
                    AppLogger.e(TAG, "切换变体失败：记录不存在, historyId=$historyId")
                    return Result.failure(IllegalArgumentException("历史消息不存在"))
                }
            if (history.userId != userId) {
                AppLogger.e(TAG, "切换变体失败：无权操作, historyId=$historyId")
                return Result.failure(SecurityException("无权操作此消息"))
            }

            val updated = MessageVariants.switchedTo(history, newIndex)
                ?: return Result.failure(IndexOutOfBoundsException("变体下标越界: $newIndex"))

            val apply: suspend () -> Unit = {
                userDialogueHistoryRepo.update(updated)
                userDialogueEventRepository?.syncActiveVariant(historyId, newIndex)
            }
            if (db != null) {
                db.withTransaction { apply() }
            } else {
                apply()
            }

            Result.success(
                mapOf(
                    "historyId" to historyId,
                    "variantIndex" to newIndex,
                    "success" to true
                )
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "切换变体时发生异常", e)
            Result.failure(e)
        }
    }

    /**
     * 撤回事件软失效：该来源的 ACTIVE 事件置 SUPERSEDED，并逐条补 DEL 变更日志（保留墓碑）。
     * 部分撤回与整条删除都要调用（内容已变，旧事件不应再注入后续总结）。
     */
    private suspend fun supersedeEventsForHistory(historyId: String) {
        val eventRepo = userDialogueEventRepository ?: return
        try {
            val activeEvents = eventRepo.getBySourceHistoryId(historyId)
                .filter { it.status == UserDialogueEventEntity.STATUS_ACTIVE }
            if (activeEvents.isEmpty()) return
            memoryChangeLogRepository.appendEventChanges(
                events = activeEvents,
                op = MemoryChangeLogEntity.OP_DEL,
                batchId = null,
                sourceHistoryId = historyId
            )
            eventRepo.supersedeBySourceHistoryId(historyId)
        } catch (e: Exception) {
            AppLogger.e(TAG, "事件软失效失败, historyId=$historyId", e)
            throw e
        }
    }

    /**
     * 按变更日志回滚场景认知到截止时间前的最近版本。
     * 无日志记录（存量数据，日志功能上线前）时保持现状不清空——宁可不回滚也不丢记忆。
     */
    private suspend fun rollbackScenePerception(
        roleId: String,
        userId: String,
        sceneId: String,
        cutoff: Long,
        historyId: String
    ) {
        val log = memoryChangeLogRepository.getLatestPerceptionStateBefore(roleId, userId, sceneId, cutoff)
            ?: return
        val restored = log.oldValue
        val current = roleCardSceneRepo.getSceneById(sceneId)?.userPerception
        if (restored == current) return
        if (restored == null) {
            roleCardSceneRepo.clearUserPerception(sceneId)
        } else {
            roleCardSceneRepo.updateUserPerception(sceneId, restored)
        }
        memoryChangeLogRepository.appendPerceptionChange(
            roleId = roleId,
            userId = userId,
            sceneId = sceneId,
            targetId = sceneId,
            op = MemoryChangeLogEntity.OP_DEL,
            oldValue = current,
            newValue = restored,
            sourceHistoryId = historyId,
            batchId = null
        )
    }

    /**
     * 按变更日志回滚角色实时状态（role_live_state）到截止时间前的最近版本。
     * 无日志记录时保持现状；old_value 为空（回滚到首次写入前）时删除状态行。
     * 部分撤回不调用（下一次状态更新会以新原文修正）。
     */
    private suspend fun rollbackLiveState(
        roleId: String,
        userId: String,
        sceneId: String,
        cutoff: Long,
        historyId: String
    ) {
        val log = memoryChangeLogRepository.getLatestStateBefore(
            MemoryChangeLogEntity.TABLE_LIVE_STATE, roleId, userId, sceneId, cutoff
        ) ?: return
        val row = roleLiveStateRepository.getByScope(roleId, userId, sceneId)
        val current = row?.fieldsJson
        val restored = log.oldValue
        if (restored == current) return
        if (restored == null) {
            if (row != null) roleLiveStateRepository.deleteByScope(roleId, userId, sceneId)
            memoryChangeLogRepository.appendChange(
                tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                roleId = roleId, userId = userId, sceneId = sceneId,
                targetId = row?.stateId ?: sceneId,
                op = MemoryChangeLogEntity.OP_DEL,
                oldValue = current, newValue = null,
                sourceHistoryId = historyId, batchId = null
            )
        } else {
            if (row != null) {
                roleLiveStateRepository.updateFields(row.stateId, restored, log.batchId, historyId)
            } else {
                // 行不存在但日志有旧值（异常场景）：按旧值重建当前态
                val now = System.currentTimeMillis()
                roleLiveStateRepository.insert(
                    com.ai.stargglechat.data.local.entity.RoleLiveStateEntity(
                        stateId = roleLiveStateRepository.nextId(),
                        roleId = roleId, userId = userId, sceneId = sceneId,
                        fieldsJson = restored, batchId = log.batchId,
                        sourceHistoryId = historyId, createdAt = now, updatedAt = now
                    )
                )
            }
            memoryChangeLogRepository.appendChange(
                tableName = MemoryChangeLogEntity.TABLE_LIVE_STATE,
                roleId = roleId, userId = userId, sceneId = sceneId,
                targetId = row?.stateId ?: sceneId,
                op = MemoryChangeLogEntity.OP_DEL,
                oldValue = current, newValue = restored,
                sourceHistoryId = historyId, batchId = null
            )
        }
    }

    /**
     * 撤回消息（部分撤回或完全删除，并清理相关总结数据）
     * @param encryptedUserId 加密的用户ID
     * @param roleId 角色ID
     * @param sceneId 场景ID（用于查询记录）
     * @param historyId 历史记录ID
     * @param recallType "user" 或 "system"
     */
    suspend fun recallMessage(
        userId: String,
        roleId: String,
        sceneId: String,
        historyId: String,
        recallType: String
    ): Result<Map<String, Any?>> {
        if (userId.isBlank()) {
            AppLogger.e(TAG, "撤回消息失败：用户ID为空或解密失败")
            return Result.failure(IllegalArgumentException("用户ID不能为空或解密失败"))
        }
        if (roleId.isBlank()) {
            AppLogger.e(TAG, "撤回消息失败：角色ID为空")
            return Result.failure(IllegalArgumentException("角色ID不能为空"))
        }
        if (historyId.isBlank()) {
            AppLogger.e(TAG, "撤回消息失败：历史记录ID为空")
            return Result.failure(IllegalArgumentException("历史记录ID不能为空"))
        }
        if (recallType !in listOf("user", "system")) {
            AppLogger.e(TAG, "撤回消息失败：撤回类型无效, recallType=$recallType")
            return Result.failure(IllegalArgumentException("撤回类型必须为 user 或 system"))
        }

        return try {
            val dialogue = userDialogueHistoryRepo.getById(historyId)
                ?: run {
                    AppLogger.e(TAG, "撤回消息失败：历史记录不存在, historyId=$historyId")
                    return Result.failure(IllegalArgumentException("历史记录不存在"))
                }
            if (dialogue.userId != userId) {
                AppLogger.e(TAG, "撤回消息失败：无权操作, historyId=$historyId, userId=$userId")
                return Result.failure(SecurityException("无权操作此消息"))
            }

            val execute: suspend () -> Result<Map<String, Any?>> = execute@{
                // 撤回使该轮事件失效（软失效 + DEL 日志，保留墓碑审计）
                supersedeEventsForHistory(historyId)

                // 内部函数：完全删除记录并清理相关总结
                suspend fun deleteFullRecord(): String {
                    // 1. 获取最新5条已精炼记录
                    val recentRefined = userDialogueHistoryRepo.getRecentDialogues(
                        roleId = roleId,
                        userId = userId,
                        sceneId = sceneId,
                        limit = 5,
                        isRefined = "1"
                    )
                    // 检查是否有精炼中的记录
                    val latest = userDialogueHistoryRepo.getRecentDialogues(
                        roleId = roleId,
                        userId = userId,
                        sceneId = sceneId,
                        limit = 1
                    )
                    val hasRefining = latest.isNotEmpty() && latest[0].refiningDialogue?.isNotBlank() == true

                    val needClearRefs = recentRefined.any { it.historyId == historyId } || hasRefining

                    if (needClearRefs) {
                        // 场景认知按旧值日志回滚（不再误清 role_card.user_perception；
                        // 无日志的存量数据保持现状）
                        val cutoff = dialogue.dialogueTime.takeIf { it > 0 } ?: System.currentTimeMillis()
                        rollbackScenePerception(roleId, userId, sceneId, cutoff, historyId)
                        // 角色实时状态按旧值日志回滚（无日志的存量数据保持现状）
                        rollbackLiveState(roleId, userId, sceneId, cutoff, historyId)
                        // 将最近5条已精炼记录的 is_refined 置为 0
                        userDialogueHistoryRepo.updateRecentFiveRefinedToNot(roleId, userId, sceneId)
                        // 删除关联的 chat_summary_info
                        chatSummaryInfoRepo.deleteByHistoryId(historyId)
                        // 删除关联的 user_dialogue_history_summary
                        userDialogueHistorySummaryRepo.deleteByHistoryId(historyId)
                    }
                    // 删除主记录（事件已在事务开头软失效，保留墓碑）
                    userDialogueHistoryRepo.deleteById(historyId)
                    return "delete"
                }

                // 根据撤回类型处理
                if (recallType == "user") {
                    if (!dialogue.userDialogue.isNullOrBlank()) {
                        // 将 user_dialogue 置空
                        userDialogueHistoryRepo.update(dialogue.copy(userDialogue = ""))
                        // 检查是否两个字段都为空
                        val updated = userDialogueHistoryRepo.getById(historyId)
                        if ((updated?.userDialogue.isNullOrBlank()) && (updated?.systemDialogue.isNullOrBlank())) {
                            deleteFullRecord()
                            val resultMap = mapOf(
                                "action" to "delete",
                                "message" to "整条记录已删除"
                            )
                            return@execute Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
                        }
                        val resultMap = mapOf(
                            "action" to "partial",
                            "field" to "user",
                            "message" to "用户消息已撤回"
                        )
                        return@execute Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
                    } else {
                        // 已经为空，直接删除整条记录
                        deleteFullRecord()
                        val resultMap = mapOf(
                            "action" to "delete",
                            "message" to "整条记录已删除"
                        )
                        return@execute Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
                    }
                } else { // system
                    if (!dialogue.systemDialogue.isNullOrBlank()) {
                        // 将 system_dialogue 置空并同步清空变体位：
                        // 若残留变体，switchVariant 可把已撤回内容复活写回（回流 prompt/总结/向量）
                        userDialogueHistoryRepo.update(
                            dialogue.copy(
                                systemDialogue = "",
                                systemDialogueVariants = null,
                                systemDialogueVariantIndex = null
                            )
                        )
                        val updated = userDialogueHistoryRepo.getById(historyId)
                        if ((updated?.userDialogue.isNullOrBlank()) && (updated?.systemDialogue.isNullOrBlank())) {
                            deleteFullRecord()
                            val resultMap = mapOf(
                                "action" to "delete",
                                "message" to "整条记录已删除"
                            )
                            return@execute Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
                        }
                        val resultMap = mapOf(
                            "action" to "partial",
                            "field" to "system",
                            "message" to "AI消息已撤回"
                        )
                        return@execute Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
                    } else {
                        deleteFullRecord()
                        val resultMap = mapOf(
                            "action" to "delete",
                            "message" to "整条记录已删除"
                        )
                        return@execute Result.success(DataTool.toCamelKeys(resultMap) as Map<String, Any?>)
                    }
                }
            }

            if (db != null) {
                db.withTransaction { execute() }
            } else {
                execute()
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "撤回消息时发生异常", e)
            Result.failure(e)
        }
    }
}

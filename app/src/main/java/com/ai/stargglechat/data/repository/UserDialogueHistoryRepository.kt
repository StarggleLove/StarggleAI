// data/repository/UserDialogueHistoryRepository.kt
package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.util.SnowflakeIdGenerator
import com.ai.stargglechat.data.local.dao.UserDialogueHistoryDao
import com.ai.stargglechat.data.local.entity.EmbeddingRowRef
import com.ai.stargglechat.data.local.entity.UserDialogueHistoryEntity
import java.util.*

class UserDialogueHistoryRepository(
    private val dao: UserDialogueHistoryDao,
    // 以下为可选依赖，用于实现完整的业务逻辑
    private val chatSummaryInfoRepo: ChatSummaryInfoRepository? = null,
    private val roleCardRepo: RoleCardRepository? = null
) {
    private val snowflakeIdGenerator = SnowflakeIdGenerator(datacenterId = 0, workerId = 0)

    // ========== 基本CRUD ==========
    suspend fun getById(historyId: String) = dao.getById(historyId)

    suspend fun create(entity: UserDialogueHistoryEntity): UserDialogueHistoryEntity {
        // 若未提供 historyId 则自动生成
        val finalEntity = if (entity.historyId.isBlank()) {
            entity.copy(historyId = snowflakeIdGenerator.nextIdString())
        } else entity
        dao.insert(finalEntity)
        return finalEntity
    }

    suspend fun update(entity: UserDialogueHistoryEntity) = dao.update(entity)

    suspend fun deleteById(historyId: String): Boolean = dao.deleteById(historyId) > 0

    // ========== 业务查询 ==========

    /**
     * 获取最近的对话记录（按时间升序）
     */
    suspend fun getRecentDialogues(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int = 10,
        isSuccess: String? = null,
        isRefined: String? = null
    ): List<UserDialogueHistoryEntity> {
        // DAO 返回的是降序，反转以得到升序
        return dao.getRecentDialogues(roleId, userId, sceneId, limit, isSuccess, isRefined).reversed()
    }

    suspend fun getRecentFailedDialogue(roleId: String, userId: String, sceneId: String) =
        dao.getRecentFailedDialogue(roleId, userId, sceneId)

    // ========== 删除相关 ==========
    suspend fun deleteByRoleUserScene(roleId: String, userId: String, sceneId: String): Boolean =
        dao.deleteByRoleUserScene(roleId, userId, sceneId) > 0

    suspend fun deleteMaxByRoleUserScene(roleId: String, userId: String, sceneId: String): Boolean =
        dao.deleteMaxByRoleUserScene(roleId, userId, sceneId) > 0

    // ========== 总结相关 ==========
    suspend fun getAllUnrefinedSummary(roleId: String, userId: String, sceneId: String) =
        dao.getAllUnrefinedSummary(roleId, userId, sceneId)

    suspend fun updateAllIsRefined(roleId: String, userId: String, sceneId: String, historyId: String) =
        dao.updateAllIsRefined(roleId, userId, sceneId, historyId)

    suspend fun updateRecentFiveNotRefined(roleId: String, userId: String, sceneId: String) =
        dao.updateRecentFiveNotRefined(roleId, userId, sceneId)

    suspend fun updateRecentFiveRefinedToNot(roleId: String, userId: String, sceneId: String) =
        dao.updateRecentFiveRefinedToNot(roleId, userId, sceneId)

    suspend fun countByRoleUserScene(roleId: String, userId: String, sceneId: String) =
        dao.countByRoleUserScene(roleId, userId, sceneId)

    /**
     * 分页获取历史记录（升序）：用于上滑加载更多
     */
    suspend fun getHistoryByPage(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int,
        beforeId: String? = null
    ): List<UserDialogueHistoryEntity> {
        // DAO 返回降序，反转
        return dao.getHistoryByPage(roleId, userId, sceneId, limit, beforeId).reversed()
    }

    // ========== 批量创建（用于导入） ==========
    suspend fun batchInsert(entities: List<UserDialogueHistoryEntity>): Int {
        var cnt = 0
        for (e in entities) {
            try {
                dao.insert(e)
                cnt++
            } catch (_: Exception) {}
        }
        return cnt
    }

    // ========== 映射到UI数据 (替代后端 get_start_dialogues 等) ==========
    /**
     * 获取前端所需格式的对话列表（用于初始化聊天界面）
     */
    suspend fun getStartDialogues(
        roleId: String,
        userId: String,
        sceneId: String,
        limit: Int = 10
    ): List<Map<String, Any?>> {
        val dialogues = getRecentDialogues(roleId, userId, sceneId, limit)
        return dialogues.map {
            mapOf(
                "historyId" to it.historyId,
                "roleId" to it.roleId,
                "userId" to it.userId,
                "sceneId" to it.sceneId,
                "userDialogue" to it.userDialogue,
                "systemDialogue" to it.systemDialogue,
                "refiningDialogue" to it.refiningDialogue,
                "dialogueKeywords" to it.dialogueKeywords,
                "isSuccess" to it.isSuccess,
                "isRefined" to it.isRefined,
                "isRefinedSummary" to it.isRefinedSummary,
                "dialogueTime" to it.dialogueTime.toString(), // 可转成ISO格式，这里简单返回毫秒
                "isSensitive" to (it.isSensitive == 1),
                "systemDialogueVariants" to it.systemDialogueVariants,
                "systemDialogueVariantIndex" to it.systemDialogueVariantIndex
            )
        }
    }

    // ========== 以下方法依赖外部服务，现已完善 ==========

    /**
     * 清除角色和用户的所有总结信息
     * 对应 Python: clear_all_summaries
     */
    suspend fun clearAllSummaries(roleId: String, userId: String, sceneId: String): Boolean {
        val repo = chatSummaryInfoRepo ?: return false
        val deletedCount = repo.deleteByRoleUserScene(roleId, userId, sceneId)
        return deletedCount > 0
    }

    /**
     * 获取最新的总结状态
     * 对应 Python: get_latest_summary_status
     */
    suspend fun getLatestSummaryStatus(roleId: String, userId: String, sceneId: String): Map<String, Any?>? {
        val repo = chatSummaryInfoRepo ?: return null
        val summaryFlag = repo.getChatSummaryFlag(roleId, userId, sceneId) ?: return null
        return mapOf(
            "chatSummaryId" to summaryFlag.chatSummaryId,
            "refinedFlag" to summaryFlag.refinedFlag,
            "status" to when (summaryFlag.refinedFlag) {
                "0" -> "未精炼"
                "1" -> "已精炼"
                "2" -> "精炼中"
                else -> "未知"
            }
        )
    }

    /**
     * 获取导出聊天记录所需的数据
     * 对应 Python: get_dialogue_history_for_export
     * @return Pair<userPerception?, dialogueHistoryList>
     */
    suspend fun getDialogueHistoryForExport(
        roleId: String,
        userId: String,
        sceneId: String
    ): Pair<String?, List<Map<String, String?>>> {
        val roleRepo = roleCardRepo ?: return null to emptyList()
        val role = roleRepo.getByRoleId(roleId) ?: return null to emptyList()
        val userPerception = role.userPerception

        // 查询所有成功对话，按 history_id 升序
        val dialogues = dao.getRecentDialogues(roleId, userId, sceneId, limit = Int.MAX_VALUE, isSuccess = "1")
            .reversed() // 确保升序

        val dialogueHistory = dialogues
            .filter { !it.userDialogue.isNullOrBlank() || !it.systemDialogue.isNullOrBlank() }
            .map {
                mapOf(
                    "systemDialogue" to (it.systemDialogue ?: ""),
                    "userDialogue" to (it.userDialogue ?: "")
                )
            }

        return userPerception to dialogueHistory
    }

    /**
     * 导入聊天记录全流程（包含修改 RoleCard）
     * 对应 Python: import_dialogue_history
     * @return 结果 Map，包含 userPerceptionUpdated, dialoguesImported, dialoguesTotal
     */
    suspend fun importDialogueHistory(
        roleId: String,
        userId: String,
        sceneId: String,
        userPerception: String?,
        dialogues: List<Map<String, String>> // <"systemDialogue", "userDialogue">
    ): Map<String, Any> {
        val roleRepo = roleCardRepo ?: return mapOf("error" to "RoleCardRepository not available")
        val results = mutableMapOf<String, Any>(
            "userPerceptionUpdated" to false,
            "dialoguesImported" to 0,
            "dialoguesTotal" to dialogues.size
        )

        // 1. 更新角色感知（如果有传入）
        if (!userPerception.isNullOrBlank()) {
            val updated = roleRepo.updateUserPerception(roleId, userPerception)
            results["userPerceptionUpdated"] = updated
        }

        // 2. 生成对话记录并批量插入
        if (dialogues.isNotEmpty()) {
            val baseTime = System.currentTimeMillis()
            val entities = dialogues.mapIndexed { index, pair ->
                val systemDialogue = pair["systemDialogue"] ?: pair["system_dialogue"] ?: ""
                val userDialogue = pair["userDialogue"] ?: pair["user_dialogue"] ?: ""
                // 跳过全空记录
                if (systemDialogue.isBlank() && userDialogue.isBlank()) return@mapIndexed null
                val dialogueTime = baseTime + index * 1000  // 每一秒错开时间
                UserDialogueHistoryEntity(
                    historyId = snowflakeIdGenerator.nextIdString(),
                    roleId = roleId,
                    userId = userId,
                    sceneId = sceneId,
                    userDialogue = userDialogue,
                    systemDialogue = systemDialogue,
                    dialogueTime = dialogueTime,
                    isSuccess = "1",
                    isRefined = "0",
                    isRefinedSummary = "0",
                    isSensitive = 0
                )
            }.filterNotNull()

            if (entities.isNotEmpty()) {
                val insertedCount = batchInsert(entities)
                results["dialoguesImported"] = insertedCount
            }
        }

        return results
    }

    /**
     * 获取场景下所有已存储语义向量的对话记录（用于深度记忆检索）
     */
    suspend fun getAllWithEmbeddingVector(
        roleId: String,
        userId: String,
        sceneId: String
    ): List<UserDialogueHistoryEntity> {
        return dao.getAllWithEmbeddingVector(roleId, userId, sceneId)
    }

    // ========== 深度记忆召回与定向更新 ==========

    /** 深度记忆召回投影：只取向量召回所需四列，按 history_id DESC 取最近 limit 行 */
    suspend fun getEmbeddingRefs(roleId: String, userId: String, sceneId: String, limit: Int): List<EmbeddingRowRef> =
        dao.getEmbeddingRefs(roleId, userId, sceneId, limit)

    /** 定向覆写单行向量（对话后异步向量化与重建共用，避免整实体写回互相覆盖） */
    suspend fun updateEmbeddingVector(historyId: String, vectorStr: String?) =
        dao.updateEmbeddingVector(historyId, vectorStr)

    /** 定向更新总结状态两列（总结任务的写回与向量写回/回复落库互不覆盖） */
    suspend fun updateSummaryState(historyId: String, isRefinedSummary: String, refiningDialogue: String?): Int =
        dao.updateSummaryState(historyId, isRefinedSummary, refiningDialogue)

    /** 仅当行仍处于「总结中」时复位为未总结（晚到/失败任务的安全复位） */
    suspend fun resetSummaryStateIfInProgress(historyId: String): Int =
        dao.resetSummaryStateIfInProgress(historyId)

    /** 定向更新回复状态五列（回复落库主路径，避免整实体快照覆盖并发写） */
    suspend fun updateReplyState(
        historyId: String,
        systemDialogue: String,
        isSuccess: String,
        dialogueTime: Long,
        systemDialogueVariants: String?,
        systemDialogueVariantIndex: Int?
    ): Int = dao.updateReplyState(
        historyId, systemDialogue, isSuccess, dialogueTime, systemDialogueVariants, systemDialogueVariantIndex
    )
}
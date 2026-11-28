// data/repository/RoomDialogueHistoryRepository.kt
package com.ai.stargglechat.data.repository

import androidx.room.RoomDatabase
import androidx.room.withTransaction
import com.ai.stargglechat.data.local.dao.RoomDialogueHistoryDao
import com.ai.stargglechat.data.local.entity.RoomDialogueHistoryEntity

class RoomDialogueHistoryRepository(
    private val dao: RoomDialogueHistoryDao,
    private val summaryRepo: RoomDialogueHistorySummaryRepository? = null, // 注入总结仓库，用于撤回时删除总结
    private val ragIndexRepo: com.ai.stargglechat.data.repository.adventure.RoomRagIndexRepository? = null, // RAG索引仓库，撤回时级联清理
    private val roleMemoryRepo: com.ai.stargglechat.data.repository.adventure.RoomMapRoleMemoryRepository? = null, // NPC记忆仓库，撤回时级联清理
    private val foreshadowingRepo: com.ai.stargglechat.data.repository.adventure.ForeshadowingRepository? = null, // 结构化伏笔仓库，撤回时级联清理
    private val db: RoomDatabase? = null // 注入后撤回级联在事务内执行（口径同 adventure 包仓库），为 null 维持逐条写
) {

    // ========== 基础 CRUD ==========
    suspend fun getById(id: Int) = dao.getById(id)

    suspend fun create(entity: RoomDialogueHistoryEntity): RoomDialogueHistoryEntity {
        val newId = dao.insert(entity).toInt()
        return dao.getById(newId) ?: entity.copy(roomHistoryId = newId)
    }

    // 同时增加 getDialoguesByRoomAndUser 封装
    suspend fun getDialoguesByRoomAndUser(
        roomId: String,
        userId: String,
        orderByAsc: Boolean = true,
        onlySuccess: Boolean = true,
        sceneId: String? = null,
        limit: Int = Int.MAX_VALUE
    ): List<RoomDialogueHistoryEntity> {
        val list = dao.getDialoguesByRoomAndUser(roomId, userId, onlySuccess, sceneId, limit)
        return if (orderByAsc) list.reversed() else list
    }

    /** 统计对话记录数（用于总结阈值判断，避免全量加载） */
    suspend fun countDialoguesByRoomAndUser(
        roomId: String,
        userId: String,
        onlySuccess: Boolean = true,
        sceneId: String? = null
    ): Int = dao.countDialoguesByRoomAndUser(roomId, userId, onlySuccess, sceneId)

    suspend fun batchCreate(entities: List<RoomDialogueHistoryEntity>): List<RoomDialogueHistoryEntity> {
        dao.insertAll(entities)
        return entities
    }

    suspend fun update(entity: RoomDialogueHistoryEntity) = dao.update(entity)

    suspend fun deleteById(id: Int) = dao.deleteById(id)

    /** 「重回」定位：被重回 AI 记录之前最近的一条用户类记录（真实用户消息/点名触发消息，user_dialogue 均非空） */
    suspend fun getNearestUserInputBefore(
        roomId: String,
        userId: String,
        beforeId: Int,
        sceneId: String? = null
    ): RoomDialogueHistoryEntity? = dao.getNearestUserInputBefore(roomId, userId, beforeId, sceneId)

    // ========== 查询 ==========

    /**
     * 获取最近的对话记录（升序排列，前端直接使用）
     */
    suspend fun getRecentDialogues(
        userId: String,
        roomId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        onlySuccess: Boolean = false,
        limit: Int = 50
    ): List<RoomDialogueHistoryEntity> {
        val list = dao.getRecentDialogues(userId, roomId, roleId, chatNo, onlySuccess, limit)
        return list.reversed() // 升序
    }

    suspend fun getRecentDialoguesCount(
        userId: String,
        roomId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        isRefined: Int? = null
    ): List<RoomDialogueHistoryDao.DialogueCountResult> =
        dao.getRecentDialoguesCount(userId, roomId, roleId, chatNo, isRefined)

    suspend fun updateHisUserDialogue(roomId: String): Int = dao.updateHisUserDialogue(roomId)

    suspend fun deleteByRoomAndUser(roomId: String, userId: String): Int =
        dao.deleteByRoomAndUser(roomId, userId)

    suspend fun deleteMaxByRoomAndUser(roomId: String, userId: String): Int =
        dao.deleteMaxByRoomAndUser(roomId, userId)

    suspend fun getByConditions(
        roomId: String? = null,
        userId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        isSuccess: String? = null,
        limit: Int = 100,
        offset: Int = 0
    ): List<RoomDialogueHistoryEntity> =
        dao.getByConditions(roomId, userId, roleId, chatNo, isSuccess, limit, offset)

    suspend fun countByConditions(
        roomId: String? = null,
        userId: String? = null,
        roleId: String? = null,
        chatNo: String? = null,
        isSuccess: String? = null
    ): Int = dao.countByConditions(roomId, userId, roleId, chatNo, isSuccess)

    suspend fun countByRoomUserScene(roomId: String, userId: String, sceneId: String): Int =
        dao.countByRoomUserScene(roomId, userId, sceneId)

    /** 获取指定场景下开场白记录的 room_history_id（userDialogue 为空的首条记录） */
    suspend fun getMinHistoryIdByRoomScene(roomId: String, sceneId: String, userId: String): Int? =
        dao.getMinHistoryIdByRoomScene(roomId, sceneId, userId)

    /** RAG语义检索：获取已存储向量的对话记录 */
    suspend fun getAllWithEmbeddingVector(
        roomId: String,
        userId: String,
        sceneId: String? = null,
        limit: Int = 200
    ): List<RoomDialogueHistoryEntity> =
        dao.getAllWithEmbeddingVector(roomId, userId, sceneId, limit)

    /**
     * 基于游标分页（升序返回）
     * @param visibleOnly 仅返回对用户可见的记录（过滤触发消息），默认 false 用于 AI 上下文
     */
    suspend fun getHistoryByPage(
        roomId: String,
        userId: String,
        onlySuccess: Boolean = false,
        sceneId: String? = null,
        beforeId: Int? = null,
        limit: Int = 10,
        visibleOnly: Boolean = false
    ): List<RoomDialogueHistoryEntity> {
        val list = dao.getHistoryByPage(roomId, userId, onlySuccess, sceneId, beforeId, limit, visibleOnly)
        return list.reversed()
    }

    suspend fun deleteByRoomUserAndScene(roomId: String, userId: String, sceneId: String): Int =
        dao.deleteByRoomUserAndScene(roomId, userId, sceneId)

    suspend fun deleteByChatNo(roomId: String, userId: String, chatNo: String): Int =
        dao.deleteByChatNo(roomId, userId, chatNo)

    suspend fun updateRoleHeadImgByRoleId(roleId: String, newHeadImg: String): Int =
        dao.updateRoleHeadImgByRoleId(roleId, newHeadImg)

    suspend fun clearUserDialogue(roomHistoryId: Int): Int = dao.clearUserDialogue(roomHistoryId)
    suspend fun clearSystemDialogue(roomHistoryId: Int): Int = dao.clearSystemDialogue(roomHistoryId)

    // ========== 业务方法（完善撤回逻辑，移除 TODO） ==========

    /**
     * 撤回用户消息：
     * - 找到该用户消息记录，获取其 chat_no
     * - 删除整个 chat_no 下的所有记录（用户消息及其所有AI回复）
     * - 若撤回记录的 room_history_id 小于最新总结记录对应的 room_history_id，
     *   且两者之间的记录数少于15条，则删除该最新总结记录。
     */
    suspend fun revokeUserMessage(
        roomHistoryId: Int,
        userId: String,
        roomId: String
    ): Boolean {
        val dialogue = dao.getById(roomHistoryId) ?: return false
        if (dialogue.userId != userId || dialogue.roomId != roomId) return false
        if (dialogue.userDialogue.isNullOrBlank()) return false

        // 获取最新总结记录（如果 summaryRepo 已注入），按当前场景过滤
        val latestSummary = summaryRepo?.getLatestByRoomAndUser(roomId, userId, dialogue.sceneId)

        // 判断是否需要删除总结记录
        var needDeleteSummary = false
        var summaryRoomHistoryId: Int? = null
        if (latestSummary != null && latestSummary.roomHistoryId.isNotBlank()) {
            val summaryId = latestSummary.roomHistoryId.toIntOrNull()
            if (summaryId != null && roomHistoryId <= summaryId) {
                // 统计两个 ID 之间的记录数（不含端点）
                val count = dao.countBetweenIds(roomId, userId, roomHistoryId, summaryId)
                if (count < 15) {
                    needDeleteSummary = true
                    summaryRoomHistoryId = summaryId
                }
            }
        }

        // 预取该 chatNo 下的所有 roomHistoryId（用于删除后级联清理 RAG/NPC 记忆）
        val historyIdsToClean = dao.getIdsByChatNo(roomId, userId, dialogue.chatNo)

        // 执行撤回：主删除与全部级联清理放同一事务，中途失败整体回滚
        // （避免 RAG/记忆/伏笔残留指向已删除记录，被撤回内容仍可被召回）
        val revokeAll: suspend () -> Unit = {
            dao.deleteByChatNo(roomId, userId, dialogue.chatNo)
            ragIndexRepo?.let { ragRepo ->
                for (hid in historyIdsToClean) ragRepo.deleteByHistoryId(hid)
            }
            roleMemoryRepo?.let { memRepo ->
                for (hid in historyIdsToClean) memRepo.deleteByHistoryId(hid)
            }
            foreshadowingRepo?.let { fsRepo ->
                for (hid in historyIdsToClean) fsRepo.deleteByHistoryId(hid)
            }
            // 删除关联总结记录（如果需要）
            if (needDeleteSummary && summaryRoomHistoryId != null) {
                summaryRepo?.deleteByRoomHistoryId(summaryRoomHistoryId.toString())
            }
        }
        if (db != null) db.withTransaction { revokeAll() } else revokeAll()

        return true
    }

    /**
     * 撤回AI消息：
     * - 仅删除该条 AI 回复记录
     * - 若撤回记录的 room_history_id 小于最新总结记录对应的 room_history_id，
     *   且两者之间的记录数少于15条，则删除该最新总结记录。
     */
    suspend fun revokeAiMessage(
        roomHistoryId: Int,
        userId: String,
        roomId: String
    ): Boolean {
        val dialogue = dao.getById(roomHistoryId) ?: return false
        if (dialogue.userId != userId || dialogue.roomId != roomId) return false
        if (dialogue.systemDialogue.isNullOrBlank()) return false

        // 获取最新总结记录，按当前场景过滤
        val latestSummary = summaryRepo?.getLatestByRoomAndUser(roomId, userId, dialogue.sceneId)

        var needDeleteSummary = false
        var summaryRoomHistoryId: Int? = null
        if (latestSummary != null && latestSummary.roomHistoryId.isNotBlank()) {
            val summaryId = latestSummary.roomHistoryId.toIntOrNull()
            if (summaryId != null && roomHistoryId <= summaryId) {
                val count = dao.countBetweenIds(roomId, userId, roomHistoryId, summaryId)
                if (count < 15) {
                    needDeleteSummary = true
                    summaryRoomHistoryId = summaryId
                }
            }
        }

        // 执行撤回：主删除与级联清理放同一事务，中途失败整体回滚
        val revokeAll: suspend () -> Unit = {
            dao.deleteById(roomHistoryId)
            ragIndexRepo?.deleteByHistoryId(roomHistoryId)
            roleMemoryRepo?.deleteByHistoryId(roomHistoryId)
            foreshadowingRepo?.deleteByHistoryId(roomHistoryId)
            if (needDeleteSummary && summaryRoomHistoryId != null) {
                summaryRepo?.deleteByRoomHistoryId(summaryRoomHistoryId.toString())
            }
        }
        if (db != null) db.withTransaction { revokeAll() } else revokeAll()

        return true
    }

    /**
     * 删除指定对话记录（整条），同时删除关联的总结记录。
     * 对应 Python: delete_by_history_id
     */
    suspend fun deleteByHistoryId(
        roomHistoryId: Int,
        userId: String,
        roomId: String
    ): Boolean {
        // 1. 检查记录是否存在且属于当前用户
        val dialogue = dao.getById(roomHistoryId) ?: return false
        if (dialogue.userId != userId || dialogue.roomId != roomId) return false

        // 2. 删除对话记录与关联总结（同一事务，避免孤儿总结）
        var deleted = false
        val deleteAll: suspend () -> Unit = {
            deleted = dao.deleteById(roomHistoryId) > 0
            if (deleted) {
                summaryRepo?.deleteByRoomHistoryId(roomHistoryId.toString())
            }
        }
        if (db != null) db.withTransaction { deleteAll() } else deleteAll()

        return deleted
    }
}
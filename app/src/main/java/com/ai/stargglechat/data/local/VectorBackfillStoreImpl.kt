package com.ai.stargglechat.data.local

import androidx.room.withTransaction
import com.ai.stargglechat.embedding.RagChunkBackfillRow
import com.ai.stargglechat.embedding.RoomDialogueBackfillRow
import com.ai.stargglechat.embedding.UserDialogueBackfillRow
import com.ai.stargglechat.embedding.VectorBackfillStore

/**
 * [VectorBackfillStore] 的 Room 实现：批查询 + 事务内批量定点更新。
 */
class VectorBackfillStoreImpl(private val db: AppDatabase) : VectorBackfillStore {

    private val ragDao = db.roomRagIndexDao()
    private val roomDialogueDao = db.roomDialogueHistoryDao()
    private val userDialogueDao = db.userDialogueHistoryDao()
    private val emotionDao = db.emotionVectorInfoDao()

    override suspend fun ragBatch(limit: Int, afterId: String): List<RagChunkBackfillRow> =
        ragDao.getVectorBackfillBatch(limit, afterId).map {
            RagChunkBackfillRow(it.chunkId, it.chunkType, it.chunkText)
        }

    override suspend fun updateRagVectors(updates: List<Pair<String, String?>>) {
        db.withTransaction {
            updates.forEach { (chunkId, vectorStr) -> ragDao.updateEmbeddingVector(chunkId, vectorStr) }
        }
    }

    override suspend fun roomDialogueBatch(limit: Int, afterId: Int): List<RoomDialogueBackfillRow> =
        roomDialogueDao.getVectorBackfillBatch(limit, afterId).map {
            RoomDialogueBackfillRow(it.roomHistoryId, it.userDialogue, it.systemDialogue, it.summaryContent)
        }

    override suspend fun updateRoomDialogueVectors(updates: List<Pair<Int, String?>>) {
        db.withTransaction {
            updates.forEach { (id, vectorStr) -> roomDialogueDao.updateEmbeddingVector(id, vectorStr) }
        }
    }

    override suspend fun userDialogueBatch(limit: Int, afterId: String): List<UserDialogueBackfillRow> =
        userDialogueDao.getVectorBackfillBatch(limit, afterId).map {
            UserDialogueBackfillRow(it.historyId, it.userDialogue, it.systemDialogue)
        }

    override suspend fun updateUserDialogueVectors(updates: List<Pair<String, String?>>) {
        db.withTransaction {
            updates.forEach { (id, vectorStr) -> userDialogueDao.updateEmbeddingVector(id, vectorStr) }
        }
    }

    override suspend fun deleteAllEmotionVectors() {
        emotionDao.deleteAll()
    }
}

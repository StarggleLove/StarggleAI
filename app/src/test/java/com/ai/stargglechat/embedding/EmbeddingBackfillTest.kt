package com.ai.stargglechat.embedding

import com.ai.stargglechat.data.local.dao.AppMetaDao
import com.ai.stargglechat.data.local.entity.AppMetaEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一次性向量重建的编排逻辑：
 * 标记命中跳过、各表嵌入输入规则（npc_memory 前缀 / take(256/300/150)）、
 * 失败行置空、情绪向量清空、标记最后写。
 */
class EmbeddingBackfillTest {

    /** 共享事件日志：验证标记在所有表更新完成后才写入。 */
    private val events = mutableListOf<String>()

    private class FakeStore(
        private val ragRows: List<RagChunkBackfillRow>,
        private val roomRows: List<RoomDialogueBackfillRow>,
        private val userRows: List<UserDialogueBackfillRow>,
        private val events: MutableList<String>
    ) : VectorBackfillStore {
        val ragUpdates = mutableListOf<Pair<String, String?>>()
        val roomUpdates = mutableListOf<Pair<Int, String?>>()
        val userUpdates = mutableListOf<Pair<String, String?>>()
        var emotionsDeleted = 0

        private fun <T> page(all: List<T>, limit: Int, offset: Int): List<T> =
            if (offset >= all.size) emptyList() else all.drop(offset).take(limit)

        override suspend fun ragBatch(limit: Int, offset: Int): List<RagChunkBackfillRow> =
            page(ragRows, limit, offset)

        override suspend fun updateRagVectors(updates: List<Pair<String, String?>>) {
            ragUpdates += updates
            events += updates.map { "rag:${it.first}" }
        }

        override suspend fun roomDialogueBatch(limit: Int, offset: Int): List<RoomDialogueBackfillRow> =
            page(roomRows, limit, offset)

        override suspend fun updateRoomDialogueVectors(updates: List<Pair<Int, String?>>) {
            roomUpdates += updates
            events += updates.map { "room:${it.first}" }
        }

        override suspend fun userDialogueBatch(limit: Int, offset: Int): List<UserDialogueBackfillRow> =
            page(userRows, limit, offset)

        override suspend fun updateUserDialogueVectors(updates: List<Pair<String, String?>>) {
            userUpdates += updates
            events += updates.map { "user:${it.first}" }
        }

        override suspend fun deleteAllEmotionVectors() {
            emotionsDeleted++
            events += "emotions"
        }
    }

    private class FakeEmbedder(
        private val failText: (String) -> Boolean = { false }
    ) : TextEmbedder {
        val inputs = mutableListOf<String>()

        override fun embedQuery(text: String): FloatArray = embedDocument(text)

        override fun embedDocument(text: String): FloatArray {
            inputs += text
            if (failText(text)) throw IllegalStateException("boom")
            return if (text.contains("全零")) {
                FloatArray(EmbeddingService.EMBEDDING_DIM)
            } else {
                FloatArray(EmbeddingService.EMBEDDING_DIM) { 0.1f }
            }
        }
    }

    private class FakeMeta(
        initial: String?,
        private val events: MutableList<String>
    ) : AppMetaDao {
        var value: String? = initial

        override suspend fun get(key: String): String? = value
        override suspend fun getAll(): List<AppMetaEntity> = emptyList()
        override suspend fun put(key: String, value: String) {
            events += "put-marker"
            this.value = value
        }
        override suspend fun delete(key: String): Int {
            events += "delete-marker"
            return 1
        }
    }

    @Test
    fun `marker matching skips rebuild entirely`() = runTest {
        val store = FakeStore(
            ragRows = listOf(RagChunkBackfillRow("c1", "npc_memory", "x")),
            roomRows = emptyList(), userRows = emptyList(), events = events
        )
        val embedder = FakeEmbedder()

        val ran = EmbeddingBackfill(store, embedder, FakeMeta(EmbeddingModelMarker.META_VALUE, events)).runIfNeeded()

        assertFalse(ran)
        assertEquals(0, embedder.inputs.size)
        assertEquals(0, store.ragUpdates.size)
        assertEquals(0, store.emotionsDeleted)
    }

    @Test
    fun `rag rows reembed with npc prefix and 256 truncation`() = runTest {
        val longText = "刻".repeat(300)
        val store = FakeStore(
            ragRows = listOf(
                RagChunkBackfillRow("c1", "npc_memory", "记忆内容"),
                RagChunkBackfillRow("c2", "key_moment", longText)
            ),
            roomRows = emptyList(), userRows = emptyList(), events = events
        )
        val embedder = FakeEmbedder()

        assertTrue(EmbeddingBackfill(store, embedder, FakeMeta(null, events)).runIfNeeded())

        assertEquals("npc_memory: 记忆内容", embedder.inputs[0])
        assertEquals(longText.take(256), embedder.inputs[1])
        val expectedVectorStr = VectorCodec.encode(FloatArray(EmbeddingService.EMBEDDING_DIM) { 0.1f })
        assertTrue(store.ragUpdates.none { it.second == null })
        store.ragUpdates.forEach { assertEquals(expectedVectorStr, it.second) }
    }

    @Test
    fun `room dialogue reembed mirrors summary-first composition and 300 truncation`() = runTest {
        val longSummary = "摘".repeat(400)
        val store = FakeStore(
            ragRows = emptyList(),
            roomRows = listOf(
                RoomDialogueBackfillRow(1, "你好", "回答", null),
                RoomDialogueBackfillRow(2, "问", "原始回答", longSummary)
            ),
            userRows = emptyList(), events = events
        )
        val embedder = FakeEmbedder()

        assertTrue(EmbeddingBackfill(store, embedder, FakeMeta(null, events)).runIfNeeded())

        assertEquals("用户：你好。角色：回答", embedder.inputs[0])
        // summaryContent 优先于 systemDialogue，整体截 300
        assertEquals(300, embedder.inputs[1].length)
        assertTrue(embedder.inputs[1].startsWith("用户：问。角色：摘"))
        assertTrue(store.roomUpdates.all { it.second != null })
    }

    @Test
    fun `user dialogue reembed truncates to 150 as digest is unrecoverable`() = runTest {
        val store = FakeStore(
            ragRows = emptyList(), roomRows = emptyList(),
            userRows = listOf(UserDialogueBackfillRow("h1", "问", "答".repeat(200))),
            events = events
        )
        val embedder = FakeEmbedder()

        assertTrue(EmbeddingBackfill(store, embedder, FakeMeta(null, events)).runIfNeeded())

        assertEquals(150, embedder.inputs[0].length)
        assertTrue(embedder.inputs[0].startsWith("用户：问。角色：答"))
    }

    @Test
    fun `failed rows are nulled out and marker is still written`() = runTest {
        val store = FakeStore(
            ragRows = listOf(RagChunkBackfillRow("c1", "key_moment", "内容")),
            roomRows = listOf(RoomDialogueBackfillRow(1, "问", "答", null)),
            userRows = emptyList(), events = events
        )
        val meta = FakeMeta(null, events)
        val embedder = FakeEmbedder(failText = { true })

        assertTrue(EmbeddingBackfill(store, embedder, meta).runIfNeeded())

        assertNull(store.ragUpdates.single().second)
        assertNull(store.roomUpdates.single().second)
        assertEquals(EmbeddingModelMarker.META_VALUE, meta.value)
    }

    @Test
    fun `all-zero vector output is treated as failure`() = runTest {
        val store = FakeStore(
            ragRows = listOf(RagChunkBackfillRow("c1", "key_moment", "全零向量")),
            roomRows = emptyList(), userRows = emptyList(), events = events
        )
        val embedder = FakeEmbedder()

        assertTrue(EmbeddingBackfill(store, embedder, FakeMeta(null, events)).runIfNeeded())

        assertNull(store.ragUpdates.single().second)
    }

    @Test
    fun `marker written only after all tables processed`() = runTest {
        val store = FakeStore(
            ragRows = listOf(RagChunkBackfillRow("c1", "key_moment", "x")),
            roomRows = listOf(RoomDialogueBackfillRow(1, "a", "b", null)),
            userRows = listOf(UserDialogueBackfillRow("h1", "a", "b")),
            events = events
        )
        val meta = FakeMeta(null, events)

        assertTrue(EmbeddingBackfill(store, FakeEmbedder(), meta).runIfNeeded())

        assertEquals(EmbeddingModelMarker.META_VALUE, meta.value)
        assertEquals("put-marker", events.last())
        assertTrue(events.indexOf("rag:c1") < events.indexOf("put-marker"))
        assertTrue(events.indexOf("room:1") < events.indexOf("put-marker"))
        assertTrue(events.indexOf("user:h1") < events.indexOf("put-marker"))
        assertEquals(1, store.emotionsDeleted)
    }
}

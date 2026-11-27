package com.ai.stargglechat.embedding

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * EmbeddingGemma-2 任务前缀与维度契约：
 * 前缀措辞与官方文档逐字一致（与旧一代 300M 的 "query: / document: " 措辞不同，
 * 且向量重建的标记值也依赖维度），改动任一项都意味着向量空间变更。
 */
class EmbeddingPromptTest {

    @Test
    fun `prompt prefixes match official embeddinggemma-2 wording`() {
        assertEquals("task: search query | text: ", EmbeddingService.PROMPT_QUERY)
        assertEquals("task: search result | text: ", EmbeddingService.PROMPT_DOCUMENT)
        assertEquals("task: classification | text: ", EmbeddingService.PROMPT_CLASSIFY)
        assertEquals("task: clustering | text: ", EmbeddingService.PROMPT_CLUSTER)
    }

    @Test
    fun `embedding dimension stays 768 to match stored vectors`() {
        assertEquals(768, EmbeddingService.EMBEDDING_DIM)
    }

    @Test
    fun `model marker value reflects current model and dimension`() {
        assertEquals("embeddinggemma-2-text-270m:768", EmbeddingModelMarker.META_VALUE)
    }
}

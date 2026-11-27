package com.ai.stargglechat.data.repository

import com.ai.stargglechat.data.local.dao.AiPurposeModelDao
import com.ai.stargglechat.data.local.entity.AiPurposeModelEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AiPurposeModelRepositoryTest {

    private val dao = mockk<AiPurposeModelDao>()
    private val repository = AiPurposeModelRepository(dao)

    @Test
    fun `bind upserts composite key binding`() = runTest {
        coEvery { dao.upsert(any()) } returns Unit
        val captured = slot<AiPurposeModelEntity>()

        repository.bind("u1", "async5", "m1")

        coVerify { dao.upsert(capture(captured)) }
        assertEquals("u1", captured.captured.userId)
        assertEquals("async5", captured.captured.purpose)
        assertEquals("m1", captured.captured.aiModelId)
    }

    @Test
    fun `getBinding delegates to dao`() = runTest {
        coEvery { dao.getByPurpose("u1", "async5") } returns
            AiPurposeModelEntity("u1", "async5", "m1")

        assertEquals("m1", repository.getBinding("u1", "async5")?.aiModelId)
    }
}

package com.ai.stargglechat.network.llm

import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.data.local.entity.AiModelInfoEntity
import com.ai.stargglechat.data.local.entity.AiPurposeModelEntity
import com.ai.stargglechat.data.local.entity.CompanyInfoEntity
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.AiPurposeModelRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.network.service.CallModelStreamService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LlmConfigResolverTest {

    private val aiModelRepo = mockk<AiModelInfoRepository>()
    private val companyRepo = mockk<CompanyInfoRepository>()
    private val purposeRepo = mockk<AiPurposeModelRepository>()
    private val resolver = LlmConfigResolver(aiModelRepo, companyRepo)
    private val routingResolver = LlmConfigResolver(
        aiModelRepo, companyRepo, purposeModelRepo = purposeRepo
    )

    private fun model(
        id: String = "m1",
        comId: String = "c1",
        name: String = "deepseek-chat",
        type: String = "0",
        think: String = "0",
        stream: String = "1",
        userId: String = "u1"
    ) = AiModelInfoEntity(
        aiModelId = id,
        comId = comId,
        userId = userId,
        comName = "DeepSeek",
        aiModelName = name,
        aiModelType = type,
        isUsing = "1",
        isThink = think,
        isStream = stream
    )

    private fun company(id: String = "c1", url: String = "https://api.deepseek.com/v1", key: String = "sk-1") =
        CompanyInfoEntity(
            comId = id,
            userId = "u1",
            comName = "DeepSeek",
            comUrl = url,
            apiKey = key
        )

    @Test
    fun `resolve text builds endpoint from active model and company`() = runTest {
        coEvery { aiModelRepo.getActiveModel("u1") } returns model(think = "1", stream = "0")
        coEvery { companyRepo.getById("c1") } returns company()

        val endpoint = resolver.resolveText("u1")

        assertEquals("m1", endpoint.modelId)
        assertEquals("deepseek-chat", endpoint.modelName)
        assertEquals("https://api.deepseek.com/v1", endpoint.baseUrl)
        assertEquals("sk-1", endpoint.apiKey)
        assertTrue(endpoint.isThink)
        assertEquals(false, endpoint.isStream)
        assertEquals(CallModelStreamService.Provider.DEEPSEEK, endpoint.provider)
    }

    @Test
    fun `user think toggle overrides model default`() = runTest {
        val userRepo = mockk<UserInfoRepository>()
        val resolverWithUser = LlmConfigResolver(aiModelRepo, companyRepo, userRepo)
        coEvery { aiModelRepo.getActiveModel("u1") } returns model(think = "0")
        coEvery { companyRepo.getById("c1") } returns company()

        coEvery { userRepo.getByUserId("u1") } returns mockk<UserInfoEntity> {
            every { isThink } returns 1
        }
        assertTrue(resolverWithUser.resolveText("u1").isThink)

        coEvery { userRepo.getByUserId("u1") } returns mockk<UserInfoEntity> {
            every { isThink } returns 0
        }
        assertEquals(false, resolverWithUser.resolveText("u1").isThink)
    }

    @Test
    fun `missing active model throws clear error`() = runTest {
        coEvery { aiModelRepo.getActiveModel("u1") } returns null
        try {
            resolver.resolveText("u1")
            fail("expected NoActiveModelException")
        } catch (e: NoActiveModelException) {
            assertTrue(e.message!!.contains("未配置文本模型"))
        }
    }

    @Test
    fun `missing company throws clear error`() = runTest {
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns null
        try {
            resolver.resolveText("u1")
            fail("expected NoActiveModelException")
        } catch (e: NoActiveModelException) {
            assertTrue(e.message!!.contains("运营商"))
        }
    }

    @Test
    fun `blank company url throws clear error`() = runTest {
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns company(url = "  ")
        try {
            resolver.resolveText("u1")
            fail("expected NoActiveModelException")
        } catch (e: NoActiveModelException) {
            assertTrue(e.message!!.contains("请求地址"))
        }
    }

    @Test
    fun `voice uses active type 2 model`() = runTest {
        coEvery { aiModelRepo.getActiveTtsModel("u1") } returns model(id = "v1", name = "mimo-v2-tts", type = "2")
        coEvery { companyRepo.getById("c1") } returns company(key = "tts-key")

        val endpoint = resolver.resolveVoice("u1")

        assertEquals("mimo-v2-tts", endpoint!!.modelName)
        assertEquals("tts-key", endpoint.apiKey)
    }

    @Test
    fun `voice returns null when none configured`() = runTest {
        coEvery { aiModelRepo.getActiveTtsModel("u1") } returns null
        assertNull(resolver.resolveVoice("u1"))
    }

    @Test
    fun `edge voice needs no company row`() = runTest {
        coEvery { aiModelRepo.getActiveTtsModel("u1") } returns model(
            id = "v1", comId = LlmConfigResolver.EDGE_TTS_ID, name = "edge-voice", type = "2"
        )
        val endpoint = resolver.resolveVoice("u1")
        assertEquals("edge-voice", endpoint!!.modelName)
        assertEquals("", endpoint.apiKey)
    }

    // ==================== 分路模型路由 ====================

    @Test
    fun `purpose binding selects bound model over active model`() = runTest {
        val purpose = ServerConfig.AsyncPurpose.DIRECTOR_OUTLINE
        coEvery { purposeRepo.getBinding("u1", purpose) } returns
            AiPurposeModelEntity(userId = "u1", purpose = purpose, aiModelId = "m-bound")
        coEvery { aiModelRepo.getById("m-bound") } returns
            model(id = "m-bound", comId = "c2", name = "director-pro")
        coEvery { companyRepo.getById("c2") } returns
            company(id = "c2", url = "https://api.pro.com/v1", key = "sk-2")

        val endpoint = routingResolver.resolveText("u1", purpose)

        assertEquals("m-bound", endpoint.modelId)
        assertEquals("director-pro", endpoint.modelName)
        assertEquals("https://api.pro.com/v1", endpoint.baseUrl)
        assertEquals("sk-2", endpoint.apiKey)
    }

    @Test
    fun `missing binding falls back to active model`() = runTest {
        coEvery { purposeRepo.getBinding("u1", "async5") } returns null
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns company()

        assertEquals("m1", routingResolver.resolveText("u1", "async5").modelId)
    }

    @Test
    fun `deleted bound model falls back to active model`() = runTest {
        coEvery { purposeRepo.getBinding("u1", "async5") } returns
            AiPurposeModelEntity("u1", "async5", "deleted")
        coEvery { aiModelRepo.getById("deleted") } returns null
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns company()

        assertEquals("m1", routingResolver.resolveText("u1", "async5").modelId)
    }

    @Test
    fun `non-text bound model falls back to active text model`() = runTest {
        coEvery { purposeRepo.getBinding("u1", "async5") } returns
            AiPurposeModelEntity("u1", "async5", "v1")
        coEvery { aiModelRepo.getById("v1") } returns model(id = "v1", type = "2")
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns company()

        assertEquals("m1", routingResolver.resolveText("u1", "async5").modelId)
    }

    @Test
    fun `binding owned by another user falls back to active model`() = runTest {
        coEvery { purposeRepo.getBinding("u1", "async5") } returns
            AiPurposeModelEntity("u1", "async5", "m-other")
        coEvery { aiModelRepo.getById("m-other") } returns model(id = "m-other", userId = "u2")
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns company()

        assertEquals("m1", routingResolver.resolveText("u1", "async5").modelId)
    }

    @Test
    fun `null purpose keeps legacy active model path`() = runTest {
        coEvery { aiModelRepo.getActiveModel("u1") } returns model()
        coEvery { companyRepo.getById("c1") } returns company()

        assertEquals("m1", routingResolver.resolveText("u1").modelId)
    }
}

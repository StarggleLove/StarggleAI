package com.ai.stargglechat.network.llm

import com.ai.stargglechat.config.ServerConfig
import com.ai.stargglechat.config.SwitchConfig
import com.ai.stargglechat.data.repository.AiModelInfoRepository
import com.ai.stargglechat.data.repository.AiPurposeModelRepository
import com.ai.stargglechat.data.repository.CompanyInfoRepository
import com.ai.stargglechat.data.repository.UserInfoRepository
import com.ai.stargglechat.data.local.entity.UserInfoEntity
import com.ai.stargglechat.network.service.CallModelStreamService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * LlmConfigResolver 的 online 开关分支：
 * - 开：直返 StarggleGateway.endpoint，不查本地模型/运营商表；
 *   思考偏好仍取 user_info.is_think。
 * - 关：单机既有契约不变（无模型抛 NoActiveModelException）。
 */
class LlmConfigResolverOnlineModeTest {

    private val aiModelRepo = mockk<AiModelInfoRepository>()
    private val companyRepo = mockk<CompanyInfoRepository>()
    private val userRepo = mockk<UserInfoRepository>()
    private val purposeRepo = mockk<AiPurposeModelRepository>()

    @Before
    fun setUp() {
        SwitchConfig.resetForTest()
    }

    @After
    fun tearDown() {
        SwitchConfig.resetForTest()
    }

    private fun onlineResolver() = LlmConfigResolver(
        aiModelRepo, companyRepo, userRepo, purposeRepo,
        onlineMode = { true }
    )

    @Test
    fun `online mode routes to gateway without consulting local model tables`() = runTest {
        coEvery { userRepo.getByUserId(any()) } returns null
        val endpoint = onlineResolver().resolveText("u1", ServerConfig.AsyncPurpose.GENERIC_CHAT)

        assertEquals(ServerConfig.DEFAULT_LLM_URL, endpoint.baseUrl)
        assertEquals("", endpoint.modelName)
        assertEquals("", endpoint.apiKey)
        assertEquals(CallModelStreamService.Provider.OPENAI_COMPAT, endpoint.provider)
        assertEquals("u1", endpoint.userId)

        coVerify(exactly = 0) { aiModelRepo.getActiveModel(any()) }
        coVerify(exactly = 0) { aiModelRepo.getById(any()) }
        coVerify(exactly = 0) { companyRepo.getById(any()) }
        coVerify(exactly = 0) { purposeRepo.getBinding(any(), any()) }
    }

    @Test
    fun `online mode reads thinking preference from user info`() = runTest {
        coEvery { userRepo.getByUserId("u1") } returns mockk<UserInfoEntity> {
            every { isThink } returns 1
        }
        coEvery { userRepo.getByUserId("u2") } returns null

        assertTrue(onlineResolver().resolveText("u1").isThink)
        assertFalse(onlineResolver().resolveText("u2").isThink)
    }

    @Test
    fun `global switch default wiring also routes to gateway`() = runTest {
        SwitchConfig.setOnlineMode(true)
        coEvery { userRepo.getByUserId(any()) } returns null
        val resolver = LlmConfigResolver(aiModelRepo, companyRepo, userRepo)

        val endpoint = resolver.resolveText("u1")

        assertEquals(ServerConfig.DEFAULT_LLM_URL, endpoint.baseUrl)
    }

    @Test
    fun `injected offline flag keeps standalone contract unchanged`() = runTest {
        val resolver = LlmConfigResolver(
            aiModelRepo, companyRepo, userRepo, purposeRepo,
            onlineMode = { false }
        )
        coEvery { aiModelRepo.getActiveModel("u1") } returns null

        try {
            resolver.resolveText("u1")
            fail("expected NoActiveModelException")
        } catch (e: NoActiveModelException) {
            assertTrue(e.message!!.contains("未配置文本模型"))
        }
    }
}

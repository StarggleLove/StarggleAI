package com.ai.stargglechat.ui.company

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanyPresetsTest {

    @Test
    fun `presets have unique names and usable http urls`() {
        val presets = CompanyPresets.all

        assertTrue("preset list should not be empty", presets.isNotEmpty())
        assertEquals(
            "preset names must be unique",
            presets.size,
            presets.map { it.name }.toSet().size
        )
        assertEquals(
            "preset urls must be unique",
            presets.size,
            presets.map { it.url }.toSet().size
        )
        presets.forEach {
            assertTrue("blank preset name", it.name.isNotBlank())
            assertTrue("preset url must be http(s): ${it.name}", it.url.startsWith("http"))
        }
    }

    @Test
    fun `deepseek preset matches the active provider url`() {
        val deepSeek = CompanyPresets.all.first { it.name == "DeepSeek" }
        assertEquals("https://api.deepseek.com", deepSeek.url)
    }

    @Test
    fun `filter matches name or url and blank returns all`() {
        assertEquals(CompanyPresets.all, CompanyPresets.filter(""))
        assertEquals(CompanyPresets.all, CompanyPresets.filter("   "))

        assertTrue(CompanyPresets.filter("deep").any { it.name == "DeepSeek" })
        assertTrue(CompanyPresets.filter("openai.com").any { it.name == "OpenAI" })
        assertTrue(CompanyPresets.filter("zzz-no-match").isEmpty())
    }
}

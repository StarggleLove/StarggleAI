package com.ai.stargglechat.config

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/**
 * AppLocale 语言归一纯函数（只测 [AppLocale.resolveTagFromLocale]，不触碰 LocaleList 等框架类）：
 * - 项目只有中英两套资源：任何 zh* 变体归一为中文，其余一切语种（含 null/ROOT）归一为英文。
 * - 该规则是有意的产品决策：未支持语种回落英文（values/ 为中文兜底，故运行时资源不缺）。
 */
class AppLocaleTest {

    @Test
    fun `simplified chinese resolves to zh`() {
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocale.resolveTagFromLocale(Locale.SIMPLIFIED_CHINESE))
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocale.resolveTagFromLocale(Locale("zh", "CN")))
    }

    @Test
    fun `traditional chinese variants resolve to zh`() {
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocale.resolveTagFromLocale(Locale("zh", "TW")))
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocale.resolveTagFromLocale(Locale("zh", "HK")))
        assertEquals(AppLocaleConfig.LANG_ZH, AppLocale.resolveTagFromLocale(Locale("zh")))
    }

    @Test
    fun `english locales resolve to en`() {
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.US))
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.UK))
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.ENGLISH))
    }

    @Test
    fun `unsupported languages resolve to en`() {
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.FRANCE))
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.JAPAN))
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.GERMANY))
    }

    @Test
    fun `null and root locales resolve to en`() {
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(null))
        assertEquals(AppLocaleConfig.LANG_EN, AppLocale.resolveTagFromLocale(Locale.ROOT))
    }
}

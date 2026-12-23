/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiConfigTest {

    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("gemini_config_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun modelCapabilities_coverHeliumGemini3Gemini25AndUnknown() {
        val helium = GeminiModelCapabilities.forModel("gemini-helium")
        assertEquals(ThinkingSupportMode.THINKING_LEVEL, helium.thinkingMode)
        assertTrue(helium.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(helium.supportsThinkingLevel(GeminiThinkingLevel.HIGH))
        assertEquals(GeminiThinkingLevel.MINIMAL, helium.defaultFreshThinkingLevel)
        assertTrue(helium.supportsTemperature)

        val gemini3Flash = GeminiModelCapabilities.forModel("gemini-3-flash-preview")
        assertEquals(ThinkingSupportMode.THINKING_LEVEL, gemini3Flash.thinkingMode)
        assertTrue(gemini3Flash.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))

        val gemini31Pro = GeminiModelCapabilities.forModel("gemini-3.1-pro-preview")
        assertEquals(ThinkingSupportMode.THINKING_LEVEL, gemini31Pro.thinkingMode)
        assertFalse(gemini31Pro.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(gemini31Pro.supportsThinkingLevel(GeminiThinkingLevel.LOW))
        assertTrue(gemini31Pro.supportsThinkingLevel(GeminiThinkingLevel.HIGH))

        val gemini25 = GeminiModelCapabilities.forModel("gemini-2.5-flash")
        assertEquals(ThinkingSupportMode.THINKING_BUDGET_ONLY, gemini25.thinkingMode)
        assertFalse(gemini25.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertFalse(gemini25.supportsThinkingLevel(GeminiThinkingLevel.LOW))
        assertTrue(gemini25.supportsThinkingLevel(GeminiThinkingLevel.DEFAULT))

        val unknown = GeminiModelCapabilities.forModel("custom-unknown-model-v1")
        assertEquals(ThinkingSupportMode.NONE, unknown.thinkingMode)
        assertFalse(unknown.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(unknown.supportsThinkingLevel(GeminiThinkingLevel.DEFAULT))

        val gemini4 = GeminiModelCapabilities.forModel("gemini-4-pro")
        assertEquals(ThinkingSupportMode.THINKING_LEVEL, gemini4.thinkingMode)
        assertFalse(gemini4.supportsTemperature)
    }

    @Test
    fun freshInstallUsesMinimalForHelium_upgradePreservesLegacyDefault() {
        // Fresh install: no stored thinking level, preserve flag false -> MINIMAL for gemini-helium
        val freshResolved = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium")
        assertEquals(GeminiThinkingLevel.MINIMAL, freshResolved.effectiveThinkingLevel)
        assertEquals(Defaults.PREF_CLOUD_AI_MAX_TOKENS, freshResolved.maxOutputTokens)
        assertEquals(0.1f, freshResolved.temperature)

        // Upgrade from older install: preserve legacy flag set -> DEFAULT (no thinkingConfig)
        prefs.edit().putBoolean(Settings.PREF_GEMINI_PRESERVE_LEGACY_THINKING, true).commit()
        val upgradedResolved = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium")
        assertEquals(GeminiThinkingLevel.DEFAULT, upgradedResolved.requestedThinkingLevel)
        assertNull(upgradedResolved.effectiveThinkingLevel)

        // Explicit user change overrides legacy preservation
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.LOW)
        val afterUserChoice = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium")
        assertEquals(GeminiThinkingLevel.LOW, afterUserChoice.effectiveThinkingLevel)
    }

    @Test
    fun inheritVsDefaultDistinctionWorksCorrectly() {
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.MINIMAL)
        prefs.edit().putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, 1024).commit()
        GeminiSettingsStore.setGlobalTemperaturePref(prefs, "0.1")

        // Key 1: Inherit -> gets global MINIMAL, 1024, 0.1
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 1, GeminiCustomKeyOverrides(thinkingLevel = CustomThinkingLevelSetting.INHERIT)
        )
        val key1 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 1)
        assertEquals(GeminiThinkingLevel.MINIMAL, key1.effectiveThinkingLevel)
        assertEquals(1024, key1.maxOutputTokens)
        assertEquals(0.1f, key1.temperature)

        // Key 2: Explicit DEFAULT -> omits thinkingConfig even though global is MINIMAL
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 2, GeminiCustomKeyOverrides(thinkingLevel = CustomThinkingLevelSetting.DEFAULT)
        )
        val key2 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 2)
        assertEquals(GeminiThinkingLevel.DEFAULT, key2.requestedThinkingLevel)
        assertNull(key2.effectiveThinkingLevel)
    }

    @Test
    fun perKeyOverridesHavePriorityAndStayIndependent() {
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.MINIMAL)
        prefs.edit().putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, 1024).commit()
        GeminiSettingsStore.setGlobalTemperaturePref(prefs, "0.1")

        // Key 1 (e.g., Fix): inherit model, Minimal, 512 tokens, 0.1 temp
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs,
            1,
            GeminiCustomKeyOverrides(
                model = null,
                thinkingLevel = CustomThinkingLevelSetting.MINIMAL,
                maxOutputTokens = 512,
                temperaturePref = "0.1"
            )
        )

        // Key 2 (e.g., Question): different model, Low thinking, 1024 tokens, API default temp
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs,
            2,
            GeminiCustomKeyOverrides(
                model = "gemini-3.1-pro-preview",
                thinkingLevel = CustomThinkingLevelSetting.LOW,
                maxOutputTokens = 2048,
                temperaturePref = GeminiSettingsStore.TEMP_API_DEFAULT
            )
        )

        val resolved1 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 1)
        assertEquals("gemini-helium", resolved1.model)
        assertEquals(GeminiThinkingLevel.MINIMAL, resolved1.effectiveThinkingLevel)
        assertEquals(512, resolved1.maxOutputTokens)
        assertEquals(0.1f, resolved1.temperature)

        val resolved2 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 2)
        assertEquals("gemini-3.1-pro-preview", resolved2.model)
        assertEquals(GeminiThinkingLevel.LOW, resolved2.effectiveThinkingLevel)
        assertEquals(2048, resolved2.maxOutputTokens)
        assertNull(resolved2.temperature)

        // Clearing key 1 must not affect key 2
        GeminiSettingsStore.clearCustomKeyOverrides(prefs, 1)
        assertFalse(GeminiSettingsStore.getCustomKeyOverrides(prefs, 1).hasAnyOverride())
        assertTrue(GeminiSettingsStore.getCustomKeyOverrides(prefs, 2).hasAnyOverride())
        assertEquals("gemini-3.1-pro-preview", GeminiSettingsStore.getCustomKeyOverrides(prefs, 2).model)
    }

    @Test
    fun incompatibleModelSafelyOmitsThinkingLevel() {
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.MINIMAL)

        // gemini-2.5-flash uses thinkingBudget only -> effectiveThinkingLevel must be null
        val resolved25 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-2.5-flash")
        assertNull(resolved25.effectiveThinkingLevel)

        // gemini-3.1-pro-preview does not support MINIMAL -> safely omitted
        val resolvedPro = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-3.1-pro-preview")
        assertNull(resolvedPro.effectiveThinkingLevel)

        // Unknown model -> safely omitted
        val resolvedUnknown = GeminiSettingsStore.resolveRequestConfig(prefs, "my-legacy-model")
        assertNull(resolvedUnknown.effectiveThinkingLevel)
    }

    @Test
    fun extractCustomKeyIndexMapsToolbarKeys() {
        assertEquals(1, GeminiSettingsStore.extractCustomKeyIndex(ToolbarKey.CUSTOM_AI_1))
        assertEquals(10, GeminiSettingsStore.extractCustomKeyIndex(ToolbarKey.CUSTOM_AI_10))
        assertNull(GeminiSettingsStore.extractCustomKeyIndex(ToolbarKey.PROOFREAD))
        assertNull(GeminiSettingsStore.extractCustomKeyIndex(null))
    }

    @Test
    fun legacyBackupWithoutNewKeysLoadsCleanlyWithSafeDefaults() {
        // Simulates old backup preferences containing only pre-existing keys
        prefs.edit()
            .putString("ai_provider", "GEMINI")
            .putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, 2048)
            .commit()

        val resolved = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-2.5-flash", customKeyIndex = 3)
        assertEquals("gemini-2.5-flash", resolved.model)
        assertNull(resolved.effectiveThinkingLevel)
        assertEquals(2048, resolved.maxOutputTokens)
        assertEquals(0.1f, resolved.temperature)
        assertFalse(resolved.autoRetryEnabled)
        assertFalse(resolved.diagnosticsEnabled)
    }
}

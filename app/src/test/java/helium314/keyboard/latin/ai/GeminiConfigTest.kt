/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.AppUpgrade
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
    fun modelCapabilities_matchOfficialGeminiMatrix() {
        // gemini-helium & gemini-4-helium: MINIMAL..XHIGH, sampling deprecated
        for (model in listOf("gemini-helium", "gemini-4-helium", "models/gemini-helium")) {
            val caps = GeminiModelCapabilities.forModel(model)
            assertEquals(ThinkingSupportMode.THINKING_LEVEL, caps.thinkingMode)
            assertTrue(caps.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
            assertTrue(caps.supportsThinkingLevel(GeminiThinkingLevel.HIGH))
            assertTrue(caps.supportsThinkingLevel(GeminiThinkingLevel.XHIGH))
            assertEquals(GeminiThinkingLevel.MINIMAL, caps.defaultFreshThinkingLevel)
            assertFalse("$model must not send deprecated sampling params", caps.supportsTemperature)
            assertFalse(caps.supportsTopK)
            assertFalse(caps.supportsTopP)
        }

        // gemini-4-neon / gemini-4-hydrogen: LOW..XHIGH, no MINIMAL, no sampling
        val neon = GeminiModelCapabilities.forModel("gemini-4-neon")
        assertFalse(neon.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(neon.supportsThinkingLevel(GeminiThinkingLevel.LOW))
        assertTrue(neon.supportsThinkingLevel(GeminiThinkingLevel.XHIGH))
        assertFalse(neon.supportsTemperature)

        // gemini-4-carbon: LOW..HIGH, no MINIMAL, no XHIGH, no sampling
        val carbon = GeminiModelCapabilities.forModel("gemini-4-carbon")
        assertFalse(carbon.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(carbon.supportsThinkingLevel(GeminiThinkingLevel.HIGH))
        assertFalse(carbon.supportsThinkingLevel(GeminiThinkingLevel.XHIGH))
        assertFalse(carbon.supportsTemperature)

        // gemini-3.6-flash: supports MINIMAL..HIGH, no XHIGH, no sampling
        val flash36 = GeminiModelCapabilities.forModel("gemini-3.6-flash")
        assertEquals(ThinkingSupportMode.THINKING_LEVEL, flash36.thinkingMode)
        assertTrue(flash36.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(flash36.supportsThinkingLevel(GeminiThinkingLevel.HIGH))
        assertFalse(flash36.supportsThinkingLevel(GeminiThinkingLevel.XHIGH))
        assertFalse(flash36.supportsTemperature)

        // gemini-3.8-flash: LOW..HIGH (no MINIMAL, no XHIGH), no sampling
        val flash38 = GeminiModelCapabilities.forModel("gemini-3.8-flash")
        assertFalse(flash38.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(flash38.supportsThinkingLevel(GeminiThinkingLevel.LOW))
        assertTrue(flash38.supportsThinkingLevel(GeminiThinkingLevel.HIGH))
        assertFalse(flash38.supportsThinkingLevel(GeminiThinkingLevel.XHIGH))
        assertFalse(flash38.supportsTemperature)

        // gemini-3.5-flash-lite: MINIMAL..HIGH, sampling deprecated
        val lite35 = GeminiModelCapabilities.forModel("gemini-3.5-flash-lite")
        assertTrue(lite35.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertFalse(lite35.supportsTemperature)

        // gemini-3.1-flash-lite: MINIMAL..HIGH, sampling supported
        val lite31 = GeminiModelCapabilities.forModel("gemini-3.1-flash-lite")
        assertTrue(lite31.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(lite31.supportsTemperature)

        // gemini-3.1-pro-preview: LOW..HIGH, no MINIMAL, sampling supported
        val pro31 = GeminiModelCapabilities.forModel("gemini-3.1-pro-preview")
        assertFalse(pro31.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(pro31.supportsThinkingLevel(GeminiThinkingLevel.LOW))
        assertTrue(pro31.supportsTemperature)

        // gemini-2.5-flash: thinkingBudget only, sampling supported
        val gemini25 = GeminiModelCapabilities.forModel("gemini-2.5-flash")
        assertEquals(ThinkingSupportMode.THINKING_BUDGET_ONLY, gemini25.thinkingMode)
        assertFalse(gemini25.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
        assertTrue(gemini25.supportsThinkingLevel(GeminiThinkingLevel.DEFAULT))
        assertTrue(gemini25.supportsTemperature)

        // Moving alias & unknown models (even with gemini-4 prefix!): safe conservative defaults
        for (safeModel in listOf("gemini-flash-latest", "gemini-4-unreleased-xyz", "custom-unknown-v1")) {
            val caps = GeminiModelCapabilities.forModel(safeModel)
            assertEquals("Expected NONE for $safeModel", ThinkingSupportMode.NONE, caps.thinkingMode)
            assertFalse(caps.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL))
            assertFalse(caps.supportsTemperature)
        }
    }

    @Test
    fun freshInstallUsesMinimalForHelium_appUpgradePreservesLegacyEvenWithSameVersionCode() {
        // Fresh install (existingVersionCode == 0)
        AppUpgrade.applyGeminiMigrationIfNeeded(prefs, existingVersionCode = 0)
        val freshResolved = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium")
        assertEquals(GeminiThinkingLevel.MINIMAL, freshResolved.effectiveThinkingLevel)
        assertEquals(Defaults.PREF_CLOUD_AI_MAX_TOKENS, freshResolved.maxOutputTokens)
        assertNull("gemini-helium omits deprecated temperature", freshResolved.temperature)
        assertNull(freshResolved.topK)
        assertNull(freshResolved.topP)

        // Existing install upgrade even with the exact same versionCode (4450)
        prefs.edit().clear().commit()
        AppUpgrade.applyGeminiMigrationIfNeeded(prefs, existingVersionCode = 4450)
        val upgradedResolved = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium")
        assertEquals(GeminiThinkingLevel.DEFAULT, upgradedResolved.requestedThinkingLevel)
        assertNull(upgradedResolved.effectiveThinkingLevel)

        // Legacy sampling defaults (0.1, topK=1, topP=0.95) preserved for sampling-capable models
        val upgraded25 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-2.5-flash")
        assertEquals(0.1f, upgraded25.temperature)
        assertEquals(1, upgraded25.topK)
        assertEquals(0.95f, upgraded25.topP)

        // Explicit user change overrides legacy preservation
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.LOW)
        val afterUserChoice = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium")
        assertEquals(GeminiThinkingLevel.LOW, afterUserChoice.effectiveThinkingLevel)
    }

    @Test
    fun inheritVsDefaultAndCrossModelInheritanceWorkCorrectly() {
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.MINIMAL)
        prefs.edit().putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, 1024).commit()
        GeminiSettingsStore.setGlobalTimeoutSeconds(prefs, 20)

        // Key 1: Inherit -> gets global MINIMAL, 1024, 20s timeout
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 1, GeminiCustomKeyOverrides(thinkingLevel = CustomThinkingLevelSetting.INHERIT)
        )
        val key1 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 1)
        assertEquals(GeminiThinkingLevel.MINIMAL, key1.effectiveThinkingLevel)
        assertEquals(1024, key1.maxOutputTokens)
        assertEquals(20, key1.timeoutSeconds)

        // Key 2: Explicit DEFAULT -> omits thinkingConfig even though global is MINIMAL
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 2, GeminiCustomKeyOverrides(thinkingLevel = CustomThinkingLevelSetting.DEFAULT)
        )
        val key2 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 2)
        assertEquals(GeminiThinkingLevel.DEFAULT, key2.requestedThinkingLevel)
        assertNull(key2.effectiveThinkingLevel)

        // Key 3: Inherit thinking from global (MINIMAL) while overriding model to gemini-3.8-flash (no MINIMAL)
        // Must safely omit thinkingLevel while preserving requestedThinkingLevel == MINIMAL
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 3, GeminiCustomKeyOverrides(model = "gemini-3.8-flash", thinkingLevel = CustomThinkingLevelSetting.INHERIT)
        )
        val key3 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 3)
        assertEquals(GeminiThinkingLevel.MINIMAL, key3.requestedThinkingLevel)
        assertNull(key3.effectiveThinkingLevel)
    }

    @Test
    fun perKeyOverridesHavePriorityAndStayIndependentIncludingSamplingAndTimeout() {
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.MINIMAL)
        prefs.edit().putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, 1024).commit()
        GeminiSettingsStore.setGlobalTemperaturePref(prefs, "0.2")
        GeminiSettingsStore.setGlobalTopKPref(prefs, "40")
        GeminiSettingsStore.setGlobalTopPPref(prefs, "0.9")
        GeminiSettingsStore.setGlobalTimeoutSeconds(prefs, 15)

        // Key 1 (e.g., Fix): gemini-helium, Minimal, 512 tokens, 10s timeout
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs,
            1,
            GeminiCustomKeyOverrides(
                model = null,
                thinkingLevel = CustomThinkingLevelSetting.MINIMAL,
                maxOutputTokens = 512,
                timeoutSeconds = 10
            )
        )

        // Key 2 (e.g., Question): gemini-3.1-pro-preview, Low, 2048 tokens, API default sampling, 30s timeout
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs,
            2,
            GeminiCustomKeyOverrides(
                model = "gemini-3.1-pro-preview",
                thinkingLevel = CustomThinkingLevelSetting.LOW,
                maxOutputTokens = 2048,
                temperaturePref = GeminiSettingsStore.PARAM_API_DEFAULT,
                topKPref = GeminiSettingsStore.PARAM_API_DEFAULT,
                topPPref = GeminiSettingsStore.PARAM_API_DEFAULT,
                timeoutSeconds = 30
            )
        )

        val resolved1 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 1)
        assertEquals("gemini-helium", resolved1.model)
        assertEquals(GeminiThinkingLevel.MINIMAL, resolved1.effectiveThinkingLevel)
        assertEquals(512, resolved1.maxOutputTokens)
        assertEquals(10, resolved1.timeoutSeconds)
        assertNull(resolved1.temperature)
        assertNull(resolved1.topK)
        assertNull(resolved1.topP)

        val resolved2 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 2)
        assertEquals("gemini-3.1-pro-preview", resolved2.model)
        assertEquals(GeminiThinkingLevel.LOW, resolved2.effectiveThinkingLevel)
        assertEquals(2048, resolved2.maxOutputTokens)
        assertEquals(30, resolved2.timeoutSeconds)
        assertNull(resolved2.temperature)
        assertNull(resolved2.topK)
        assertNull(resolved2.topP)

        // Key 3 inherits sampling on sampling-capable model
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 3, GeminiCustomKeyOverrides(model = "gemini-3.1-flash-lite")
        )
        val resolved3 = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-helium", customKeyIndex = 3)
        assertEquals(0.2f, resolved3.temperature)
        assertEquals(40, resolved3.topK)
        assertEquals(0.9f, resolved3.topP)
        assertEquals(15, resolved3.timeoutSeconds)

        // Clearing key 1 must not affect key 2
        GeminiSettingsStore.clearCustomKeyOverrides(prefs, 1)
        assertFalse(GeminiSettingsStore.getCustomKeyOverrides(prefs, 1).hasAnyOverride())
        assertTrue(GeminiSettingsStore.getCustomKeyOverrides(prefs, 2).hasAnyOverride())
        assertEquals("gemini-3.1-pro-preview", GeminiSettingsStore.getCustomKeyOverrides(prefs, 2).model)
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
        prefs.edit()
            .putString("ai_provider", "GEMINI")
            .putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, 2048)
            .commit()

        val resolved = GeminiSettingsStore.resolveRequestConfig(prefs, "gemini-2.5-flash", customKeyIndex = 3)
        assertEquals("gemini-2.5-flash", resolved.model)
        assertNull(resolved.effectiveThinkingLevel)
        assertEquals(2048, resolved.maxOutputTokens)
        assertEquals(0.1f, resolved.temperature)
        assertNull(resolved.topK)
        assertNull(resolved.topP)
        assertEquals(15, resolved.timeoutSeconds)
        assertFalse(resolved.autoRetryEnabled)
        assertFalse(resolved.diagnosticsEnabled)
    }
}

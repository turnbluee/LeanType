/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.SharedPreferences
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Discrete thinking levels for Gemini models that support `thinkingConfig.thinkingLevel`.
 * [DEFAULT] omits `thinkingConfig` completely so the API uses its native behavior.
 */
enum class GeminiThinkingLevel(val prefValue: String, val apiValue: String?) {
    DEFAULT("default", null),
    MINIMAL("minimal", "MINIMAL"),
    LOW("low", "LOW"),
    MEDIUM("medium", "MEDIUM"),
    HIGH("high", "HIGH"),
    XHIGH("xhigh", "XHIGH");

    companion object {
        fun fromPrefValue(value: String?): GeminiThinkingLevel? =
            entries.firstOrNull { it.prefValue.equals(value?.trim(), ignoreCase = true) }
    }
}

/**
 * Per-custom-key thinking level setting.
 * Explicitly distinguishes [INHERIT] (use global keyboard setting) from [DEFAULT]
 * (omit `thinkingConfig` even when the global setting is Minimal/Low/Medium/High/XHigh).
 */
enum class CustomThinkingLevelSetting(val prefValue: String) {
    INHERIT("inherit"),
    DEFAULT("default"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh");

    fun toThinkingLevelOrNull(): GeminiThinkingLevel? = when (this) {
        INHERIT -> null
        DEFAULT -> GeminiThinkingLevel.DEFAULT
        MINIMAL -> GeminiThinkingLevel.MINIMAL
        LOW -> GeminiThinkingLevel.LOW
        MEDIUM -> GeminiThinkingLevel.MEDIUM
        HIGH -> GeminiThinkingLevel.HIGH
        XHIGH -> GeminiThinkingLevel.XHIGH
    }

    companion object {
        fun fromPrefValue(value: String?): CustomThinkingLevelSetting =
            entries.firstOrNull { it.prefValue.equals(value?.trim(), ignoreCase = true) } ?: INHERIT
    }
}

enum class ThinkingSupportMode {
    /** Model accepts `thinkingConfig.thinkingLevel`. */
    THINKING_LEVEL,
    /** Model uses legacy `thinkingConfig.thinkingBudget` and does not accept `thinkingLevel`. */
    THINKING_BUDGET_ONLY,
    /** Model does not support `thinkingConfig` or is unknown; never send `thinkingConfig`. */
    NONE
}

data class GeminiModelCapabilities(
    val thinkingMode: ThinkingSupportMode,
    val supportedThinkingLevels: List<GeminiThinkingLevel>,
    /** Whether `temperature`, `topK`, and `topP` are supported by this model. */
    val supportsTemperature: Boolean = true,
    val supportsTopK: Boolean = supportsTemperature,
    val supportsTopP: Boolean = supportsTemperature,
    val minTemperature: Float = 0.0f,
    val maxTemperature: Float = 2.0f,
    val minTopK: Int = 1,
    val maxTopK: Int = 100,
    val minTopP: Float = 0.0f,
    val maxTopP: Float = 1.0f,
    val defaultFreshThinkingLevel: GeminiThinkingLevel = GeminiThinkingLevel.DEFAULT
) {
    fun supportsThinkingLevel(level: GeminiThinkingLevel): Boolean =
        level == GeminiThinkingLevel.DEFAULT ||
            (thinkingMode == ThinkingSupportMode.THINKING_LEVEL && level in supportedThinkingLevels)

    companion object {
        private val LEVELS_MINIMAL_TO_XHIGH = listOf(
            GeminiThinkingLevel.DEFAULT,
            GeminiThinkingLevel.MINIMAL,
            GeminiThinkingLevel.LOW,
            GeminiThinkingLevel.MEDIUM,
            GeminiThinkingLevel.HIGH,
            GeminiThinkingLevel.XHIGH
        )
        private val LEVELS_LOW_TO_XHIGH = listOf(
            GeminiThinkingLevel.DEFAULT,
            GeminiThinkingLevel.LOW,
            GeminiThinkingLevel.MEDIUM,
            GeminiThinkingLevel.HIGH,
            GeminiThinkingLevel.XHIGH
        )
        private val LEVELS_MINIMAL_TO_HIGH = listOf(
            GeminiThinkingLevel.DEFAULT,
            GeminiThinkingLevel.MINIMAL,
            GeminiThinkingLevel.LOW,
            GeminiThinkingLevel.MEDIUM,
            GeminiThinkingLevel.HIGH
        )
        private val LEVELS_LOW_TO_HIGH = listOf(
            GeminiThinkingLevel.DEFAULT,
            GeminiThinkingLevel.LOW,
            GeminiThinkingLevel.MEDIUM,
            GeminiThinkingLevel.HIGH
        )
        private val DEFAULT_ONLY = listOf(GeminiThinkingLevel.DEFAULT)

        private fun matchesModelFamily(normalized: String, exactPrefix: String): Boolean =
            normalized == exactPrefix || normalized.startsWith("$exactPrefix-")

        /**
         * Determines verified API parameter capabilities for known Gemini model families.
         * Does NOT assume arbitrary future models share capabilities based only on a major-version
         * prefix: unknown models and moving `-latest` aliases receive safe conservative defaults
         * so unsupported parameters are never sent to the API.
         */
        fun forModel(modelName: String): GeminiModelCapabilities {
            val normalized = modelName.trim().removePrefix("models/").lowercase(Locale.US)
            if (normalized.isEmpty()) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.NONE,
                    supportedThinkingLevels = DEFAULT_ONLY,
                    supportsTemperature = false
                )
            }

            // Moving aliases (`gemini-flash-latest`, `gemini-flash-lite-latest`, `gemini-pro-latest`):
            // Target model can change over time; avoid sending version-specific parameters.
            if (normalized.endsWith("-latest")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.NONE,
                    supportedThinkingLevels = DEFAULT_ONLY,
                    supportsTemperature = false
                )
            }

            // Gemini Helium / Gemini 4 Helium:
            // Supports MINIMAL..XHIGH; prefers MINIMAL on fresh installs; sampling params deprecated.
            if (matchesModelFamily(normalized, "gemini-helium") ||
                matchesModelFamily(normalized, "gemini-4-helium")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_MINIMAL_TO_XHIGH,
                    supportsTemperature = false,
                    defaultFreshThinkingLevel = GeminiThinkingLevel.MINIMAL
                )
            }

            // Gemini 4 Neon & Hydrogen: LOW..XHIGH; sampling params deprecated.
            if (matchesModelFamily(normalized, "gemini-4-neon") ||
                matchesModelFamily(normalized, "gemini-4-hydrogen")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_LOW_TO_XHIGH,
                    supportsTemperature = false
                )
            }

            // Gemini 4 Carbon & Argon: LOW..HIGH; sampling params deprecated.
            if (matchesModelFamily(normalized, "gemini-4-carbon") ||
                matchesModelFamily(normalized, "gemini-4-argon")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_LOW_TO_HIGH,
                    supportsTemperature = false
                )
            }

            // Gemini 3.8 Flash & 3.7 Flash: LOW..HIGH (no MINIMAL, no XHIGH); sampling deprecated.
            if (matchesModelFamily(normalized, "gemini-3.8-flash") ||
                matchesModelFamily(normalized, "gemini-3.7-flash")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_LOW_TO_HIGH,
                    supportsTemperature = false
                )
            }

            // Gemini 3.6 Flash: MINIMAL..HIGH; sampling deprecated.
            if (matchesModelFamily(normalized, "gemini-3.6-flash")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_MINIMAL_TO_HIGH,
                    supportsTemperature = false
                )
            }

            // Gemini 3.5 Flash / 3.5 Flash-Lite: MINIMAL..HIGH; sampling deprecated.
            if (matchesModelFamily(normalized, "gemini-3.5-flash-lite") ||
                matchesModelFamily(normalized, "gemini-3.5-flash")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_MINIMAL_TO_HIGH,
                    supportsTemperature = false
                )
            }

            // Gemini 3.1 Flash-Lite, 3.1 Flash, 3.0 Flash, 3 Flash: MINIMAL..HIGH; sampling supported.
            if (matchesModelFamily(normalized, "gemini-3.1-flash-lite") ||
                matchesModelFamily(normalized, "gemini-3.1-flash") ||
                matchesModelFamily(normalized, "gemini-3.0-flash") ||
                matchesModelFamily(normalized, "gemini-3-flash")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_MINIMAL_TO_HIGH,
                    supportsTemperature = true
                )
            }

            // Gemini 3.1 Pro, 3.0 Pro, 3 Pro: LOW..HIGH (no MINIMAL); sampling supported.
            if (matchesModelFamily(normalized, "gemini-3.1-pro") ||
                matchesModelFamily(normalized, "gemini-3.0-pro") ||
                matchesModelFamily(normalized, "gemini-3-pro")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_LOW_TO_HIGH,
                    supportsTemperature = true
                )
            }

            // Gemini 2.5 family uses legacy thinkingBudget (never map thinkingLevel arbitrarily).
            if (normalized.startsWith("gemini-2.5-")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_BUDGET_ONLY,
                    supportedThinkingLevels = DEFAULT_ONLY,
                    supportsTemperature = true
                )
            }

            // Legacy Gemini 1.5 / 2.0 and Gemma models: no thinkingConfig, sampling supported.
            if (normalized.startsWith("gemini-2.0-") ||
                normalized.startsWith("gemini-1.5-") ||
                normalized.startsWith("gemma-")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.NONE,
                    supportedThinkingLevels = DEFAULT_ONLY,
                    supportsTemperature = true
                )
            }

            // Unknown or unverified models (including future versions): safe fallback without sending
            // thinkingConfig or potentially deprecated sampling parameters.
            return GeminiModelCapabilities(
                thinkingMode = ThinkingSupportMode.NONE,
                supportedThinkingLevels = DEFAULT_ONLY,
                supportsTemperature = false
            )
        }
    }
}

/**
 * Per-custom-key Gemini parameter overrides stored by stable custom key index (1..10).
 */
data class GeminiCustomKeyOverrides(
    /** Null or blank means inherit global Gemini model. */
    val model: String? = null,
    /** [CustomThinkingLevelSetting.INHERIT] uses global; [CustomThinkingLevelSetting.DEFAULT] forces API default. */
    val thinkingLevel: CustomThinkingLevelSetting = CustomThinkingLevelSetting.INHERIT,
    /** Null or <= 0 means inherit global Cloud AI Max Tokens. */
    val maxOutputTokens: Int? = null,
    /**
     * Temperature override string:
     * - [GeminiSettingsStore.PARAM_INHERIT] -> inherit global
     * - [GeminiSettingsStore.PARAM_API_DEFAULT] -> omit parameter in request
     * - numeric float string (e.g. "0.1") -> explicit value
     */
    val temperaturePref: String = GeminiSettingsStore.PARAM_INHERIT,
    /** Top-K override string: inherit / api_default / integer string (1..100). */
    val topKPref: String = GeminiSettingsStore.PARAM_INHERIT,
    /** Top-P override string: inherit / api_default / float string (0.0..1.0). */
    val topPPref: String = GeminiSettingsStore.PARAM_INHERIT,
    /** Timeout override in seconds, or null/<=0 to inherit global timeout. */
    val timeoutSeconds: Int? = null
) {
    fun hasAnyOverride(): Boolean =
        !model.isNullOrBlank() ||
            thinkingLevel != CustomThinkingLevelSetting.INHERIT ||
            (maxOutputTokens != null && maxOutputTokens > 0) ||
            temperaturePref != GeminiSettingsStore.PARAM_INHERIT ||
            topKPref != GeminiSettingsStore.PARAM_INHERIT ||
            topPPref != GeminiSettingsStore.PARAM_INHERIT ||
            (timeoutSeconds != null && timeoutSeconds > 0)
}

/**
 * Fully resolved parameters ready to be serialized into a Gemini `generateContent` request.
 */
data class ResolvedGeminiConfig(
    val model: String,
    val requestedThinkingLevel: GeminiThinkingLevel,
    /** Effective thinking level to actually send in `thinkingConfig`, or null when omitted. */
    val effectiveThinkingLevel: GeminiThinkingLevel?,
    val maxOutputTokens: Int,
    /** Effective temperature to send, or null to omit `temperature` (API default / unsupported). */
    val temperature: Float?,
    /** Effective topK to send, or null to omit `topK` (API default / unsupported). */
    val topK: Int? = null,
    /** Effective topP to send, or null to omit `topP` (API default / unsupported). */
    val topP: Float? = null,
    val timeoutSeconds: Int = Defaults.PREF_GEMINI_TIMEOUT_SECONDS,
    val autoRetryEnabled: Boolean = false,
    val diagnosticsEnabled: Boolean = false,
    val customKeyIndex: Int? = null
)

object GeminiSettingsStore {
    const val PARAM_INHERIT = "inherit"
    const val PARAM_API_DEFAULT = "api_default"
    // Backwards-compatible aliases
    const val TEMP_INHERIT = PARAM_INHERIT
    const val TEMP_API_DEFAULT = PARAM_API_DEFAULT

    const val DEFAULT_TEMPERATURE_PREF = "0.1"
    const val LEGACY_TOP_K_PREF = "1"
    const val LEGACY_TOP_P_PREF = "0.95"

    const val MIN_CUSTOM_KEY_INDEX = 1
    const val MAX_CUSTOM_KEY_INDEX = 10

    const val PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX = "pref_custom_ai_gemini_model_"
    const val PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX = "pref_custom_ai_gemini_thinking_"
    const val PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX = "pref_custom_ai_gemini_max_tokens_"
    const val PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX = "pref_custom_ai_gemini_temp_"
    const val PREF_CUSTOM_AI_GEMINI_TOP_K_PREFIX = "pref_custom_ai_gemini_top_k_"
    const val PREF_CUSTOM_AI_GEMINI_TOP_P_PREFIX = "pref_custom_ai_gemini_top_p_"
    const val PREF_CUSTOM_AI_GEMINI_TIMEOUT_PREFIX = "pref_custom_ai_gemini_timeout_"

    val TEMPERATURE_PRESETS = listOf("0.0", "0.1", "0.2", "0.3", "0.5", "0.7", "1.0")
    val TOP_K_PRESETS = listOf("1", "10", "20", "40", "64")
    val TOP_P_PRESETS = listOf("0.5", "0.8", "0.9", "0.95", "1.0")
    val TIMEOUT_PRESETS_SECONDS = listOf(5, 10, 15, 20, 30, 45, 60)

    private val _modelRevision = MutableStateFlow(0)
    val modelRevision: StateFlow<Int> = _modelRevision.asStateFlow()

    fun notifyModelChanged() {
        _modelRevision.value = _modelRevision.value + 1
    }

    fun extractCustomKeyIndex(toolbarKey: ToolbarKey?): Int? {
        val name = toolbarKey?.name ?: return null
        if (!name.startsWith("CUSTOM_AI_")) return null
        val index = name.removePrefix("CUSTOM_AI_").toIntOrNull() ?: return null
        return index.takeIf { it in MIN_CUSTOM_KEY_INDEX..MAX_CUSTOM_KEY_INDEX }
    }

    fun getGlobalThinkingLevel(prefs: SharedPreferences, modelName: String): GeminiThinkingLevel {
        val stored = prefs.getString(Settings.PREF_GEMINI_THINKING_LEVEL, null)
        val parsed = GeminiThinkingLevel.fromPrefValue(stored)
        if (parsed != null) return parsed

        val preserveLegacy = prefs.getBoolean(Settings.PREF_GEMINI_PRESERVE_LEGACY_THINKING, false)
        if (preserveLegacy) return GeminiThinkingLevel.DEFAULT

        return GeminiModelCapabilities.forModel(modelName).defaultFreshThinkingLevel
    }

    fun setGlobalThinkingLevel(prefs: SharedPreferences, level: GeminiThinkingLevel) {
        prefs.edit()
            .putString(Settings.PREF_GEMINI_THINKING_LEVEL, level.prefValue)
            .putBoolean(Settings.PREF_GEMINI_PRESERVE_LEGACY_THINKING, false)
            .apply()
    }

    fun getGlobalTemperaturePref(prefs: SharedPreferences): String {
        val raw = prefs.getString(Settings.PREF_GEMINI_TEMPERATURE, DEFAULT_TEMPERATURE_PREF)?.trim()
        if (raw.isNullOrEmpty()) return DEFAULT_TEMPERATURE_PREF
        if (raw.equals(PARAM_API_DEFAULT, ignoreCase = true)) return PARAM_API_DEFAULT
        return parseTemperature(raw)?.let { formatDecimal(it) } ?: DEFAULT_TEMPERATURE_PREF
    }

    fun setGlobalTemperaturePref(prefs: SharedPreferences, value: String) {
        val normalized = when {
            value.equals(PARAM_API_DEFAULT, ignoreCase = true) -> PARAM_API_DEFAULT
            else -> parseTemperature(value)?.let { formatDecimal(it) } ?: DEFAULT_TEMPERATURE_PREF
        }
        prefs.edit().putString(Settings.PREF_GEMINI_TEMPERATURE, normalized).apply()
    }

    fun getGlobalTopKPref(prefs: SharedPreferences): String {
        val stored = prefs.getString(Settings.PREF_GEMINI_TOP_K, null)?.trim()
        if (!stored.isNullOrEmpty()) {
            if (stored.equals(PARAM_API_DEFAULT, ignoreCase = true)) return PARAM_API_DEFAULT
            return parseTopK(stored)?.toString() ?: PARAM_API_DEFAULT
        }
        return if (prefs.getBoolean(Settings.PREF_GEMINI_PRESERVE_LEGACY_THINKING, false)) {
            LEGACY_TOP_K_PREF
        } else {
            PARAM_API_DEFAULT
        }
    }

    fun setGlobalTopKPref(prefs: SharedPreferences, value: String) {
        val normalized = when {
            value.equals(PARAM_API_DEFAULT, ignoreCase = true) -> PARAM_API_DEFAULT
            else -> parseTopK(value)?.toString() ?: PARAM_API_DEFAULT
        }
        prefs.edit().putString(Settings.PREF_GEMINI_TOP_K, normalized).apply()
    }

    fun getGlobalTopPPref(prefs: SharedPreferences): String {
        val stored = prefs.getString(Settings.PREF_GEMINI_TOP_P, null)?.trim()
        if (!stored.isNullOrEmpty()) {
            if (stored.equals(PARAM_API_DEFAULT, ignoreCase = true)) return PARAM_API_DEFAULT
            return parseTopP(stored)?.let { formatDecimal(it) } ?: PARAM_API_DEFAULT
        }
        return if (prefs.getBoolean(Settings.PREF_GEMINI_PRESERVE_LEGACY_THINKING, false)) {
            LEGACY_TOP_P_PREF
        } else {
            PARAM_API_DEFAULT
        }
    }

    fun setGlobalTopPPref(prefs: SharedPreferences, value: String) {
        val normalized = when {
            value.equals(PARAM_API_DEFAULT, ignoreCase = true) -> PARAM_API_DEFAULT
            else -> parseTopP(value)?.let { formatDecimal(it) } ?: PARAM_API_DEFAULT
        }
        prefs.edit().putString(Settings.PREF_GEMINI_TOP_P, normalized).apply()
    }

    fun getGlobalTimeoutSeconds(prefs: SharedPreferences): Int {
        val stored = prefs.getInt(Settings.PREF_GEMINI_TIMEOUT_SECONDS, Defaults.PREF_GEMINI_TIMEOUT_SECONDS)
        return stored.takeIf { it in 5..60 } ?: Defaults.PREF_GEMINI_TIMEOUT_SECONDS
    }

    fun setGlobalTimeoutSeconds(prefs: SharedPreferences, seconds: Int) {
        prefs.edit().putInt(Settings.PREF_GEMINI_TIMEOUT_SECONDS, seconds.coerceIn(5, 60)).apply()
    }

    fun isAutoRetryEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(Settings.PREF_GEMINI_AUTO_RETRY, Defaults.PREF_GEMINI_AUTO_RETRY)

    fun setAutoRetryEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(Settings.PREF_GEMINI_AUTO_RETRY, enabled).apply()
    }

    fun isDiagnosticsEnabled(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(Settings.PREF_GEMINI_DIAGNOSTICS_ENABLED, Defaults.PREF_GEMINI_DIAGNOSTICS_ENABLED)

    fun setDiagnosticsEnabled(prefs: SharedPreferences, enabled: Boolean) {
        prefs.edit().putBoolean(Settings.PREF_GEMINI_DIAGNOSTICS_ENABLED, enabled).apply()
    }

    fun getCustomKeyOverrides(prefs: SharedPreferences, keyIndex: Int): GeminiCustomKeyOverrides {
        if (keyIndex !in MIN_CUSTOM_KEY_INDEX..MAX_CUSTOM_KEY_INDEX) return GeminiCustomKeyOverrides()
        val model = prefs.getString(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val thinking = CustomThinkingLevelSetting.fromPrefValue(
            prefs.getString(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex, CustomThinkingLevelSetting.INHERIT.prefValue)
        )
        val maxTokens = prefs.getInt(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex, 0).takeIf { it > 0 }
        val tempPref = normalizeDecimalOverride(
            prefs.getString(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex, PARAM_INHERIT),
            ::parseTemperature
        )
        val topKPref = normalizeTopKOverride(
            prefs.getString(PREF_CUSTOM_AI_GEMINI_TOP_K_PREFIX + keyIndex, PARAM_INHERIT)
        )
        val topPPref = normalizeDecimalOverride(
            prefs.getString(PREF_CUSTOM_AI_GEMINI_TOP_P_PREFIX + keyIndex, PARAM_INHERIT),
            ::parseTopP
        )
        val timeoutSec = prefs.getInt(PREF_CUSTOM_AI_GEMINI_TIMEOUT_PREFIX + keyIndex, 0)
            .takeIf { it in 5..60 }

        return GeminiCustomKeyOverrides(
            model = model,
            thinkingLevel = thinking,
            maxOutputTokens = maxTokens,
            temperaturePref = tempPref,
            topKPref = topKPref,
            topPPref = topPPref,
            timeoutSeconds = timeoutSec
        )
    }

    fun saveCustomKeyOverrides(prefs: SharedPreferences, keyIndex: Int, overrides: GeminiCustomKeyOverrides) {
        if (keyIndex !in MIN_CUSTOM_KEY_INDEX..MAX_CUSTOM_KEY_INDEX) return
        val editor = prefs.edit()

        val cleanModel = overrides.model?.trim()
        if (cleanModel.isNullOrEmpty()) editor.remove(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex)
        else editor.putString(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex, cleanModel)

        if (overrides.thinkingLevel == CustomThinkingLevelSetting.INHERIT) {
            editor.remove(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex)
        } else {
            editor.putString(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex, overrides.thinkingLevel.prefValue)
        }

        val tokens = overrides.maxOutputTokens
        if (tokens == null || tokens <= 0) editor.remove(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex)
        else editor.putInt(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex, tokens)

        writeStringOverride(editor, PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex, overrides.temperaturePref) {
            parseTemperature(it)?.let(::formatDecimal)
        }
        writeStringOverride(editor, PREF_CUSTOM_AI_GEMINI_TOP_K_PREFIX + keyIndex, overrides.topKPref) {
            parseTopK(it)?.toString()
        }
        writeStringOverride(editor, PREF_CUSTOM_AI_GEMINI_TOP_P_PREFIX + keyIndex, overrides.topPPref) {
            parseTopP(it)?.let(::formatDecimal)
        }

        val timeoutSec = overrides.timeoutSeconds
        if (timeoutSec == null || timeoutSec !in 5..60) editor.remove(PREF_CUSTOM_AI_GEMINI_TIMEOUT_PREFIX + keyIndex)
        else editor.putInt(PREF_CUSTOM_AI_GEMINI_TIMEOUT_PREFIX + keyIndex, timeoutSec)

        editor.apply()
    }

    fun clearCustomKeyOverrides(prefs: SharedPreferences, keyIndex: Int) {
        if (keyIndex !in MIN_CUSTOM_KEY_INDEX..MAX_CUSTOM_KEY_INDEX) return
        prefs.edit()
            .remove(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_TOP_K_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_TOP_P_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_TIMEOUT_PREFIX + keyIndex)
            .apply()
    }

    /**
     * Resolves the effective Gemini configuration for either a global request ([customKeyIndex] == null)
     * or a specific Custom AI Key ([customKeyIndex] in 1..10).
     */
    fun resolveRequestConfig(
        prefs: SharedPreferences,
        globalModel: String,
        customKeyIndex: Int? = null
    ): ResolvedGeminiConfig {
        val overrides = customKeyIndex?.let { getCustomKeyOverrides(prefs, it) } ?: GeminiCustomKeyOverrides()

        val resolvedModel = overrides.model?.takeIf { it.isNotBlank() } ?: globalModel.trim()
        val capabilities = GeminiModelCapabilities.forModel(resolvedModel)

        // Inherit resolves the global keyboard setting (based on the global model when unset),
        // then applies the effective model's capabilities so unsupported levels safely fall back to API default.
        val requestedThinking = overrides.thinkingLevel.toThinkingLevelOrNull()
            ?: getGlobalThinkingLevel(prefs, globalModel.trim())

        val effectiveThinking = if (
            requestedThinking != GeminiThinkingLevel.DEFAULT &&
            capabilities.supportsThinkingLevel(requestedThinking)
        ) {
            requestedThinking
        } else {
            null
        }

        val globalMaxTokens = prefs.getInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, Defaults.PREF_CLOUD_AI_MAX_TOKENS)
            .takeIf { it > 0 } ?: Defaults.PREF_CLOUD_AI_MAX_TOKENS
        val resolvedMaxTokens = overrides.maxOutputTokens?.takeIf { it > 0 } ?: globalMaxTokens

        val tempPref = if (overrides.temperaturePref == PARAM_INHERIT) getGlobalTemperaturePref(prefs) else overrides.temperaturePref
        val resolvedTemp = if (!capabilities.supportsTemperature || tempPref.equals(PARAM_API_DEFAULT, ignoreCase = true)) {
            null
        } else {
            parseTemperature(tempPref)?.coerceIn(capabilities.minTemperature, capabilities.maxTemperature)
        }

        val topKPref = if (overrides.topKPref == PARAM_INHERIT) getGlobalTopKPref(prefs) else overrides.topKPref
        val resolvedTopK = if (!capabilities.supportsTopK || topKPref.equals(PARAM_API_DEFAULT, ignoreCase = true)) {
            null
        } else {
            parseTopK(topKPref)?.coerceIn(capabilities.minTopK, capabilities.maxTopK)
        }

        val topPPref = if (overrides.topPPref == PARAM_INHERIT) getGlobalTopPPref(prefs) else overrides.topPPref
        val resolvedTopP = if (!capabilities.supportsTopP || topPPref.equals(PARAM_API_DEFAULT, ignoreCase = true)) {
            null
        } else {
            parseTopP(topPPref)?.coerceIn(capabilities.minTopP, capabilities.maxTopP)
        }

        val resolvedTimeout = overrides.timeoutSeconds?.takeIf { it in 5..60 } ?: getGlobalTimeoutSeconds(prefs)

        return ResolvedGeminiConfig(
            model = resolvedModel,
            requestedThinkingLevel = requestedThinking,
            effectiveThinkingLevel = effectiveThinking,
            maxOutputTokens = resolvedMaxTokens,
            temperature = resolvedTemp,
            topK = resolvedTopK,
            topP = resolvedTopP,
            timeoutSeconds = resolvedTimeout,
            autoRetryEnabled = isAutoRetryEnabled(prefs),
            diagnosticsEnabled = isDiagnosticsEnabled(prefs),
            customKeyIndex = customKeyIndex
        )
    }

    fun parseTemperature(raw: String?): Float? {
        val value = raw?.trim()?.replace(',', '.')?.toFloatOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return value.takeIf { it in 0.0f..2.0f }
    }

    fun parseTopK(raw: String?): Int? {
        val value = raw?.trim()?.toIntOrNull() ?: return null
        return value.takeIf { it in 1..100 }
    }

    fun parseTopP(raw: String?): Float? {
        val value = raw?.trim()?.replace(',', '.')?.toFloatOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return value.takeIf { it in 0.0f..1.0f }
    }

    fun formatTemperature(value: Float): String = formatDecimal(value)

    fun formatDecimal(value: Float): String {
        val formatted = String.format(Locale.US, "%.2f", value)
        return formatted.trimEnd('0').let { if (it.endsWith(".")) "${it}0" else it }
    }

    private fun normalizeDecimalOverride(raw: String?, parser: (String?) -> Float?): String {
        val trimmed = raw?.trim()
        return when {
            trimmed.isNullOrEmpty() || trimmed.equals(PARAM_INHERIT, ignoreCase = true) -> PARAM_INHERIT
            trimmed.equals(PARAM_API_DEFAULT, ignoreCase = true) -> PARAM_API_DEFAULT
            else -> parser(trimmed)?.let(::formatDecimal) ?: PARAM_INHERIT
        }
    }

    private fun normalizeTopKOverride(raw: String?): String {
        val trimmed = raw?.trim()
        return when {
            trimmed.isNullOrEmpty() || trimmed.equals(PARAM_INHERIT, ignoreCase = true) -> PARAM_INHERIT
            trimmed.equals(PARAM_API_DEFAULT, ignoreCase = true) -> PARAM_API_DEFAULT
            else -> parseTopK(trimmed)?.toString() ?: PARAM_INHERIT
        }
    }

    private fun writeStringOverride(
        editor: SharedPreferences.Editor,
        key: String,
        value: String,
        normalizer: (String) -> String?
    ) {
        val trimmed = value.trim()
        when {
            trimmed.isEmpty() || trimmed.equals(PARAM_INHERIT, ignoreCase = true) -> editor.remove(key)
            trimmed.equals(PARAM_API_DEFAULT, ignoreCase = true) -> editor.putString(key, PARAM_API_DEFAULT)
            else -> {
                val normalized = normalizer(trimmed)
                if (normalized != null) editor.putString(key, normalized) else editor.remove(key)
            }
        }
    }
}

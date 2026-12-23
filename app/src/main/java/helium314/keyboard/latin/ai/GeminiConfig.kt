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
    HIGH("high", "HIGH");

    companion object {
        fun fromPrefValue(value: String?): GeminiThinkingLevel? =
            entries.firstOrNull { it.prefValue.equals(value?.trim(), ignoreCase = true) }
    }
}

/**
 * Per-custom-key thinking level setting.
 * Explicitly distinguishes [INHERIT] (use global keyboard setting) from [DEFAULT]
 * (omit `thinkingConfig` even when the global setting is Minimal/Low/Medium/High).
 */
enum class CustomThinkingLevelSetting(val prefValue: String) {
    INHERIT("inherit"),
    DEFAULT("default"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high");

    fun toThinkingLevelOrNull(): GeminiThinkingLevel? = when (this) {
        INHERIT -> null
        DEFAULT -> GeminiThinkingLevel.DEFAULT
        MINIMAL -> GeminiThinkingLevel.MINIMAL
        LOW -> GeminiThinkingLevel.LOW
        MEDIUM -> GeminiThinkingLevel.MEDIUM
        HIGH -> GeminiThinkingLevel.HIGH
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
    val supportsTemperature: Boolean = true,
    val minTemperature: Float = 0.0f,
    val maxTemperature: Float = 2.0f,
    val defaultFreshThinkingLevel: GeminiThinkingLevel = GeminiThinkingLevel.DEFAULT
) {
    fun supportsThinkingLevel(level: GeminiThinkingLevel): Boolean =
        level == GeminiThinkingLevel.DEFAULT ||
            (thinkingMode == ThinkingSupportMode.THINKING_LEVEL && level in supportedThinkingLevels)

    companion object {
        private val ALL_LEVELS = listOf(
            GeminiThinkingLevel.DEFAULT,
            GeminiThinkingLevel.MINIMAL,
            GeminiThinkingLevel.LOW,
            GeminiThinkingLevel.MEDIUM,
            GeminiThinkingLevel.HIGH
        )
        private val LEVELS_WITHOUT_MINIMAL = listOf(
            GeminiThinkingLevel.DEFAULT,
            GeminiThinkingLevel.LOW,
            GeminiThinkingLevel.MEDIUM,
            GeminiThinkingLevel.HIGH
        )
        private val DEFAULT_ONLY = listOf(GeminiThinkingLevel.DEFAULT)

        /**
         * Determines safe API parameter capabilities for a Gemini model identifier.
         * Unknown or legacy models safely default to [ThinkingSupportMode.NONE] so unsupported
         * parameters are never sent to the API.
         */
        fun forModel(modelName: String): GeminiModelCapabilities {
            val normalized = modelName.trim().removePrefix("models/").lowercase(Locale.US)
            if (normalized.isEmpty()) {
                return GeminiModelCapabilities(ThinkingSupportMode.NONE, DEFAULT_ONLY)
            }

            // Gemini Helium (supports MINIMAL..HIGH, prefers MINIMAL on fresh installs)
            if (normalized == "gemini-helium" || normalized.startsWith("gemini-helium-")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = ALL_LEVELS,
                    supportsTemperature = true,
                    defaultFreshThinkingLevel = GeminiThinkingLevel.MINIMAL
                )
            }

            // Gemini 2.5 family uses thinkingBudget (never map thinkingLevel arbitrarily to thinkingBudget)
            if (normalized.startsWith("gemini-2.5")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_BUDGET_ONLY,
                    supportedThinkingLevels = DEFAULT_ONLY,
                    supportsTemperature = true
                )
            }

            // Gemini 3.6+ Flash / Gemini 4+ families: sampling controls deprecated, MINIMAL may not be supported
            if (normalized.startsWith("gemini-4") ||
                normalized.startsWith("gemini-3.6") ||
                normalized.startsWith("gemini-3.7") ||
                normalized.startsWith("gemini-3.8") ||
                normalized.startsWith("gemini-3.9")
            ) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_WITHOUT_MINIMAL,
                    supportsTemperature = false
                )
            }

            // Gemini 3 / 3.1 / 3.5 Flash & Flash-Lite models support MINIMAL..HIGH
            if (normalized.startsWith("gemini-3") && normalized.contains("flash")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = ALL_LEVELS,
                    supportsTemperature = true
                )
            }

            // Gemini 3 / 3.1 / 3.5 Pro models support LOW/MEDIUM/HIGH (no MINIMAL)
            if (normalized.startsWith("gemini-3") && normalized.contains("pro")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_WITHOUT_MINIMAL,
                    supportsTemperature = true
                )
            }

            // Other explicit Gemini 3 models (excluding deep-research)
            if (normalized.startsWith("gemini-3") && !normalized.contains("deep-research")) {
                return GeminiModelCapabilities(
                    thinkingMode = ThinkingSupportMode.THINKING_LEVEL,
                    supportedThinkingLevels = LEVELS_WITHOUT_MINIMAL,
                    supportsTemperature = true
                )
            }

            // Legacy Gemini 1.x / 2.0, Gemma, deep-research, aliases, or unknown models:
            // safe behavior without sending unsupported thinkingConfig.
            return GeminiModelCapabilities(
                thinkingMode = ThinkingSupportMode.NONE,
                supportedThinkingLevels = DEFAULT_ONLY,
                supportsTemperature = true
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
     * - [GeminiSettingsStore.TEMP_INHERIT] or null -> inherit global temperature
     * - [GeminiSettingsStore.TEMP_API_DEFAULT] -> omit temperature parameter in request
     * - numeric float string (e.g. "0.1") -> explicit temperature value
     */
    val temperaturePref: String = GeminiSettingsStore.TEMP_INHERIT
) {
    fun hasAnyOverride(): Boolean =
        !model.isNullOrBlank() ||
            thinkingLevel != CustomThinkingLevelSetting.INHERIT ||
            (maxOutputTokens != null && maxOutputTokens > 0) ||
            temperaturePref != GeminiSettingsStore.TEMP_INHERIT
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
    val topK: Int? = 1,
    val topP: Float? = 0.95f,
    val autoRetryEnabled: Boolean = false,
    val diagnosticsEnabled: Boolean = false
)

object GeminiSettingsStore {
    const val TEMP_INHERIT = "inherit"
    const val TEMP_API_DEFAULT = "api_default"
    const val DEFAULT_TEMPERATURE_PREF = "0.1"
    const val DEFAULT_TOP_K = 1
    const val DEFAULT_TOP_P = 0.95f

    const val MIN_CUSTOM_KEY_INDEX = 1
    const val MAX_CUSTOM_KEY_INDEX = 10

    const val PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX = "pref_custom_ai_gemini_model_"
    const val PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX = "pref_custom_ai_gemini_thinking_"
    const val PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX = "pref_custom_ai_gemini_max_tokens_"
    const val PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX = "pref_custom_ai_gemini_temp_"

    val TEMPERATURE_PRESETS = listOf("0.0", "0.1", "0.2", "0.3", "0.5", "0.7", "1.0")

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
        if (raw.equals(TEMP_API_DEFAULT, ignoreCase = true)) return TEMP_API_DEFAULT
        return parseTemperature(raw)?.let { formatTemperature(it) } ?: DEFAULT_TEMPERATURE_PREF
    }

    fun setGlobalTemperaturePref(prefs: SharedPreferences, value: String) {
        val normalized = when {
            value.equals(TEMP_API_DEFAULT, ignoreCase = true) -> TEMP_API_DEFAULT
            else -> parseTemperature(value)?.let { formatTemperature(it) } ?: DEFAULT_TEMPERATURE_PREF
        }
        prefs.edit().putString(Settings.PREF_GEMINI_TEMPERATURE, normalized).apply()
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
        val rawTokens = prefs.getInt(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex, 0)
        val maxTokens = rawTokens.takeIf { it > 0 }
        val rawTemp = prefs.getString(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex, TEMP_INHERIT)?.trim()
        val tempPref = when {
            rawTemp.isNullOrEmpty() || rawTemp.equals(TEMP_INHERIT, ignoreCase = true) -> TEMP_INHERIT
            rawTemp.equals(TEMP_API_DEFAULT, ignoreCase = true) -> TEMP_API_DEFAULT
            else -> parseTemperature(rawTemp)?.let { formatTemperature(it) } ?: TEMP_INHERIT
        }
        return GeminiCustomKeyOverrides(
            model = model,
            thinkingLevel = thinking,
            maxOutputTokens = maxTokens,
            temperaturePref = tempPref
        )
    }

    fun saveCustomKeyOverrides(prefs: SharedPreferences, keyIndex: Int, overrides: GeminiCustomKeyOverrides) {
        if (keyIndex !in MIN_CUSTOM_KEY_INDEX..MAX_CUSTOM_KEY_INDEX) return
        val editor = prefs.edit()
        val cleanModel = overrides.model?.trim()
        if (cleanModel.isNullOrEmpty()) {
            editor.remove(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex)
        } else {
            editor.putString(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex, cleanModel)
        }

        if (overrides.thinkingLevel == CustomThinkingLevelSetting.INHERIT) {
            editor.remove(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex)
        } else {
            editor.putString(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex, overrides.thinkingLevel.prefValue)
        }

        val tokens = overrides.maxOutputTokens
        if (tokens == null || tokens <= 0) {
            editor.remove(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex)
        } else {
            editor.putInt(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex, tokens)
        }

        val temp = overrides.temperaturePref.trim()
        if (temp.isEmpty() || temp.equals(TEMP_INHERIT, ignoreCase = true)) {
            editor.remove(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex)
        } else if (temp.equals(TEMP_API_DEFAULT, ignoreCase = true)) {
            editor.putString(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex, TEMP_API_DEFAULT)
        } else {
            val parsed = parseTemperature(temp)
            if (parsed != null) {
                editor.putString(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex, formatTemperature(parsed))
            } else {
                editor.remove(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex)
            }
        }
        editor.apply()
    }

    fun clearCustomKeyOverrides(prefs: SharedPreferences, keyIndex: Int) {
        if (keyIndex !in MIN_CUSTOM_KEY_INDEX..MAX_CUSTOM_KEY_INDEX) return
        prefs.edit()
            .remove(PREF_CUSTOM_AI_GEMINI_MODEL_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_THINKING_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_MAX_TOKENS_PREFIX + keyIndex)
            .remove(PREF_CUSTOM_AI_GEMINI_TEMP_PREFIX + keyIndex)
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

        val requestedThinking = overrides.thinkingLevel.toThinkingLevelOrNull()
            ?: getGlobalThinkingLevel(prefs, resolvedModel)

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

        val tempPref = if (overrides.temperaturePref == TEMP_INHERIT) {
            getGlobalTemperaturePref(prefs)
        } else {
            overrides.temperaturePref
        }

        val resolvedTemp = if (!capabilities.supportsTemperature || tempPref.equals(TEMP_API_DEFAULT, ignoreCase = true)) {
            null
        } else {
            parseTemperature(tempPref)?.coerceIn(capabilities.minTemperature, capabilities.maxTemperature)
        }

        return ResolvedGeminiConfig(
            model = resolvedModel,
            requestedThinkingLevel = requestedThinking,
            effectiveThinkingLevel = effectiveThinking,
            maxOutputTokens = resolvedMaxTokens,
            temperature = resolvedTemp,
            topK = if (capabilities.supportsTemperature) DEFAULT_TOP_K else null,
            topP = if (capabilities.supportsTemperature) DEFAULT_TOP_P else null,
            autoRetryEnabled = isAutoRetryEnabled(prefs),
            diagnosticsEnabled = isDiagnosticsEnabled(prefs)
        )
    }

    fun parseTemperature(raw: String?): Float? {
        val trimmed = raw?.trim()?.replace(',', '.') ?: return null
        val value = trimmed.toFloatOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return value.takeIf { it in 0.0f..2.0f }
    }

    fun formatTemperature(value: Float): String {
        val formatted = String.format(Locale.US, "%.2f", value)
        return formatted.trimEnd('0').let { if (it.endsWith(".")) "${it}0" else it }
    }
}

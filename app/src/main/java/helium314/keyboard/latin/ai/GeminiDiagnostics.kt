/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Non-sensitive performance and diagnostic metadata for the most recent Gemini request.
 * Never stores user input text, conversation contents, model responses, or API keys.
 */
@Serializable
data class GeminiRequestStats(
    val timestampMs: Long,
    val model: String,
    /** The `thinkingLevel` value actually transmitted in `thinkingConfig`, or null if omitted. */
    val sentThinkingLevel: String?,
    val durationMs: Long,
    val httpStatus: Int?,
    val promptTokens: Int?,
    val outputTokens: Int?,
    val thoughtsTokens: Int?,
    val finishReason: String?,
    val errorCategory: String?,
    val isSuccess: Boolean
)

object GeminiDiagnosticsStore {
    private const val PREF_LAST_STATS_JSON = "gemini_last_request_stats_json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Volatile
    private var cachedLastStats: GeminiRequestStats? = null

    fun record(prefs: SharedPreferences?, stats: GeminiRequestStats) {
        cachedLastStats = stats
        if (prefs != null) {
            runCatching {
                prefs.edit().putString(PREF_LAST_STATS_JSON, json.encodeToString(stats)).apply()
            }
        }
    }

    fun getLastStats(prefs: SharedPreferences? = null): GeminiRequestStats? {
        cachedLastStats?.let { return it }
        val raw = prefs?.getString(PREF_LAST_STATS_JSON, null) ?: return null
        return runCatching { json.decodeFromString<GeminiRequestStats>(raw) }
            .getOrNull()
            ?.also { cachedLastStats = it }
    }

    fun clear(prefs: SharedPreferences? = null) {
        cachedLastStats = null
        prefs?.edit()?.remove(PREF_LAST_STATS_JSON)?.apply()
    }
}

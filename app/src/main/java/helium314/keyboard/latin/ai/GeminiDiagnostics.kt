/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Non-sensitive performance and diagnostic metadata for a single Gemini request.
 * Never stores user input text, prompts, conversation contents, clipboard data,
 * model responses, raw HTTP payloads, or API keys.
 */
@Serializable
data class GeminiRequestStats(
    val timestampMs: Long,
    /** Stable Custom AI Key index (1..10), or null for built-in Proofread/other requests. */
    val customKeyIndex: Int? = null,
    val model: String,
    /** The Thinking Level requested by user/config (e.g. "MINIMAL", "DEFAULT"). */
    val requestedThinkingLevel: String? = null,
    /** The `thinkingLevel` value actually transmitted in `thinkingConfig`, or null if omitted. */
    val sentThinkingLevel: String?,
    val durationMs: Long,
    val httpStatus: Int?,
    val promptTokens: Int?,
    val outputTokens: Int?,
    val thoughtsTokens: Int?,
    val totalTokens: Int? = null,
    val finishReason: String?,
    val attempts: Int = 1,
    val errorCategory: String?,
    val isSuccess: Boolean
)

data class GeminiDiagnosticsSummary(
    val totalCount: Int,
    val successCount: Int,
    val errorCount: Int,
    val avgSuccessDurationMs: Long?,
    val medianSuccessDurationMs: Long?,
    val minSuccessDurationMs: Long?,
    val maxSuccessDurationMs: Long?,
    val avgThoughtsTokens: Long?
)

object GeminiDiagnosticsStore {
    const val MAX_HISTORY_ENTRIES = 20
    const val PREF_HISTORY_JSON = "gemini_request_history_json"
    const val PREF_LEGACY_LAST_STATS_JSON = "gemini_last_request_stats_json"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    private var cachedHistory: List<GeminiRequestStats>? = null

    fun record(prefs: SharedPreferences?, stats: GeminiRequestStats) {
        synchronized(lock) {
            val existing = loadHistoryLocked(prefs)
            val updated = (listOf(stats) + existing).take(MAX_HISTORY_ENTRIES)
            cachedHistory = updated
            if (prefs != null) {
                runCatching {
                    prefs.edit()
                        .putString(PREF_HISTORY_JSON, json.encodeToString(updated))
                        .remove(PREF_LEGACY_LAST_STATS_JSON)
                        .apply()
                }
            }
        }
    }

    fun getHistory(prefs: SharedPreferences? = null): List<GeminiRequestStats> = synchronized(lock) {
        loadHistoryLocked(prefs)
    }

    fun getLastStats(prefs: SharedPreferences? = null): GeminiRequestStats? =
        getHistory(prefs).firstOrNull()

    fun clear(prefs: SharedPreferences? = null) {
        synchronized(lock) {
            cachedHistory = emptyList()
            prefs?.edit()
                ?.remove(PREF_HISTORY_JSON)
                ?.remove(PREF_LEGACY_LAST_STATS_JSON)
                ?.apply()
        }
    }

    /**
     * Filters [entries] by optional [customKeyIndexFilter] (use [KEY_FILTER_ALL] for all,
     * [KEY_FILTER_PROOFREAD] for built-in proofread where customKeyIndex == null, or 1..10)
     * and optional [modelFilter] (null for all models).
     */
    fun filter(
        entries: List<GeminiRequestStats>,
        customKeyIndexFilter: Int = KEY_FILTER_ALL,
        modelFilter: String? = null
    ): List<GeminiRequestStats> = entries.filter { entry ->
        val keyMatch = when (customKeyIndexFilter) {
            KEY_FILTER_ALL -> true
            KEY_FILTER_PROOFREAD -> entry.customKeyIndex == null
            else -> entry.customKeyIndex == customKeyIndexFilter
        }
        val modelMatch = modelFilter.isNullOrBlank() || entry.model == modelFilter
        keyMatch && modelMatch
    }

    fun computeSummary(entries: List<GeminiRequestStats>): GeminiDiagnosticsSummary {
        val successes = entries.filter { it.isSuccess }
        val errors = entries.size - successes.size
        val durations = successes.map { it.durationMs }.sorted()
        val avgDuration = if (durations.isNotEmpty()) durations.sum() / durations.size else null
        val medianDuration = if (durations.isNotEmpty()) {
            val mid = durations.size / 2
            if (durations.size % 2 == 1) durations[mid] else (durations[mid - 1] + durations[mid]) / 2L
        } else null
        val thoughts = entries.mapNotNull { it.thoughtsTokens }
        val avgThoughts = if (thoughts.isNotEmpty()) thoughts.sum().toLong() / thoughts.size else null

        return GeminiDiagnosticsSummary(
            totalCount = entries.size,
            successCount = successes.size,
            errorCount = errors,
            avgSuccessDurationMs = avgDuration,
            medianSuccessDurationMs = medianDuration,
            minSuccessDurationMs = durations.firstOrNull(),
            maxSuccessDurationMs = durations.lastOrNull(),
            avgThoughtsTokens = avgThoughts
        )
    }

    private fun loadHistoryLocked(prefs: SharedPreferences?): List<GeminiRequestStats> {
        cachedHistory?.let { return it }
        if (prefs == null) return emptyList()
        val rawHistory = prefs.getString(PREF_HISTORY_JSON, null)
        if (!rawHistory.isNullOrBlank()) {
            val decoded = runCatching { json.decodeFromString<List<GeminiRequestStats>>(rawHistory) }
                .getOrDefault(emptyList())
                .take(MAX_HISTORY_ENTRIES)
            cachedHistory = decoded
            return decoded
        }
        // Seamless migration from single-entry format
        val rawLegacy = prefs.getString(PREF_LEGACY_LAST_STATS_JSON, null)
        if (!rawLegacy.isNullOrBlank()) {
            val single = runCatching { json.decodeFromString<GeminiRequestStats>(rawLegacy) }.getOrNull()
            val list = if (single != null) listOf(single) else emptyList()
            cachedHistory = list
            return list
        }
        return emptyList()
    }

    const val KEY_FILTER_ALL = -1
    const val KEY_FILTER_PROOFREAD = 0
}

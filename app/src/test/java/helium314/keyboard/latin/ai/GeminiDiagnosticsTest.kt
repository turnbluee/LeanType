/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiDiagnosticsTest {

    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("gemini_diag_test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        GeminiDiagnosticsStore.clear(prefs)
    }

    private fun entry(
        ts: Long,
        keyIndex: Int? = 1,
        model: String = "gemini-helium",
        durationMs: Long = 1000L,
        thoughtsTokens: Int? = 0,
        isSuccess: Boolean = true
    ) = GeminiRequestStats(
        timestampMs = ts,
        customKeyIndex = keyIndex,
        model = model,
        requestedThinkingLevel = "MINIMAL",
        sentThinkingLevel = "MINIMAL",
        durationMs = durationMs,
        httpStatus = if (isSuccess) 200 else 503,
        promptTokens = 100,
        outputTokens = 10,
        thoughtsTokens = thoughtsTokens,
        totalTokens = 110 + (thoughtsTokens ?: 0),
        finishReason = if (isSuccess) "STOP" else null,
        attempts = 1,
        errorCategory = if (isSuccess) null else "SERVER_ERROR_5XX",
        isSuccess = isSuccess
    )

    @Test
    fun ringBufferKeepsLatest20EntriesAndEvictsOldest() {
        for (i in 1..25) {
            GeminiDiagnosticsStore.record(prefs, entry(ts = i.toLong(), durationMs = i * 100L))
        }
        val history = GeminiDiagnosticsStore.getHistory(prefs)
        assertEquals(20, history.size)
        // Newest first
        assertEquals(25L, history.first().timestampMs)
        assertEquals(6L, history.last().timestampMs)
    }

    @Test
    fun summaryComputesCountsAvgMedianMinMaxAndAvgThoughts() {
        val entries = listOf(
            entry(1L, durationMs = 1000L, thoughtsTokens = 0, isSuccess = true),
            entry(2L, durationMs = 2000L, thoughtsTokens = 20, isSuccess = true),
            entry(3L, durationMs = 4000L, thoughtsTokens = 40, isSuccess = true),
            entry(4L, durationMs = 9000L, thoughtsTokens = null, isSuccess = false)
        )
        val summary = GeminiDiagnosticsStore.computeSummary(entries)
        assertEquals(4, summary.totalCount)
        assertEquals(3, summary.successCount)
        assertEquals(1, summary.errorCount)
        assertEquals(2333L, summary.avgSuccessDurationMs)
        assertEquals(2000L, summary.medianSuccessDurationMs)
        assertEquals(1000L, summary.minSuccessDurationMs)
        assertEquals(4000L, summary.maxSuccessDurationMs)
        assertEquals(20L, summary.avgThoughtsTokens)

        // Even number of successes -> average of two middle elements
        val evenSummary = GeminiDiagnosticsStore.computeSummary(
            listOf(entry(1L, durationMs = 1000L), entry(2L, durationMs = 3000L))
        )
        assertEquals(2000L, evenSummary.medianSuccessDurationMs)

        // Empty -> null metrics
        val emptySummary = GeminiDiagnosticsStore.computeSummary(emptyList())
        assertEquals(0, emptySummary.totalCount)
        assertNull(emptySummary.avgSuccessDurationMs)
    }

    @Test
    fun filterByCustomKeyAndModelWorks() {
        val entries = listOf(
            entry(1L, keyIndex = null, model = "gemini-helium"),
            entry(2L, keyIndex = 1, model = "gemini-helium"),
            entry(3L, keyIndex = 2, model = "gemini-3.6-flash"),
            entry(4L, keyIndex = 2, model = "gemini-helium")
        )
        assertEquals(4, GeminiDiagnosticsStore.filter(entries).size)
        assertEquals(1, GeminiDiagnosticsStore.filter(entries, customKeyIndexFilter = GeminiDiagnosticsStore.KEY_FILTER_PROOFREAD).size)
        assertEquals(2, GeminiDiagnosticsStore.filter(entries, customKeyIndexFilter = 2).size)
        assertEquals(1, GeminiDiagnosticsStore.filter(entries, customKeyIndexFilter = 2, modelFilter = "gemini-3.6-flash").size)
        assertEquals(3, GeminiDiagnosticsStore.filter(entries, modelFilter = "gemini-helium").size)
    }

    @Test
    fun concurrentRecordingIsThreadSafeAndCapsAt20() {
        val pool = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(24)
        for (i in 1..24) {
            pool.execute {
                GeminiDiagnosticsStore.record(prefs, entry(ts = i.toLong()))
                latch.countDown()
            }
        }
        latch.await()
        pool.shutdown()

        val history = GeminiDiagnosticsStore.getHistory(prefs)
        assertEquals(20, history.size)
        assertTrue(history.all { it.timestampMs in 1L..24L })
    }
}

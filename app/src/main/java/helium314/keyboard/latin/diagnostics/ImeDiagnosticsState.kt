// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.diagnostics

import helium314.keyboard.latin.inputlogic.SpaceState
import org.json.JSONObject

/**
 * Snapshot of real internal LeanType state fields (InputLogic, WordComposer, RichInputConnection)
 * captured before/after key operations without mutating any state or issuing IPC queries.
 *
 * Units note:
 * - [wordCodePointCount] uses WordComposer.size() (code points).
 * - [wordUtf16Len], [expectedSelStart], [expectedSelEnd], [reportedSelStart], [composingTextUtf16Len],
 *   and [committedCacheUtf16Len] use UTF-16 code units matching Android InputConnection offsets.
 */
data class InternalStateSnapshot(
    val isComposingWord: Boolean,
    val wordCodePointCount: Int,
    val wordUtf16Len: Int,
    val isBatchMode: Boolean,
    val isResumed: Boolean,
    val cursorPosInWord: Int,
    val isComposingBatchMode: Boolean,
    val spaceState: Int,
    val expectedSelStart: Int,
    val expectedSelEnd: Int,
    val reportedSelStart: Int,
    val composingTextUtf16Len: Int,
    val committedCacheUtf16Len: Int,
    val inferredComposingStart: Int,
    val nestLevel: Int,
    val pendingInFlightDeletions: Int,
    val swipeSelectionEnd: Int,
    val deletingSwipedSelection: Boolean,
    val autoCorrectionIndicatorOn: Boolean,
    val hasDeletedSwipe: Boolean,
    val lastComposedCanRevert: Boolean,
    val lastComposedPickedOverTyped: Boolean,
    val lastComposedCommittedLen: Int,
    val resumedWordStart: Int,
    val resumedWordEnd: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("mWordComposer.isComposingWord", isComposingWord)
        put("mWordComposer.codePoints", wordCodePointCount)
        put("mWordComposer.utf16Len", wordUtf16Len)
        put("mWordComposer.isBatchMode", isBatchMode)
        put("mWordComposer.isResumed", isResumed)
        put("mWordComposer.cursorPos", cursorPosInWord)
        put("isComposingBatchMode", isComposingBatchMode)
        put("mSpaceState", spaceStateName(spaceState))
        put("mExpectedSelStart", expectedSelStart)
        put("mExpectedSelEnd", expectedSelEnd)
        put("mReportedSelStart", reportedSelStart)
        put("mComposingText.utf16Len", composingTextUtf16Len)
        put("mCommittedCache.utf16Len", committedCacheUtf16Len)
        put("inferredComposingStart", inferredComposingStart)
        put("mNestLevel", nestLevel)
        put("mPendingInFlightDeletions", pendingInFlightDeletions)
        put("swipeSelectionEnd", swipeSelectionEnd)
        if (deletingSwipedSelection) put("mDeletingSwipedSelection", true)
        if (autoCorrectionIndicatorOn) put("mIsAutoCorrectionIndicatorOn", true)
        if (hasDeletedSwipe) put("hasDeletedSwipe", true)
        if (lastComposedCanRevert || lastComposedCommittedLen > 0) {
            put("mLastComposedWord.canRevert", lastComposedCanRevert)
            put("mLastComposedWord.pickedOverTyped", lastComposedPickedOverTyped)
            put("mLastComposedWord.committedLen", lastComposedCommittedLen)
        }
        if (resumedWordStart >= 0 || resumedWordEnd >= 0) {
            put("mResumedWordStart", resumedWordStart)
            put("mResumedWordEnd", resumedWordEnd)
        }
    }

    companion object {
        fun spaceStateName(spaceState: Int): String = when (spaceState) {
            SpaceState.NONE -> "NONE"
            SpaceState.DOUBLE -> "DOUBLE"
            SpaceState.SWAP_PUNCTUATION -> "SWAP_PUNCTUATION"
            SpaceState.WEAK -> "WEAK"
            SpaceState.PHANTOM -> "PHANTOM"
            SpaceState.KEPT_BY_SWIPE -> "KEPT_BY_SWIPE"
            else -> "UNKNOWN($spaceState)"
        }
    }
}

data class RecordingUiState(
    val enabled: Boolean = false,
    val recording: Boolean = false,
    val level: DiagnosticLevel = DiagnosticLevel.PASSIVE,
    val scenario: DiagnosticScenario = DiagnosticScenario.BUG_01,
    val customLabel: String = "",
    val packageFilter: String? = ImeDiagnosticsSettings.DEFAULT_TARGET_PACKAGE,
    val includeTextSnippets: Boolean = false,
    val activeSessionId: String? = null,
    val activeSessionFileName: String? = null,
    val eventCount: Int = 0,
    val droppedEvents: Int = 0,
    val remainingSeconds: Int = 0,
    val waitingForEditor: Boolean = false,
    val blockedSensitiveField: Boolean = false,
    val currentPackageMatched: Boolean = false,
    val lastStopReason: String? = null
)

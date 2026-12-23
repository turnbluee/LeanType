// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.diagnostics.ControllableFakeInputConnection
import helium314.keyboard.latin.diagnostics.ImeDiagnosticsRecorder
import helium314.keyboard.latin.diagnostics.ShadowDiagInputMethodService
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Regression tests directly reproducing the real Samsung Galaxy S25 Ultra / Firefox 162 /
 * Antigravity ProseMirror diagnostic traces for BUG-01, BUG-02, and BUG-03.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    shadows = [
        ShadowLocaleManagerCompat::class,
        ShadowInputMethodManager2::class,
        ShadowDiagInputMethodService::class,
        ShadowKeyboardSwitcher::class,
        ShadowFacilitator2::class,
    ]
)
class WebEditorInputFixesTest {
    private lateinit var context: Context
    private lateinit var latinIME: LatinIME
    private lateinit var fakeIc: WebFixFakeInputConnection

    /** Extends ControllableFakeInputConnection with Firefox/GeckoView edge-case behaviors. */
    class WebFixFakeInputConnection : ControllableFakeInputConnection() {
        var ignoreOutOfBoundsSetSelection: Boolean = false
        var ignoreAllSetSelection: Boolean = false
        var commitTextsSent = mutableListOf<String>()
        var finishComposingCount: Int = 0
        var delKeyDownCount: Int = 0

        override fun commitText(cs: CharSequence, newCursorPosition: Int): Boolean {
            commitTextsSent.add(cs.toString())
            return super.commitText(cs, newCursorPosition)
        }

        override fun finishComposingText(): Boolean {
            finishComposingCount++
            return super.finishComposingText()
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            if (ignoreAllSetSelection) {
                callTrace.add("setSelection($start,$end)->ignored")
                return true
            }
            if (ignoreOutOfBoundsSetSelection && (start < 0 || end > text.length || start > text.length)) {
                callTrace.add("setSelection($start,$end)->ignored_oob(len:${text.length})")
                return true
            }
            return super.setSelection(start, end)
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_DEL) {
                delKeyDownCount++
            }
            return super.sendKeyEvent(event)
        }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            "${BuildConfig.APPLICATION_ID}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        ImeDiagnosticsRecorder.resetForTest()
        context.prefs().edit().putBoolean(Settings.PREF_DELETE_SWIPE_WORD_BY_WORD, true).commit()

        fakeIc = WebFixFakeInputConnection()
        ShadowDiagInputMethodService.fakeIc = fakeIc
        ShadowDiagInputMethodService.editorInfo = firefoxEditorInfo()

        latinIME = Robolectric.setupService(LatinIME::class.java)
        startEditorSession(ShadowDiagInputMethodService.editorInfo)
    }

    @After
    fun tearDown() {
        ImeDiagnosticsRecorder.resetForTest()
        context.prefs().edit().remove(Settings.PREF_DELETE_SWIPE_WORD_BY_WORD).commit()
    }

    private fun firefoxEditorInfo(
        pkg: String = "org.mozilla.firefox",
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
    ) = EditorInfo().apply {
        packageName = pkg
        this.inputType = inputType
        imeOptions = EditorInfo.IME_ACTION_NONE
        initialSelStart = fakeIc.selectionStart
        initialSelEnd = fakeIc.selectionEnd
    }

    private fun startEditorSession(ei: EditorInfo, restarting: Boolean = false) {
        ShadowDiagInputMethodService.editorInfo = ei
        latinIME.onStartInput(ei, restarting)
        latinIME.onStartInputInternal(ei, restarting)
        latinIME.onStartInputView(ei, restarting)
        latinIME.onStartInputViewInternal(ei, restarting)
    }

    private fun glideWord(word: String) {
        val sv = Settings.getValues()
        latinIME.mInputLogic.onStartBatchInput(sv, latinIME.keyboardSwitcher, latinIME.mHandler)
        val info = SuggestedWordInfo(
            word, "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_TYPED,
            Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE
        )
        val sw = SuggestedWords(
            ArrayList(listOf(info)), null, info, false, false, false,
            SuggestedWords.INPUT_STYLE_TAIL_BATCH, 1
        )
        latinIME.mInputLogic.onUpdateTailBatchInputCompleted(sv, sw, latinIME.keyboardSwitcher)
    }

    private fun typeChar(c: Char) {
        val sv = Settings.getValues()
        val ev = Event.createSoftwareKeypressEvent(
            c.code, Event.NOT_A_KEY_CODE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false
        )
        latinIME.mInputLogic.onCodeInput(sv, ev, 0, latinIME.mHandler)
    }

    private fun pressSpace() {
        val sv = Settings.getValues()
        val ev = Event.createSoftwareKeypressEvent(
            Constants.CODE_SPACE, Constants.CODE_SPACE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false
        )
        latinIME.mInputLogic.onCodeInput(sv, ev, 0, latinIME.mHandler)
    }

    private fun pressBackspace() {
        val sv = Settings.getValues()
        val ev = Event.createSoftwareKeypressEvent(
            Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false
        )
        latinIME.mInputLogic.onCodeInput(sv, ev, 0, latinIME.mHandler)
    }

    // -------------------------------------------------------------------------
    // BUG-01: Transient +1 composing overshoot, drifted exp, and web-reclaim
    // -------------------------------------------------------------------------

    @Test
    fun bug01a_webTransientOvershootPreservesBatchModeAndWholeWordBackspace() {
        fakeIc.setState("\n", selS = 1, selE = 1)
        startEditorSession(firefoxEditorInfo())

        glideWord("привет!")
        assertEquals("\nпривет!", fakeIc.text)
        assertTrue(latinIME.mInputLogic.wordComposer.isBatchMode())

        // Exact Firefox/Antigravity 1ms transient overshoot: new=[9,9] with intact composingSpan=[1,8],
        // followed 1ms later by settled new=[8,8], composingSpan=[1,8].
        latinIME.onUpdateSelection(1, 1, 9, 9, 1, 8)
        latinIME.onUpdateSelection(9, 9, 8, 8, 1, 8)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))

        assertTrue(latinIME.mInputLogic.wordComposer.isComposingWord())
        assertTrue(latinIME.mInputLogic.wordComposer.isBatchMode(), "Batch mode must survive transient +1 overshoot")
        assertFalse(latinIME.mInputLogic.wordComposer.isResumed())
        assertEquals(8, latinIME.mInputLogic.connection.expectedSelectionStart)

        // Single Backspace must delete the whole swiped word, not 1 character
        pressBackspace()
        assertEquals("\n", fakeIc.text)
    }

    @Test
    fun bug01b_webTransientOvershootAndNonOvershootWithDriftedExpectedSelection() {
        // Exact 290a72 trace: empty Antigravity root <p> has "\n" at index 1,
        // user pressed extra Backspace so mExpectedSel drifted to [0,0] while editor stayed at 1.
        fakeIc.setState("\n", selS = 1, selE = 1)
        startEditorSession(firefoxEditorInfo())
        latinIME.mInputLogic.connection.syncExpectedSelection(0, 0)

        glideWord("привет")
        // mExpectedSel is now [6,6] while actual buffer is "\nпривет" with composingSpan=[1,7]
        assertEquals(6, latinIME.mInputLogic.connection.expectedSelectionStart)

        // Case 1: Firefox overshoots to [8,8] (exp + 2!) with intact composingSpan=[1,7], then settles to [7,7]
        latinIME.onUpdateSelection(1, 1, 8, 8, 1, 7)
        latinIME.onUpdateSelection(8, 8, 7, 7, 1, 7)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))

        assertTrue(latinIME.mInputLogic.wordComposer.isBatchMode())
        assertEquals(7, latinIME.mInputLogic.connection.expectedSelectionStart)
        pressBackspace()
        assertEquals("\n", fakeIc.text)

        // Case 2: Non-overshoot settled callback [1,1] -> [7,7] with drifted exp=[6,6]
        fakeIc.setState("\n", selS = 1, selE = 1)
        latinIME.mInputLogic.connection.syncExpectedSelection(0, 0)
        glideWord("привет")
        latinIME.onUpdateSelection(1, 1, 7, 7, 1, 7)
        assertTrue(latinIME.mInputLogic.wordComposer.isBatchMode())
        assertEquals(7, latinIME.mInputLogic.connection.expectedSelectionStart)
        pressBackspace()
        assertEquals("\n", fakeIc.text)
    }

    @Test
    fun bug01c_genuineUserTapPastComposingEndIsNotSwallowed() {
        // Type "abc" -> composing [0,3] inside "abc world"
        fakeIc.setState(" world", selS = 0, selE = 0)
        startEditorSession(firefoxEditorInfo())
        "abc".forEach { typeChar(it) }
        // Settled callback clears mExpectingWebComposingSelectionUpdate
        latinIME.onUpdateSelection(2, 2, 3, 3, 0, 3)
        assertTrue(latinIME.mInputLogic.wordComposer.isComposingWord())

        // Genuine user tap from index 3 to index 4 (composingSpanEnd + 1) MUST reset composing
        fakeIc.selectionStart = 4
        fakeIc.selectionEnd = 4
        latinIME.onUpdateSelection(3, 3, 4, 4, 0, 3)
        assertFalse(latinIME.mInputLogic.wordComposer.isComposingWord(), "Genuine user tap past word end must reset composing")
        assertEquals(4, latinIME.mInputLogic.connection.expectedSelectionStart)
    }

    @Test
    fun bug01d_markdownPrefixShrinkWebReclaimKeepsExactRangeAndBatchMode() {
        // Exact d613e2 [040..067] trace: "\n1. " (len 4) + glide "привет!" (len 7 -> exp=[11,11]),
        // Antigravity converts "\n1. привет!" -> "\n\nпривет!" (len 9) and drops composingSpan=[-1,-1].
        fakeIc.setState("\n1. ", selS = 4, selE = 4)
        startEditorSession(firefoxEditorInfo())

        glideWord("привет!")
        assertEquals(11, latinIME.mInputLogic.connection.expectedSelectionStart)

        // Editor rewrote "\n1. привет!" -> "\n\nпривет!" (len 9, composing dropped)
        fakeIc.setState("\n\nпривет!", selS = 9, selE = 9, compS = -1, compE = -1)
        // First callback [4,4]->[10,10] (monotonic catchup < exp 11), then settled [10,10]->[9,9] with composingSpan=[-1,-1]
        latinIME.onUpdateSelection(4, 4, 10, 10, -1, -1)
        latinIME.onUpdateSelection(10, 10, 9, 9, -1, -1)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))

        // Web reclaim must set exact composing region [2,9] (NOT [4,9]), keep mComposingText, and preserve batch mode
        assertEquals(2, fakeIc.composingStart)
        assertEquals(9, fakeIc.composingEnd)
        assertEquals(7, latinIME.mInputLogic.connection.composingTextLength)
        assertTrue(latinIME.mInputLogic.wordComposer.isComposingWord())
        assertTrue(latinIME.mInputLogic.wordComposer.isBatchMode(), "Batch mode must survive web-reclaim + 200ms timer")
        assertFalse(latinIME.mInputLogic.wordComposer.isResumed())

        // Single Backspace must still delete the whole swiped word
        pressBackspace()
        assertEquals("\n\n", fakeIc.text)
    }

    // -------------------------------------------------------------------------
    // BUG-02: Unchanged word commit uses finishComposingText() in web editors
    // -------------------------------------------------------------------------

    @Test
    fun bug02a_unchangedWordCommitInWebEditorUsesFinishComposingNotCommitText() {
        fakeIc.setState("\n\n", selS = 2, selE = 2)
        startEditorSession(firefoxEditorInfo())

        // (i) Normal typing in list item + Space
        "привет".forEach { typeChar(it) }
        fakeIc.commitTextsSent.clear()
        fakeIc.finishComposingCount = 0

        pressSpace()
        assertEquals("\n\nпривет ", fakeIc.text)
        assertTrue(fakeIc.finishComposingCount >= 1, "Unchanged web word must close via finishComposingText()")
        assertEquals(listOf(" "), fakeIc.commitTextsSent, "Only Space should be committed via commitText, never re-committing unchanged word")

        // (ii) Resumed word via setComposingRegion (exact BUG-02 trigger from 05ec53 [089, 909], ca4c7e [199, 527]) + Space.
        // Uses Latin word because Robolectric's default subtype is en_US (SCRIPT_LATIN) and
        // restartSuggestionsOnWordTouchedByCursor validates ScriptUtils.isLetterPartOfScript.
        fakeIc.setState("\n\nhello", selS = 7, selE = 7, compS = -1, compE = -1)
        startEditorSession(firefoxEditorInfo())
        latinIME.mInputLogic.restartSuggestionsOnWordTouchedByCursor(Settings.getValues())
        assertTrue(latinIME.mInputLogic.wordComposer.isResumed())
        assertEquals(2, fakeIc.composingStart)
        assertEquals(7, fakeIc.composingEnd)

        fakeIc.commitTextsSent.clear()
        fakeIc.finishComposingCount = 0
        pressSpace()

        assertEquals("\n\nhello ", fakeIc.text)
        assertTrue(fakeIc.finishComposingCount >= 1)
        assertEquals(listOf(" "), fakeIc.commitTextsSent, "Resumed unchanged word inside <li> must NOT trigger commitText replacement")
    }

    @Test
    fun bug02b_changedWordAutocorrectOrPickInWebEditorStillUsesCommitText() {
        fakeIc.setState("\n\n", selS = 2, selE = 2)
        startEditorSession(firefoxEditorInfo())

        "wrld".forEach { typeChar(it) }
        fakeIc.commitTextsSent.clear()

        val pickInfo = SuggestedWordInfo(
            "world", "", SuggestedWordInfo.MAX_SCORE, SuggestedWordInfo.KIND_CORRECTION,
            Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE
        )
        latinIME.mInputLogic.onPickSuggestionManually(
            Settings.getValues(), pickInfo, 0, latinIME.mHandler
        )

        assertTrue(fakeIc.commitTextsSent.contains("world"), "Changed word must still commit via commitText")
        assertTrue(fakeIc.text.startsWith("\n\nworld"))
    }

    // -------------------------------------------------------------------------
    // BUG-03: Delete swipe out-of-bounds clamping, >2000 chars, pre-selection, fallback
    // -------------------------------------------------------------------------

    @Test
    fun bug03a_deleteSwipeClampsOutOfBoundsExpectedEndAfterSilentPrefixShrink() {
        // Exact 05ec53 [089..125] trace: buffer is "\nпривет " (len 8),
        // but expectedSelection drifted to [9,9] (out of bounds by +1).
        fakeIc.setState("\nпривет ", selS = 8, selE = 8)
        fakeIc.ignoreOutOfBoundsSetSelection = true
        startEditorSession(firefoxEditorInfo())
        latinIME.mInputLogic.connection.syncExpectedSelection(9, 9)

        latinIME.keyboardActionListener.onMoveDeletePointer(-1, 0)
        latinIME.keyboardActionListener.onUpWithDeletePointerActive()

        // Must clamp anchor to 8, select [1,8] (NOT [2,9]), and delete via commitText("") without KEYCODE_DEL
        assertEquals("\n", fakeIc.text)
        assertEquals(0, fakeIc.delKeyDownCount)
        assertEquals(1, latinIME.mInputLogic.connection.expectedSelectionStart)
        assertEquals(1, latinIME.mInputLogic.connection.expectedSelectionEnd)
    }

    @Test
    fun bug03b_deleteSwipeDoesNotClampInLongEditorOver2000Chars() {
        val prefix = "a".repeat(2500) + " "
        val full = prefix + "hello"
        fakeIc.setState(full, selS = full.length, selE = full.length)
        startEditorSession(firefoxEditorInfo())

        latinIME.keyboardActionListener.onMoveDeletePointer(-1, 0)
        latinIME.keyboardActionListener.onUpWithDeletePointerActive()

        assertEquals(prefix, fakeIc.text)
        assertEquals(2501, latinIME.mInputLogic.connection.expectedSelectionStart)
        assertEquals(0, fakeIc.delKeyDownCount)
    }

    @Test
    fun bug03c_deleteSwipePreservesPreExistingSelectionEnd() {
        fakeIc.setState("Hello how are yuo", selS = 14, selE = 17)
        startEditorSession(firefoxEditorInfo())

        latinIME.keyboardActionListener.onMoveDeletePointer(-1, 0)
        latinIME.keyboardActionListener.onUpWithDeletePointerActive()

        assertEquals("Hello how ", fakeIc.text)
        assertEquals(0, fakeIc.delKeyDownCount)
    }

    @Test
    fun bug03d_deleteSwipeIgnoredSetSelectionFallbackDoesNotDriftExpectedSelection() {
        context.prefs().edit().putBoolean(Settings.PREF_DELETE_SWIPE_WORD_BY_WORD, false).commit()
        fakeIc.setState("Hello how are you", selS = 17, selE = 17)
        fakeIc.ignoreAllSetSelection = true
        startEditorSession(firefoxEditorInfo())

        latinIME.keyboardActionListener.onMoveDeletePointer(-3, 0)
        latinIME.keyboardActionListener.onUpWithDeletePointerActive()

        // Editor ignored setSelection so fallback KEYCODE_DEL deletes 1 char (17 -> 16),
        // and expectedSelection must track 16 (NOT collapse to swipe start 14!).
        assertEquals(1, fakeIc.delKeyDownCount)
        assertEquals("Hello how are yo", fakeIc.text)
        assertEquals(16, latinIME.mInputLogic.connection.expectedSelectionStart)
        assertEquals(16, latinIME.mInputLogic.connection.expectedSelectionEnd)
    }
}

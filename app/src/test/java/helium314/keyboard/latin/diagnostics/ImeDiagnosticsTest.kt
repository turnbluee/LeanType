// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.diagnostics

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Handler
import android.text.InputType
import android.text.SpannableString
import android.text.style.SuggestionSpan
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.ShadowFacilitator2
import helium314.keyboard.latin.ShadowKeyboardSwitcher
import helium314.keyboard.latin.SuggestedWords
import helium314.keyboard.latin.SuggestedWords.SuggestedWordInfo
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.time.Duration
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Controllable FakeInputConnection for testing all 8 editor scenarios from Section 13
 * plus strict zero-behavior-alteration equivalence between Diagnostics OFF and Passive mode.
 */
open class ControllableFakeInputConnection : InputConnection {
    var text: String = ""
    var selectionStart: Int = 0
    var selectionEnd: Int = 0
    var composingStart: Int = -1
    var composingEnd: Int = -1

    /** Scenario toggles */
    var ignoreMutationsReturnTrue: Boolean = false
    var dropComposingOnSet: Boolean = false
    var collapseSelectionOnSetSelection: Boolean = false
    var setComposingRegionReturnValue: Boolean = true
    var autoDispatchSelectionUpdate: ((oldS: Int, oldE: Int, newS: Int, newE: Int, cs: Int, ce: Int) -> Unit)? = null

    val callTrace = mutableListOf<String>()

    fun clearTrace() = callTrace.clear()

    fun setState(newText: String, selS: Int = newText.length, selE: Int = selS, compS: Int = -1, compE: Int = -1) {
        text = newText
        selectionStart = selS
        selectionEnd = selE
        composingStart = compS
        composingEnd = compE
    }

    override fun beginBatchEdit(): Boolean {
        callTrace.add("beginBatchEdit()->true")
        return true
    }

    override fun endBatchEdit(): Boolean {
        callTrace.add("endBatchEdit()->true")
        return true
    }

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
        val safeEnd = selectionStart.coerceIn(0, text.length)
        val safeStart = (safeEnd - n).coerceAtLeast(0)
        val res = text.substring(safeStart, safeEnd)
        callTrace.add("getTextBeforeCursor($n,$flags)->len:${res.length}")
        return res
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence {
        val safeStart = selectionEnd.coerceIn(0, text.length)
        val safeEnd = (safeStart + n).coerceAtMost(text.length)
        val res = text.substring(safeStart, safeEnd)
        callTrace.add("getTextAfterCursor($n,$flags)->len:${res.length}")
        return res
    }

    override fun getSelectedText(flags: Int): CharSequence? {
        val res = if (selectionStart == selectionEnd) null
        else text.substring(minOf(selectionStart, selectionEnd).coerceIn(0, text.length), maxOf(selectionStart, selectionEnd).coerceIn(0, text.length))
        callTrace.add("getSelectedText($flags)->${res?.length ?: "null"}")
        return res
    }

    override fun setComposingText(cs: CharSequence, newCursorPosition: Int): Boolean {
        callTrace.add("setComposingText(len:${cs.length},pos:$newCursorPosition)->true")
        if (ignoreMutationsReturnTrue) return true
        val oldS = selectionStart
        val oldE = selectionEnd
        val replaceStart = if (composingStart >= 0 && composingEnd >= composingStart) composingStart else minOf(selectionStart, selectionEnd)
        val replaceEnd = if (composingStart >= 0 && composingEnd >= composingStart) composingEnd else maxOf(selectionStart, selectionEnd)
        val safeStart = replaceStart.coerceIn(0, text.length)
        val safeEnd = replaceEnd.coerceIn(safeStart, text.length)
        text = text.substring(0, safeStart) + cs.toString() + text.substring(safeEnd)
        selectionStart = safeStart + cs.length
        selectionEnd = selectionStart
        if (dropComposingOnSet) {
            composingStart = -1
            composingEnd = -1
        } else {
            composingStart = safeStart
            composingEnd = safeStart + cs.length
        }
        autoDispatchSelectionUpdate?.invoke(oldS, oldE, selectionStart, selectionEnd, composingStart, composingEnd)
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        callTrace.add("setComposingRegion($start,$end)->$setComposingRegionReturnValue")
        if (ignoreMutationsReturnTrue) return setComposingRegionReturnValue
        if (setComposingRegionReturnValue) {
            composingStart = start.coerceIn(0, text.length)
            composingEnd = end.coerceIn(composingStart, text.length)
        }
        return setComposingRegionReturnValue
    }

    override fun finishComposingText(): Boolean {
        callTrace.add("finishComposingText()->true")
        if (!ignoreMutationsReturnTrue) {
            composingStart = -1
            composingEnd = -1
        }
        return true
    }

    override fun commitText(cs: CharSequence, newCursorPosition: Int): Boolean {
        callTrace.add("commitText(len:${cs.length},pos:$newCursorPosition)->true")
        if (ignoreMutationsReturnTrue) return true
        val oldS = selectionStart
        val oldE = selectionEnd
        val replaceStart = if (composingStart >= 0 && composingEnd >= composingStart) composingStart else minOf(selectionStart, selectionEnd)
        val replaceEnd = if (composingStart >= 0 && composingEnd >= composingStart) composingEnd else maxOf(selectionStart, selectionEnd)
        val safeStart = replaceStart.coerceIn(0, text.length)
        val safeEnd = replaceEnd.coerceIn(safeStart, text.length)
        text = text.substring(0, safeStart) + cs.toString() + text.substring(safeEnd)
        selectionStart = safeStart + cs.length
        selectionEnd = selectionStart
        composingStart = -1
        composingEnd = -1
        autoDispatchSelectionUpdate?.invoke(oldS, oldE, selectionStart, selectionEnd, -1, -1)
        return true
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        callTrace.add("setSelection($start,$end)->true")
        if (ignoreMutationsReturnTrue) return true
        val oldS = selectionStart
        val oldE = selectionEnd
        val safeS = start.coerceIn(0, text.length)
        val safeE = end.coerceIn(0, text.length)
        if (collapseSelectionOnSetSelection) {
            selectionStart = safeS
            selectionEnd = safeS
        } else {
            selectionStart = safeS
            selectionEnd = safeE
        }
        autoDispatchSelectionUpdate?.invoke(oldS, oldE, selectionStart, selectionEnd, composingStart, composingEnd)
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        callTrace.add("deleteSurroundingText($beforeLength,$afterLength)->true")
        if (ignoreMutationsReturnTrue) return true
        val oldS = selectionStart
        val oldE = selectionEnd
        val delStart = (selectionStart - beforeLength).coerceAtLeast(0)
        val delEnd = (selectionEnd + afterLength).coerceAtMost(text.length)
        text = text.substring(0, delStart) + text.substring(delEnd)
        selectionStart = delStart
        selectionEnd = delStart
        composingStart = -1
        composingEnd = -1
        autoDispatchSelectionUpdate?.invoke(oldS, oldE, selectionStart, selectionEnd, -1, -1)
        return true
    }

    override fun sendKeyEvent(event: KeyEvent): Boolean {
        callTrace.add("sendKeyEvent(a:${event.action},k:${event.keyCode})->true")
        if (ignoreMutationsReturnTrue || event.action != KeyEvent.ACTION_DOWN) return true
        if (event.keyCode == KeyEvent.KEYCODE_DEL) {
            val oldS = selectionStart
            val oldE = selectionEnd
            if (selectionStart != selectionEnd) {
                val s = minOf(selectionStart, selectionEnd).coerceIn(0, text.length)
                val e = maxOf(selectionStart, selectionEnd).coerceIn(s, text.length)
                text = text.substring(0, s) + text.substring(e)
                selectionStart = s
                selectionEnd = s
            } else if (selectionStart > 0) {
                text = text.substring(0, selectionStart - 1) + text.substring(selectionStart)
                selectionStart -= 1
                selectionEnd = selectionStart
            }
            composingStart = -1
            composingEnd = -1
            autoDispatchSelectionUpdate?.invoke(oldS, oldE, selectionStart, selectionEnd, -1, -1)
        }
        return true
    }

    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText {
        callTrace.add("getExtractedText($flags)->len:${text.length}")
        return ExtractedText().also {
            it.text = text
            it.startOffset = 0
            it.selectionStart = selectionStart
            it.selectionEnd = selectionEnd
        }
    }

    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
        callTrace.add("requestCursorUpdates($cursorUpdateMode)->true")
        return true
    }

    override fun performContextMenuAction(id: Int): Boolean {
        callTrace.add("performContextMenuAction($id)->false")
        return false
    }

    override fun performEditorAction(editorAction: Int): Boolean = true
    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = true
    override fun getCursorCapsMode(reqModes: Int): Int = 0
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean = false
    override fun commitCompletion(text: CompletionInfo?): Boolean = false
    override fun clearMetaKeyStates(states: Int): Boolean = false
    override fun reportFullscreenMode(enabled: Boolean): Boolean = false
    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean = false
    override fun getHandler(): Handler? = null
    override fun closeConnection() = Unit
    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean = false
}

@Implements(InputMethodService::class)
class ShadowDiagInputMethodService {
    companion object {
        var fakeIc: ControllableFakeInputConnection = ControllableFakeInputConnection()
        var editorInfo: EditorInfo = EditorInfo().apply {
            packageName = "org.mozilla.firefox"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        }
    }

    @Implementation
    fun getCurrentInputEditorInfo(): EditorInfo = editorInfo

    @Implementation
    fun getCurrentInputConnection(): InputConnection = fakeIc

    @Implementation
    fun isInputViewShown(): Boolean = true
}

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
class ImeDiagnosticsTest {
    private lateinit var context: Context
    private lateinit var latinIME: LatinIME
    private lateinit var fakeIc: ControllableFakeInputConnection

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(
            "${BuildConfig.APPLICATION_ID}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
        )
        ImeDiagnosticsRecorder.resetForTest()
        ImeDiagnosticsRecorder.setSyncWriteForTest(false)
        ImeDiagnosticsExporter.clearAllSessions(context)

        fakeIc = ControllableFakeInputConnection()
        ShadowDiagInputMethodService.fakeIc = fakeIc
        ShadowDiagInputMethodService.editorInfo = firefoxEditorInfo()

        latinIME = Robolectric.setupService(LatinIME::class.java)
        startEditorSession(ShadowDiagInputMethodService.editorInfo)
    }

    @After
    fun tearDown() {
        ImeDiagnosticsRecorder.resetForTest()
        ImeDiagnosticsExporter.clearAllSessions(context)
        context.prefs().edit().remove(Settings.PREF_DELETE_SWIPE_WORD_BY_WORD).commit()
    }

    private fun firefoxEditorInfo(
        inputType: Int = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
        pkg: String = "org.mozilla.firefox",
        imeOpts: Int = EditorInfo.IME_ACTION_NONE,
        privateOpts: String? = null
    ) = EditorInfo().apply {
        packageName = pkg
        this.inputType = inputType
        this.imeOptions = imeOpts
        this.privateImeOptions = privateOpts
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

    private fun gestureWord(word: String) {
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

    private fun pressBackspace() {
        val sv = Settings.getValues()
        val ev = Event.createSoftwareKeypressEvent(
            Event.NOT_A_CODE_POINT, KeyCode.DELETE, 0, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false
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

    private fun configureAndStartRecording(
        level: DiagnosticLevel = DiagnosticLevel.PASSIVE,
        scenario: DiagnosticScenario = DiagnosticScenario.BUG_01,
        customLabel: String = "",
        filterMode: PackageFilterMode = PackageFilterMode.FIREFOX_ONLY,
        customPackage: String = "org.mozilla.firefox",
        includeSnippets: Boolean = false,
        autoStopSeconds: Int = 300,
        editorInfo: EditorInfo? = ShadowDiagInputMethodService.editorInfo
    ): File {
        val s = ImeDiagnosticsSettings(
            enabled = true,
            level = level,
            scenario = scenario,
            customLabel = customLabel,
            packageFilterMode = filterMode,
            customPackageName = customPackage,
            includeTextSnippets = includeSnippets,
            autoStopSeconds = autoStopSeconds
        )
        ImeDiagnosticsRecorder.updateSettings(context, s)
        val sid = ImeDiagnosticsRecorder.startSession(context, trigger = "test", editorInfo = editorInfo)
        assertNotNull(sid)
        return File(ImeDiagnosticsRecorder.sessionsDir(context), "$sid.jsonl")
    }

    private fun stopAndReadEvents(file: File, anonymize: Boolean = false): List<JSONObject> {
        ImeDiagnosticsRecorder.stopSession("test_done")
        ImeDiagnosticsRecorder.flushPendingWrites(2000L)
        return ImeDiagnosticsExporter.readLines(file, anonymize)
            .map { JSONObject(it) }
            .filter { it.optString("recordType") == "event" }
    }

    // -------------------------------------------------------------------------
    // 1. Zero-behavior-alteration check (OFF vs PASSIVE: identical IC trace & state)
    // -------------------------------------------------------------------------

    @Test
    fun passiveModeDoesNotAlterInputConnectionTraceOrEditorText() {
        fun runSequence(recordPassive: Boolean): Pair<List<String>, String> {
            // Advance past RichInputConnection's 100ms web-editor requestCursorUpdates throttle
            // so both runs start from identical timer state.
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            fakeIc.setState("")
            fakeIc.clearTrace()
            startEditorSession(firefoxEditorInfo())
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            val sessionFile = if (recordPassive) configureAndStartRecording(level = DiagnosticLevel.PASSIVE) else null
            fakeIc.clearTrace()

            gestureWord("привет")
            pressSpace()
            gestureWord("мир")
            pressBackspace()

            val trace = fakeIc.callTrace.toList()
            val finalText = fakeIc.text
            if (sessionFile != null) {
                ImeDiagnosticsRecorder.stopSession("done")
                ImeDiagnosticsRecorder.flushPendingWrites(2000L)
            }
            return trace to finalText
        }

        val (offTrace, offText) = runSequence(recordPassive = false)
        val (passiveTrace, passiveText) = runSequence(recordPassive = true)

        assertEquals(offText, passiveText, "Editor text must be identical between OFF and Passive mode")
        assertEquals(offTrace, passiveTrace, "Passive mode must not add or change any InputConnection call")
    }

    // -------------------------------------------------------------------------
    // 2. Eight FakeInputConnection Editor Scenarios (Section 13)
    // -------------------------------------------------------------------------

    @Test
    fun scenario1_normalEditorGestureAndBackspaceDeletesWholeWord() {
        val file = configureAndStartRecording(scenario = DiagnosticScenario.CONTROL)
        gestureWord("привет")
        assertEquals("привет", fakeIc.text)
        pressBackspace()
        assertEquals("", fakeIc.text)

        val events = stopAndReadEvents(file)
        val decision = events.firstOrNull { it.optString("type") == "DELETE_DECISION" }
        assertNotNull(decision)
        assertEquals("WORD_BATCH_DELETE", decision.getJSONObject("params").optString("mode"))
    }

    @Test
    fun scenario2_composingRegionLossResetsBatchAndCausesSingleCharDelete() {
        fakeIc.dropComposingOnSet = true
        fakeIc.setComposingRegionReturnValue = false
        val file = configureAndStartRecording(scenario = DiagnosticScenario.BUG_01)

        gestureWord("привет")
        assertTrue(latinIME.mInputLogic.wordComposer.isComposingWord())
        assertTrue(latinIME.mInputLogic.wordComposer.isBatchMode())
        // Simulate a genuinely non-belated web editor DOM rewrite after gesture:
        // e.g. editor normalizes text with a trailing space (length 7) and drops composing span [-1, -1].
        fakeIc.setState("привет ", selS = 7, selE = 7, compS = -1, compE = -1)
        latinIME.onUpdateSelection(6, 6, 7, 7, -1, -1)
        // Verify composing/batch state was actually reset before pressing Backspace
        assertFalse(latinIME.mInputLogic.wordComposer.isComposingWord())
        assertFalse(latinIME.mInputLogic.wordComposer.isBatchMode())
        // Now user presses single Backspace -> deletes only 1 character instead of the whole word
        pressBackspace()

        val events = stopAndReadEvents(file)
        val selEv = events.lastOrNull { it.optString("type") == "ON_UPDATE_SELECTION" }
        assertNotNull(selEv)
        assertEquals("RESET_ENTIRE_STATE", selEv.getJSONObject("params").optString("decision"))
        assertTrue(events.any { it.optString("type") == "COMPOSING_STATE_RESET" })
        val decision = events.lastOrNull { it.optString("type") == "DELETE_DECISION" }
        assertNotNull(decision)
        assertEquals("WEB_CHARACTER_KEYCODE_DEL", decision.getJSONObject("params").optString("mode"))
        assertEquals("привет", fakeIc.text)
    }

    @Test
    fun scenario3_belatedOnUpdateSelectionIsLoggedWithExactBranch() {
        val file = configureAndStartRecording(scenario = DiagnosticScenario.BUG_01)
        gestureWord("привет")
        // Exact expected selection update arrives -> belated check returns true (exact_match)
        latinIME.onUpdateSelection(0, 0, 6, 6, 0, 6)

        val events = stopAndReadEvents(file)
        val belated = events.firstOrNull { it.optString("type") == "IC_IS_BELATED_EXPECTED_CHECK" }
        assertNotNull(belated)
        assertEquals("exact_match", belated.getJSONObject("params").optString("branch"))
        assertEquals(true, belated.optBoolean("result"))
    }

    @Test
    fun scenario4_unexpectedCursorJumpTriggersResetAndLogsDivergence() {
        fakeIc.setState("привет мир", selS = 10, selE = 10)
        startEditorSession(firefoxEditorInfo())
        val file = configureAndStartRecording(scenario = DiagnosticScenario.BUG_01)
        gestureWord("тест")
        // Editor unexpectedly jumps cursor to offset 2
        latinIME.onUpdateSelection(14, 14, 2, 2, -1, -1)

        val events = stopAndReadEvents(file)
        val selEv = events.lastOrNull { it.optString("type") == "ON_UPDATE_SELECTION" }
        assertNotNull(selEv)
        assertEquals("RESET_ENTIRE_STATE", selEv.getJSONObject("params").optString("decision"))
    }

    @Test
    fun scenario5_selectionCollapsedDuringDeleteSwipeProducesNoOpAndLogsReason() {
        context.prefs().edit().putBoolean(Settings.PREF_DELETE_SWIPE_WORD_BY_WORD, true).commit()
        fakeIc.setState("привет", selS = 6, selE = 6)
        fakeIc.collapseSelectionOnSetSelection = true
        fakeIc.autoDispatchSelectionUpdate = { oldS, oldE, newS, newE, cs, ce ->
            latinIME.onUpdateSelection(oldS, oldE, newS, newE, cs, ce)
        }
        startEditorSession(firefoxEditorInfo())
        val file = configureAndStartRecording(scenario = DiagnosticScenario.BUG_03)

        // Start delete swipe left 1 word -> FakeIC collapses selection to (0, 0) and notifies onUpdateSelection
        latinIME.keyboardActionListener.onMoveDeletePointer(-1, 0)
        latinIME.keyboardActionListener.onUpWithDeletePointerActive()

        // Word remains untouched and cursor sits at 0 (exact BUG-03 reproduction!)
        assertEquals("привет", fakeIc.text)
        assertEquals(0, fakeIc.selectionStart)

        val events = stopAndReadEvents(file)
        val swipeUp = events.firstOrNull { it.optString("type") == "DELETE_SWIPE_UP" }
        assertNotNull(swipeUp)
        assertFalse(swipeUp.getJSONObject("params").optBoolean("willDelete"))
        assertEquals("connection_hasSelection_false", swipeUp.getJSONObject("params").optString("skipReason"))
    }

    @Test
    fun scenario6_inputRestartInvalidatesPendingExtendedSnapshots() {
        val file = configureAndStartRecording(level = DiagnosticLevel.EXTENDED, scenario = DiagnosticScenario.BUG_02)
        gestureWord("привет")
        pressSpace()
        // Immediately restart input session before 50/150/300ms snapshots fire
        latinIME.onFinishInput()
        startEditorSession(firefoxEditorInfo(), restarting = true)

        // Advance Main looper past 500ms -> stale snapshots MUST NOT fire!
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

        val events = stopAndReadEvents(file)
        assertTrue(events.any { it.optString("type") == "LIFECYCLE_ON_FINISH_INPUT" })
        assertFalse(
            events.any { it.optString("type") == "EXTENDED_SNAPSHOT" },
            "Stale delayed snapshots must be cancelled on input restart"
        )
    }

    @Test
    fun scenario7_editorMutatesTextBetweenOperationsObservedByExtendedSnapshots() {
        fakeIc.setState("1. ", selS = 3, selE = 3)
        startEditorSession(firefoxEditorInfo())
        val file = configureAndStartRecording(level = DiagnosticLevel.EXTENDED, scenario = DiagnosticScenario.BUG_02)

        gestureWord("привет")
        pressSpace()
        // Simulate web editor asynchronously stripping "1. " 25ms after Space
        fakeIc.setState("привет ", selS = 7, selE = 7)

        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(350))

        val events = stopAndReadEvents(file)
        val snapshots = events.filter { it.optString("type") == "EXTENDED_SNAPSHOT" }
        assertEquals(3, snapshots.size, "Expected 50ms, 150ms, 300ms delayed snapshots")
        val firstSnapParams = snapshots.first().getJSONObject("params")
        assertEquals("ok", firstSnapParams.optString("beforeStatus"))
        assertEquals("empty", firstSnapParams.optString("afterStatus"))
        assertEquals("null", firstSnapParams.optString("selectedStatus"))
        assertEquals(7, firstSnapParams.getJSONObject("beforeCursor").optInt("len"))
    }

    @Test
    fun scenario8_icReturnsTrueWithoutMutatingStateRecordedHonestly() {
        fakeIc.ignoreMutationsReturnTrue = true
        val file = configureAndStartRecording(level = DiagnosticLevel.EXTENDED, scenario = DiagnosticScenario.BUG_01)

        gestureWord("привет")
        assertEquals("", fakeIc.text, "FakeIC intentionally ignored mutation")
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(350))

        val events = stopAndReadEvents(file)
        val setComp = events.firstOrNull { it.optString("type") == "IC_SET_COMPOSING_TEXT" }
        assertNotNull(setComp)
        assertEquals(true, setComp.optBoolean("result"))
        val snap = events.firstOrNull { it.optString("type") == "EXTENDED_SNAPSHOT" }
        assertNotNull(snap)
        assertEquals("empty", snap.getJSONObject("params").optString("beforeStatus"))
    }

    // -------------------------------------------------------------------------
    // 3. Privacy, Fail-Closed Authorization & Anonymization Tests
    // -------------------------------------------------------------------------

    @Test
    fun disabledDiagnosticsRecordsNothing() {
        ImeDiagnosticsRecorder.resetForTest()
        gestureWord("секрет")
        pressSpace()
        assertFalse(ImeDiagnosticsRecorder.isRecording)
        assertTrue(ImeDiagnosticsExporter.listSessions(context).isEmpty())
    }

    @Test
    fun failClosedWhenStartedFromSettingsWithoutKnownEditorAndEmptyCustomFilter() {
        ImeDiagnosticsRecorder.clearTrackedEditorOnFinishInput()
        val file = configureAndStartRecording(
            filterMode = PackageFilterMode.FIREFOX_ONLY,
            editorInfo = null
        )
        assertTrue(ImeDiagnosticsRecorder.uiState.value.waitingForEditor)
        // Events before any authorized editor attaches MUST NOT be captured
        ImeDiagnosticsRecorder.recordEvent("TEST", "SHOULD_BE_DROPPED")
        val events = stopAndReadEvents(file)
        assertTrue(events.isEmpty(), "Unknown editor must fail closed and drop events")

        // Empty custom package filter must match NOTHING
        val emptyCustom = ImeDiagnosticsSettings(
            enabled = true,
            packageFilterMode = PackageFilterMode.CUSTOM,
            customPackageName = "   "
        )
        assertFalse(emptyCustom.matchesPackage("org.mozilla.firefox"))
        assertFalse(emptyCustom.matchesPackage("com.example.app"))
    }

    @Test
    fun passwordFieldsAreStrictlyBlockedBeforeAndDuringRecording() {
        val pwInfo = firefoxEditorInfo(
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        )
        startEditorSession(pwInfo)
        val file = configureAndStartRecording(includeSnippets = true, editorInfo = pwInfo)

        assertTrue(ImeDiagnosticsRecorder.uiState.value.blockedSensitiveField)
        gestureWord("MySecretPass123")
        pressBackspace()

        // Switch to normal field -> allowed, then back to password -> blocked again
        val normalInfo = firefoxEditorInfo()
        startEditorSession(normalInfo)
        assertFalse(ImeDiagnosticsRecorder.uiState.value.blockedSensitiveField)
        gestureWord("обычное")

        val otpInfo = firefoxEditorInfo(privateOpts = "nm,otp_input")
        startEditorSession(otpInfo)
        assertTrue(ImeDiagnosticsRecorder.uiState.value.blockedSensitiveField)
        gestureWord("998877")

        ImeDiagnosticsRecorder.stopSession("done")
        ImeDiagnosticsRecorder.flushPendingWrites(2000L)
        val rawContent = file.readText(Charsets.UTF_8)
        assertFalse(rawContent.contains("MySecretPass123"), "Password text must NEVER be recorded")
        assertFalse(rawContent.contains("998877"), "Sensitive OTP text must NEVER be recorded")
        assertTrue(rawContent.contains("SENSITIVE_FIELD_BLOCKED"))
    }

    @Test
    fun anonymizationStripsSecretsMalformedLinesAndCustomLabelWhilePreservingStructure() {
        val secretMarker = "СекретМаркер🚀é"
        val labelSecret = "MyPrivateNote42"
        val file = configureAndStartRecording(
            scenario = DiagnosticScenario.BUG_02,
            customLabel = labelSecret,
            includeSnippets = true
        )

        // Also test Span details + Russian + emoji surrogate pair + combining mark
        val spanned = SpannableString("1. $secretMarker").apply {
            setSpan(SuggestionSpan(Locale("ru"), arrayOf("АльтернативаСекрет"), SuggestionSpan.FLAG_EASY_CORRECT), 3, length, 0)
        }
        val summaryWithSnippet = ImeDiagnosticsConfig.describeText(spanned, includeSnippet = true)
        assertEquals("ordered", summaryWithSnippet["listPrefix"])
        assertNotNull(summaryWithSnippet["spanDetails"])
        // SuggestionSpan alternatives must NEVER appear even in snippet mode
        assertFalse(summaryWithSnippet.toString().contains("АльтернативаСекрет"))

        val summaryNoSnippet = ImeDiagnosticsConfig.describeText(spanned, includeSnippet = false)
        assertFalse(summaryNoSnippet.toString().contains(secretMarker))
        assertEquals("ordered", summaryNoSnippet["listPrefix"])

        gestureWord(secretMarker)
        pressSpace()
        ImeDiagnosticsRecorder.stopSession("done")
        ImeDiagnosticsRecorder.flushPendingWrites(2000L)

        // Append a simulated truncated malformed line containing the secret marker
        file.appendText("{\"recordType\":\"event\",\"params\":{\"snippet\":\"$secretMarker")

        val anonLines = ImeDiagnosticsExporter.readLines(file, anonymize = true)
        val anonJoined = anonLines.joinToString("\n")
        val anonTxt = ImeDiagnosticsExporter.formatHumanReadableReport(anonLines, anonymize = false)

        assertFalse(anonJoined.contains(secretMarker), "Anonymized JSONL must not contain secret marker")
        assertFalse(anonJoined.contains(labelSecret), "Anonymized JSONL must strip customLabel")
        assertFalse(anonTxt.contains(secretMarker), "Anonymized TXT must not contain secret marker")
        assertFalse(anonTxt.contains(labelSecret), "Anonymized TXT must not contain customLabel")
        assertTrue(anonJoined.contains("malformed_redacted"), "Malformed line must be replaced by content-free marker")

        // Crucial P1 check: structural evidence (len, mask) MUST survive anonymization!
        val commitLine = anonLines.map { JSONObject(it) }
            .firstOrNull { it.optString("type") == "IC_SET_COMPOSING_TEXT" || it.optString("type") == "IC_COMMIT_TEXT" }
        assertNotNull(commitLine)
        val textMeta = commitLine.getJSONObject("params").optJSONObject("text")
        assertNotNull(textMeta, "Structural params.text summary must be preserved in anonymized export")
        assertTrue(textMeta.optInt("len", 0) > 0)
        assertTrue(textMeta.optString("mask").isNotEmpty())
    }

    @Test
    fun printableHardwareKeyCodeAndNumericSendKeyEventAreNotLogged() {
        val file = configureAndStartRecording()
        val sv = Settings.getValues()
        // Simulate hardware printable letter event where keyCode is populated (e.g. KEYCODE_A = 29)
        val ev = Event.createHardwareKeypressEvent(
            'a'.code, KeyEvent.KEYCODE_A, 0, null, false
        )
        latinIME.mInputLogic.onCodeInput(sv, ev, 0, latinIME.mHandler)
        // Simulate numeric key event sent through sendDownUpKeyEvent (e.g. PIN/digit "7")
        latinIME.mInputLogic.sendDownUpKeyEvent(KeyEvent.KEYCODE_7)

        val anonLines = run {
            ImeDiagnosticsRecorder.stopSession("done")
            ImeDiagnosticsRecorder.flushPendingWrites(2000L)
            ImeDiagnosticsExporter.readLines(file, anonymize = true)
        }
        val joined = anonLines.joinToString("\n")
        assertFalse(joined.contains("KEYCODE_7"), "Numeric keyCode must not leak into logs")
        assertFalse(joined.contains("KEYCODE_A"), "Printable letter keyCode must not leak into logs")

        val events = anonLines.map { JSONObject(it) }.filter { it.optString("recordType") == "event" }
        val press = events.firstOrNull { it.optString("type") == "CHAR_KEY_PRESSED" }
        assertNotNull(press)
        assertFalse(press.getJSONObject("params").has("keyCode"), "Printable keyCode must not be logged")
        assertEquals("LETTER", press.getJSONObject("params").optString("charClass"))

        val keyEv = events.firstOrNull { it.optString("type") == "IC_SEND_KEY_EVENT" }
        assertNotNull(keyEv)
        assertEquals("PRINTABLE_DIGIT", keyEv.getJSONObject("params").optString("keyCategory"))
    }

    // -------------------------------------------------------------------------
    // 4. Real Async Writer Concurrency & Auto-Stop Tests
    // -------------------------------------------------------------------------

    @Test
    fun rapidStopStartAndDuplicateStopDoNotCorruptOrCrossWriteSessions() {
        ImeDiagnosticsRecorder.setSyncWriteForTest(false)
        val fileA = configureAndStartRecording(scenario = DiagnosticScenario.BUG_01)
        repeat(25) { idx ->
            ImeDiagnosticsRecorder.recordEvent("TEST", "SESSION_A_EVENT", mapOf("i" to idx))
        }
        // Immediately stop (twice!) and start session B before executor drains
        ImeDiagnosticsRecorder.stopSession("stop_a_1")
        ImeDiagnosticsRecorder.stopSession("stop_a_2")
        val fileB = configureAndStartRecording(scenario = DiagnosticScenario.BUG_03)
        repeat(15) { idx ->
            ImeDiagnosticsRecorder.recordEvent("TEST", "SESSION_B_EVENT", mapOf("i" to idx))
        }
        ImeDiagnosticsRecorder.stopSession("stop_b")
        assertTrue(ImeDiagnosticsRecorder.flushPendingWrites(3000L))

        val linesA = fileA.readLines(Charsets.UTF_8)
        val linesB = fileB.readLines(Charsets.UTF_8)

        assertTrue(linesA.any { it.contains("SESSION_A_EVENT") })
        assertFalse(linesA.any { it.contains("SESSION_B_EVENT") }, "Session B events must never enter Session A")
        assertEquals(1, linesA.count { it.contains("\"session_end\"") }, "Duplicate stop must produce exactly one session_end")

        assertTrue(linesB.any { it.contains("SESSION_B_EVENT") })
        assertFalse(linesB.any { it.contains("SESSION_A_EVENT") }, "Session A events must never enter Session B")
        assertEquals(1, linesB.count { it.contains("\"session_end\"") }, "Session B must stay open until its own stop")
    }

    @Test
    fun autoStopTimerStopsSessionAfterConfiguredTimeout() {
        val file = configureAndStartRecording(autoStopSeconds = 30)
        assertTrue(ImeDiagnosticsRecorder.isRecording)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(32))
        assertFalse(ImeDiagnosticsRecorder.isRecording, "Session must auto-stop when deadline passes")
        ImeDiagnosticsRecorder.flushPendingWrites(2000L)
        val content = file.readText(Charsets.UTF_8)
        assertTrue(content.contains("auto_timeout"))
    }
}

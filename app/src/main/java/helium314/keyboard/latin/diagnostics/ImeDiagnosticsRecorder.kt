// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.diagnostics

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.inputmethod.EditorInfo
import helium314.keyboard.compat.AppQuirksManager
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.utils.InputTypeUtils
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Low-overhead, privacy-first IME diagnostics recorder.
 *
 * Design invariants:
 * - Off by default; when [isRecording] is false, hot paths incur a single volatile read.
 * - Never writes raw user text to Android Log / logcat.
 * - Fail-closed authorization: unknown editor state or empty custom package filter suspends capture.
 * - Hard-blocks recording on password and sensitive fields.
 * - Each session owns its own writer, frozen configuration, counters, and idempotent close lifecycle;
 *   queued I/O tasks for session A can never write into or close session B.
 * - Bounded async queue prevents unbounded memory growth under burst load.
 * - Editor generation tokens invalidate stale delayed snapshots across input restarts.
 */
object ImeDiagnosticsRecorder {
    const val SESSIONS_DIR_NAME = "ime_diagnostics"
    const val MAX_SESSIONS = 20
    const val MAX_SESSION_BYTES = 2L * 1024L * 1024L // 2 MiB per session
    const val MAX_QUEUED_EVENTS = 512
    const val MAX_QUEUED_BYTES = 512L * 1024L // 512 KiB in-flight queue cap
    const val SCHEMA_VERSION = 2

    private class ActiveSession(
        val sessionId: String,
        val file: File,
        val frozenSettings: ImeDiagnosticsSettings,
        val startElapsedMs: Long,
        val deadlineElapsedMs: Long
    ) {
        val seqCounter = AtomicInteger(0)
        val actionCounter = AtomicInteger(0)
        val currentActionId = AtomicInteger(0)
        val opCounter = AtomicInteger(0)
        val writtenBytes = AtomicLong(0L)
        val queuedEvents = AtomicInteger(0)
        val queuedBytes = AtomicLong(0L)
        val droppedEvents = AtomicInteger(0)
        val closingStarted = AtomicBoolean(false)
        val writerClosed = AtomicBoolean(false)
        var writer: BufferedWriter? = null
    }

    private data class KnownEditorState(
        val packageName: String?,
        val isSensitive: Boolean,
        val noPersonalizedLearning: Boolean,
        val editorInfo: EditorInfo?
    )

    private val lifecycleLock = Any()

    @Volatile
    private var activeSession: ActiveSession? = null

    @Volatile
    var isRecording: Boolean = false
        private set

    @Volatile
    var isEnabled: Boolean = false
        private set

    @Volatile
    private var savedSettings: ImeDiagnosticsSettings = ImeDiagnosticsSettings()

    @Volatile
    private var knownEditor: KnownEditorState? = null

    @Volatile
    private var isAuthorizedForCapture: Boolean = false

    @Volatile
    private var isCurrentFieldBlocked: Boolean = false

    @Volatile
    private var isCurrentPackageMatched: Boolean = false

    @Volatile
    private var isWaitingForEditor: Boolean = false

    @Volatile
    private var syncWriteForTest: Boolean = false

    private val editorGenerationCounter = AtomicInteger(0)

    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "ImeDiagWriter").apply { isDaemon = true }
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val pendingSnapshotRunnables = mutableListOf<Runnable>()
    private var autoStopTicker: Runnable? = null

    private val _uiState = MutableStateFlow(RecordingUiState())
    val uiState: StateFlow<RecordingUiState> = _uiState.asStateFlow()

    val currentEditorGeneration: Int
        get() = editorGenerationCounter.get()

    val isExtendedModeActive: Boolean
        get() {
            val s = activeSession ?: return false
            return isRecording && s.frozenSettings.level == DiagnosticLevel.EXTENDED && isAuthorizedForCapture
        }

    val shouldIncludeTextSnippets: Boolean
        get() {
            val s = activeSession ?: return false
            return isRecording && s.frozenSettings.includeTextSnippets && isAuthorizedForCapture
        }

    val currentAction: Int
        get() = activeSession?.currentActionId?.get() ?: 0

    fun isActiveSessionFile(file: File): Boolean =
        activeSession?.file?.name == file.name

    fun sessionsDir(context: Context): File =
        File((context.applicationContext ?: context).filesDir, SESSIONS_DIR_NAME).apply { mkdirs() }

    fun initialize(context: Context) {
        val loaded = ImeDiagnosticsConfig.load(context)
        synchronized(lifecycleLock) {
            savedSettings = loaded
            isEnabled = loaded.enabled
            if (!loaded.enabled && activeSession != null) {
                stopSessionLocked("disabled", expectedSession = activeSession)
            } else {
                publishUiStateLocked()
            }
        }
    }

    fun updateSettings(context: Context, settings: ImeDiagnosticsSettings) {
        ImeDiagnosticsConfig.save(context, settings)
        synchronized(lifecycleLock) {
            savedSettings = settings
            isEnabled = settings.enabled
            if (!settings.enabled && activeSession != null) {
                stopSessionLocked("disabled", expectedSession = activeSession)
            } else {
                // Active session retains frozenSettings so session_start remains truthful;
                // new settings take effect on the next session.
                publishUiStateLocked()
            }
        }
    }

    /**
     * Tracks current editor state even while recording is off so starting a session from Settings
     * or the keyboard pill always evaluates against real, known editor authorization (fail-closed).
     */
    fun trackEditorInfo(editorInfo: EditorInfo?, bumpGeneration: Boolean = true) {
        if (bumpGeneration) {
            editorGenerationCounter.incrementAndGet()
            cancelPendingSnapshots()
        }
        synchronized(lifecycleLock) {
            knownEditor = if (editorInfo == null) {
                null
            } else {
                KnownEditorState(
                    packageName = editorInfo.packageName,
                    isSensitive = ImeDiagnosticsConfig.isSensitiveField(editorInfo),
                    noPersonalizedLearning = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0,
                    editorInfo = editorInfo
                )
            }
            recomputeAuthorizationLocked()
            publishUiStateLocked()
        }
    }

    fun clearTrackedEditorOnFinishInput() {
        editorGenerationCounter.incrementAndGet()
        cancelPendingSnapshots()
        synchronized(lifecycleLock) {
            knownEditor = null
            recomputeAuthorizationLocked()
            publishUiStateLocked()
        }
    }

    fun startSession(
        context: Context,
        trigger: String = "settings",
        editorInfo: EditorInfo? = null,
        extraMetadata: Map<String, Any?> = emptyMap()
    ): String? {
        val appContext = context.applicationContext ?: context
        val loaded = ImeDiagnosticsConfig.load(appContext)
        val frozen = if (loaded.enabled) loaded else loaded.copy(enabled = true).also {
            ImeDiagnosticsConfig.save(appContext, it)
        }

        val session: ActiveSession
        val startJson: String
        var initialEditorInfo: EditorInfo? = null
        var initialMatched = false
        var initialSensitive = false
        var initialEditorGen = 0

        synchronized(lifecycleLock) {
            savedSettings = frozen
            isEnabled = true

            if (activeSession != null) {
                stopSessionLocked("restarted", expectedSession = activeSession)
            }

            if (editorInfo != null) {
                knownEditor = KnownEditorState(
                    packageName = editorInfo.packageName,
                    isSensitive = ImeDiagnosticsConfig.isSensitiveField(editorInfo),
                    noPersonalizedLearning = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0,
                    editorInfo = editorInfo
                )
            }

            val dir = sessionsDir(appContext)
            pruneOldSessions(dir, MAX_SESSIONS - 1, excludeFileName = null)

            val nowWall = System.currentTimeMillis()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowWall))
            val shortUid = UUID.randomUUID().toString().substring(0, 6)
            val safeScenario = frozen.scenario.wireName.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val sessionId = "${stamp}_${safeScenario}_$shortUid"
            val file = File(dir, "$sessionId.jsonl")

            val startElapsed = SystemClock.elapsedRealtime()
            session = ActiveSession(
                sessionId = sessionId,
                file = file,
                frozenSettings = frozen,
                startElapsedMs = startElapsed,
                deadlineElapsedMs = startElapsed + frozen.autoStopSeconds * 1000L
            )

            activeSession = session
            isRecording = true
            recomputeAuthorizationLocked()

            initialEditorInfo = editorInfo ?: knownEditor?.editorInfo
            initialMatched = isCurrentPackageMatched
            initialSensitive = isCurrentFieldBlocked
            initialEditorGen = editorGenerationCounter.get()

            val meta = JSONObject().apply {
                put("recordType", "session_start")
                put("schemaVersion", SCHEMA_VERSION)
                put("sessionId", sessionId)
                put("wallTimeMs", nowWall)
                put("wallTimeIso", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date(nowWall)))
                put("trigger", trigger)
                put("appVersionName", BuildConfig.VERSION_NAME)
                put("appVersionCode", BuildConfig.VERSION_CODE)
                put("applicationId", BuildConfig.APPLICATION_ID)
                put("gitCommit", BuildConfig.GIT_COMMIT)
                put("androidSdk", Build.VERSION.SDK_INT)
                put("androidRelease", Build.VERSION.RELEASE ?: "unknown")
                put("deviceManufacturer", Build.MANUFACTURER ?: "unknown")
                put("deviceModel", Build.MODEL ?: "unknown")
                put("level", frozen.level.wireName)
                put("scenario", frozen.scenario.wireName)
                put("customLabel", frozen.customLabel)
                put("packageFilterMode", frozen.packageFilterMode.wireName)
                put("packageFilter", frozen.effectivePackageFilter() ?: "ALL")
                put("includeTextSnippets", frozen.includeTextSnippets)
                put("autoStopSeconds", frozen.autoStopSeconds)
                put("editorGeneration", initialEditorGen)
                if (extraMetadata.isNotEmpty()) {
                    put("imeConfig", mapToJson(extraMetadata))
                }
            }
            startJson = meta.toString()

            submitOpenAndWriteLine(session, startJson)
            // Emit initial editor metadata directly against the captured session & locked snapshot
            // without mutating knownEditor after releasing lifecycleLock.
            emitEditorMetadataToSession(
                session = session,
                editorInfo = initialEditorInfo,
                adjustedInputType = null,
                imeMetadata = extraMetadata,
                matched = initialMatched,
                sensitive = initialSensitive,
                editorGen = initialEditorGen
            )
            scheduleAutoStopTickerLocked(session)
            publishUiStateLocked(lastStopReason = null)
        }

        return session.sessionId
    }

    fun stopSession(reason: String = "user_stop") {
        synchronized(lifecycleLock) {
            stopSessionLocked(reason, expectedSession = activeSession)
        }
    }

    private fun stopSessionIfCurrent(expectedSession: ActiveSession, reason: String) {
        synchronized(lifecycleLock) {
            if (activeSession === expectedSession) {
                stopSessionLocked(reason, expectedSession = expectedSession)
            }
        }
    }

    private fun stopSessionLocked(reason: String, expectedSession: ActiveSession?) {
        val session = activeSession
        if (session == null || (expectedSession != null && session !== expectedSession)) {
            return
        }
        if (!session.closingStarted.compareAndSet(false, true)) {
            return
        }
        activeSession = null
        isRecording = false
        recomputeAuthorizationLocked()
        cancelPendingSnapshots()
        cancelAutoStopTickerLocked()

        val endObj = JSONObject().apply {
            put("recordType", "session_end")
            put("sessionId", session.sessionId)
            put("tMs", (SystemClock.elapsedRealtime() - session.startElapsedMs).coerceAtLeast(0L))
            put("wallTimeMs", System.currentTimeMillis())
            put("reason", reason)
            put("totalEvents", session.seqCounter.get())
            put("droppedEvents", session.droppedEvents.get())
            put("bytesWritten", session.writtenBytes.get())
        }
        submitWriteAndClose(session, endObj.toString())
        publishUiStateLocked(lastStopReason = reason)
    }

    fun onServiceDestroy() {
        synchronized(lifecycleLock) {
            stopSessionLocked("service_destroy", expectedSession = activeSession)
            knownEditor = null
            recomputeAuthorizationLocked()
            publishUiStateLocked()
        }
    }

    fun toggleRecording(
        context: Context,
        trigger: String = "keyboard",
        editorInfo: EditorInfo? = null,
        extraMetadata: Map<String, Any?> = emptyMap()
    ): Boolean {
        return if (isRecording) {
            stopSession("user_stop")
            false
        } else {
            startSession(context, trigger, editorInfo, extraMetadata) != null
        }
    }

    fun onEditorSessionUpdated(
        editorInfo: EditorInfo?,
        adjustedInputType: Int?,
        imeMetadata: Map<String, Any?> = emptyMap(),
        bumpGeneration: Boolean = true
    ) {
        if (bumpGeneration) {
            editorGenerationCounter.incrementAndGet()
            cancelPendingSnapshots()
        }
        val session: ActiveSession?
        val matched: Boolean
        val sensitive: Boolean
        val editorGen: Int
        synchronized(lifecycleLock) {
            knownEditor = if (editorInfo == null) {
                null
            } else {
                KnownEditorState(
                    packageName = editorInfo.packageName,
                    isSensitive = ImeDiagnosticsConfig.isSensitiveField(editorInfo),
                    noPersonalizedLearning = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0,
                    editorInfo = editorInfo
                )
            }
            recomputeAuthorizationLocked()
            session = activeSession
            matched = isCurrentPackageMatched
            sensitive = isCurrentFieldBlocked
            editorGen = editorGenerationCounter.get()
            publishUiStateLocked()
        }

        if (session == null) return
        emitEditorMetadataToSession(
            session = session,
            editorInfo = editorInfo,
            adjustedInputType = adjustedInputType,
            imeMetadata = imeMetadata,
            matched = matched,
            sensitive = sensitive,
            editorGen = editorGen
        )
    }

    private fun emitEditorMetadataToSession(
        session: ActiveSession,
        editorInfo: EditorInfo?,
        adjustedInputType: Int?,
        imeMetadata: Map<String, Any?>,
        matched: Boolean,
        sensitive: Boolean,
        editorGen: Int
    ) {
        if (!matched) return

        val pkg = editorInfo?.packageName
        if (sensitive) {
            writeEventToSession(
                session = session,
                source = "IME",
                type = "SENSITIVE_FIELD_BLOCKED",
                params = mapOf(
                    "packageName" to (pkg ?: "unknown"),
                    "reason" to "password_or_sensitive_input_type",
                    "editorGeneration" to editorGen
                ),
                causalLink = "lifecycle"
            )
            return
        }

        if (editorInfo == null) return

        val rawType = editorInfo.inputType
        val adjType = adjustedInputType ?: AppQuirksManager.adjustInputType(rawType, pkg)
        val params = LinkedHashMap<String, Any?>()
        params["editorGeneration"] = editorGen
        params["packageName"] = pkg ?: "unknown"
        params["inputTypeRaw"] = ImeDiagnosticsConfig.describeInputType(rawType)
        params["inputTypeAdjusted"] = ImeDiagnosticsConfig.describeInputType(adjType)
        params["inputTypeChangedByQuirks"] = (rawType != adjType)
        params["imeOptions"] = ImeDiagnosticsConfig.describeImeOptions(editorInfo.imeOptions)
        params["noPersonalizedLearning"] = (editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        params["initialSelStart"] = editorInfo.initialSelStart
        params["initialSelEnd"] = editorInfo.initialSelEnd
        params["fieldId"] = editorInfo.fieldId
        params["isWebEditText"] = InputTypeUtils.isWebEditText(rawType)
        params["isWebEditor"] = InputTypeUtils.isWebEditor(editorInfo)
        params["isDirectCommitApp"] = AppQuirksManager.isDirectCommitApp(pkg)
        params["shouldUseSelectionForWordReplacement"] = AppQuirksManager.shouldUseSelectionForWordReplacement(pkg)
        params["hasPrivateImeOptions"] = !editorInfo.privateImeOptions.isNullOrEmpty()
        imeMetadata.forEach { (k, v) -> params[k] = v }

        writeEventToSession(
            session = session,
            source = "IME",
            type = "EDITOR_SESSION_INFO",
            params = params,
            causalLink = "lifecycle"
        )
    }

    fun nextOperationId(): Int = activeSession?.opCounter?.incrementAndGet() ?: 0

    fun beginAction(
        source: String,
        type: String,
        params: Map<String, Any?> = emptyMap(),
        state: InternalStateSnapshot? = null,
        parentActionId: Int? = null,
        gestureId: Int? = null
    ): Int {
        val session = activeSession ?: return 0
        if (!isAuthorizedForCapture) return session.currentActionId.get()
        val id = session.actionCounter.incrementAndGet()
        session.currentActionId.set(id)
        writeEventToSession(
            session = session,
            source = source,
            type = type,
            params = params,
            stateBefore = state,
            actionId = id,
            parentActionId = parentActionId,
            gestureId = gestureId,
            causalLink = "action_root"
        )
        return id
    }

    fun recordEvent(
        source: String,
        type: String,
        params: Map<String, Any?> = emptyMap(),
        result: Any? = null,
        durationMs: Long? = null,
        stateBefore: InternalStateSnapshot? = null,
        stateAfter: InternalStateSnapshot? = null,
        actionId: Int? = null,
        parentActionId: Int? = null,
        gestureId: Int? = null,
        opId: Int? = null,
        causalLink: String = "sync_within_action"
    ) {
        val session = activeSession ?: return
        if (!isAuthorizedForCapture) return
        writeEventToSession(
            session = session,
            source = source,
            type = type,
            params = params,
            result = result,
            durationMs = durationMs,
            stateBefore = stateBefore,
            stateAfter = stateAfter,
            actionId = actionId ?: session.currentActionId.get(),
            parentActionId = parentActionId,
            gestureId = gestureId,
            opId = opId,
            causalLink = causalLink
        )
    }

    /**
     * Schedules bounded, coalesced delayed snapshots in Extended mode only.
     * Any pending snapshots from earlier triggers are cancelled so back-to-back triggers
     * (e.g. delete swipe -> Backspace) never stack duplicate IC probes.
     * Snapshots are also invalidated if session or editorGeneration changes.
     */
    fun scheduleExtendedSnapshots(
        triggerActionId: Int,
        triggerType: String,
        delaysMs: List<Long> = listOf(50L, 150L, 300L),
        snapshotProvider: () -> Map<String, Any?>?
    ) {
        val session = activeSession ?: return
        if (!isExtendedModeActive) return
        val expectedGen = editorGenerationCounter.get()
        // Coalesce: replace any pending delayed snapshots from earlier triggers
        cancelPendingSnapshots()

        for (delay in delaysMs) {
            val runnable = object : Runnable {
                override fun run() {
                    synchronized(pendingSnapshotRunnables) {
                        pendingSnapshotRunnables.remove(this)
                    }
                    if (activeSession !== session) return
                    if (!isExtendedModeActive) return
                    if (editorGenerationCounter.get() != expectedGen) return
                    val data = try {
                        snapshotProvider()
                    } catch (_: Exception) {
                        mapOf("error" to "snapshot_exception")
                    } ?: return
                    val params = LinkedHashMap<String, Any?>()
                    params["triggerType"] = triggerType
                    params["delayMs"] = delay
                    params["editorGeneration"] = expectedGen
                    params["interveningActions"] = (session.actionCounter.get() - triggerActionId).coerceAtLeast(0)
                    params["observedElapsedMs"] = (SystemClock.elapsedRealtime() - session.startElapsedMs).coerceAtLeast(0L)
                    data.forEach { (k, v) -> params[k] = v }
                    writeEventToSession(
                        session = session,
                        source = "SNAPSHOT",
                        type = "EXTENDED_SNAPSHOT",
                        params = params,
                        actionId = triggerActionId,
                        causalLink = "delayed_snapshot_temporal"
                    )
                }
            }
            synchronized(pendingSnapshotRunnables) {
                pendingSnapshotRunnables.add(runnable)
            }
            try {
                mainHandler.postDelayed(runnable, delay)
            } catch (_: Exception) {
                synchronized(pendingSnapshotRunnables) {
                    pendingSnapshotRunnables.remove(runnable)
                }
            }
        }
    }

    fun cancelPendingSnapshots() {
        synchronized(pendingSnapshotRunnables) {
            for (r in pendingSnapshotRunnables) {
                try {
                    mainHandler.removeCallbacks(r)
                } catch (_: Exception) {
                    // ignore in headless test environments
                }
            }
            pendingSnapshotRunnables.clear()
        }
    }

    fun textSummary(text: CharSequence?): Map<String, Any?> =
        ImeDiagnosticsConfig.describeText(text, includeSnippet = shouldIncludeTextSnippets)

    /** Waits for all queued writes/closes currently on the writer executor to complete. */
    fun flushPendingWrites(timeoutMs: Long = 2000L): Boolean {
        if (syncWriteForTest) return true
        val latch = CountDownLatch(1)
        return try {
            ioExecutor.execute { latch.countDown() }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            false
        }
    }

    private fun recomputeAuthorizationLocked() {
        val session = activeSession
        val editor = knownEditor
        if (session == null) {
            isWaitingForEditor = false
            isCurrentFieldBlocked = editor?.isSensitive == true
            isCurrentPackageMatched = editor != null && savedSettings.matchesPackage(editor.packageName)
            isAuthorizedForCapture = false
            return
        }
        if (editor == null) {
            // Fail closed when editor is unknown (e.g. started from Settings before switching to target app)
            isWaitingForEditor = true
            isCurrentFieldBlocked = false
            isCurrentPackageMatched = false
            isAuthorizedForCapture = false
            return
        }
        isWaitingForEditor = false
        isCurrentFieldBlocked = editor.isSensitive
        isCurrentPackageMatched = session.frozenSettings.matchesPackage(editor.packageName)
        isAuthorizedForCapture = !isCurrentFieldBlocked && isCurrentPackageMatched
    }

    private fun writeEventToSession(
        session: ActiveSession,
        source: String,
        type: String,
        params: Map<String, Any?> = emptyMap(),
        result: Any? = null,
        durationMs: Long? = null,
        stateBefore: InternalStateSnapshot? = null,
        stateAfter: InternalStateSnapshot? = null,
        actionId: Int = session.currentActionId.get(),
        parentActionId: Int? = null,
        gestureId: Int? = null,
        opId: Int? = null,
        causalLink: String = "sync_within_action"
    ) {
        if (session.closingStarted.get()) return
        val seq = session.seqCounter.incrementAndGet()
        val tMs = (SystemClock.elapsedRealtime() - session.startElapsedMs).coerceAtLeast(0L)

        val obj = JSONObject().apply {
            put("recordType", "event")
            put("seq", seq)
            put("tMs", tMs)
            put("sessionId", session.sessionId)
            put("editorGeneration", editorGenerationCounter.get())
            put("actionId", actionId)
            if (parentActionId != null && parentActionId > 0) put("parentActionId", parentActionId)
            if (gestureId != null && gestureId > 0) put("gestureId", gestureId)
            if (opId != null && opId > 0) put("opId", opId)
            put("causalLink", causalLink)
            put("thread", Thread.currentThread().name)
            put("source", source)
            put("type", type)
            if (params.isNotEmpty()) put("params", mapToJson(params))
            if (result != null) put("result", anyToJsonValue(result))
            if (durationMs != null) put("durationMs", durationMs)
            if (stateBefore != null) put("stateBefore", stateBefore.toJson())
            if (stateAfter != null) put("stateAfter", stateAfter.toJson())
        }
        submitWriteLine(session, obj.toString())
        if (seq % 10 == 0 || seq <= 5) {
            synchronized(lifecycleLock) {
                if (activeSession === session) publishUiStateLocked()
            }
        }
    }

    private fun submitOpenAndWriteLine(session: ActiveSession, firstLine: String) {
        val task = Runnable {
            if (session.writerClosed.get()) return@Runnable
            try {
                val w = BufferedWriter(OutputStreamWriter(FileOutputStream(session.file, true), Charsets.UTF_8))
                session.writer = w
                val bytes = firstLine.toByteArray(Charsets.UTF_8).size + 1L
                w.write(firstLine)
                w.newLine()
                w.flush()
                session.writtenBytes.addAndGet(bytes)
            } catch (_: Exception) {
                session.droppedEvents.incrementAndGet()
                closeSessionWriterOnIoThread(session)
                stopSessionIfCurrent(session, "open_failed")
            }
        }
        dispatchIo(session, task)
    }

    private fun submitWriteLine(session: ActiveSession, line: String) {
        val lineBytes = line.toByteArray(Charsets.UTF_8).size + 1L
        val qEvents = session.queuedEvents.incrementAndGet()
        val qBytes = session.queuedBytes.addAndGet(lineBytes)
        if (qEvents > MAX_QUEUED_EVENTS || qBytes > MAX_QUEUED_BYTES) {
            session.queuedEvents.decrementAndGet()
            session.queuedBytes.addAndGet(-lineBytes)
            session.droppedEvents.incrementAndGet()
            return
        }

        val task = Runnable {
            var hitMaxSize = false
            try {
                if (session.writerClosed.get()) return@Runnable
                val w = session.writer ?: return@Runnable
                if (session.writtenBytes.get() + lineBytes > MAX_SESSION_BYTES) {
                    session.droppedEvents.incrementAndGet()
                    hitMaxSize = true
                } else {
                    try {
                        w.write(line)
                        w.newLine()
                        w.flush()
                        session.writtenBytes.addAndGet(lineBytes)
                    } catch (_: Exception) {
                        session.droppedEvents.incrementAndGet()
                    }
                }
            } finally {
                session.queuedEvents.decrementAndGet()
                session.queuedBytes.addAndGet(-lineBytes)
            }
            if (hitMaxSize) {
                stopSessionIfCurrent(session, "max_size")
            }
        }
        dispatchIo(session, task)
    }

    private fun submitWriteAndClose(session: ActiveSession, endLine: String) {
        val task = Runnable {
            if (!session.writerClosed.compareAndSet(false, true)) return@Runnable
            val w = session.writer
            session.writer = null
            if (w != null) {
                try {
                    w.write(endLine)
                    w.newLine()
                    w.flush()
                    session.writtenBytes.addAndGet(endLine.toByteArray(Charsets.UTF_8).size + 1L)
                } catch (_: Exception) {
                    session.droppedEvents.incrementAndGet()
                } finally {
                    try {
                        w.close()
                    } catch (_: Exception) {
                        // ignore
                    }
                }
            }
        }
        dispatchIo(session, task)
    }

    private fun closeSessionWriterOnIoThread(session: ActiveSession) {
        if (!session.writerClosed.compareAndSet(false, true)) return
        val w = session.writer
        session.writer = null
        try {
            w?.flush()
            w?.close()
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun dispatchIo(session: ActiveSession, task: Runnable) {
        if (syncWriteForTest) {
            task.run()
        } else {
            try {
                ioExecutor.execute(task)
            } catch (_: Exception) {
                session.droppedEvents.incrementAndGet()
            }
        }
    }

    private fun scheduleAutoStopTickerLocked(session: ActiveSession) {
        cancelAutoStopTickerLocked()
        val ticker = object : Runnable {
            override fun run() {
                synchronized(lifecycleLock) {
                    if (activeSession !== session) return
                    val remainingMs = session.deadlineElapsedMs - SystemClock.elapsedRealtime()
                    if (remainingMs <= 0L) {
                        stopSessionLocked("auto_timeout", expectedSession = session)
                        return
                    }
                    publishUiStateLocked()
                }
                try {
                    mainHandler.postDelayed(this, 1000L)
                } catch (_: Exception) {
                    // ignore
                }
            }
        }
        autoStopTicker = ticker
        try {
            mainHandler.postDelayed(ticker, 1000L)
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun cancelAutoStopTickerLocked() {
        val ticker = autoStopTicker ?: return
        autoStopTicker = null
        try {
            mainHandler.removeCallbacks(ticker)
        } catch (_: Exception) {
            // ignore
        }
    }

    private fun publishUiStateLocked(lastStopReason: String? = _uiState.value.lastStopReason) {
        val session = activeSession
        val s = session?.frozenSettings ?: savedSettings
        val remainingSec = if (session != null) {
            ((session.deadlineElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L) / 1000L).toInt()
        } else {
            0
        }
        _uiState.value = RecordingUiState(
            enabled = isEnabled,
            recording = session != null,
            level = s.level,
            scenario = s.scenario,
            customLabel = s.customLabel,
            packageFilter = s.effectivePackageFilter(),
            includeTextSnippets = s.includeTextSnippets,
            activeSessionId = session?.sessionId,
            activeSessionFileName = session?.file?.name,
            eventCount = session?.seqCounter?.get() ?: 0,
            droppedEvents = session?.droppedEvents?.get() ?: 0,
            remainingSeconds = remainingSec,
            waitingForEditor = isWaitingForEditor,
            blockedSensitiveField = isCurrentFieldBlocked,
            currentPackageMatched = isCurrentPackageMatched,
            lastStopReason = lastStopReason
        )
    }

    internal fun pruneOldSessions(dir: File, keepMax: Int, excludeFileName: String? = null) {
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") && f.name != excludeFileName }
            ?.sortedByDescending { it.lastModified() } ?: return
        if (files.size <= keepMax) return
        files.drop(keepMax).forEach { it.delete() }
    }

    private fun mapToJson(map: Map<String, Any?>): JSONObject {
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k, anyToJsonValue(v))
        }
        return obj
    }

    private fun anyToJsonValue(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is JSONObject, is JSONArray, is String, is Number, is Boolean -> v
        is Map<*, *> -> {
            val obj = JSONObject()
            for ((mk, mv) in v) {
                if (mk != null) obj.put(mk.toString(), anyToJsonValue(mv))
            }
            obj
        }
        is Iterable<*> -> {
            val arr = JSONArray()
            for (item in v) arr.put(anyToJsonValue(item))
            arr
        }
        is IntArray -> JSONArray().apply { v.forEach { put(it) } }
        is InternalStateSnapshot -> v.toJson()
        else -> v.toString()
    }

    // --- Test helpers ---

    internal fun setSyncWriteForTest(sync: Boolean) {
        syncWriteForTest = sync
    }

    internal fun flushForTest(timeoutMs: Long = 2000L) {
        flushPendingWrites(timeoutMs)
    }

    internal fun resetForTest() {
        stopSession("test_reset")
        flushPendingWrites(2000L)
        synchronized(lifecycleLock) {
            isEnabled = false
            knownEditor = null
            savedSettings = ImeDiagnosticsSettings()
            recomputeAuthorizationLocked()
            _uiState.value = RecordingUiState()
        }
    }
}

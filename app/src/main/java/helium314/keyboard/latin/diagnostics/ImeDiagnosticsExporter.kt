// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DiagnosticSessionSummary(
    val file: File,
    val sessionId: String,
    val wallTimeMs: Long,
    val scenario: String,
    val customLabel: String,
    val level: String,
    val packageFilter: String,
    val includeTextSnippets: Boolean,
    val eventCount: Int,
    val droppedEvents: Int,
    val sizeBytes: Long,
    val isActive: Boolean = false
) {
    fun formattedDate(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(wallTimeMs))
}

data class ExportedDiagnosticFiles(
    val jsonlFile: File,
    val txtFile: File
)

object ImeDiagnosticsExporter {
    private const val EXPORT_PREFIX = "ime_diag_"
    private const val MAX_CACHED_EXPORT_FILES = 12

    // Keys that can hold free-form or raw user content and MUST be stripped during anonymization.
    // Note: "text" is intentionally NOT in this set because IC events store approved structural
    // summaries under params.text ({len, cpLen, mask, trailingSpace, listPrefix, spans, spanDetails});
    // any nested "snippet" or unapproved raw string inside a text summary is stripped schema-aware.
    private val SENSITIVE_STRIP_KEYS = setOf("snippet", "rawText", "clipboard", "apiKey", "customLabel")
    private val APPROVED_TEXT_SUMMARY_KEYS = setOf(
        "null", "len", "cpLen", "truncatedForSummary", "mask", "trailingSpace",
        "listPrefix", "spans", "spanDetails"
    )
    private val TEXT_SUMMARY_CONTAINER_KEYS = setOf("text", "word", "separator", "beforeCursor", "afterCursor", "selectedText", "textBefore")

    fun listSessions(context: Context): List<DiagnosticSessionSummary> {
        val dir = ImeDiagnosticsRecorder.sessionsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") } ?: return emptyList()
        return files.sortedByDescending { it.lastModified() }.map { parseSummary(it) }
    }

    fun deleteSession(context: Context, file: File): Boolean {
        if (ImeDiagnosticsRecorder.isActiveSessionFile(file)) {
            ImeDiagnosticsRecorder.stopSession("deleted_by_user")
            ImeDiagnosticsRecorder.flushPendingWrites(2000L)
        }
        cleanupCachedExportsForSession(context, file.nameWithoutExtension)
        return file.delete()
    }

    fun clearAllSessions(context: Context): Int {
        if (ImeDiagnosticsRecorder.isRecording) {
            ImeDiagnosticsRecorder.stopSession("cleared_by_user")
            ImeDiagnosticsRecorder.flushPendingWrites(2000L)
        }
        cleanupAllCachedExports(context)
        val dir = ImeDiagnosticsRecorder.sessionsDir(context)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".jsonl") } ?: return 0
        var count = 0
        for (f in files) {
            if (f.delete()) count++
        }
        return count
    }

    fun parseSummary(file: File): DiagnosticSessionSummary {
        var sessionId = file.nameWithoutExtension
        var wallTimeMs = file.lastModified()
        var scenario = "UNKNOWN"
        var customLabel = ""
        var level = "passive"
        var packageFilter = "ALL"
        var includeSnippets = false
        var eventCount = 0
        var droppedEvents = 0

        try {
            file.forEachLine(Charsets.UTF_8) { line ->
                if (line.isBlank()) return@forEachLine
                try {
                    val obj = JSONObject(line)
                    when (obj.optString("recordType")) {
                        "session_start" -> {
                            sessionId = obj.optString("sessionId", sessionId)
                            wallTimeMs = obj.optLong("wallTimeMs", wallTimeMs)
                            scenario = obj.optString("scenario", scenario)
                            customLabel = obj.optString("customLabel", "")
                            level = obj.optString("level", level)
                            packageFilter = obj.optString("packageFilter", packageFilter)
                            includeSnippets = obj.optBoolean("includeTextSnippets", false)
                        }
                        "session_end" -> {
                            droppedEvents = obj.optInt("droppedEvents", droppedEvents)
                        }
                        "event" -> eventCount++
                    }
                } catch (_: Exception) {
                    // skip malformed line
                }
            }
        } catch (_: Exception) {
            // ignore read errors
        }

        return DiagnosticSessionSummary(
            file = file,
            sessionId = sessionId,
            wallTimeMs = wallTimeMs,
            scenario = scenario,
            customLabel = customLabel,
            level = level,
            packageFilter = packageFilter,
            includeTextSnippets = includeSnippets,
            eventCount = eventCount,
            droppedEvents = droppedEvents,
            sizeBytes = file.length(),
            isActive = ImeDiagnosticsRecorder.isActiveSessionFile(file)
        )
    }

    /**
     * Schema-aware anonymization for GitHub / external sharing:
     * - Strips raw text snippets, free-form customLabel, clipboard/apiKey fields.
     * - Retains approved structural metadata (lengths, character-class masks, list prefixes, span metadata)
     *   under text-summary objects so the analyzer can still diagnose BUG-01/02/03 on anonymized logs.
     * - Never returns a raw unparsed line on JSON syntax error (replaces with content-free marker).
     */
    fun anonymizeJsonLine(line: String): String {
        if (line.isBlank()) return ""
        return try {
            val obj = JSONObject(line)
            sanitizeObjectRecursive(obj, parentKey = null)
            if (obj.optString("recordType") == "session_start") {
                obj.put("anonymized", true)
                obj.put("includeTextSnippets", false)
                obj.remove("customLabel")
            }
            obj.toString()
        } catch (_: Exception) {
            JSONObject().apply {
                put("recordType", "malformed_redacted")
                put("anonymized", true)
            }.toString()
        }
    }

    private fun sanitizeObjectRecursive(node: Any?, parentKey: String?) {
        when (node) {
            is JSONObject -> {
                val keys = mutableListOf<String>()
                val iter = node.keys()
                while (iter.hasNext()) keys.add(iter.next())
                val isTextSummaryObj = parentKey in TEXT_SUMMARY_CONTAINER_KEYS
                for (k in keys) {
                    if (k in SENSITIVE_STRIP_KEYS) {
                        node.remove(k)
                    } else if (isTextSummaryObj && k !in APPROVED_TEXT_SUMMARY_KEYS) {
                        node.remove(k)
                    } else {
                        val child = node.opt(k)
                        // If a container that should hold a structural summary somehow holds a plain String, redact it
                        if (k in TEXT_SUMMARY_CONTAINER_KEYS && child is String) {
                            node.remove(k)
                        } else {
                            sanitizeObjectRecursive(child, parentKey = k)
                        }
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    sanitizeObjectRecursive(node.opt(i), parentKey = parentKey)
                }
            }
        }
    }

    fun readLines(file: File, anonymize: Boolean): List<String> {
        if (ImeDiagnosticsRecorder.isActiveSessionFile(file)) {
            ImeDiagnosticsRecorder.flushPendingWrites(1000L)
        }
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8)
            .filter { it.isNotBlank() }
            .map { if (anonymize) anonymizeJsonLine(it) else it }
            .filter { it.isNotBlank() }
    }

    fun formatHumanReadableReport(lines: List<String>, anonymize: Boolean): String {
        val effectiveLines = if (anonymize) lines.map { anonymizeJsonLine(it) } else lines
        val sb = StringBuilder()
        var sessionStart: JSONObject? = null
        var sessionEnd: JSONObject? = null
        val events = mutableListOf<JSONObject>()
        var malformedCount = 0

        for (line in effectiveLines) {
            try {
                val obj = JSONObject(line)
                when (obj.optString("recordType")) {
                    "session_start" -> sessionStart = obj
                    "session_end" -> sessionEnd = obj
                    "event" -> events.add(obj)
                    "malformed_redacted" -> malformedCount++
                }
            } catch (_: Exception) {
                malformedCount++
            }
        }

        sb.appendLine("=== LeanType IME Diagnostics Report ===")
        if (sessionStart != null) {
            val isAnon = anonymize || sessionStart.optBoolean("anonymized", false)
            sb.appendLine("Session: ${sessionStart.optString("sessionId")}")
            sb.appendLine("Time: ${sessionStart.optString("wallTimeIso")}")
            sb.appendLine("App: ${sessionStart.optString("applicationId")} ${sessionStart.optString("appVersionName")} (${sessionStart.optInt("appVersionCode")}) commit=${sessionStart.optString("gitCommit")}")
            sb.appendLine("Device: ${sessionStart.optString("deviceManufacturer")} ${sessionStart.optString("deviceModel")} | Android ${sessionStart.optString("androidRelease")} (SDK ${sessionStart.optInt("androidSdk")})")
            val labelPart = if (isAnon) "" else sessionStart.optString("customLabel").takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
            sb.appendLine("Scenario: ${sessionStart.optString("scenario")}$labelPart")
            sb.appendLine("Mode: ${sessionStart.optString("level")} | Filter: ${sessionStart.optString("packageFilter")} | Anonymized: ${isAnon || !sessionStart.optBoolean("includeTextSnippets", false)}")
        }
        sb.appendLine()
        sb.appendLine("--- Timeline (${events.size} events) ---")

        var composingResets = 0
        var selectionUpdates = 0
        var deleteSwipesWithoutDelete = 0

        for (ev in events) {
            val seq = ev.optInt("seq", 0)
            val tMs = ev.optLong("tMs", 0L)
            val actionId = ev.optInt("actionId", 0)
            val gestureId = ev.optInt("gestureId", 0)
            val causal = ev.optString("causalLink", "sync_within_action")
            val type = ev.optString("type", "UNKNOWN")
            val params = ev.optJSONObject("params")
            val result = ev.opt("result")
            val durationMs = if (ev.has("durationMs")) ev.optLong("durationMs") else null
            val stateAfter = ev.optJSONObject("stateAfter")
            val stateBefore = ev.optJSONObject("stateBefore")

            if (type == "COMPOSING_STATE_RESET") composingResets++
            if (type == "ON_UPDATE_SELECTION") selectionUpdates++
            if (type == "DELETE_SWIPE_UP" && params?.optBoolean("willDelete", true) == false) {
                deleteSwipesWithoutDelete++
            }

            val seqStr = String.format(Locale.US, "%04d", seq)
            val timeStr = String.format(Locale.US, "+%04dms", tMs)
            val isAsync = causal.contains("async") || causal.contains("temporal")
            val actionMark = if (isAsync) "~" else ""
            val actionStr = if (actionId > 0) " [A${String.format(Locale.US, "%03d", actionId)}$actionMark]" else ""
            val gestureStr = if (gestureId > 0) "[G$gestureId]" else ""

            sb.append("[$seqStr][$timeStr]$actionStr$gestureStr $type")

            val details = formatEventDetails(params, result, durationMs, stateBefore, stateAfter)
            if (details.isNotEmpty()) {
                sb.append(' ').append(details)
            }
            sb.appendLine()
        }

        sb.appendLine()
        sb.appendLine("--- Quick Summary ---")
        sb.appendLine("Events: ${events.size} | onUpdateSelection: $selectionUpdates | ComposingResets: $composingResets | DeleteSwipeNoOp: $deleteSwipesWithoutDelete | MalformedRedacted: $malformedCount")
        if (sessionEnd != null) {
            sb.appendLine("Ended: reason=${sessionEnd.optString("reason")} duration=${sessionEnd.optLong("tMs")}ms dropped=${sessionEnd.optInt("droppedEvents")}")
        }
        return sb.toString()
    }

    private fun formatEventDetails(
        params: JSONObject?,
        result: Any?,
        durationMs: Long?,
        stateBefore: JSONObject?,
        stateAfter: JSONObject?
    ): String {
        val parts = mutableListOf<String>()
        if (params != null) {
            val iter = params.keys()
            while (iter.hasNext()) {
                val k = iter.next()
                val v = params.opt(k)
                parts += "$k=${formatShortValue(v)}"
            }
        }
        if (result != null && result != JSONObject.NULL) {
            parts += "result=${formatShortValue(result)}"
        }
        if (durationMs != null) {
            parts += "dur=${durationMs}ms"
        }
        val state = stateAfter ?: stateBefore
        if (state != null) {
            val composing = state.optBoolean("mWordComposer.isComposingWord", false)
            val batch = state.optBoolean("mWordComposer.isBatchMode", false)
            val wordLen = state.optInt("mWordComposer.utf16Len", state.optInt("mWordComposer.size", 0))
            val expS = state.optInt("mExpectedSelStart", -1)
            val expE = state.optInt("mExpectedSelEnd", -1)
            val repS = state.optInt("mReportedSelStart", -1)
            val space = state.optString("mSpaceState", "NONE")
            parts += "state(comp=$composing/$wordLen,batch=$batch,exp=[$expS,$expE],rep=$repS,space=$space)"
        }
        return parts.joinToString(" ")
    }

    private fun formatShortValue(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val len = if (v.has("len")) v.optInt("len") else null
            val mask = v.optString("mask", "")
            val snippet = v.optString("snippet", "")
            val listPrefix = v.optString("listPrefix", "")
            if (len != null) {
                buildString {
                    append("{len=").append(len)
                    if (mask.isNotEmpty()) append(",mask=").append(mask)
                    if (listPrefix.isNotEmpty()) append(",list=").append(listPrefix)
                    if (snippet.isNotEmpty()) append(",snip=\"").append(snippet).append("\"")
                    append("}")
                }
            } else {
                v.toString()
            }
        }
        else -> v.toString()
    }

    fun prepareExportFiles(
        context: Context,
        sessionFile: File,
        anonymize: Boolean
    ): ExportedDiagnosticFiles {
        val exportDir = File((context.applicationContext ?: context).cacheDir, "logs").apply { mkdirs() }
        pruneCachedExports(exportDir)
        val suffix = if (anonymize) "_anon" else "_full"
        val base = EXPORT_PREFIX + sessionFile.nameWithoutExtension + suffix
        val jsonlOut = File(exportDir, "$base.jsonl")
        val txtOut = File(exportDir, "$base.txt")

        val lines = readLines(sessionFile, anonymize)
        jsonlOut.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        txtOut.writeText(formatHumanReadableReport(lines, anonymize = false), Charsets.UTF_8)
        return ExportedDiagnosticFiles(jsonlFile = jsonlOut, txtFile = txtOut)
    }

    fun cleanupCachedExportsForSession(context: Context, sessionBaseName: String) {
        val exportDir = File((context.applicationContext ?: context).cacheDir, "logs")
        if (!exportDir.exists()) return
        val prefix = EXPORT_PREFIX + sessionBaseName
        exportDir.listFiles { f -> f.isFile && f.name.startsWith(prefix) }?.forEach { it.delete() }
    }

    fun cleanupAllCachedExports(context: Context) {
        val exportDir = File((context.applicationContext ?: context).cacheDir, "logs")
        if (!exportDir.exists()) return
        exportDir.listFiles { f -> f.isFile && f.name.startsWith(EXPORT_PREFIX) }?.forEach { it.delete() }
    }

    private fun pruneCachedExports(exportDir: File) {
        val files = exportDir.listFiles { f -> f.isFile && f.name.startsWith(EXPORT_PREFIX) }
            ?.sortedByDescending { it.lastModified() } ?: return
        if (files.size <= MAX_CACHED_EXPORT_FILES) return
        files.drop(MAX_CACHED_EXPORT_FILES).forEach { it.delete() }
    }

    fun buildShareIntent(context: Context, file: File, mimeType: String, subject: String): Intent {
        val appContext = context.applicationContext ?: context
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

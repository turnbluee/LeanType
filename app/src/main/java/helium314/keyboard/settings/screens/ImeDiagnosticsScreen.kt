// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import helium314.keyboard.latin.R
import helium314.keyboard.latin.diagnostics.DiagnosticLevel
import helium314.keyboard.latin.diagnostics.DiagnosticScenario
import helium314.keyboard.latin.diagnostics.DiagnosticSessionSummary
import helium314.keyboard.latin.diagnostics.ImeDiagnosticsConfig
import helium314.keyboard.latin.diagnostics.ImeDiagnosticsExporter
import helium314.keyboard.latin.diagnostics.ImeDiagnosticsRecorder
import helium314.keyboard.latin.diagnostics.ImeDiagnosticsSettings
import helium314.keyboard.latin.diagnostics.PackageFilterMode
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.filePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private data class ViewingReportState(
    val session: DiagnosticSessionSummary,
    val anonymized: Boolean,
    val reportText: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImeDiagnosticsScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf(ImeDiagnosticsConfig.load(ctx)) }
    val recState by ImeDiagnosticsRecorder.uiState.collectAsState()
    var sessions by remember { mutableStateOf<List<DiagnosticSessionSummary>>(emptyList()) }
    var viewingReport by remember { mutableStateOf<ViewingReportState?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var pendingSaveSession by remember { mutableStateOf<Pair<DiagnosticSessionSummary, Boolean>?>(null) }

    fun refreshSessionsAsync() {
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                ImeDiagnosticsExporter.listSessions(ctx)
            }
            sessions = loaded
        }
    }

    val saveLauncher = filePicker { uri ->
        val pair = pendingSaveSession ?: return@filePicker
        pendingSaveSession = null
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    val lines = ImeDiagnosticsExporter.readLines(pair.first.file, anonymize = pair.second)
                    ctx.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write((lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8))
                    }
                    true
                } catch (_: Exception) {
                    false
                }
            }
            Toast.makeText(
                ctx,
                if (ok) R.string.ime_diag_saved_toast else R.string.ime_diag_export_failed_toast,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    LaunchedEffect(recState.recording, recState.activeSessionId) {
        ImeDiagnosticsRecorder.initialize(ctx)
        sessions = withContext(Dispatchers.IO) {
            ImeDiagnosticsExporter.listSessions(ctx)
        }
    }

    fun applySettings(updated: ImeDiagnosticsSettings) {
        settings = updated
        ImeDiagnosticsRecorder.updateSettings(ctx, updated)
    }

    fun shareFileAsync(session: DiagnosticSessionSummary, anonymize: Boolean, shareTxt: Boolean) {
        scope.launch {
            val intent = withContext(Dispatchers.IO) {
                try {
                    val exported = ImeDiagnosticsExporter.prepareExportFiles(ctx, session.file, anonymize)
                    val target = if (shareTxt) exported.txtFile else exported.jsonlFile
                    val mime = if (shareTxt) "text/plain" else "application/json"
                    ImeDiagnosticsExporter.buildShareIntent(
                        ctx,
                        target,
                        mime,
                        "LeanType IME Diagnostics ${session.sessionId}"
                    )
                } catch (_: Exception) {
                    null
                }
            }
            if (intent != null) {
                ctx.startActivity(Intent.createChooser(intent, ctx.getString(R.string.ime_diag_share_chooser)))
            } else {
                Toast.makeText(ctx, R.string.ime_diag_export_failed_toast, Toast.LENGTH_SHORT).show()
            }
        }
    }

    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.ime_diag_title),
        settings = emptyList()
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "enable_card") {
                Spacer(modifier = Modifier.height(4.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.ime_diag_enable_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(R.string.ime_diag_enable_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.enabled,
                                onCheckedChange = { applySettings(settings.copy(enabled = it)) }
                            )
                        }

                        HorizontalDivider()

                        val statusText = if (recState.recording) {
                            val min = recState.remainingSeconds / 60
                            val sec = recState.remainingSeconds % 60
                            stringResource(
                                R.string.ime_diag_status_recording,
                                recState.eventCount,
                                String.format(Locale.US, "%02d:%02d", min, sec)
                            )
                        } else {
                            stringResource(R.string.ime_diag_status_idle)
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = if (recState.recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )

                        if (recState.recording && recState.blockedSensitiveField) {
                            Text(
                                text = stringResource(R.string.ime_diag_sensitive_blocked_notice),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        } else if (recState.recording && (recState.waitingForEditor || !recState.currentPackageMatched)) {
                            Text(
                                text = stringResource(
                                    R.string.ime_diag_package_waiting_notice,
                                    recState.packageFilter?.ifEmpty { "(none)" } ?: stringResource(R.string.ime_diag_filter_all)
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (recState.recording) {
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                ImeDiagnosticsRecorder.stopSession("user_stop")
                                                ImeDiagnosticsRecorder.flushPendingWrites(1500L)
                                            }
                                            refreshSessionsAsync()
                                        }
                                    } else {
                                        if (!settings.enabled) {
                                            applySettings(settings.copy(enabled = true))
                                        }
                                        ImeDiagnosticsRecorder.startSession(ctx, trigger = "settings")
                                        refreshSessionsAsync()
                                    }
                                },
                                colors = if (recState.recording) {
                                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                                } else {
                                    ButtonDefaults.buttonColors()
                                }
                            ) {
                                Text(
                                    stringResource(
                                        if (recState.recording) R.string.ime_diag_stop_button else R.string.ime_diag_start_button
                                    )
                                )
                            }
                            if (sessions.isNotEmpty()) {
                                OutlinedButton(onClick = { confirmClearAll = true }) {
                                    Text(stringResource(R.string.ime_diag_clear_all_button))
                                }
                            }
                        }

                        Text(
                            text = stringResource(R.string.ime_diag_keyboard_pill_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item(key = "config_card") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = stringResource(R.string.ime_diag_level_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = settings.level == DiagnosticLevel.PASSIVE,
                                onClick = { applySettings(settings.copy(level = DiagnosticLevel.PASSIVE)) },
                                label = { Text(stringResource(R.string.ime_diag_level_passive)) }
                            )
                            FilterChip(
                                selected = settings.level == DiagnosticLevel.EXTENDED,
                                onClick = { applySettings(settings.copy(level = DiagnosticLevel.EXTENDED)) },
                                label = { Text(stringResource(R.string.ime_diag_level_extended)) }
                            )
                        }
                        Text(
                            text = stringResource(
                                if (settings.level == DiagnosticLevel.PASSIVE) R.string.ime_diag_level_passive_summary
                                else R.string.ime_diag_level_extended_summary
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        HorizontalDivider()

                        Text(
                            text = stringResource(R.string.ime_diag_scenario_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            DiagnosticScenario.entries.forEach { sc ->
                                FilterChip(
                                    selected = settings.scenario == sc,
                                    onClick = { applySettings(settings.copy(scenario = sc)) },
                                    label = { Text(sc.wireName) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = settings.customLabel,
                            onValueChange = { applySettings(settings.copy(customLabel = it.take(64))) },
                            label = { Text(stringResource(R.string.ime_diag_custom_label_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )

                        HorizontalDivider()

                        Text(
                            text = stringResource(R.string.ime_diag_package_filter_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilterChip(
                                selected = settings.packageFilterMode == PackageFilterMode.FIREFOX_ONLY,
                                onClick = { applySettings(settings.copy(packageFilterMode = PackageFilterMode.FIREFOX_ONLY)) },
                                label = { Text(stringResource(R.string.ime_diag_filter_firefox)) }
                            )
                            FilterChip(
                                selected = settings.packageFilterMode == PackageFilterMode.ALL_APPS,
                                onClick = { applySettings(settings.copy(packageFilterMode = PackageFilterMode.ALL_APPS)) },
                                label = { Text(stringResource(R.string.ime_diag_filter_all)) }
                            )
                            FilterChip(
                                selected = settings.packageFilterMode == PackageFilterMode.CUSTOM,
                                onClick = { applySettings(settings.copy(packageFilterMode = PackageFilterMode.CUSTOM)) },
                                label = { Text(stringResource(R.string.ime_diag_filter_custom)) }
                            )
                        }
                        if (settings.packageFilterMode == PackageFilterMode.CUSTOM) {
                            OutlinedTextField(
                                value = settings.customPackageName,
                                onValueChange = { applySettings(settings.copy(customPackageName = it.take(128))) },
                                label = { Text(stringResource(R.string.ime_diag_custom_package_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        HorizontalDivider()

                        Text(
                            text = stringResource(R.string.ime_diag_autostop_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(60, 180, 300, 600).forEach { seconds ->
                                FilterChip(
                                    selected = settings.autoStopSeconds == seconds,
                                    onClick = { applySettings(settings.copy(autoStopSeconds = seconds)) },
                                    label = { Text(stringResource(R.string.ime_diag_autostop_minutes, seconds / 60)) }
                                )
                            }
                        }

                        HorizontalDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = stringResource(R.string.ime_diag_include_snippets_title),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = stringResource(R.string.ime_diag_include_snippets_summary),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.includeTextSnippets,
                                onCheckedChange = { applySettings(settings.copy(includeTextSnippets = it)) }
                            )
                        }
                    }
                }
            }

            item(key = "sessions_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.ime_diag_sessions_header, sessions.size),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    TextButton(onClick = { refreshSessionsAsync() }) {
                        Text(stringResource(R.string.ime_diag_refresh_button))
                    }
                }
            }

            if (sessions.isEmpty()) {
                item(key = "sessions_empty") {
                    Text(
                        text = stringResource(R.string.ime_diag_sessions_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 24.dp)
                    )
                }
            } else {
                items(sessions, key = { it.file.name }) { session ->
                    SessionCard(
                        session = session,
                        onViewAnon = {
                            scope.launch {
                                val report = withContext(Dispatchers.IO) {
                                    val lines = ImeDiagnosticsExporter.readLines(session.file, anonymize = true)
                                    ImeDiagnosticsExporter.formatHumanReadableReport(lines, anonymize = false)
                                }
                                viewingReport = ViewingReportState(session, anonymized = true, reportText = report)
                            }
                        },
                        onShareTxtAnon = { shareFileAsync(session, anonymize = true, shareTxt = true) },
                        onShareJsonlAnon = { shareFileAsync(session, anonymize = true, shareTxt = false) },
                        onShareJsonlFull = { shareFileAsync(session, anonymize = false, shareTxt = false) },
                        onSaveJsonlAnon = {
                            pendingSaveSession = session to true
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("application/json")
                                .putExtra(Intent.EXTRA_TITLE, "${session.sessionId}_anon.jsonl")
                            saveLauncher.launch(intent)
                        },
                        onDelete = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    ImeDiagnosticsExporter.deleteSession(ctx, session.file)
                                }
                                refreshSessionsAsync()
                            }
                        }
                    )
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    viewingReport?.let { state ->
        AlertDialog(
            onDismissRequest = { viewingReport = null },
            title = {
                Text(
                    text = "${state.session.sessionId} (${if (state.anonymized) stringResource(R.string.ime_diag_mode_anon_tag) else stringResource(R.string.ime_diag_mode_full_tag)})",
                    fontSize = 14.sp
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = state.reportText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 14.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("ime_diagnostics", state.reportText))
                    Toast.makeText(ctx, R.string.ime_diag_copied_toast, Toast.LENGTH_SHORT).show()
                }) {
                    Text(stringResource(R.string.ime_diag_copy_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { viewingReport = null }) {
                    Text(stringResource(android.R.string.ok))
                }
            }
        )
    }

    if (confirmClearAll) {
        ConfirmationDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(stringResource(R.string.ime_diag_clear_all_title)) },
            content = { Text(stringResource(R.string.ime_diag_clear_all_message)) },
            confirmButtonText = stringResource(R.string.ime_diag_clear_all_button),
            onConfirmed = {
                confirmClearAll = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        ImeDiagnosticsExporter.clearAllSessions(ctx)
                    }
                    refreshSessionsAsync()
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionCard(
    session: DiagnosticSessionSummary,
    onViewAnon: () -> Unit,
    onShareTxtAnon: () -> Unit,
    onShareJsonlAnon: () -> Unit,
    onShareJsonlFull: () -> Unit,
    onSaveJsonlAnon: () -> Unit,
    onDelete: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val labelSuffix = session.customLabel.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
            val activeTag = if (session.isActive) " • ${stringResource(R.string.ime_diag_session_active_tag)}" else ""
            Text(
                text = "${session.scenario}$labelSuffix$activeTag",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (session.isActive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(
                    R.string.ime_diag_session_meta_line,
                    session.formattedDate(),
                    session.level,
                    session.eventCount,
                    (session.sizeBytes / 1024).coerceAtLeast(1)
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = stringResource(
                    R.string.ime_diag_session_filter_line,
                    session.packageFilter,
                    stringResource(if (session.includeTextSnippets) R.string.ime_diag_on else R.string.ime_diag_off),
                    session.droppedEvents
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedButton(onClick = onViewAnon, enabled = !session.isActive) {
                    Text(stringResource(R.string.ime_diag_view_button), fontSize = 12.sp)
                }
                OutlinedButton(onClick = onShareTxtAnon, enabled = !session.isActive) {
                    Text(stringResource(R.string.ime_diag_share_txt_github), fontSize = 12.sp)
                }
                OutlinedButton(onClick = onShareJsonlAnon, enabled = !session.isActive) {
                    Text(stringResource(R.string.ime_diag_share_jsonl_anon), fontSize = 12.sp)
                }
                if (session.includeTextSnippets) {
                    OutlinedButton(onClick = onShareJsonlFull, enabled = !session.isActive) {
                        Text(stringResource(R.string.ime_diag_share_jsonl_full), fontSize = 12.sp)
                    }
                }
                OutlinedButton(onClick = onSaveJsonlAnon, enabled = !session.isActive) {
                    Text(stringResource(R.string.ime_diag_save_anon_button), fontSize = 12.sp)
                }
                TextButton(onClick = onDelete, enabled = !session.isActive) {
                    Text(
                        stringResource(R.string.delete),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

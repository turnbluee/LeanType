/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.settings.screens

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.CategorizedSettingsScreen
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.NextScreenIcon
import helium314.keyboard.settings.SettingsContainer
import helium314.keyboard.settings.preferences.ListPreference
import helium314.keyboard.settings.SettingsWithoutKey
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.dialogs.TextInputDialog
import helium314.keyboard.settings.dialogs.ListPickerDialog
import helium314.keyboard.settings.preferences.SliderPreference
import helium314.keyboard.settings.preferences.SwitchPreference
import helium314.keyboard.settings.Theme

import helium314.keyboard.settings.preferences.BackupRestorePreference
import helium314.keyboard.settings.preferences.LoadGestureLibPreference
import helium314.keyboard.settings.previewDark
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import helium314.keyboard.settings.FeedbackManager
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import java.util.Locale


@Composable
fun AdvancedSettingsScreen(
    onClickBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val activity = ctx.getActivity() as? SettingsActivity
    val prefChanged = (activity?.prefChanged ?: MutableStateFlow(0)).collectAsState()


    val items = remember(prefChanged.value) {
        listOfNotNull(
            Settings.PREF_ALWAYS_INCOGNITO_MODE,
            Settings.PREF_DISABLE_NETWORK,
            SettingsWithoutKey.APP_QUIRKS,
            SettingsWithoutKey.BACKGROUND_SERVICES,
            SettingsWithoutKey.BACKUP_RESTORE,
            SettingsWithoutKey.IME_DIAGNOSTICS,
            if (BuildConfig.DEBUG || prefs.getBoolean(DebugSettings.PREF_SHOW_DEBUG_SETTINGS, Defaults.PREF_SHOW_DEBUG_SETTINGS))
                SettingsWithoutKey.DEBUG_SETTINGS else null,
            R.string.fine_tune_advanced_title,

            Settings.PREF_PHYSICAL_KEYBOARD_LAYOUT,
            Settings.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP,
            Settings.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY,
            Settings.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS,
            Settings.PREF_EMOJI_MAX_SDK,
            Settings.PREF_URL_DETECTION,
        )
    }
    CategorizedSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.settings_screen_advanced),
        settings = items
    )
}

// Settings defined below but shown on other screens: each list is registered with the screen
// that shows it, so a long press in the search opens that screen and not the advanced one.
private val translationSettingKeys = setOf(
    SettingsWithoutKey.TRANSLATION_ENGINE,
    SettingsWithoutKey.TRANSLATION_SOURCE_LANGUAGE,
    SettingsWithoutKey.GEMINI_TARGET_LANGUAGE,
)
private val aiIntegrationSettingKeys = setOf(
    SettingsWithoutKey.GEMINI_API_KEY, SettingsWithoutKey.GEMINI_MODEL, SettingsWithoutKey.AI_PROVIDER,
    SettingsWithoutKey.GEMINI_CONNECTION_TEST,
    SettingsWithoutKey.GEMINI_THINKING_LEVEL, SettingsWithoutKey.GEMINI_TEMPERATURE,
    SettingsWithoutKey.GEMINI_ADVANCED_GENERATION, SettingsWithoutKey.GEMINI_TIMEOUT,
    SettingsWithoutKey.GEMINI_AUTO_RETRY, SettingsWithoutKey.GEMINI_DIAGNOSTICS,
    SettingsWithoutKey.GEMINI_LAST_REQUEST_STATS,
    SettingsWithoutKey.GROQ_TOKEN, SettingsWithoutKey.GROQ_MODEL,
    SettingsWithoutKey.HUGGINGFACE_TOKEN, SettingsWithoutKey.HUGGINGFACE_MODEL, SettingsWithoutKey.HUGGINGFACE_ENDPOINT,
    SettingsWithoutKey.OPENAI_USE_MAX_COMPLETION_TOKENS, SettingsWithoutKey.OPENAI_OMIT_TEMPERATURE,
    SettingsWithoutKey.AI_ALLOW_INSECURE_CONNECTIONS, SettingsWithoutKey.CLOUD_AI_MAX_TOKENS,
    SettingsWithoutKey.TRANSLATE_GEMINI_MODEL, SettingsWithoutKey.TRANSLATE_GROQ_MODEL, SettingsWithoutKey.TRANSLATE_HUGGINGFACE_MODEL,
    SettingsWithoutKey.VOICE_GEMINI_MODEL, SettingsWithoutKey.VOICE_GROQ_MODEL, SettingsWithoutKey.VOICE_HUGGINGFACE_MODEL,
    SettingsWithoutKey.CUSTOM_AI_KEYS, SettingsWithoutKey.LOAD_OFFLINE_AI_PLUGIN,
    SettingsWithoutKey.OFFLINE_KEEP_MODEL_LOADED, SettingsWithoutKey.OFFLINE_MODEL_PATH,
)

fun createAdvancedScreenSettings(context: Context) =
    createAdvancedSettings(context).filter { it.key !in aiIntegrationSettingKeys && it.key !in translationSettingKeys }

fun createAIIntegrationSettings(context: Context) = createAdvancedSettings(context).filter { it.key in aiIntegrationSettingKeys }

fun createTranslationSettings(context: Context) = createAdvancedSettings(context).filter { it.key in translationSettingKeys }

/** Keeps the saved model in a fetched model list, so the setting still shows it if the provider no longer lists it */
private fun withSavedModel(items: List<Pair<String, String>>, savedModel: String) =
    if (savedModel.isBlank() || items.any { it.second == savedModel }) items else items + (savedModel to savedModel)

@SuppressLint("ApplySharedPref")
private fun createAdvancedSettings(context: Context) = listOfNotNull(
    Setting(context, Settings.PREF_ALWAYS_INCOGNITO_MODE,
        R.string.incognito, R.string.prefs_force_incognito_mode_summary)
    {
        SwitchPreference(it, Defaults.PREF_ALWAYS_INCOGNITO_MODE) { KeyboardSwitcher.getInstance().setThemeNeedsReload() }
    },
    Setting(context, Settings.PREF_PHYSICAL_KEYBOARD_LAYOUT, R.string.prefs_physical_keyboard_layout,
        R.string.prefs_physical_keyboard_layout_summary) { setting ->
        val items = listOf(
            stringResource(R.string.physical_keyboard_layout_match_soft) to Defaults.PREF_PHYSICAL_KEYBOARD_LAYOUT,
            stringResource(R.string.physical_keyboard_layout_system_default) to "system_default",
            "AZERTY (French)" to "azerty",
            "QWERTZ (German)" to "qwertz",
            "QWERTY" to "qwerty",
            "Dvorak" to "dvorak",
            "Colemak" to "colemak",
            "Colemak Mod-DH" to "colemak_dh",
            "Workman" to "workman",
            "Bépo (French)" to "bepo",
            "PC QWERTY" to "pcqwerty",
        )
        ListPreference(setting, items, Defaults.PREF_PHYSICAL_KEYBOARD_LAYOUT)
    },
    Setting(context, Settings.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP, R.string.prefs_physical_key_long_press_popup,
        R.string.prefs_physical_key_long_press_popup_summary)
    {
        SwitchPreference(it, Defaults.PREF_PHYSICAL_KEY_LONG_PRESS_POPUP)
    },
    Setting(context, Settings.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY, R.string.prefs_enable_emoji_alt_physical_key,
        R.string.prefs_enable_emoji_alt_physical_key_summary)
    {
        SwitchPreference(it, Defaults.PREF_ENABLE_EMOJI_ALT_PHYSICAL_KEY)
    },
    Setting(context, Settings.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS, R.string.prefs_physical_keyboard_suggestion_shortcuts,
        R.string.prefs_physical_keyboard_suggestion_shortcuts_summary) { setting ->
        val items = listOf(
            stringResource(R.string.physical_keyboard_shortcut_disabled) to "disabled",
            stringResource(R.string.physical_keyboard_shortcut_alt) to "alt",
            stringResource(R.string.physical_keyboard_shortcut_ctrl) to "ctrl",
            stringResource(R.string.physical_keyboard_shortcut_number) to "number",
        )
        ListPreference(setting, items, Defaults.PREF_PHYSICAL_KEYBOARD_SUGGESTION_SHORTCUTS)
    },
    Setting(context, SettingsWithoutKey.BACKUP_RESTORE, R.string.backup_restore_title) {
        BackupRestorePreference(it)
    },
    Setting(context, SettingsWithoutKey.APP_QUIRKS, R.string.app_quirks_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.app_quirks_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.AppQuirks) }
        ) { NextScreenIcon() }
    },
    Setting(context, SettingsWithoutKey.BACKGROUND_SERVICES, R.string.background_services_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.background_services_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.BackgroundServices) }
        ) { NextScreenIcon() }
    },
    Setting(context, SettingsWithoutKey.IME_DIAGNOSTICS, R.string.ime_diag_title) {
        Preference(
            name = it.title,
            description = stringResource(R.string.ime_diag_summary),
            onClick = { SettingsDestination.navigateTo(SettingsDestination.ImeDiagnostics) }
        ) { NextScreenIcon() }
    },
    Setting(context, SettingsWithoutKey.DEBUG_SETTINGS, R.string.debug_settings_title) {
        Preference(
            name = it.title,
            onClick = { SettingsDestination.navigateTo(SettingsDestination.Debug) }
        ) { NextScreenIcon() }
    },
    Setting(context, Settings.PREF_EMOJI_MAX_SDK, R.string.prefs_key_emoji_max_sdk) { setting ->
        val ctx = LocalContext.current
        SliderPreference(
            name = setting.title,
            key = setting.key,
            default = 0,
            range = 21f..35f,
            description = {
                "Android " + when(it) {
                    21 -> "5.0"
                    22 -> "5.1"
                    23 -> "6"
                    24 -> "7.0"
                    25 -> "7.1"
                    26 -> "8.0"
                    27 -> "8.1"
                    28 -> "9"
                    29 -> "10"
                    30 -> "11"
                    31 -> "12"
                    32 -> "12L"
                    33 -> "13"
                    34 -> "14"
                    35 -> "15"
                    else -> "version unknown"
                }
            },
            onConfirmed = {
                SupportedEmojis.load(ctx)
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            }
        )
    },
    Setting(context, Settings.PREF_URL_DETECTION, R.string.url_detection_title, R.string.url_detection_summary) {
        SwitchPreference(it, Defaults.PREF_URL_DETECTION)
    },

    Setting(context, SettingsWithoutKey.GEMINI_API_KEY, R.string.gemini_api_key_title, R.string.gemini_api_key_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        Preference(
            name = setting.title,
            description = if (service.hasApiKey()) stringResource(R.string.key_set) else stringResource(R.string.gemini_api_key_summary),
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.gemini_api_key_hint)) },
                initialText = service.getApiKey() ?: "",
                onConfirmed = { service.setApiKey(it) },
                title = { Text(stringResource(R.string.gemini_api_key_title)) },
                neutralButtonText = if (service.hasApiKey()) stringResource(R.string.delete) else null,
                onNeutral = { service.setApiKey(null) },
                extraContent = {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        androidx.compose.material3.Button(
                            onClick = {
                                val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://aistudio.google.com/app/apikey"))
                                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                ctx.startActivity(intent)
                            }
                        ) {
                            Text(stringResource(R.string.get_api_key))
                        }
                    }
                }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_MODEL, R.string.gemini_model_title, R.string.gemini_model_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        var items by remember { mutableStateOf(helium314.keyboard.latin.utils.ProofreadService.AVAILABLE_MODELS.map { it to it }) }
        var selectedModel by remember { mutableStateOf(service.getModelName()) }
        var isLoading by remember { mutableStateOf(true) }
        var showListDialog by rememberSaveable { mutableStateOf(false) }
        var showCustomDialog by rememberSaveable { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            val models = service.fetchAvailableModels(helium314.keyboard.latin.utils.ProofreadService.AIProvider.GEMINI)
            items = withSavedModel(models.map { it to it }, selectedModel)
            isLoading = false
        }

        val customOptionValue = "__custom_gemini_model__"
        val dialogItems = remember(items, selectedModel) {
            withSavedModel(items, selectedModel) + (ctx.getString(R.string.gemini_model_custom_option) to customOptionValue)
        }

        Preference(
            name = setting.title,
            description = selectedModel,
            onClick = { showListDialog = true }
        )

        if (showListDialog) {
            ListPickerDialog(
                onDismissRequest = { showListDialog = false },
                items = dialogItems,
                onItemSelected = { chosen ->
                    showListDialog = false
                    if (chosen.second == customOptionValue) {
                        showCustomDialog = true
                    } else {
                        service.setModelName(chosen.second)
                        selectedModel = chosen.second
                        helium314.keyboard.latin.ai.GeminiSettingsStore.notifyModelChanged()
                    }
                },
                selectedItem = dialogItems.firstOrNull { it.second == selectedModel },
                title = {
                    androidx.compose.foundation.layout.Column {
                        Text(setting.title)
                        if (isLoading) {
                            androidx.compose.material3.LinearProgressIndicator(
                                Modifier.fillMaxWidth().padding(top = 8.dp)
                            )
                        }
                    }
                },
                getItemName = { it.first },
                allowSearch = true
            )
        }

        if (showCustomDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomDialog = false },
                onConfirmed = { input ->
                    val trimmed = input.trim().removePrefix("models/")
                    if (trimmed.isNotEmpty()) {
                        service.setModelName(trimmed)
                        selectedModel = trimmed
                        items = withSavedModel(items, trimmed)
                        helium314.keyboard.latin.ai.GeminiSettingsStore.notifyModelChanged()
                    }
                    showCustomDialog = false
                },
                title = { Text(setting.title) },
                textInputLabel = { Text(stringResource(R.string.gemini_model_custom_hint)) },
                initialText = selectedModel,
                checkTextValid = { it.trim().isNotEmpty() }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_THINKING_LEVEL, R.string.gemini_thinking_level_title, R.string.gemini_thinking_level_summary) { setting ->
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val modelRev by helium314.keyboard.latin.ai.GeminiSettingsStore.modelRevision.collectAsState()
        val currentModel = remember(modelRev) { service.getModelName() }
        val capabilities = remember(currentModel) { helium314.keyboard.latin.ai.GeminiModelCapabilities.forModel(currentModel) }

        var selectedLevel by remember(currentModel) {
            mutableStateOf(helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalThinkingLevel(prefs, currentModel))
        }
        var showDialog by rememberSaveable { mutableStateOf(false) }

        fun levelLabel(level: helium314.keyboard.latin.ai.GeminiThinkingLevel): String = when (level) {
            helium314.keyboard.latin.ai.GeminiThinkingLevel.DEFAULT -> ctx.getString(R.string.gemini_thinking_level_default)
            helium314.keyboard.latin.ai.GeminiThinkingLevel.MINIMAL -> ctx.getString(R.string.gemini_thinking_level_minimal)
            helium314.keyboard.latin.ai.GeminiThinkingLevel.LOW -> ctx.getString(R.string.gemini_thinking_level_low)
            helium314.keyboard.latin.ai.GeminiThinkingLevel.MEDIUM -> ctx.getString(R.string.gemini_thinking_level_medium)
            helium314.keyboard.latin.ai.GeminiThinkingLevel.HIGH -> ctx.getString(R.string.gemini_thinking_level_high)
            helium314.keyboard.latin.ai.GeminiThinkingLevel.XHIGH -> ctx.getString(R.string.gemini_thinking_level_xhigh)
        }

        val isSupported = capabilities.thinkingMode == helium314.keyboard.latin.ai.ThinkingSupportMode.THINKING_LEVEL
        val effectiveDisplayLevel = if (capabilities.supportsThinkingLevel(selectedLevel)) {
            selectedLevel
        } else {
            helium314.keyboard.latin.ai.GeminiThinkingLevel.DEFAULT
        }
        val description = when (capabilities.thinkingMode) {
            helium314.keyboard.latin.ai.ThinkingSupportMode.THINKING_LEVEL -> {
                if (selectedLevel != helium314.keyboard.latin.ai.GeminiThinkingLevel.DEFAULT &&
                    !capabilities.supportsThinkingLevel(selectedLevel)
                ) {
                    ctx.getString(R.string.gemini_thinking_fallback_format, levelLabel(selectedLevel), currentModel)
                } else {
                    levelLabel(effectiveDisplayLevel)
                }
            }
            helium314.keyboard.latin.ai.ThinkingSupportMode.THINKING_BUDGET_ONLY ->
                ctx.getString(R.string.gemini_thinking_budget_only_summary, currentModel)
            helium314.keyboard.latin.ai.ThinkingSupportMode.NONE ->
                ctx.getString(R.string.gemini_thinking_unsupported_summary, currentModel)
        }

        Preference(
            name = setting.title,
            description = description,
            enabled = isSupported,
            onClick = { showDialog = true }
        )

        if (showDialog && isSupported) {
            val items = capabilities.supportedThinkingLevels.map { levelLabel(it) to it }
            ListPickerDialog(
                onDismissRequest = { showDialog = false },
                items = items,
                onItemSelected = { chosen ->
                    showDialog = false
                    selectedLevel = chosen.second
                    helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalThinkingLevel(prefs, chosen.second)
                },
                selectedItem = items.firstOrNull { it.second == effectiveDisplayLevel } ?: items.firstOrNull(),
                title = { Text(setting.title) },
                getItemName = { it.first },
                allowSearch = false
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_TEMPERATURE, R.string.gemini_temperature_title, R.string.gemini_temperature_summary) { setting ->
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val modelRev by helium314.keyboard.latin.ai.GeminiSettingsStore.modelRevision.collectAsState()
        val currentModel = remember(modelRev) { service.getModelName() }
        val capabilities = remember(currentModel) { helium314.keyboard.latin.ai.GeminiModelCapabilities.forModel(currentModel) }

        var selectedTemp by remember { mutableStateOf(helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTemperaturePref(prefs)) }
        var showListDialog by rememberSaveable { mutableStateOf(false) }
        var showCustomDialog by rememberSaveable { mutableStateOf(false) }

        val customOptionValue = "__custom_gemini_temp__"
        val presets = buildList {
            add(ctx.getString(R.string.gemini_temperature_api_default) to helium314.keyboard.latin.ai.GeminiSettingsStore.TEMP_API_DEFAULT)
            helium314.keyboard.latin.ai.GeminiSettingsStore.TEMPERATURE_PRESETS.forEach { preset ->
                add(preset to preset)
            }
            add(ctx.getString(R.string.gemini_temperature_custom_option) to customOptionValue)
        }

        val description = if (!capabilities.supportsTemperature) {
            ctx.getString(R.string.gemini_temperature_unsupported_summary, currentModel)
        } else if (selectedTemp == helium314.keyboard.latin.ai.GeminiSettingsStore.TEMP_API_DEFAULT) {
            ctx.getString(R.string.gemini_temperature_api_default)
        } else {
            selectedTemp
        }

        Preference(
            name = setting.title,
            description = description,
            enabled = capabilities.supportsTemperature,
            onClick = { showListDialog = true }
        )

        if (showListDialog && capabilities.supportsTemperature) {
            ListPickerDialog(
                onDismissRequest = { showListDialog = false },
                items = presets,
                onItemSelected = { chosen ->
                    showListDialog = false
                    if (chosen.second == customOptionValue) {
                        showCustomDialog = true
                    } else {
                        helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTemperaturePref(prefs, chosen.second)
                        selectedTemp = helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTemperaturePref(prefs)
                    }
                },
                selectedItem = presets.firstOrNull { it.second == selectedTemp } ?: presets.last(),
                title = { Text(setting.title) },
                getItemName = { it.first },
                allowSearch = false
            )
        }

        if (showCustomDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomDialog = false },
                onConfirmed = { input ->
                    val parsed = helium314.keyboard.latin.ai.GeminiSettingsStore.parseTemperature(input)
                    if (parsed != null) {
                        val formatted = helium314.keyboard.latin.ai.GeminiSettingsStore.formatTemperature(parsed)
                        helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTemperaturePref(prefs, formatted)
                        selectedTemp = formatted
                    }
                    showCustomDialog = false
                },
                title = { Text(setting.title) },
                textInputLabel = { Text(stringResource(R.string.gemini_temperature_custom_hint)) },
                initialText = if (selectedTemp == helium314.keyboard.latin.ai.GeminiSettingsStore.TEMP_API_DEFAULT) "" else selectedTemp,
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                checkTextValid = { helium314.keyboard.latin.ai.GeminiSettingsStore.parseTemperature(it) != null }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_CONNECTION_TEST, R.string.gemini_connection_test_title, R.string.gemini_connection_test_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var showDialog by rememberSaveable { mutableStateOf(false) }
        var isTesting by remember { mutableStateOf(false) }
        var statusText by remember { mutableStateOf<String?>(null) }

        Preference(
            name = setting.title,
            description = setting.description,
            onClick = {
                statusText = null
                showDialog = true
            }
        )

        if (showDialog) {
            ConfirmationDialog(
                onDismissRequest = { if (!isTesting) showDialog = false },
                onConfirmed = { if (!isTesting) showDialog = false },
                title = { Text(setting.title) },
                content = {
                    androidx.compose.foundation.layout.Column(
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                    ) {
                        androidx.compose.material3.Button(
                            enabled = !isTesting,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                isTesting = true
                                statusText = ctx.getString(R.string.gemini_test_in_progress)
                                scope.launch {
                                    val res = service.testApiKey()
                                    statusText = res.fold(
                                        onSuccess = { it },
                                        onFailure = { it.message ?: ctx.getString(R.string.gemini_err_unknown, "error") }
                                    )
                                    isTesting = false
                                }
                            }
                        ) {
                            Text(stringResource(R.string.gemini_test_key_button))
                        }
                        androidx.compose.material3.OutlinedButton(
                            enabled = !isTesting,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                isTesting = true
                                statusText = ctx.getString(R.string.gemini_test_in_progress)
                                scope.launch {
                                    val res = service.testSelectedModel()
                                    statusText = res.fold(
                                        onSuccess = { it },
                                        onFailure = { it.message ?: ctx.getString(R.string.gemini_err_unknown, "error") }
                                    )
                                    isTesting = false
                                }
                            }
                        ) {
                            Text(stringResource(R.string.gemini_test_model_button))
                        }
                        if (statusText != null) {
                            Text(
                                text = statusText!!,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_ADVANCED_GENERATION, R.string.gemini_advanced_generation_title) { setting ->
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val modelRev by helium314.keyboard.latin.ai.GeminiSettingsStore.modelRevision.collectAsState()
        val currentModel = remember(modelRev) { service.getModelName() }
        val capabilities = remember(currentModel) { helium314.keyboard.latin.ai.GeminiModelCapabilities.forModel(currentModel) }

        var topKPref by remember { mutableStateOf(helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTopKPref(prefs)) }
        var topPPref by remember { mutableStateOf(helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTopPPref(prefs)) }
        var showMenuDialog by rememberSaveable { mutableStateOf(false) }
        var showTopKDialog by rememberSaveable { mutableStateOf(false) }
        var showCustomTopKDialog by rememberSaveable { mutableStateOf(false) }
        var showTopPDialog by rememberSaveable { mutableStateOf(false) }
        var showCustomTopPDialog by rememberSaveable { mutableStateOf(false) }

        val supported = capabilities.supportsTopK || capabilities.supportsTopP
        fun labelOrApiDefault(v: String) =
            if (v == helium314.keyboard.latin.ai.GeminiSettingsStore.PARAM_API_DEFAULT) {
                ctx.getString(R.string.gemini_sampling_api_default)
            } else v

        val summary = if (!supported) {
            ctx.getString(R.string.gemini_sampling_unsupported_summary, currentModel)
        } else {
            ctx.getString(R.string.gemini_advanced_generation_summary, labelOrApiDefault(topKPref), labelOrApiDefault(topPPref))
        }

        Preference(
            name = setting.title,
            description = summary,
            enabled = supported,
            onClick = { showMenuDialog = true }
        )

        if (showMenuDialog && supported) {
            ConfirmationDialog(
                onDismissRequest = { showMenuDialog = false },
                onConfirmed = { showMenuDialog = false },
                title = { Text(setting.title) },
                content = {
                    androidx.compose.foundation.layout.Column {
                        Preference(
                            name = stringResource(R.string.gemini_top_k_title),
                            description = labelOrApiDefault(topKPref),
                            enabled = capabilities.supportsTopK,
                            onClick = { showTopKDialog = true }
                        )
                        Preference(
                            name = stringResource(R.string.gemini_top_p_title),
                            description = labelOrApiDefault(topPPref),
                            enabled = capabilities.supportsTopP,
                            onClick = { showTopPDialog = true }
                        )
                    }
                }
            )
        }

        if (showTopKDialog) {
            val customVal = "__custom_topk__"
            val items = buildList {
                add(ctx.getString(R.string.gemini_sampling_api_default) to helium314.keyboard.latin.ai.GeminiSettingsStore.PARAM_API_DEFAULT)
                helium314.keyboard.latin.ai.GeminiSettingsStore.TOP_K_PRESETS.forEach { add(it to it) }
                add(ctx.getString(R.string.gemini_temperature_custom_option) to customVal)
            }
            ListPickerDialog(
                onDismissRequest = { showTopKDialog = false },
                items = items,
                onItemSelected = { chosen ->
                    showTopKDialog = false
                    if (chosen.second == customVal) showCustomTopKDialog = true
                    else {
                        helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTopKPref(prefs, chosen.second)
                        topKPref = helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTopKPref(prefs)
                    }
                },
                selectedItem = items.firstOrNull { it.second == topKPref } ?: items.last(),
                title = { Text(stringResource(R.string.gemini_top_k_title)) },
                getItemName = { it.first },
                allowSearch = false
            )
        }

        if (showCustomTopKDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomTopKDialog = false },
                onConfirmed = { input ->
                    val parsed = helium314.keyboard.latin.ai.GeminiSettingsStore.parseTopK(input)
                    if (parsed != null) {
                        helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTopKPref(prefs, parsed.toString())
                        topKPref = parsed.toString()
                    }
                    showCustomTopKDialog = false
                },
                title = { Text(stringResource(R.string.gemini_top_k_title)) },
                textInputLabel = { Text(stringResource(R.string.gemini_top_k_custom_hint)) },
                initialText = if (topKPref == helium314.keyboard.latin.ai.GeminiSettingsStore.PARAM_API_DEFAULT) "" else topKPref,
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                checkTextValid = { helium314.keyboard.latin.ai.GeminiSettingsStore.parseTopK(it) != null }
            )
        }

        if (showTopPDialog) {
            val customVal = "__custom_topp__"
            val items = buildList {
                add(ctx.getString(R.string.gemini_sampling_api_default) to helium314.keyboard.latin.ai.GeminiSettingsStore.PARAM_API_DEFAULT)
                helium314.keyboard.latin.ai.GeminiSettingsStore.TOP_P_PRESETS.forEach { add(it to it) }
                add(ctx.getString(R.string.gemini_temperature_custom_option) to customVal)
            }
            ListPickerDialog(
                onDismissRequest = { showTopPDialog = false },
                items = items,
                onItemSelected = { chosen ->
                    showTopPDialog = false
                    if (chosen.second == customVal) showCustomTopPDialog = true
                    else {
                        helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTopPPref(prefs, chosen.second)
                        topPPref = helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTopPPref(prefs)
                    }
                },
                selectedItem = items.firstOrNull { it.second == topPPref } ?: items.last(),
                title = { Text(stringResource(R.string.gemini_top_p_title)) },
                getItemName = { it.first },
                allowSearch = false
            )
        }

        if (showCustomTopPDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomTopPDialog = false },
                onConfirmed = { input ->
                    val parsed = helium314.keyboard.latin.ai.GeminiSettingsStore.parseTopP(input)
                    if (parsed != null) {
                        val formatted = helium314.keyboard.latin.ai.GeminiSettingsStore.formatDecimal(parsed)
                        helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTopPPref(prefs, formatted)
                        topPPref = formatted
                    }
                    showCustomTopPDialog = false
                },
                title = { Text(stringResource(R.string.gemini_top_p_title)) },
                textInputLabel = { Text(stringResource(R.string.gemini_top_p_custom_hint)) },
                initialText = if (topPPref == helium314.keyboard.latin.ai.GeminiSettingsStore.PARAM_API_DEFAULT) "" else topPPref,
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                checkTextValid = { helium314.keyboard.latin.ai.GeminiSettingsStore.parseTopP(it) != null }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_TIMEOUT, R.string.gemini_timeout_title, R.string.gemini_timeout_summary) { setting ->
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        var timeoutSec by remember { mutableStateOf(helium314.keyboard.latin.ai.GeminiSettingsStore.getGlobalTimeoutSeconds(prefs)) }
        var showDialog by rememberSaveable { mutableStateOf(false) }

        val items = helium314.keyboard.latin.ai.GeminiSettingsStore.TIMEOUT_PRESETS_SECONDS.map { sec ->
            ctx.getString(R.string.gemini_timeout_seconds_format, sec) to sec
        }

        Preference(
            name = setting.title,
            description = ctx.getString(R.string.gemini_timeout_seconds_format, timeoutSec),
            onClick = { showDialog = true }
        )

        if (showDialog) {
            ListPickerDialog(
                onDismissRequest = { showDialog = false },
                items = items,
                onItemSelected = { chosen ->
                    showDialog = false
                    timeoutSec = chosen.second
                    helium314.keyboard.latin.ai.GeminiSettingsStore.setGlobalTimeoutSeconds(prefs, chosen.second)
                },
                selectedItem = items.firstOrNull { it.second == timeoutSec },
                title = { Text(setting.title) },
                getItemName = { it.first },
                allowSearch = false
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_AUTO_RETRY, R.string.gemini_auto_retry_title, R.string.gemini_auto_retry_summary) { setting ->
        SwitchPreference(
            name = setting.title,
            key = Settings.PREF_GEMINI_AUTO_RETRY,
            default = Defaults.PREF_GEMINI_AUTO_RETRY,
            description = setting.description
        )
    },
    Setting(context, SettingsWithoutKey.GEMINI_DIAGNOSTICS, R.string.gemini_diagnostics_title, R.string.gemini_diagnostics_summary) { setting ->
        SwitchPreference(
            name = setting.title,
            key = Settings.PREF_GEMINI_DIAGNOSTICS_ENABLED,
            default = Defaults.PREF_GEMINI_DIAGNOSTICS_ENABLED,
            description = setting.description
        )
    },
    Setting(context, SettingsWithoutKey.GEMINI_LAST_REQUEST_STATS, R.string.gemini_diag_history_title) { setting ->
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        var history by remember { mutableStateOf(helium314.keyboard.latin.ai.GeminiDiagnosticsStore.getHistory(prefs)) }
        var showDialog by rememberSaveable { mutableStateOf(false) }
        var keyFilter by rememberSaveable { mutableStateOf(helium314.keyboard.latin.ai.GeminiDiagnosticsStore.KEY_FILTER_ALL) }
        var modelFilter by rememberSaveable { mutableStateOf<String?>(null) }

        val na = ctx.getString(R.string.gemini_last_stats_na)
        val totalSummary = remember(history) { helium314.keyboard.latin.ai.GeminiDiagnosticsStore.computeSummary(history) }
        val summaryLine = if (history.isEmpty()) {
            ctx.getString(R.string.gemini_last_stats_summary_empty)
        } else {
            ctx.getString(
                R.string.gemini_diag_history_summary,
                totalSummary.totalCount,
                totalSummary.successCount,
                totalSummary.errorCount
            )
        }

        Preference(
            name = setting.title,
            description = summaryLine,
            onClick = {
                history = helium314.keyboard.latin.ai.GeminiDiagnosticsStore.getHistory(prefs)
                showDialog = true
            }
        )

        if (showDialog) {
            val filtered = helium314.keyboard.latin.ai.GeminiDiagnosticsStore.filter(history, keyFilter, modelFilter)
            val statsSummary = helium314.keyboard.latin.ai.GeminiDiagnosticsStore.computeSummary(filtered)
            val distinctKeys = remember(history) {
                history.map { it.customKeyIndex ?: helium314.keyboard.latin.ai.GeminiDiagnosticsStore.KEY_FILTER_PROOFREAD }
                    .distinct()
                    .sorted()
            }
            val distinctModels = remember(history) { history.map { it.model }.distinct().sorted() }
            val timeFormat = remember { java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

            fun fmtMs(v: Long?) = v?.let { ctx.getString(R.string.gemini_duration_ms_format, it) } ?: na

            ConfirmationDialog(
                onDismissRequest = { showDialog = false },
                onConfirmed = { showDialog = false },
                title = { Text(stringResource(R.string.gemini_diag_history_title)) },
                neutralButtonText = if (history.isNotEmpty()) stringResource(R.string.gemini_last_stats_clear) else null,
                onNeutral = {
                    helium314.keyboard.latin.ai.GeminiDiagnosticsStore.clear(prefs)
                    history = emptyList()
                    keyFilter = helium314.keyboard.latin.ai.GeminiDiagnosticsStore.KEY_FILTER_ALL
                    modelFilter = null
                },
                content = {
                    if (history.isEmpty()) {
                        Text(stringResource(R.string.gemini_last_stats_summary_empty))
                    } else {
                        androidx.compose.foundation.layout.Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 420.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                        ) {
                            // Summary block
                            Text(
                                text = stringResource(R.string.gemini_diag_summary_header),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = ctx.getString(R.string.gemini_diag_success_error_counts, statsSummary.successCount, statsSummary.errorCount),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = ctx.getString(
                                    R.string.gemini_diag_latency_stats,
                                    fmtMs(statsSummary.avgSuccessDurationMs),
                                    fmtMs(statsSummary.medianSuccessDurationMs),
                                    fmtMs(statsSummary.minSuccessDurationMs),
                                    fmtMs(statsSummary.maxSuccessDurationMs)
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = ctx.getString(
                                    R.string.gemini_diag_avg_thoughts,
                                    statsSummary.avgThoughtsTokens?.toString() ?: na
                                ),
                                style = MaterialTheme.typography.bodySmall
                            )

                            // Filter chips by AI button
                            if (distinctKeys.size > 1) {
                                androidx.compose.foundation.layout.FlowRow(
                                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
                                ) {
                                    androidx.compose.material3.FilterChip(
                                        selected = keyFilter == helium314.keyboard.latin.ai.GeminiDiagnosticsStore.KEY_FILTER_ALL,
                                        onClick = { keyFilter = helium314.keyboard.latin.ai.GeminiDiagnosticsStore.KEY_FILTER_ALL },
                                        label = { Text(stringResource(R.string.gemini_diag_filter_all)) }
                                    )
                                    distinctKeys.forEach { k ->
                                        val label = if (k == helium314.keyboard.latin.ai.GeminiDiagnosticsStore.KEY_FILTER_PROOFREAD) {
                                            ctx.getString(R.string.gemini_diag_filter_proofread)
                                        } else {
                                            ctx.getString(R.string.gemini_diag_filter_key, k)
                                        }
                                        androidx.compose.material3.FilterChip(
                                            selected = keyFilter == k,
                                            onClick = { keyFilter = k },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                            }

                            // Filter chips by model
                            if (distinctModels.size > 1) {
                                androidx.compose.foundation.layout.FlowRow(
                                    horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp)
                                ) {
                                    androidx.compose.material3.FilterChip(
                                        selected = modelFilter == null,
                                        onClick = { modelFilter = null },
                                        label = { Text(stringResource(R.string.gemini_diag_filter_all)) }
                                    )
                                    distinctModels.forEach { m ->
                                        androidx.compose.material3.FilterChip(
                                            selected = modelFilter == m,
                                            onClick = { modelFilter = m },
                                            label = { Text(m) }
                                        )
                                    }
                                }
                            }

                            androidx.compose.material3.HorizontalDivider()

                            filtered.forEach { entry ->
                                val keyLabel = entry.customKeyIndex?.let { ctx.getString(R.string.gemini_diag_filter_key, it) }
                                    ?: ctx.getString(R.string.gemini_diag_filter_proofread)
                                val timeStr = timeFormat.format(java.util.Date(entry.timestampMs))
                                val sentThinking = entry.sentThinkingLevel ?: ctx.getString(R.string.gemini_last_stats_thinking_omitted)
                                val reqThinking = entry.requestedThinkingLevel ?: na
                                val statusLine = "$timeStr • $keyLabel • ${entry.model}"
                                val metricsLine = buildString {
                                    append("${fmtMs(entry.durationMs)} • HTTP ${entry.httpStatus ?: na} • ${ctx.getString(R.string.gemini_diag_attempts)}: ${entry.attempts}")
                                    append("\n${ctx.getString(R.string.gemini_diag_requested_thinking)}: $reqThinking → $sentThinking")
                                    append("\nTokens in/out/think/total: ${entry.promptTokens ?: na}/${entry.outputTokens ?: na}/${entry.thoughtsTokens ?: na}/${entry.totalTokens ?: na}")
                                    append("\n${ctx.getString(R.string.gemini_last_stats_finish_reason)}: ${entry.finishReason ?: na}")
                                    if (!entry.isSuccess && entry.errorCategory != null) {
                                        append(" • ${entry.errorCategory}")
                                    }
                                }
                                androidx.compose.foundation.layout.Column(modifier = Modifier.padding(vertical = 4.dp)) {
                                    Text(
                                        text = statusLine,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (entry.isSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = metricsLine,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                androidx.compose.material3.HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                                )
                            }
                        }
                    }
                }
            )
        }
    },
    Setting(context, SettingsWithoutKey.AI_PROVIDER, R.string.ai_provider_title, R.string.ai_provider_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val items = listOf(
            ctx.getString(R.string.ai_provider_huggingface) to helium314.keyboard.latin.utils.ProofreadService.AIProvider.GROQ.name,
            ctx.getString(R.string.ai_provider_gemini) to helium314.keyboard.latin.utils.ProofreadService.AIProvider.GEMINI.name,
            ctx.getString(R.string.ai_provider_openai) to helium314.keyboard.latin.utils.ProofreadService.AIProvider.OPENAI.name
        )
        var selectedProvider by remember { mutableStateOf(service.getProvider().name) }
        ListPreference(
            setting = setting,
            items = items,
            default = selectedProvider,
            onChanged = { newProvider ->
                service.setProvider(helium314.keyboard.latin.utils.ProofreadService.AIProvider.valueOf(newProvider))
                selectedProvider = newProvider
                // Provider change is reflected on the AI Integration screen the next
                // time the user navigates there; the screen reads provider on
                // each composition.
            }
        )
    },
    Setting(context, SettingsWithoutKey.GROQ_TOKEN, R.string.groq_token_title, R.string.groq_token_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        var hasToken by remember { mutableStateOf(service.getGroqToken() != null) }
        
        Preference(
            name = setting.title,
            description = if (hasToken) stringResource(R.string.key_set) else stringResource(R.string.key_not_set),
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.groq_token_hint)) },
                initialText = service.getGroqToken() ?: "",
                onConfirmed = { 
                    service.setGroqToken(it)
                    hasToken = true
                },
                title = { Text(stringResource(R.string.groq_token_title)) },
                neutralButtonText = if (hasToken) stringResource(R.string.delete) else null,
                onNeutral = { 
                    service.setGroqToken(null)
                    hasToken = false
                },
                extraContent = {
                    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                    TextButton(
                        onClick = { uriHandler.openUri("https://console.groq.com/keys") }
                    ) {
                        Text(stringResource(R.string.get_groq_key))
                    }
                }
            )
        }
    },
    Setting(context, SettingsWithoutKey.HUGGINGFACE_TOKEN, R.string.huggingface_token_title, R.string.huggingface_token_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        Preference(
            name = setting.title,
            description = if (service.getHuggingFaceToken() != null) stringResource(R.string.key_set) else stringResource(R.string.key_not_set),
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.huggingface_token_hint)) },
                initialText = service.getHuggingFaceToken() ?: "",
                onConfirmed = { service.setHuggingFaceToken(it) },
                title = { Text(stringResource(R.string.huggingface_token_title)) },
                neutralButtonText = if (service.getHuggingFaceToken() != null) stringResource(R.string.delete) else null,
                onNeutral = { service.setHuggingFaceToken(null) },
                extraContent = {
                    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                    TextButton(
                        onClick = { uriHandler.openUri("https://huggingface.co/settings/tokens") }
                    ) {
                        Text(stringResource(R.string.get_huggingface_key))
                    }
                }
            )
        }
    },
    Setting(context, SettingsWithoutKey.HUGGINGFACE_MODEL, R.string.huggingface_model_title, R.string.huggingface_model_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        Preference(
            name = setting.title,
            description = service.getHuggingFaceModel(),
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.huggingface_model_hint)) },
                initialText = service.getHuggingFaceModel(),
                onConfirmed = { service.setHuggingFaceModel(it) },
                title = { Text(stringResource(R.string.huggingface_model_title)) }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GROQ_MODEL, R.string.huggingface_model_title, R.string.huggingface_model_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        var items by remember { mutableStateOf(helium314.keyboard.latin.utils.GroqModels.AVAILABLE_MODELS.map { it to it }) }
        var selectedModel by remember { mutableStateOf(service.getGroqModel()) }

        var isLoading by remember { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            val models = service.fetchAvailableModels(helium314.keyboard.latin.utils.ProofreadService.AIProvider.GROQ)
            items = withSavedModel(models.map { it to it }, selectedModel)
            isLoading = false
        }
        
        ListPreference(
            setting = setting,
            items = items,
            isLoading = isLoading,
            default = selectedModel,
            onChanged = { newModel ->
                service.setGroqModel(newModel)
                selectedModel = newModel
            }
        )
    },
    Setting(context, SettingsWithoutKey.HUGGINGFACE_ENDPOINT, R.string.huggingface_endpoint_title, R.string.huggingface_endpoint_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        Preference(
            name = setting.title,
            description = service.getHuggingFaceEndpoint(),
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.huggingface_endpoint_hint)) },
                initialText = service.getHuggingFaceEndpoint(),
                onConfirmed = { service.setHuggingFaceEndpoint(it) },
                title = { Text(stringResource(R.string.huggingface_endpoint_title)) }
            )
        }
    },
    Setting(context, SettingsWithoutKey.OPENAI_USE_MAX_COMPLETION_TOKENS, R.string.openai_use_max_completion_tokens_title, R.string.openai_use_max_completion_tokens_summary) { setting ->
        SwitchPreference(setting, Defaults.PREF_OPENAI_USE_MAX_COMPLETION_TOKENS)
    },
    Setting(context, SettingsWithoutKey.OPENAI_OMIT_TEMPERATURE, R.string.openai_omit_temperature_title, R.string.openai_omit_temperature_summary) { setting ->
        SwitchPreference(setting, Defaults.PREF_OPENAI_OMIT_TEMPERATURE)
    },
    Setting(context, SettingsWithoutKey.AI_ALLOW_INSECURE_CONNECTIONS, R.string.ai_allow_insecure_connections_title, R.string.ai_allow_insecure_connections_summary) { setting ->
        SwitchPreference(setting, Defaults.PREF_AI_ALLOW_INSECURE_CONNECTIONS)
    },
    Setting(context, SettingsWithoutKey.CLOUD_AI_MAX_TOKENS, R.string.cloud_ai_max_tokens_title, R.string.cloud_ai_max_tokens_summary) {
        val prefs = context.prefs()
        var maxTokens by remember { mutableStateOf(prefs.getInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, Defaults.PREF_CLOUD_AI_MAX_TOKENS)) }
        var showListDialog by rememberSaveable { mutableStateOf(false) }
        var showCustomDialog by rememberSaveable { mutableStateOf(false) }

        val tokenEntries = context.resources.getStringArray(R.array.cloud_ai_max_tokens_entries)
        val tokenValues = context.resources.getStringArray(R.array.cloud_ai_max_tokens_values).map { it.toInt() }
        val tokenItems = listOf(context.getString(R.string.gemini_tokens_short_option) to 512) + tokenEntries.zip(tokenValues)

        val currentItem = tokenItems.firstOrNull { it.second == maxTokens }
        val description = currentItem?.first ?: context.getString(R.string.cloud_ai_max_tokens_custom_desc, maxTokens)

        Preference(
            name = context.getString(R.string.cloud_ai_max_tokens_title),
            description = description,
            onClick = { showListDialog = true }
        )

        val dialogItems = tokenItems + (context.getString(R.string.cloud_ai_max_tokens_custom_option) to -1)

        if (showListDialog) {
            ListPickerDialog(
                onDismissRequest = { showListDialog = false },
                items = dialogItems,
                onItemSelected = {
                    showListDialog = false
                    if (it.second == -1) {
                        showCustomDialog = true
                    } else {
                        maxTokens = it.second
                        prefs.edit().putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, it.second).apply()
                    }
                },
                selectedItem = currentItem ?: dialogItems.last(),
                title = { Text(context.getString(R.string.cloud_ai_max_tokens_title)) },
                getItemName = { it.first }
            )
        }

        if (showCustomDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomDialog = false },
                onConfirmed = { text ->
                    showCustomDialog = false
                    val value = text.toIntOrNull()
                    if (value != null && value > 0) {
                        maxTokens = value
                        prefs.edit().putInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, value).apply()
                    }
                },
                title = { Text(context.getString(R.string.cloud_ai_max_tokens_title)) },
                initialText = if (maxTokens !in tokenValues) maxTokens.toString() else "",
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                checkTextValid = { text ->
                    val value = text.toIntOrNull()
                    value != null && value > 0
                }
            )
        }
    },
    if (BuildConfig.FLAVOR != "offline" || android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
        Setting(context, SettingsWithoutKey.TRANSLATION_ENGINE, R.string.translation_engine_title, R.string.translation_engine_summary) { setting ->
            val isOfflineFlavor = BuildConfig.FLAVOR == "offline"
            val items = if (isOfflineFlavor) {
                listOf(
                    "Auto (Plugin if loaded, else Local AI)" to "auto",
                    "Translation Plugin" to "plugin",
                    "Built-in AI (Local GGUF)" to "ai"
                )
            } else {
                listOf(
                    "Auto (Plugin if loaded, else AI)" to "auto",
                    "Translation Plugin" to "plugin",
                    "Built-in AI (Gemini/Groq/OpenAI)" to "ai"
                )
            }
            ListPreference(
                setting = setting,
                items = items,
                default = "auto"
            )
        }
    } else null,
    Setting(context, SettingsWithoutKey.TRANSLATION_SOURCE_LANGUAGE, R.string.translate_source_language_title, R.string.translate_source_language_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val languageNames = ctx.resources.getStringArray(helium314.keyboard.latin.R.array.translate_language_names)
        val languageCodes = ctx.resources.getStringArray(helium314.keyboard.latin.R.array.translate_language_codes)
        var selectedLanguage by remember { mutableStateOf(service.getSourceLanguage()) }
        var showPickerDialog by remember { mutableStateOf(false) }
        var showCustomDialog by remember { mutableStateOf(false) }
        var listVersion by remember { mutableStateOf(0) }

        val items = remember(selectedLanguage, listVersion) {
            val zipped = languageNames.zip(languageCodes).toMutableList()
            val history = helium314.keyboard.latin.utils.TranslationUtils.getLanguageHistory(ctx.prefs())
            val removed = helium314.keyboard.latin.utils.TranslationUtils.getRemovedLanguages(ctx.prefs())
            val filteredZipped = zipped.filter { it.first.lowercase() !in removed && it.second.lowercase() !in removed }.toMutableList()
            for (h in history.reversed()) {
                if (h.first.lowercase() !in removed && h.second.lowercase() !in removed && filteredZipped.none { helium314.keyboard.latin.utils.TranslationUtils.isSameLanguage(it, h) }) {
                    filteredZipped.add(0, h.first to h.second)
                }
            }
            if (selectedLanguage.isNotEmpty() && !selectedLanguage.equals("auto", ignoreCase = true) && filteredZipped.none { it.second.equals(selectedLanguage, ignoreCase = true) }) {
                filteredZipped.add(0, selectedLanguage to selectedLanguage)
            }
            filteredZipped.add(0, ctx.getString(R.string.translate_language_auto) to "auto")
            filteredZipped
        }

        val displayLabel = remember(selectedLanguage, items) {
            if (selectedLanguage.equals("auto", ignoreCase = true)) {
                ctx.getString(R.string.translate_language_auto)
            } else {
                val found = items.find { it.second.equals(selectedLanguage, ignoreCase = true) }
                if (found != null) {
                    "${found.first} (${found.second})"
                } else {
                    selectedLanguage
                }
            }
        }

        helium314.keyboard.settings.preferences.Preference(
            name = stringResource(R.string.translate_source_language_title),
            description = displayLabel,
            onClick = { showPickerDialog = true }
        )

        if (showPickerDialog) {
            ConfirmationDialog(
                onDismissRequest = { showPickerDialog = false },
                onConfirmed = { showPickerDialog = false },
                confirmButtonText = null,
                cancelButtonText = null,
                neutralButtonText = stringResource(R.string.translation_custom_language_button),
                onNeutral = {
                    showPickerDialog = false
                    showCustomDialog = true
                },
                title = { Text(stringResource(R.string.translate_source_language_title)) },
                content = {
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .heightIn(max = 350.dp)
                    ) {
                        items(items.size) { index ->
                            val (name, code) = items[index]
                            val isSelected = code.equals(selectedLanguage, ignoreCase = true)
                            val isDefault = languageCodes.contains(code) || code.equals("auto", ignoreCase = true)
                            androidx.compose.foundation.layout.Row(
                                modifier = androidx.compose.ui.Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        service.setSourceLanguage(code)
                                        ctx.prefs().edit().apply {
                                            putString(setting.key, code)
                                            putString(Settings.PREF_TRANSLATION_SOURCE_LANGUAGE, code)
                                        }.apply()
                                        if (!code.equals("auto", ignoreCase = true)) {
                                            helium314.keyboard.latin.utils.TranslationUtils.saveLanguageHistory(ctx.prefs(), name, code)
                                        }
                                        selectedLanguage = code
                                        showPickerDialog = false
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                androidx.compose.material3.RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        service.setSourceLanguage(code)
                                        ctx.prefs().edit().apply {
                                            putString(setting.key, code)
                                            putString(Settings.PREF_TRANSLATION_SOURCE_LANGUAGE, code)
                                        }.apply()
                                        if (!code.equals("auto", ignoreCase = true)) {
                                            helium314.keyboard.latin.utils.TranslationUtils.saveLanguageHistory(ctx.prefs(), name, code)
                                        }
                                        selectedLanguage = code
                                        showPickerDialog = false
                                    }
                                )
                                val itemText = if (code == "auto") name else "$name ($code)"
                                Text(
                                    text = itemText,
                                    modifier = androidx.compose.ui.Modifier
                                        .weight(1f)
                                        .padding(start = 8.dp)
                                )
                                if (!isDefault) {
                                    androidx.compose.material3.IconButton(
                                        onClick = {
                                            helium314.keyboard.latin.utils.TranslationUtils.removeLanguageHistory(ctx.prefs(), code)
                                            if (isSelected) {
                                                val fallback = "auto"
                                                service.setSourceLanguage(fallback)
                                                selectedLanguage = fallback
                                            }
                                            listVersion++
                                        }
                                    ) {
                                        androidx.compose.material3.Icon(
                                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_close),
                                            contentDescription = "Delete language"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            )
        }

        if (showCustomDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomDialog = false },
                textInputLabel = { Text(stringResource(R.string.translation_custom_language_label)) },
                initialText = "",
                onConfirmed = { customLang ->
                    val trimmed = customLang.trim()
                    if (trimmed.isNotEmpty()) {
                        service.setSourceLanguage(trimmed)
                        ctx.prefs().edit().apply {
                            putString(setting.key, trimmed)
                            putString(Settings.PREF_TRANSLATION_SOURCE_LANGUAGE, trimmed)
                        }.apply()
                        helium314.keyboard.latin.utils.TranslationUtils.saveLanguageHistory(ctx.prefs(), trimmed, trimmed)
                        selectedLanguage = trimmed
                    }
                    showCustomDialog = false
                },
                title = { Text(stringResource(R.string.translation_add_custom_language_title)) }
            )
        }
    },
    Setting(context, SettingsWithoutKey.GEMINI_TARGET_LANGUAGE, R.string.translate_target_language_title, R.string.translate_target_language_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val languageNames = ctx.resources.getStringArray(helium314.keyboard.latin.R.array.translate_language_names)
        val languageCodes = ctx.resources.getStringArray(helium314.keyboard.latin.R.array.translate_language_codes)
        var selectedLanguage by remember { mutableStateOf(service.getTargetLanguage()) }
        var showPickerDialog by remember { mutableStateOf(false) }
        var showCustomDialog by remember { mutableStateOf(false) }
        var listVersion by remember { mutableStateOf(0) }

        val items = remember(selectedLanguage, listVersion) {
            val zipped = languageNames.zip(languageCodes).toMutableList()
            val history = helium314.keyboard.latin.utils.TranslationUtils.getLanguageHistory(ctx.prefs())
            val removed = helium314.keyboard.latin.utils.TranslationUtils.getRemovedLanguages(ctx.prefs())
            val filteredZipped = zipped.filter { it.first.lowercase() !in removed && it.second.lowercase() !in removed }.toMutableList()
            for (h in history.reversed()) {
                if (h.first.lowercase() !in removed && h.second.lowercase() !in removed && filteredZipped.none { helium314.keyboard.latin.utils.TranslationUtils.isSameLanguage(it, h) }) {
                    filteredZipped.add(0, h.first to h.second)
                }
            }
            if (selectedLanguage.isNotEmpty() && !selectedLanguage.equals("keyboard", ignoreCase = true) && filteredZipped.none { it.second.equals(selectedLanguage, ignoreCase = true) }) {
                filteredZipped.add(0, selectedLanguage to selectedLanguage)
            }
            filteredZipped.add(0, ctx.getString(R.string.translate_language_keyboard) to "keyboard")
            filteredZipped
        }

        val displayLabel = remember(selectedLanguage, items) {
            if (selectedLanguage.equals("keyboard", ignoreCase = true) || selectedLanguage.equals("default", ignoreCase = true)) {
                ctx.getString(R.string.translate_language_keyboard)
            } else {
                val found = items.find { it.second.equals(selectedLanguage, ignoreCase = true) }
                if (found != null) {
                    "${found.first} (${found.second})"
                } else {
                    selectedLanguage
                }
            }
        }

        helium314.keyboard.settings.preferences.Preference(
            name = stringResource(R.string.translate_target_language_title),
            description = displayLabel,
            onClick = { showPickerDialog = true }
        )

        if (showPickerDialog) {
            ConfirmationDialog(
                onDismissRequest = { showPickerDialog = false },
                onConfirmed = { showPickerDialog = false },
                confirmButtonText = null,
                cancelButtonText = null,
                neutralButtonText = stringResource(R.string.translation_custom_language_button),
                onNeutral = {
                    showPickerDialog = false
                    showCustomDialog = true
                },
                title = { Text(stringResource(R.string.translate_target_language_title)) },
                content = {
                    androidx.compose.foundation.lazy.LazyColumn(
                        modifier = androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .heightIn(max = 350.dp)
                    ) {
                        items(items.size) { index ->
                            val (name, code) = items[index]
                            val isSelected = code.equals(selectedLanguage, ignoreCase = true)
                            val isDefault = languageCodes.contains(code) || code.equals("keyboard", ignoreCase = true)
                            androidx.compose.foundation.layout.Row(
                                modifier = androidx.compose.ui.Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        service.setTargetLanguage(code)
                                        ctx.prefs().edit().apply {
                                            putString(setting.key, code)
                                            putString(Settings.PREF_OFFLINE_TRANSLATE_TARGET_LANGUAGE, name)
                                        }.apply()
                                        if (!code.equals("keyboard", ignoreCase = true)) {
                                            helium314.keyboard.latin.utils.TranslationUtils.saveLanguageHistory(ctx.prefs(), name, code)
                                        }
                                        selectedLanguage = code
                                        showPickerDialog = false
                                    }
                                    .padding(vertical = 4.dp, horizontal = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                androidx.compose.material3.RadioButton(
                                    selected = isSelected,
                                    onClick = {
                                        service.setTargetLanguage(code)
                                        ctx.prefs().edit().apply {
                                            putString(setting.key, code)
                                            putString(Settings.PREF_OFFLINE_TRANSLATE_TARGET_LANGUAGE, name)
                                        }.apply()
                                        if (!code.equals("keyboard", ignoreCase = true)) {
                                            helium314.keyboard.latin.utils.TranslationUtils.saveLanguageHistory(ctx.prefs(), name, code)
                                        }
                                        selectedLanguage = code
                                        showPickerDialog = false
                                    }
                                )
                                val itemText = if (code.equals("keyboard", ignoreCase = true) || code.equals("default", ignoreCase = true)) name else "$name ($code)"
                                Text(
                                    text = itemText,
                                    modifier = androidx.compose.ui.Modifier
                                        .weight(1f)
                                        .padding(start = 8.dp)
                                )
                                if (!isDefault) {
                                    androidx.compose.material3.IconButton(
                                        onClick = {
                                            helium314.keyboard.latin.utils.TranslationUtils.removeLanguageHistory(ctx.prefs(), code)
                                            if (isSelected) {
                                                val fallback = "keyboard"
                                                service.setTargetLanguage(fallback)
                                                selectedLanguage = fallback
                                            }
                                            listVersion++
                                        }
                                    ) {
                                        androidx.compose.material3.Icon(
                                            painter = androidx.compose.ui.res.painterResource(R.drawable.ic_close),
                                            contentDescription = "Delete language"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            )
        }

        if (showCustomDialog) {
            TextInputDialog(
                onDismissRequest = { showCustomDialog = false },
                textInputLabel = { Text(stringResource(R.string.translation_custom_language_label)) },
                initialText = "",
                onConfirmed = { customLang ->
                    val trimmed = customLang.trim()
                    if (trimmed.isNotEmpty()) {
                        service.setTargetLanguage(trimmed)
                        ctx.prefs().edit().apply {
                            putString(setting.key, trimmed)
                            putString(Settings.PREF_OFFLINE_TRANSLATE_TARGET_LANGUAGE, trimmed)
                        }.apply()
                        helium314.keyboard.latin.utils.TranslationUtils.saveLanguageHistory(ctx.prefs(), trimmed, trimmed)
                        selectedLanguage = trimmed
                    }
                    showCustomDialog = false
                },
                title = { Text(stringResource(R.string.translation_custom_target_language_title)) }
            )
        }
    },
    Setting(context, SettingsWithoutKey.TRANSLATE_GEMINI_MODEL, R.string.translate_model_title, R.string.translate_model_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        var items by remember { mutableStateOf(listOf(ctx.getString(R.string.default_proofreading) to "") + helium314.keyboard.latin.utils.ProofreadService.AVAILABLE_MODELS.map { it to it }) }
        var selectedModel by remember { mutableStateOf(service.getTranslateModelName()) }

        var isLoading by remember { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            val models = service.fetchAvailableModels(helium314.keyboard.latin.utils.ProofreadService.AIProvider.GEMINI)
            items = withSavedModel(listOf(ctx.getString(R.string.default_proofreading) to "") + models.map { it to it }, selectedModel)
            isLoading = false
        }

        ListPreference(
            setting = setting,
            items = items,
            isLoading = isLoading,
            default = selectedModel,
            onChanged = { newModel ->
                service.setTranslateModelName(newModel)
                selectedModel = newModel
            }
        )
    },
    Setting(context, SettingsWithoutKey.TRANSLATE_GROQ_MODEL, R.string.translate_model_title, R.string.translate_model_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        var items by remember { mutableStateOf(listOf(ctx.getString(R.string.default_proofreading) to "") + helium314.keyboard.latin.utils.GroqModels.AVAILABLE_MODELS.map { it to it }) }
        var selectedModel by remember { mutableStateOf(service.getTranslateGroqModel()) }

        var isLoading by remember { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            val models = service.fetchAvailableModels(helium314.keyboard.latin.utils.ProofreadService.AIProvider.GROQ)
            items = withSavedModel(listOf(ctx.getString(R.string.default_proofreading) to "") + models.map { it to it }, selectedModel)
            isLoading = false
        }
        
        ListPreference(
            setting = setting,
            items = items,
            isLoading = isLoading,
            default = selectedModel,
            onChanged = { newModel ->
                service.setTranslateGroqModel(newModel)
                selectedModel = newModel
            }
        )
    },
    Setting(context, SettingsWithoutKey.TRANSLATE_HUGGINGFACE_MODEL, R.string.translate_model_title, R.string.translate_model_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val currentModel = service.getTranslateHuggingFaceModel().ifBlank { ctx.getString(R.string.default_proofreading) }
        Preference(
            name = setting.title,
            description = currentModel,
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.huggingface_model_hint)) },
                initialText = service.getTranslateHuggingFaceModel(),
                onConfirmed = { service.setTranslateHuggingFaceModel(it) },
                title = { Text(stringResource(R.string.translate_model_title)) }
            )
        }
    },
    Setting(context, SettingsWithoutKey.VOICE_GEMINI_MODEL, R.string.voice_model_title, R.string.voice_model_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val defaultGeminiLabel = remember(ctx) { "${ctx.getString(R.string.button_default)} (${helium314.keyboard.latin.utils.ProofreadService.DEFAULT_VOICE_GEMINI_MODEL})" }
        var items by remember { mutableStateOf(listOf(defaultGeminiLabel to "") + listOf("gemini-flash-latest", "gemini-2.5-flash", "gemini-flash-lite-latest").map { it to it }) }
        var selectedModel by remember { mutableStateOf(service.getVoiceGeminiModel()) }

        var isLoading by remember { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            val models = service.fetchAvailableVoiceModels(helium314.keyboard.latin.utils.ProofreadService.AIProvider.GEMINI)
            items = withSavedModel(listOf(defaultGeminiLabel to "") + models.map { it to it }, selectedModel)
            isLoading = false
        }

        ListPreference(
            setting = setting,
            items = items,
            isLoading = isLoading,
            default = selectedModel,
            onChanged = { newModel ->
                service.setVoiceGeminiModel(newModel)
                selectedModel = newModel
            }
        )
    },
    Setting(context, SettingsWithoutKey.VOICE_GROQ_MODEL, R.string.voice_model_title, R.string.voice_model_summary) { setting ->
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val defaultGroqVoiceLabel = remember(ctx) { "${ctx.getString(R.string.button_default)} (whisper-large-v3-turbo)" }
        var items by remember { mutableStateOf(listOf(defaultGroqVoiceLabel to "") + helium314.keyboard.latin.utils.GroqModels.VOICE_MODELS.map { it to it }) }
        var selectedModel by remember { mutableStateOf(service.getVoiceGroqModel()) }

        var isLoading by remember { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            val models = service.fetchAvailableVoiceModels(helium314.keyboard.latin.utils.ProofreadService.AIProvider.GROQ)
            items = withSavedModel(listOf(defaultGroqVoiceLabel to "") + models.map { it to it }, selectedModel)
            isLoading = false
        }

        ListPreference(
            setting = setting,
            items = items,
            isLoading = isLoading,
            default = selectedModel,
            onChanged = { newModel ->
                service.setVoiceGroqModel(newModel)
                selectedModel = newModel
            }
        )
    },
    Setting(context, SettingsWithoutKey.VOICE_HUGGINGFACE_MODEL, R.string.voice_model_title, R.string.voice_model_summary) { setting ->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        val ctx = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(ctx) }
        val currentModel = service.getVoiceHuggingFaceModel().ifBlank { "Default (whisper-1)" }
        Preference(
            name = setting.title,
            description = currentModel,
            onClick = { showDialog = true }
        )
        if (showDialog) {
            TextInputDialog(
                onDismissRequest = { showDialog = false },
                textInputLabel = { Text(stringResource(R.string.huggingface_model_hint)) },
                initialText = service.getVoiceHuggingFaceModel(),
                onConfirmed = { service.setVoiceHuggingFaceModel(it) },
                title = { Text(stringResource(R.string.voice_model_title)) }
            )
        }
    },
    if (BuildConfig.FLAVOR == "standard" || BuildConfig.FLAVOR == "standardfull" || BuildConfig.FLAVOR == "offline") Setting(context, SettingsWithoutKey.CUSTOM_AI_KEYS, R.string.custom_ai_keys_title, R.string.custom_ai_keys_summary) {
        Preference(
            name = it.title,
            description = it.description,
            onClick = { SettingsDestination.navigateTo(SettingsDestination.CustomAIKeys) }
        ) { NextScreenIcon() }
    } else null,
    if (BuildConfig.FLAVOR == "offline") Setting(context, SettingsWithoutKey.LOAD_OFFLINE_AI_PLUGIN, R.string.load_offline_ai_plugin, R.string.load_offline_ai_plugin_summary) {
        val pluginVersion = helium314.keyboard.latin.ai.OfflineAiLoader.getPluginVersion(LocalContext.current) ?: "1.0"
        helium314.keyboard.settings.preferences.LoadOfflineAiPluginPreference(
            title = stringResource(R.string.load_offline_ai_plugin),
            summary = if (helium314.keyboard.latin.ai.OfflineAiLoader.hasPlugin(LocalContext.current)) stringResource(R.string.plugin_active_version_format, pluginVersion) else stringResource(R.string.load_offline_ai_plugin_summary),
            icon = R.drawable.ic_proofread
        )
    } else null,
    if (BuildConfig.FLAVOR == "offline") Setting(context, SettingsWithoutKey.OFFLINE_KEEP_MODEL_LOADED, R.string.offline_keep_model_loaded_title, R.string.offline_keep_model_loaded_summary) {
        SwitchPreference(it, Defaults.PREF_OFFLINE_KEEP_MODEL_LOADED)
    } else null,
    if (BuildConfig.FLAVOR == "offline") Setting(context, SettingsWithoutKey.OFFLINE_MODEL_PATH, R.string.offline_model_title, R.string.offline_model_summary) { setting ->
        val context = LocalContext.current
        val service = remember { helium314.keyboard.latin.utils.ProofreadService(context) }
        var modelPath by remember { mutableStateOf(service.getModelPath()) }
        
        // GGUF Model file picker
        val modelLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
            contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
        ) { uri ->
            uri?.let {
                try {
                     context.contentResolver.takePersistableUriPermission(it, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (e: Exception) {
                     Log.e("AdvancedScreen", "Failed to take persistable permission", e)
                }
                service.setModelPath(it.toString())
                modelPath = it.toString()
                FeedbackManager.message(context, "Model selected")
            }
        }

        androidx.compose.foundation.layout.Column {
            Preference(
                name = "GGUF Model (.gguf)", 
                description = if (modelPath != null) service.getModelName() else "Required - select local GGUF model file",
                onClick = { modelLauncher.launch(arrayOf("application/octet-stream", "*/*")) }
            )

            if (modelPath != null) {
                Preference(
                    name = "Remove Model",
                    description = "Unload model and free memory",
                    onClick = { 
                        service.unloadModel()
                        service.setModelPath(null)
                        modelPath = null
                    }
                )
            }

            var showSystemPromptDialog by remember { mutableStateOf(false) }
            if (showSystemPromptDialog) {
                TextInputDialog(
                    title = { Text(stringResource(R.string.offline_system_instruction_title)) },
                    initialText = service.getSystemPrompt(),
                    checkTextValid = { true },
                    onConfirmed = { 
                        service.setSystemPrompt(it)
                        showSystemPromptDialog = false 
                    },
                    onDismissRequest = { showSystemPromptDialog = false }
                )
            }

            Preference(
                name = stringResource(R.string.offline_system_instruction_title),
                description = service.getSystemPrompt().takeIf { it.isNotBlank() } ?: stringResource(R.string.button_default),
                onClick = { showSystemPromptDialog = true }
            )

            var showTranslateSystemPromptDialog by remember { mutableStateOf(false) }
            if (showTranslateSystemPromptDialog) {
                TextInputDialog(
                    title = { Text(stringResource(R.string.offline_translate_system_instruction_title)) },
                    initialText = service.getTranslateSystemPrompt(),
                    checkTextValid = { true },
                    onConfirmed = { 
                        service.setTranslateSystemPrompt(it)
                        showTranslateSystemPromptDialog = false 
                    },
                    onDismissRequest = { showTranslateSystemPromptDialog = false }
                )
            }

            Preference(
                name = stringResource(R.string.offline_translate_system_instruction_title),
                description = service.getTranslateSystemPrompt().takeIf { it.isNotBlank() } ?: stringResource(R.string.button_default),
                onClick = { showTranslateSystemPromptDialog = true }
            )
            
            Spacer(modifier = Modifier.height(16.dp))
            androidx.compose.material3.HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Sampling Settings",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
            )

            // Temperature
            SliderPreference(
                name = stringResource(R.string.offline_temp_title),
                key = Settings.PREF_OFFLINE_TEMP,
                default = Defaults.PREF_OFFLINE_TEMP,
                range = 0.0f..2.0f,
                description = { String.format(Locale.getDefault(), "%.2f", it) }
            )

            // Top-P
            SliderPreference(
                name = stringResource(R.string.offline_top_p_title),
                key = Settings.PREF_OFFLINE_TOP_P,
                default = Defaults.PREF_OFFLINE_TOP_P,
                range = 0.0f..1.0f,
                description = { String.format(Locale.getDefault(), "%.2f", it) }
            )

            // Top-K
            SliderPreference(
                name = stringResource(R.string.offline_top_k_title),
                key = Settings.PREF_OFFLINE_TOP_K,
                default = Defaults.PREF_OFFLINE_TOP_K,
                range = 1.0f..100.0f,
                description = { it.toString() }
            )

            // Min-P
            SliderPreference(
                name = stringResource(R.string.offline_min_p_title),
                key = Settings.PREF_OFFLINE_MIN_P,
                default = Defaults.PREF_OFFLINE_MIN_P,
                range = 0.0f..1.0f,
                description = { String.format(Locale.getDefault(), "%.2f", it) }
            )

            // Show Thinking
            val showThinkingSetting = Setting(context, Settings.PREF_OFFLINE_SHOW_THINKING, R.string.offline_show_thinking_title, R.string.offline_show_thinking_summary) { }
            SwitchPreference(
                setting = showThinkingSetting,
                default = Defaults.PREF_OFFLINE_SHOW_THINKING
            )

            // ponytail: custom max tokens option
            val prefs = context.prefs()
            var maxTokens by remember { mutableStateOf(prefs.getInt(Settings.PREF_OFFLINE_MAX_TOKENS, Defaults.PREF_OFFLINE_MAX_TOKENS)) }
            var showListDialog by rememberSaveable { mutableStateOf(false) }
            var showCustomDialog by rememberSaveable { mutableStateOf(false) }

            val tokenEntries = context.resources.getStringArray(R.array.offline_max_tokens_entries)
            val tokenValues = context.resources.getStringArray(R.array.offline_max_tokens_values).map { it.toInt() }
            val tokenItems = tokenEntries.zip(tokenValues)

            val currentItem = tokenItems.firstOrNull { it.second == maxTokens }
            val description = currentItem?.first ?: context.getString(R.string.offline_max_tokens_custom_desc, maxTokens)

            Preference(
                name = context.getString(R.string.offline_max_tokens_title),
                description = description,
                onClick = { showListDialog = true }
            )

            val dialogItems = tokenItems + (context.getString(R.string.offline_max_tokens_custom_option) to -1)

            if (showListDialog) {
                ListPickerDialog(
                    onDismissRequest = { showListDialog = false },
                    items = dialogItems,
                    onItemSelected = {
                        showListDialog = false
                        if (it.second == -1) {
                            showCustomDialog = true
                        } else {
                            maxTokens = it.second
                            prefs.edit().putInt(Settings.PREF_OFFLINE_MAX_TOKENS, it.second).apply()
                        }
                    },
                    selectedItem = currentItem ?: dialogItems.last(),
                    title = { Text(context.getString(R.string.offline_max_tokens_title)) },
                    getItemName = { it.first }
                )
            }

            if (showCustomDialog) {
                TextInputDialog(
                    onDismissRequest = { showCustomDialog = false },
                    onConfirmed = { text ->
                        showCustomDialog = false
                        val value = text.toIntOrNull()
                        if (value != null && value > 0) {
                            maxTokens = value
                            prefs.edit().putInt(Settings.PREF_OFFLINE_MAX_TOKENS, value).apply()
                        }
                    },
                    title = { Text(context.getString(R.string.offline_max_tokens_title)) },
                    initialText = if (maxTokens !in tokenValues) maxTokens.toString() else "",
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    checkTextValid = { text ->
                        val value = text.toIntOrNull()
                        value != null && value > 0
                    }
                )
            }
        }
    } else null
) // Close listOfNotNull
@Composable
private fun Preview() {
    SettingsActivity.settingsContainer = SettingsContainer(LocalContext.current)
    Theme(previewDark) {
        Surface {
            AdvancedSettingsScreen { }
        }
    }
}

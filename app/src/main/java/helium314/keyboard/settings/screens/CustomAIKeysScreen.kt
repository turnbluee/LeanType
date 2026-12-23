/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.settings.screens

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Button
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.ScrollState
import androidx.core.content.edit
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.R
import helium314.keyboard.latin.ai.CustomThinkingLevelSetting
import helium314.keyboard.latin.ai.GeminiCustomKeyOverrides
import helium314.keyboard.latin.ai.GeminiModelCapabilities
import helium314.keyboard.latin.ai.GeminiSettingsStore
import helium314.keyboard.latin.ai.GeminiThinkingLevel
import helium314.keyboard.latin.ai.ThinkingSupportMode
import helium314.keyboard.latin.common.Constants.Separators
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ProofreadService
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.defaultToolbarPref
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchScreen
import helium314.keyboard.settings.dialogs.ListPickerDialog
import helium314.keyboard.settings.dialogs.TextInputDialog
import helium314.keyboard.settings.preferences.SwitchPreference

@Composable
fun CustomAIKeysScreen(onClickBack: () -> Unit, onNavigateToConfig: (Int) -> Unit) {
    val context = LocalContext.current
    
    SearchScreen(
        onClickBack = onClickBack,
        title = { 
            Text(
                text = stringResource(R.string.custom_ai_keys_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold
            ) 
        },
        filteredItems = { emptyList<Int>() },
        itemContent = { },
        content = {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.custom_ai_keys_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                androidx.compose.material3.Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.custom_ai_keys_what_are_keywords),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.custom_ai_keys_keywords_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                SwitchPreference(
                    name = stringResource(R.string.custom_ai_keys_show_tags_title),
                    key = "pref_custom_ai_show_tags_on_toolbar",
                    default = false,
                    description = stringResource(R.string.custom_ai_keys_show_tags_summary)
                )
                
                (1..10).forEach { index ->
                    CustomAIKeySlot(index, context, onNavigateToConfig)
                }
                
                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    )
}

@Composable
private fun CustomAIKeySlot(index: Int, context: Context, onNavigateToConfig: (Int) -> Unit) {
    val prefs = context.prefs()
    val prefKey = "pref_custom_ai_prompt_$index"
    
    var currentPrompt by remember { mutableStateOf(prefs.getString(prefKey, "") ?: "") }
    val currentTag = remember(currentPrompt) { prefs.getString("pref_custom_ai_tag_$index", "") ?: "" }
    val isSet = currentPrompt.isNotBlank()
    
    val keyEnum = CUSTOM_AI_KEY_ENUMS[index - 1]
    val iconRes = CUSTOM_AI_KEY_ICONS[index - 1]

    val cardModifier = Modifier.fillMaxWidth()
    val cardColors = if (isSet) {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        )
    } else {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    }

    val CardContent = @Composable {
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            androidx.compose.material3.Surface(
                shape = androidx.compose.foundation.shape.CircleShape,
                color = if (isSet) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = if (isSet) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(48.dp)
            ) {
                androidx.compose.foundation.layout.Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (currentTag.isNotBlank()) currentTag else stringResource(R.string.custom_ai_key_format, index),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                val displayPrompt = if (isSet) {
                    val primaryColor = MaterialTheme.colorScheme.primary
                    buildAnnotatedString {
                        val words = currentPrompt.split(" ")
                        words.forEachIndexed { i, word ->
                            if (word.startsWith("#") && word.length > 1) {
                                pushStyle(SpanStyle(color = primaryColor, fontWeight = FontWeight.Bold))
                                append(word)
                                pop()
                            } else {
                                append(word)
                            }
                            if (i < words.size - 1) append(" ")
                        }
                    }
                } else {
                    androidx.compose.ui.text.AnnotatedString(stringResource(R.string.custom_ai_keys_not_configured))
                }

                Text(
                    text = displayPrompt,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isSet) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    androidx.compose.material3.Card(
        onClick = { onNavigateToConfig(index) },
        modifier = cardModifier,
        colors = cardColors
    ) { CardContent() }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun ConfigCustomAIKeyScreen(
    index: Int,
    onClickBack: () -> Unit
) {
    val context = LocalContext.current
    val prefs = context.prefs()
    val prefKey = "pref_custom_ai_prompt_$index"
    val initialPrompt = prefs.getString(prefKey, "") ?: ""
    val initialTag = prefs.getString("pref_custom_ai_tag_$index", "") ?: ""
    val keyEnum = CUSTOM_AI_KEY_ENUMS[index - 1]
    
    val modes = listOf(
        "#editor" to stringResource(R.string.custom_ai_keyword_editor_label),
        "#proofread" to stringResource(R.string.custom_ai_keyword_proofread_label),
        "#paraphrase" to stringResource(R.string.custom_ai_keyword_paraphrase_label),
        "#summarize" to stringResource(R.string.custom_ai_keyword_summarize_label),
        "#expand" to stringResource(R.string.custom_ai_keyword_expand_label),
        "#toneshift" to stringResource(R.string.custom_ai_keyword_toneshift_label),
        "#generate" to stringResource(R.string.custom_ai_keyword_generate_label)
    )
    
    val modifiersList = listOf(
        "#outputonly" to stringResource(R.string.custom_ai_keyword_outputonly_label),
        "#append" to stringResource(R.string.custom_ai_keyword_append_label),
        "#showthought" to stringResource(R.string.custom_ai_keyword_showthought_label)
    )

    val allKeywords = (modes.map { it.first } + modifiersList.map { it.first })
    
    // Split initial prompt into custom text and keywords
    val initialKeywords = initialPrompt.split(" ").filter { it in allKeywords }.toSet()
    val initialCustomText = initialPrompt.split(" ").filter { it !in allKeywords }.joinToString(" ")
    
    var customText by rememberSaveable { mutableStateOf(initialCustomText) }
    var tagText by rememberSaveable { mutableStateOf(initialTag) }
    var selectedKeywords by rememberSaveable { mutableStateOf(initialKeywords.toList()) }
    val selectedKeywordsSet = selectedKeywords.toSet()

    val overridesSaver = remember {
        listSaver<GeminiCustomKeyOverrides, Any?>(
            save = { o ->
                listOf(
                    o.model,
                    o.thinkingLevel.prefValue,
                    o.maxOutputTokens,
                    o.temperaturePref,
                    o.topKPref,
                    o.topPPref,
                    o.timeoutSeconds
                )
            },
            restore = { list ->
                GeminiCustomKeyOverrides(
                    model = list.getOrNull(0) as? String,
                    thinkingLevel = CustomThinkingLevelSetting.fromPrefValue(list.getOrNull(1) as? String),
                    maxOutputTokens = list.getOrNull(2) as? Int,
                    temperaturePref = (list.getOrNull(3) as? String) ?: GeminiSettingsStore.PARAM_INHERIT,
                    topKPref = (list.getOrNull(4) as? String) ?: GeminiSettingsStore.PARAM_INHERIT,
                    topPPref = (list.getOrNull(5) as? String) ?: GeminiSettingsStore.PARAM_INHERIT,
                    timeoutSeconds = list.getOrNull(6) as? Int
                )
            }
        )
    }
    var geminiOverrides by rememberSaveable(stateSaver = overridesSaver) {
        mutableStateOf(GeminiSettingsStore.getCustomKeyOverrides(prefs, index))
    }

    fun persistAndExit() {
        val finalPrompt = buildString {
            if (customText.isNotBlank()) append(customText.trim())
            if (customText.isNotBlank() && selectedKeywordsSet.isNotEmpty()) append(" ")
            append(selectedKeywordsSet.joinToString(" "))
        }
        prefs.edit {
            putString(prefKey, finalPrompt)
            putString("pref_custom_ai_tag_$index", tagText.trim())
        }
        GeminiSettingsStore.saveCustomKeyOverrides(prefs, index, geminiOverrides)
        updateToolbarKeyStatus(context, keyEnum, finalPrompt.isNotEmpty())
        onClickBack()
    }

    BackHandler { persistAndExit() }


    val keywordDescriptions = mapOf(
        "#editor" to stringResource(R.string.custom_ai_keyword_editor_desc),
        "#proofread" to stringResource(R.string.custom_ai_keyword_proofread_desc),
        "#paraphrase" to stringResource(R.string.custom_ai_keyword_paraphrase_desc),
        "#summarize" to stringResource(R.string.custom_ai_keyword_summarize_desc),
        "#expand" to stringResource(R.string.custom_ai_keyword_expand_desc),
        "#toneshift" to stringResource(R.string.custom_ai_keyword_toneshift_desc),
        "#generate" to stringResource(R.string.custom_ai_keyword_generate_desc),
        "#outputonly" to stringResource(R.string.custom_ai_keyword_outputonly_desc),
        "#append" to stringResource(R.string.custom_ai_keyword_append_desc),
        "#showthought" to stringResource(R.string.custom_ai_keyword_showthought_desc)
    )

    // Prevents nested scrollable areas from bubbling leftover scroll events to the parent screen
    val consumeUnconsumedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                return available // Consume remaining scroll delta so parent doesn't scroll
            }
        }
    }

    androidx.compose.material3.Scaffold(
        topBar = {
            androidx.compose.material3.TopAppBar(
                title = { Text(stringResource(R.string.custom_ai_keys_configure_title, index)) },
                navigationIcon = {
                    androidx.compose.material3.IconButton(
                        onClick = { persistAndExit() }
                    ) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = stringResource(android.R.string.cancel))
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        bottomBar = {
            androidx.compose.material3.Surface(
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (initialPrompt.isNotBlank()) {
                        Button(
                            onClick = {
                                prefs.edit { 
                                    remove(prefKey)
                                    remove("pref_custom_ai_tag_$index")
                                }
                                GeminiSettingsStore.clearCustomKeyOverrides(prefs, index)
                                updateToolbarKeyStatus(context, keyEnum, false)
                                onClickBack()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Text(stringResource(R.string.delete))
                        }
                    }
                    Button(
                        onClick = { persistAndExit() },
                        enabled = customText.isNotBlank(),
                        modifier = if (initialPrompt.isNotBlank()) Modifier.weight(1f) else Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(stringResource(R.string.save))
                    }
                }
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .padding(paddingValues)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.custom_ai_keys_config_instruction),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Custom prompt input
            androidx.compose.material3.OutlinedTextField(
                value = customText,
                onValueChange = { customText = it },
                label = { Text(stringResource(R.string.custom_ai_keys_prompt_label, index)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .nestedScroll(consumeUnconsumedScrollConnection),
                shape = RoundedCornerShape(16.dp)
            )

            // Custom tag input
            androidx.compose.material3.OutlinedTextField(
                value = tagText,
                onValueChange = { if (it.length <= 12) tagText = it },
                label = { Text(stringResource(R.string.custom_ai_keys_tag_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            )

            // All keywords in a single FlowRow
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                (modes + modifiersList).forEach { (keyword, label) ->
                    val isSelected = selectedKeywordsSet.contains(keyword)
                    androidx.compose.material3.FilterChip(
                        selected = isSelected,
                        onClick = {
                            selectedKeywords = if (isSelected) {
                                (selectedKeywordsSet - keyword).toList()
                            } else {
                                (selectedKeywordsSet + keyword).toList()
                            }
                        },
                        label = { Text(label) },
                        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    )
                }
            }

            // Keyword descriptions
            if (selectedKeywordsSet.isNotEmpty()) {
                androidx.compose.material3.Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                    )
                ) {
                    val keywordScrollState = rememberScrollState()
                    Column(
                        modifier = Modifier
                            .heightIn(max = 200.dp)
                            .nestedScroll(consumeUnconsumedScrollConnection)
                            .verticalScroll(keywordScrollState)
                            .padding(16.dp)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.custom_ai_keys_selected_functions),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        selectedKeywordsSet.forEach { keyword ->
                            val descriptionText = buildAnnotatedString {
                                pushStyle(SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold))
                                append(keyword)
                                pop()
                                append(": ${keywordDescriptions[keyword]}")
                            }
                            Text(
                                text = descriptionText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (BuildConfig.FLAVOR == "standard" || BuildConfig.FLAVOR == "standardfull") {
                CustomAIKeyAdvancedSection(
                    context = context,
                    overrides = geminiOverrides,
                    onOverridesChanged = { geminiOverrides = it }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun CustomAIKeyAdvancedSection(
    context: Context,
    overrides: GeminiCustomKeyOverrides,
    onOverridesChanged: (GeminiCustomKeyOverrides) -> Unit
) {
    val prefs = context.prefs()
    val service = remember(context) { ProofreadService(context) }
    val globalProvider = remember(context) { service.getProvider() }
    val globalModel = remember(context) { service.getModelName() }
    val globalMaxTokens = remember(context) {
        prefs.getInt(Settings.PREF_CLOUD_AI_MAX_TOKENS, Defaults.PREF_CLOUD_AI_MAX_TOKENS)
    }
    val globalTempPref = remember(context) { GeminiSettingsStore.getGlobalTemperaturePref(prefs) }
    val globalTopKPref = remember(context) { GeminiSettingsStore.getGlobalTopKPref(prefs) }
    val globalTopPPref = remember(context) { GeminiSettingsStore.getGlobalTopPPref(prefs) }
    val globalTimeoutSec = remember(context) { GeminiSettingsStore.getGlobalTimeoutSeconds(prefs) }

    val effectiveModel = overrides.model?.takeIf { it.isNotBlank() } ?: globalModel
    val modelCaps = remember(effectiveModel) { GeminiModelCapabilities.forModel(effectiveModel) }
    val globalThinkingForModel = remember(globalModel) {
        GeminiSettingsStore.getGlobalThinkingLevel(prefs, globalModel)
    }

    var expanded by rememberSaveable { mutableStateOf(false) }
    var samplingExpanded by rememberSaveable { mutableStateOf(false) }
    var availableModels by remember { mutableStateOf(ProofreadService.AVAILABLE_MODELS) }
    var modelsLoading by remember { mutableStateOf(false) }
    var modelsFetched by remember { mutableStateOf(false) }

    LaunchedEffect(expanded) {
        if (expanded && !modelsFetched) {
            modelsLoading = true
            val fetched = service.fetchAvailableModels(ProofreadService.AIProvider.GEMINI)
            if (fetched.isNotEmpty()) {
                availableModels = fetched
            }
            modelsLoading = false
            modelsFetched = true
        }
    }

    var showModelDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomModelDialog by rememberSaveable { mutableStateOf(false) }
    var showThinkingDialog by rememberSaveable { mutableStateOf(false) }
    var showMaxTokensDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomTokensDialog by rememberSaveable { mutableStateOf(false) }
    var showTempDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomTempDialog by rememberSaveable { mutableStateOf(false) }
    var showTopKDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomTopKDialog by rememberSaveable { mutableStateOf(false) }
    var showTopPDialog by rememberSaveable { mutableStateOf(false) }
    var showCustomTopPDialog by rememberSaveable { mutableStateOf(false) }
    var showTimeoutDialog by rememberSaveable { mutableStateOf(false) }

    fun thinkingLevelLabel(level: GeminiThinkingLevel): String = when (level) {
        GeminiThinkingLevel.DEFAULT -> context.getString(R.string.gemini_thinking_level_default)
        GeminiThinkingLevel.MINIMAL -> context.getString(R.string.gemini_thinking_level_minimal)
        GeminiThinkingLevel.LOW -> context.getString(R.string.gemini_thinking_level_low)
        GeminiThinkingLevel.MEDIUM -> context.getString(R.string.gemini_thinking_level_medium)
        GeminiThinkingLevel.HIGH -> context.getString(R.string.gemini_thinking_level_high)
        GeminiThinkingLevel.XHIGH -> context.getString(R.string.gemini_thinking_level_xhigh)
    }

    fun customThinkingLabel(setting: CustomThinkingLevelSetting): String = when (setting) {
        CustomThinkingLevelSetting.INHERIT ->
            context.getString(R.string.custom_ai_inherit_global_with_value, thinkingLevelLabel(globalThinkingForModel))
        CustomThinkingLevelSetting.DEFAULT -> context.getString(R.string.gemini_thinking_level_default)
        CustomThinkingLevelSetting.MINIMAL -> context.getString(R.string.gemini_thinking_level_minimal)
        CustomThinkingLevelSetting.LOW -> context.getString(R.string.gemini_thinking_level_low)
        CustomThinkingLevelSetting.MEDIUM -> context.getString(R.string.gemini_thinking_level_medium)
        CustomThinkingLevelSetting.HIGH -> context.getString(R.string.gemini_thinking_level_high)
        CustomThinkingLevelSetting.XHIGH -> context.getString(R.string.gemini_thinking_level_xhigh)
    }

    fun tempLabel(tempPref: String): String = when {
        tempPref == GeminiSettingsStore.TEMP_INHERIT -> {
            val globalDesc = if (globalTempPref == GeminiSettingsStore.TEMP_API_DEFAULT) {
                context.getString(R.string.gemini_temperature_api_default)
            } else {
                globalTempPref
            }
            context.getString(R.string.custom_ai_inherit_global_with_value, globalDesc)
        }
        tempPref == GeminiSettingsStore.TEMP_API_DEFAULT ->
            context.getString(R.string.gemini_temperature_api_default)
        else -> tempPref
    }

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.custom_ai_advanced_section_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (overrides.hasAnyOverride()) {
                            stringResource(R.string.custom_ai_advanced_section_summary_custom)
                        } else {
                            stringResource(R.string.custom_ai_advanced_section_summary_default)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (overrides.hasAnyOverride()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_right),
                    contentDescription = null,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(if (expanded) 90f else 0f),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (expanded) {
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (globalProvider != ProofreadService.AIProvider.GEMINI) {
                        Text(
                            text = stringResource(R.string.custom_ai_advanced_gemini_only_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                    }

                    // 1. Model
                    AdvancedSettingRow(
                        title = stringResource(R.string.custom_ai_advanced_model),
                        value = overrides.model?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.custom_ai_inherit_global_with_value, globalModel),
                        onClick = { showModelDialog = true }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // 2. Thinking Level (displays effective fallback if current model doesn't support chosen/inherited level)
                    val requestedThinking = overrides.thinkingLevel.toThinkingLevelOrNull() ?: globalThinkingForModel
                    val thinkingValueDesc = when (modelCaps.thinkingMode) {
                        ThinkingSupportMode.THINKING_LEVEL -> {
                            if (requestedThinking != GeminiThinkingLevel.DEFAULT &&
                                !modelCaps.supportsThinkingLevel(requestedThinking)
                            ) {
                                context.getString(
                                    R.string.gemini_thinking_fallback_format,
                                    customThinkingLabel(overrides.thinkingLevel),
                                    effectiveModel
                                )
                            } else {
                                customThinkingLabel(overrides.thinkingLevel)
                            }
                        }
                        ThinkingSupportMode.THINKING_BUDGET_ONLY ->
                            context.getString(R.string.gemini_thinking_budget_only_summary, effectiveModel)
                        ThinkingSupportMode.NONE ->
                            context.getString(R.string.gemini_thinking_unsupported_summary, effectiveModel)
                    }
                    AdvancedSettingRow(
                        title = stringResource(R.string.custom_ai_advanced_thinking_level),
                        value = thinkingValueDesc,
                        enabled = modelCaps.thinkingMode == ThinkingSupportMode.THINKING_LEVEL,
                        onClick = { showThinkingDialog = true }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // 3. Max Output Tokens
                    val tokensValueDesc = overrides.maxOutputTokens?.let {
                        context.getString(R.string.gemini_tokens_format, it)
                    } ?: context.getString(
                        R.string.custom_ai_inherit_global_with_value,
                        context.getString(R.string.gemini_tokens_format, globalMaxTokens)
                    )
                    AdvancedSettingRow(
                        title = stringResource(R.string.custom_ai_advanced_max_tokens),
                        value = tokensValueDesc,
                        onClick = { showMaxTokensDialog = true }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // 4. Request timeout
                    val timeoutValueDesc = overrides.timeoutSeconds?.let {
                        context.getString(R.string.gemini_timeout_seconds_format, it)
                    } ?: context.getString(
                        R.string.custom_ai_inherit_global_with_value,
                        context.getString(R.string.gemini_timeout_seconds_format, globalTimeoutSec)
                    )
                    AdvancedSettingRow(
                        title = stringResource(R.string.custom_ai_advanced_timeout),
                        value = timeoutValueDesc,
                        onClick = { showTimeoutDialog = true }
                    )

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

                    // 5. Temperature
                    val tempValueDesc = if (!modelCaps.supportsTemperature) {
                        context.getString(R.string.gemini_temperature_unsupported_summary, effectiveModel)
                    } else {
                        tempLabel(overrides.temperaturePref)
                    }
                    AdvancedSettingRow(
                        title = stringResource(R.string.custom_ai_advanced_temperature),
                        value = tempValueDesc,
                        enabled = modelCaps.supportsTemperature,
                        onClick = { showTempDialog = true }
                    )

                    // 6. Collapsible Top-K / Top-P (only expanded on demand)
                    if (modelCaps.supportsTopK || modelCaps.supportsTopP) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        fun samplingOverrideDesc(pref: String, globalVal: String): String = when (pref) {
                            GeminiSettingsStore.PARAM_INHERIT -> {
                                val g = if (globalVal == GeminiSettingsStore.PARAM_API_DEFAULT) {
                                    context.getString(R.string.gemini_sampling_api_default)
                                } else globalVal
                                context.getString(R.string.custom_ai_inherit_global_with_value, g)
                            }
                            GeminiSettingsStore.PARAM_API_DEFAULT -> context.getString(R.string.gemini_sampling_api_default)
                            else -> pref
                        }
                        AdvancedSettingRow(
                            title = stringResource(R.string.custom_ai_advanced_generation_toggle),
                            value = context.getString(
                                R.string.gemini_advanced_generation_summary,
                                samplingOverrideDesc(overrides.topKPref, globalTopKPref),
                                samplingOverrideDesc(overrides.topPPref, globalTopPPref)
                            ),
                            onClick = { samplingExpanded = !samplingExpanded }
                        )
                        if (samplingExpanded) {
                            AdvancedSettingRow(
                                title = stringResource(R.string.gemini_top_k_title),
                                value = samplingOverrideDesc(overrides.topKPref, globalTopKPref),
                                enabled = modelCaps.supportsTopK,
                                onClick = { showTopKDialog = true }
                            )
                            AdvancedSettingRow(
                                title = stringResource(R.string.gemini_top_p_title),
                                value = samplingOverrideDesc(overrides.topPPref, globalTopPPref),
                                enabled = modelCaps.supportsTopP,
                                onClick = { showTopPDialog = true }
                            )
                        }
                    }

                    if (overrides.hasAnyOverride()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { onOverridesChanged(GeminiCustomKeyOverrides()) }) {
                                Text(stringResource(R.string.custom_ai_advanced_reset))
                            }
                        }
                    }
                }
            }
        }
    }

    // Dialog 1: Model picker
    if (showModelDialog) {
        val inheritVal = "__inherit_model__"
        val customVal = "__custom_model__"
        val modelList = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to inheritVal)
            val saved = overrides.model?.trim().orEmpty()
            val merged = if (saved.isNotEmpty() && saved !in availableModels) {
                listOf(saved) + availableModels
            } else {
                availableModels
            }
            merged.forEach { add(it to it) }
            add(context.getString(R.string.gemini_model_custom_option) to customVal)
        }
        val selectedVal = overrides.model?.takeIf { it.isNotBlank() } ?: inheritVal
        ListPickerDialog(
            onDismissRequest = { showModelDialog = false },
            items = modelList,
            onItemSelected = { chosen ->
                showModelDialog = false
                when (chosen.second) {
                    inheritVal -> onOverridesChanged(overrides.copy(model = null))
                    customVal -> showCustomModelDialog = true
                    else -> onOverridesChanged(overrides.copy(model = chosen.second))
                }
            },
            selectedItem = modelList.firstOrNull { it.second == selectedVal },
            title = {
                Column {
                    Text(stringResource(R.string.custom_ai_advanced_model))
                    if (modelsLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    }
                }
            },
            getItemName = { it.first },
            allowSearch = true
        )
    }

    if (showCustomModelDialog) {
        TextInputDialog(
            onDismissRequest = { showCustomModelDialog = false },
            onConfirmed = { input ->
                val trimmed = input.trim().removePrefix("models/")
                if (trimmed.isNotEmpty()) {
                    onOverridesChanged(overrides.copy(model = trimmed))
                }
                showCustomModelDialog = false
            },
            title = { Text(stringResource(R.string.custom_ai_advanced_model)) },
            textInputLabel = { Text(stringResource(R.string.gemini_model_custom_hint)) },
            initialText = overrides.model ?: effectiveModel,
            checkTextValid = { it.trim().isNotEmpty() }
        )
    }

    // Dialog 2: Thinking Level picker (distinguishes Inherit vs Default)
    if (showThinkingDialog && modelCaps.thinkingMode == ThinkingSupportMode.THINKING_LEVEL) {
        val options = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to CustomThinkingLevelSetting.INHERIT)
            modelCaps.supportedThinkingLevels.forEach { level ->
                val customSetting = when (level) {
                    GeminiThinkingLevel.DEFAULT -> CustomThinkingLevelSetting.DEFAULT
                    GeminiThinkingLevel.MINIMAL -> CustomThinkingLevelSetting.MINIMAL
                    GeminiThinkingLevel.LOW -> CustomThinkingLevelSetting.LOW
                    GeminiThinkingLevel.MEDIUM -> CustomThinkingLevelSetting.MEDIUM
                    GeminiThinkingLevel.HIGH -> CustomThinkingLevelSetting.HIGH
                    GeminiThinkingLevel.XHIGH -> CustomThinkingLevelSetting.XHIGH
                }
                add(thinkingLevelLabel(level) to customSetting)
            }
        }
        ListPickerDialog(
            onDismissRequest = { showThinkingDialog = false },
            items = options,
            onItemSelected = { chosen ->
                showThinkingDialog = false
                onOverridesChanged(overrides.copy(thinkingLevel = chosen.second))
            },
            selectedItem = options.firstOrNull { it.second == overrides.thinkingLevel } ?: options.first(),
            title = { Text(stringResource(R.string.custom_ai_advanced_thinking_level)) },
            getItemName = { it.first },
            allowSearch = false
        )
    }

    // Dialog 3: Max Output Tokens picker
    if (showMaxTokensDialog) {
        val inheritTokens = 0
        val customTokens = -1
        val presets = listOf(512, 1024, 2048, 4096, 8192)
        val items = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to inheritTokens)
            presets.forEach { count ->
                add(context.getString(R.string.gemini_tokens_format, count) to count)
            }
            add(context.getString(R.string.cloud_ai_max_tokens_custom_option) to customTokens)
        }
        val currentVal = overrides.maxOutputTokens ?: inheritTokens
        ListPickerDialog(
            onDismissRequest = { showMaxTokensDialog = false },
            items = items,
            onItemSelected = { chosen ->
                showMaxTokensDialog = false
                when (chosen.second) {
                    inheritTokens -> onOverridesChanged(overrides.copy(maxOutputTokens = null))
                    customTokens -> showCustomTokensDialog = true
                    else -> onOverridesChanged(overrides.copy(maxOutputTokens = chosen.second))
                }
            },
            selectedItem = items.firstOrNull { it.second == currentVal } ?: items.last(),
            title = { Text(stringResource(R.string.custom_ai_advanced_max_tokens)) },
            getItemName = { it.first },
            allowSearch = false
        )
    }

    if (showCustomTokensDialog) {
        TextInputDialog(
            onDismissRequest = { showCustomTokensDialog = false },
            onConfirmed = { text ->
                val value = text.trim().toIntOrNull()
                if (value != null && value > 0) {
                    onOverridesChanged(overrides.copy(maxOutputTokens = value))
                }
                showCustomTokensDialog = false
            },
            title = { Text(stringResource(R.string.custom_ai_advanced_max_tokens)) },
            initialText = overrides.maxOutputTokens?.toString() ?: "",
            keyboardType = KeyboardType.Number,
            checkTextValid = { (it.trim().toIntOrNull() ?: 0) > 0 }
        )
    }

    // Dialog 4: Temperature picker
    if (showTempDialog && modelCaps.supportsTemperature) {
        val customTempVal = "__custom_temp__"
        val items = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to GeminiSettingsStore.TEMP_INHERIT)
            add(context.getString(R.string.gemini_temperature_api_default) to GeminiSettingsStore.TEMP_API_DEFAULT)
            GeminiSettingsStore.TEMPERATURE_PRESETS.forEach { preset ->
                add(preset to preset)
            }
            add(context.getString(R.string.gemini_temperature_custom_option) to customTempVal)
        }
        ListPickerDialog(
            onDismissRequest = { showTempDialog = false },
            items = items,
            onItemSelected = { chosen ->
                showTempDialog = false
                if (chosen.second == customTempVal) {
                    showCustomTempDialog = true
                } else {
                    onOverridesChanged(overrides.copy(temperaturePref = chosen.second))
                }
            },
            selectedItem = items.firstOrNull { it.second == overrides.temperaturePref } ?: items.last(),
            title = { Text(stringResource(R.string.custom_ai_advanced_temperature)) },
            getItemName = { it.first },
            allowSearch = false
        )
    }

    if (showCustomTempDialog) {
        TextInputDialog(
            onDismissRequest = { showCustomTempDialog = false },
            onConfirmed = { input ->
                val parsed = GeminiSettingsStore.parseTemperature(input)
                if (parsed != null) {
                    onOverridesChanged(overrides.copy(temperaturePref = GeminiSettingsStore.formatTemperature(parsed)))
                }
                showCustomTempDialog = false
            },
            title = { Text(stringResource(R.string.custom_ai_advanced_temperature)) },
            textInputLabel = { Text(stringResource(R.string.gemini_temperature_custom_hint)) },
            initialText = if (overrides.temperaturePref == GeminiSettingsStore.TEMP_INHERIT ||
                overrides.temperaturePref == GeminiSettingsStore.TEMP_API_DEFAULT
            ) "" else overrides.temperaturePref,
            keyboardType = KeyboardType.Decimal,
            checkTextValid = { GeminiSettingsStore.parseTemperature(it) != null }
        )
    }

    // Dialog 5: Timeout override picker
    if (showTimeoutDialog) {
        val inheritTimeout = 0
        val items = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to inheritTimeout)
            GeminiSettingsStore.TIMEOUT_PRESETS_SECONDS.forEach { sec ->
                add(context.getString(R.string.gemini_timeout_seconds_format, sec) to sec)
            }
        }
        val selected = overrides.timeoutSeconds ?: inheritTimeout
        ListPickerDialog(
            onDismissRequest = { showTimeoutDialog = false },
            items = items,
            onItemSelected = { chosen ->
                showTimeoutDialog = false
                onOverridesChanged(overrides.copy(timeoutSeconds = chosen.second.takeIf { it > 0 }))
            },
            selectedItem = items.firstOrNull { it.second == selected },
            title = { Text(stringResource(R.string.custom_ai_advanced_timeout)) },
            getItemName = { it.first },
            allowSearch = false
        )
    }

    // Dialog 6: Top-K override picker
    if (showTopKDialog && modelCaps.supportsTopK) {
        val customTopKVal = "__custom_topk__"
        val items = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to GeminiSettingsStore.PARAM_INHERIT)
            add(context.getString(R.string.gemini_sampling_api_default) to GeminiSettingsStore.PARAM_API_DEFAULT)
            GeminiSettingsStore.TOP_K_PRESETS.forEach { add(it to it) }
            add(context.getString(R.string.gemini_temperature_custom_option) to customTopKVal)
        }
        ListPickerDialog(
            onDismissRequest = { showTopKDialog = false },
            items = items,
            onItemSelected = { chosen ->
                showTopKDialog = false
                if (chosen.second == customTopKVal) showCustomTopKDialog = true
                else onOverridesChanged(overrides.copy(topKPref = chosen.second))
            },
            selectedItem = items.firstOrNull { it.second == overrides.topKPref } ?: items.last(),
            title = { Text(stringResource(R.string.gemini_top_k_title)) },
            getItemName = { it.first },
            allowSearch = false
        )
    }

    if (showCustomTopKDialog) {
        TextInputDialog(
            onDismissRequest = { showCustomTopKDialog = false },
            onConfirmed = { input ->
                val parsed = GeminiSettingsStore.parseTopK(input)
                if (parsed != null) onOverridesChanged(overrides.copy(topKPref = parsed.toString()))
                showCustomTopKDialog = false
            },
            title = { Text(stringResource(R.string.gemini_top_k_title)) },
            textInputLabel = { Text(stringResource(R.string.gemini_top_k_custom_hint)) },
            initialText = if (overrides.topKPref == GeminiSettingsStore.PARAM_INHERIT ||
                overrides.topKPref == GeminiSettingsStore.PARAM_API_DEFAULT
            ) "" else overrides.topKPref,
            keyboardType = KeyboardType.Number,
            checkTextValid = { GeminiSettingsStore.parseTopK(it) != null }
        )
    }

    // Dialog 7: Top-P override picker
    if (showTopPDialog && modelCaps.supportsTopP) {
        val customTopPVal = "__custom_topp__"
        val items = buildList {
            add(context.getString(R.string.custom_ai_inherit_global) to GeminiSettingsStore.PARAM_INHERIT)
            add(context.getString(R.string.gemini_sampling_api_default) to GeminiSettingsStore.PARAM_API_DEFAULT)
            GeminiSettingsStore.TOP_P_PRESETS.forEach { add(it to it) }
            add(context.getString(R.string.gemini_temperature_custom_option) to customTopPVal)
        }
        ListPickerDialog(
            onDismissRequest = { showTopPDialog = false },
            items = items,
            onItemSelected = { chosen ->
                showTopPDialog = false
                if (chosen.second == customTopPVal) showCustomTopPDialog = true
                else onOverridesChanged(overrides.copy(topPPref = chosen.second))
            },
            selectedItem = items.firstOrNull { it.second == overrides.topPPref } ?: items.last(),
            title = { Text(stringResource(R.string.gemini_top_p_title)) },
            getItemName = { it.first },
            allowSearch = false
        )
    }

    if (showCustomTopPDialog) {
        TextInputDialog(
            onDismissRequest = { showCustomTopPDialog = false },
            onConfirmed = { input ->
                val parsed = GeminiSettingsStore.parseTopP(input)
                if (parsed != null) onOverridesChanged(overrides.copy(topPPref = GeminiSettingsStore.formatDecimal(parsed)))
                showCustomTopPDialog = false
            },
            title = { Text(stringResource(R.string.gemini_top_p_title)) },
            textInputLabel = { Text(stringResource(R.string.gemini_top_p_custom_hint)) },
            initialText = if (overrides.topPPref == GeminiSettingsStore.PARAM_INHERIT ||
                overrides.topPPref == GeminiSettingsStore.PARAM_API_DEFAULT
            ) "" else overrides.topPPref,
            keyboardType = KeyboardType.Decimal,
            checkTextValid = { GeminiSettingsStore.parseTopP(it) != null }
        )
    }
}

@Composable
private fun AdvancedSettingRow(
    title: String,
    value: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val alpha = if (enabled) 1f else 0.45f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha)
        )
    }
}

private val CUSTOM_AI_KEY_ENUMS = arrayOf(
    ToolbarKey.CUSTOM_AI_1, ToolbarKey.CUSTOM_AI_2, ToolbarKey.CUSTOM_AI_3,
    ToolbarKey.CUSTOM_AI_4, ToolbarKey.CUSTOM_AI_5, ToolbarKey.CUSTOM_AI_6,
    ToolbarKey.CUSTOM_AI_7, ToolbarKey.CUSTOM_AI_8, ToolbarKey.CUSTOM_AI_9,
    ToolbarKey.CUSTOM_AI_10
)

private val CUSTOM_AI_KEY_ICONS = intArrayOf(
    R.drawable.ic_custom_ai_1, R.drawable.ic_custom_ai_2, R.drawable.ic_custom_ai_3,
    R.drawable.ic_custom_ai_4, R.drawable.ic_custom_ai_5, R.drawable.ic_custom_ai_6,
    R.drawable.ic_custom_ai_7, R.drawable.ic_custom_ai_8, R.drawable.ic_custom_ai_9,
    R.drawable.ic_custom_ai_10
)

private fun updateToolbarKeyStatus(context: Context, key: ToolbarKey, enable: Boolean) {
    val prefs = context.prefs()
    val toolbarKeys = prefs.getString(Settings.PREF_TOOLBAR_KEYS, defaultToolbarPref) ?: ""
    val normalizedToolbarKeys = if (toolbarKeys.contains(";") || toolbarKeys.contains(",")) {
        toolbarKeys.replace(";", Separators.ENTRY).replace(",", Separators.KV)
    } else {
        toolbarKeys
    }
    val entries = normalizedToolbarKeys.split(Separators.ENTRY)
        .filter { it.contains(Separators.KV) }
        .distinctBy { it.substringBefore(Separators.KV) }
        .toMutableList()
    val keyEntryPrefix = "${key.name}${Separators.KV}"
    val existingIndex = entries.indexOfFirst { it.startsWith(keyEntryPrefix) }
    if (enable) {
        if (existingIndex != -1) entries[existingIndex] = "${key.name}${Separators.KV}true"
        else entries.add("${key.name}${Separators.KV}true")
    } else {
        if (existingIndex != -1) entries[existingIndex] = "${key.name}${Separators.KV}false"
    }
    prefs.edit { putString(Settings.PREF_TOOLBAR_KEYS, entries.joinToString(Separators.ENTRY)) }
}

private class KeywordVisualTransformation(private val color: androidx.compose.ui.graphics.Color) : VisualTransformation {
    override fun filter(text: androidx.compose.ui.text.AnnotatedString): TransformedText {
        val annotatedString = buildAnnotatedString {
            val textStr = text.text
            val regex = Regex("(#[a-zA-Z0-9_]+)")
            var lastIndex = 0

            regex.findAll(textStr).forEach { matchResult ->
                // Append text before hashtag
                append(textStr.substring(lastIndex, matchResult.range.first))
                // Apply style to hashtag
                pushStyle(SpanStyle(color = color, fontWeight = FontWeight.Bold))
                append(matchResult.value)
                pop()
                lastIndex = matchResult.range.last + 1
            }
            // Append remaining text
            if (lastIndex < textStr.length) {
                append(textStr.substring(lastIndex))
            }
        }
        return TransformedText(annotatedString, OffsetMapping.Identity)
    }
}



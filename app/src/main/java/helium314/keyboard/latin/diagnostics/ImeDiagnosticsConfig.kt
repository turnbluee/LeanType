// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.diagnostics

import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.text.Spanned
import android.text.style.SuggestionSpan
import android.view.inputmethod.EditorInfo
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.InputTypeUtils

enum class DiagnosticLevel(val wireName: String) {
    PASSIVE("passive"),
    EXTENDED("extended");

    companion object {
        fun fromWireName(value: String?): DiagnosticLevel =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: PASSIVE
    }
}

enum class DiagnosticScenario(val wireName: String) {
    BUG_01("BUG-01"),
    BUG_02("BUG-02"),
    BUG_03("BUG-03"),
    CONTROL("CONTROL"),
    CUSTOM("CUSTOM");

    companion object {
        fun fromWireName(value: String?): DiagnosticScenario =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: BUG_01
    }
}

enum class PackageFilterMode(val wireName: String) {
    FIREFOX_ONLY("firefox"),
    ALL_APPS("all"),
    CUSTOM("custom");

    companion object {
        fun fromWireName(value: String?): PackageFilterMode =
            entries.firstOrNull { it.wireName.equals(value, ignoreCase = true) } ?: FIREFOX_ONLY
    }
}

data class ImeDiagnosticsSettings(
    val enabled: Boolean = false,
    val level: DiagnosticLevel = DiagnosticLevel.PASSIVE,
    val scenario: DiagnosticScenario = DiagnosticScenario.BUG_01,
    val customLabel: String = "",
    val packageFilterMode: PackageFilterMode = PackageFilterMode.FIREFOX_ONLY,
    val customPackageName: String = DEFAULT_TARGET_PACKAGE,
    val includeTextSnippets: Boolean = false,
    val autoStopSeconds: Int = DEFAULT_AUTO_STOP_SECONDS
) {
    fun effectivePackageFilter(): String? = when (packageFilterMode) {
        PackageFilterMode.ALL_APPS -> null
        PackageFilterMode.FIREFOX_ONLY -> DEFAULT_TARGET_PACKAGE
        PackageFilterMode.CUSTOM -> customPackageName.trim()
    }

    /**
     * Fail-closed package matching:
     * - ALL_APPS requires a non-blank packageName (never matches unknown editor).
     * - FIREFOX_ONLY matches org.mozilla.firefox only.
     * - CUSTOM requires a non-blank valid customPackageName; empty custom filter matches NOTHING.
     */
    fun matchesPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return when (packageFilterMode) {
            PackageFilterMode.ALL_APPS -> true
            PackageFilterMode.FIREFOX_ONLY -> packageName.equals(DEFAULT_TARGET_PACKAGE, ignoreCase = true)
            PackageFilterMode.CUSTOM -> {
                val filter = customPackageName.trim()
                filter.isNotEmpty() && packageName.equals(filter, ignoreCase = true)
            }
        }
    }

    companion object {
        const val DEFAULT_TARGET_PACKAGE = "org.mozilla.firefox"
        const val DEFAULT_AUTO_STOP_SECONDS = 300
        const val MAX_SNIPPET_LENGTH = 32
        const val MAX_SUMMARY_SCAN_CHARS = 128
    }
}

object ImeDiagnosticsConfig {
    private const val PREFS_NAME = "ime_diagnostics_prefs"
    private const val KEY_ENABLED = "diag_enabled"
    private const val KEY_LEVEL = "diag_level"
    private const val KEY_SCENARIO = "diag_scenario"
    private const val KEY_CUSTOM_LABEL = "diag_custom_label"
    private const val KEY_PACKAGE_FILTER_MODE = "diag_package_filter_mode"
    private const val KEY_CUSTOM_PACKAGE = "diag_custom_package"
    private const val KEY_INCLUDE_SNIPPETS = "diag_include_text_snippets"
    private const val KEY_AUTO_STOP_SECONDS = "diag_auto_stop_seconds"

    private val ORDERED_LIST_PREFIX = Regex("^\\s*\\d+[.)]\\s+")
    private val BULLET_LIST_PREFIX = Regex("^\\s*[-*•–—]\\s+")
    private val SENSITIVE_PRIVATE_OPT_TOKENS = listOf("password", "passcode", "pin", "otp", "creditcard", "cvv", "sensitive")

    fun prefs(context: Context): SharedPreferences =
        DeviceProtectedUtils.getSharedPreferences(context.applicationContext ?: context, PREFS_NAME)

    fun load(context: Context): ImeDiagnosticsSettings {
        val p = prefs(context)
        return ImeDiagnosticsSettings(
            enabled = p.getBoolean(KEY_ENABLED, false),
            level = DiagnosticLevel.fromWireName(p.getString(KEY_LEVEL, DiagnosticLevel.PASSIVE.wireName)),
            scenario = DiagnosticScenario.fromWireName(p.getString(KEY_SCENARIO, DiagnosticScenario.BUG_01.wireName)),
            customLabel = p.getString(KEY_CUSTOM_LABEL, "") ?: "",
            packageFilterMode = PackageFilterMode.fromWireName(
                p.getString(KEY_PACKAGE_FILTER_MODE, PackageFilterMode.FIREFOX_ONLY.wireName)
            ),
            customPackageName = p.getString(KEY_CUSTOM_PACKAGE, ImeDiagnosticsSettings.DEFAULT_TARGET_PACKAGE)
                ?: ImeDiagnosticsSettings.DEFAULT_TARGET_PACKAGE,
            includeTextSnippets = p.getBoolean(KEY_INCLUDE_SNIPPETS, false),
            autoStopSeconds = p.getInt(KEY_AUTO_STOP_SECONDS, ImeDiagnosticsSettings.DEFAULT_AUTO_STOP_SECONDS)
                .coerceIn(30, 900)
        )
    }

    fun save(context: Context, settings: ImeDiagnosticsSettings) {
        prefs(context).edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putString(KEY_LEVEL, settings.level.wireName)
            .putString(KEY_SCENARIO, settings.scenario.wireName)
            .putString(KEY_CUSTOM_LABEL, settings.customLabel.take(64))
            .putString(KEY_PACKAGE_FILTER_MODE, settings.packageFilterMode.wireName)
            .putString(KEY_CUSTOM_PACKAGE, settings.customPackageName.trim().take(128))
            .putBoolean(KEY_INCLUDE_SNIPPETS, settings.includeTextSnippets)
            .putInt(KEY_AUTO_STOP_SECONDS, settings.autoStopSeconds.coerceIn(30, 900))
            .apply()
    }

    fun isSensitiveField(editorInfo: EditorInfo?): Boolean {
        if (editorInfo == null) return false
        val inputType = editorInfo.inputType
        if (InputTypeUtils.isAnyPasswordInputType(inputType)) return true
        val typeClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (typeClass == InputType.TYPE_CLASS_TEXT && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )
        ) {
            return true
        }
        if (typeClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            return true
        }
        val privateOpts = editorInfo.privateImeOptions?.lowercase()
        if (!privateOpts.isNullOrEmpty() && SENSITIVE_PRIVATE_OPT_TOKENS.any { privateOpts.contains(it) }) {
            return true
        }
        return false
    }

    /**
     * Produces a bounded, privacy-safe structural summary of a CharSequence.
     * Caps work to the tail [ImeDiagnosticsSettings.MAX_SUMMARY_SCAN_CHARS] chars to avoid scanning/copying large buffers.
     * By default (includeSnippet = false), ZERO raw user characters are stored.
     */
    fun describeText(
        text: CharSequence?,
        includeSnippet: Boolean,
        maxSnippetLen: Int = ImeDiagnosticsSettings.MAX_SNIPPET_LENGTH
    ): Map<String, Any?> {
        if (text == null) {
            return mapOf("null" to true, "len" to 0)
        }
        val totalLen = text.length
        val scanLimit = ImeDiagnosticsSettings.MAX_SUMMARY_SCAN_CHARS
        val truncatedForSummary = totalLen > scanLimit
        val tailSlice = if (truncatedForSummary) {
            text.subSequence(totalLen - scanLimit, totalLen).toString()
        } else {
            text.toString()
        }
        val cpLen = if (truncatedForSummary) -1 else Character.codePointCount(tailSlice, 0, tailSlice.length)
        val mask = buildStructuralMask(tailSlice, maxSnippetLen, prefixEllipsis = truncatedForSummary)
        val listPrefix = detectListPrefix(tailSlice)
        val trailingSpace = tailSlice.isNotEmpty() && tailSlice.last().isWhitespace()

        val spanDetails = if (text is Spanned && totalLen > 0) {
            extractSafeSpanDetails(text)
        } else {
            emptyList()
        }

        val map = LinkedHashMap<String, Any?>()
        map["len"] = totalLen
        if (cpLen >= 0) map["cpLen"] = cpLen
        if (truncatedForSummary) map["truncatedForSummary"] = true
        map["mask"] = mask
        map["trailingSpace"] = trailingSpace
        if (listPrefix != "none") {
            map["listPrefix"] = listPrefix
        }
        if (spanDetails.isNotEmpty()) {
            map["spans"] = spanDetails.map { it["type"] }.distinct()
            map["spanDetails"] = spanDetails
        }
        if (includeSnippet) {
            map["snippet"] = sanitizeSnippet(tailSlice, maxSnippetLen, alreadyTruncated = truncatedForSummary)
        }
        return map
    }

    private fun extractSafeSpanDetails(spanned: Spanned): List<Map<String, Any?>> {
        val spans = spanned.getSpans(0, spanned.length, Any::class.java)
        if (spans.isEmpty()) return emptyList()
        val out = ArrayList<Map<String, Any?>>(minOf(spans.size, 8))
        for (span in spans) {
            if (out.size >= 8) break
            val detail = LinkedHashMap<String, Any?>()
            detail["type"] = span.javaClass.simpleName
            detail["start"] = spanned.getSpanStart(span)
            detail["end"] = spanned.getSpanEnd(span)
            detail["flags"] = spanned.getSpanFlags(span)
            if (span is SuggestionSpan) {
                detail["suggestionFlags"] = span.flags
                detail["suggestionsCount"] = span.suggestions?.size ?: 0
            }
            out.add(detail)
        }
        return out
    }

    internal fun buildStructuralMask(
        raw: String,
        maxLen: Int = 32,
        prefixEllipsis: Boolean = false
    ): String {
        if (raw.isEmpty()) return ""
        val over = raw.length > maxLen
        val slice = if (over) raw.substring(raw.length - maxLen) else raw
        val sb = StringBuilder(slice.length + 2)
        if (over || prefixEllipsis) sb.append("..")
        var i = 0
        while (i < slice.length) {
            val cp = Character.codePointAt(slice, i)
            i += Character.charCount(cp)
            val ch = when {
                cp == '\n'.code -> 'N'
                cp == '\r'.code -> 'R'
                cp == '\t'.code -> 'T'
                cp == ' '.code || cp == '\u00A0'.code -> '_'
                cp == '.'.code -> '.'
                cp == '-'.code || cp == '•'.code || cp == '*'.code -> '-'
                Character.isLetter(cp) -> 'L'
                Character.isDigit(cp) -> 'D'
                Character.isWhitespace(cp) -> '_'
                else -> 'P'
            }
            sb.append(ch)
        }
        return sb.toString()
    }

    internal fun detectListPrefix(raw: String): String {
        val lastLine = raw.substringAfterLast('\n')
        return when {
            ORDERED_LIST_PREFIX.containsMatchIn(lastLine) -> "ordered"
            BULLET_LIST_PREFIX.containsMatchIn(lastLine) -> "bullet"
            else -> "none"
        }
    }

    internal fun sanitizeSnippet(raw: String, maxLen: Int, alreadyTruncated: Boolean = false): String {
        val truncated = if (raw.length > maxLen) {
            "…" + raw.substring(raw.length - maxLen)
        } else if (alreadyTruncated) {
            "…" + raw
        } else {
            raw
        }
        return truncated
            .replace("\r", "\\r")
            .replace("\n", "\\n")
            .replace("\t", "\\t")
    }

    fun describeInputType(inputType: Int): String {
        if (inputType == InputType.TYPE_NULL) return "TYPE_NULL"
        val parts = mutableListOf<String>()
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val flags = inputType and InputType.TYPE_MASK_FLAGS
        parts += when (cls) {
            InputType.TYPE_CLASS_TEXT -> "TEXT"
            InputType.TYPE_CLASS_NUMBER -> "NUMBER"
            InputType.TYPE_CLASS_PHONE -> "PHONE"
            InputType.TYPE_CLASS_DATETIME -> "DATETIME"
            else -> "CLASS_0x${cls.toString(16)}"
        }
        if (cls == InputType.TYPE_CLASS_TEXT) {
            val varName = when (variation) {
                InputType.TYPE_TEXT_VARIATION_NORMAL -> "NORMAL"
                InputType.TYPE_TEXT_VARIATION_URI -> "URI"
                InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS -> "EMAIL"
                InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT -> "EMAIL_SUBJECT"
                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE -> "SHORT_MSG"
                InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE -> "LONG_MSG"
                InputType.TYPE_TEXT_VARIATION_PERSON_NAME -> "PERSON_NAME"
                InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS -> "POSTAL"
                InputType.TYPE_TEXT_VARIATION_PASSWORD -> "PASSWORD"
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> "VISIBLE_PASSWORD"
                InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> "WEB_EDIT_TEXT"
                InputType.TYPE_TEXT_VARIATION_FILTER -> "FILTER"
                InputType.TYPE_TEXT_VARIATION_PHONETIC -> "PHONETIC"
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> "WEB_EMAIL"
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> "WEB_PASSWORD"
                else -> "VAR_0x${variation.toString(16)}"
            }
            parts += varName
            if ((flags and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS) != 0) parts += "CAP_CHARS"
            if ((flags and InputType.TYPE_TEXT_FLAG_CAP_WORDS) != 0) parts += "CAP_WORDS"
            if ((flags and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0) parts += "CAP_SENTENCES"
            if ((flags and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT) != 0) parts += "AUTO_CORRECT"
            if ((flags and InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE) != 0) parts += "AUTO_COMPLETE"
            if ((flags and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) parts += "MULTI_LINE"
            if ((flags and InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0) parts += "IME_MULTI_LINE"
            if ((flags and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0) parts += "NO_SUGGESTIONS"
        }
        return parts.joinToString("|") + " (0x${inputType.toString(16)})"
    }

    fun describeImeOptions(imeOptions: Int): String {
        val parts = mutableListOf<String>()
        val action = imeOptions and EditorInfo.IME_MASK_ACTION
        parts += when (action) {
            EditorInfo.IME_ACTION_UNSPECIFIED -> "ACTION_UNSPECIFIED"
            EditorInfo.IME_ACTION_NONE -> "ACTION_NONE"
            EditorInfo.IME_ACTION_GO -> "ACTION_GO"
            EditorInfo.IME_ACTION_SEARCH -> "ACTION_SEARCH"
            EditorInfo.IME_ACTION_SEND -> "ACTION_SEND"
            EditorInfo.IME_ACTION_NEXT -> "ACTION_NEXT"
            EditorInfo.IME_ACTION_DONE -> "ACTION_DONE"
            EditorInfo.IME_ACTION_PREVIOUS -> "ACTION_PREVIOUS"
            else -> "ACTION_$action"
        }
        if ((imeOptions and EditorInfo.IME_FLAG_NO_FULLSCREEN) != 0) parts += "NO_FULLSCREEN"
        if ((imeOptions and EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0) parts += "NO_EXTRACT_UI"
        if ((imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) parts += "NO_ENTER_ACTION"
        if ((imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0) parts += "NO_PERSONALIZED_LEARNING"
        return parts.joinToString("|") + " (0x${imeOptions.toString(16)})"
    }
}

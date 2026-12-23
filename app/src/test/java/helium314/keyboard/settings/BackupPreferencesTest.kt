// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.ai.CustomThinkingLevelSetting
import helium314.keyboard.latin.ai.GeminiCustomKeyOverrides
import helium314.keyboard.latin.ai.GeminiDiagnosticsStore
import helium314.keyboard.latin.ai.GeminiRequestStats
import helium314.keyboard.latin.ai.GeminiSettingsStore
import helium314.keyboard.latin.ai.GeminiThinkingLevel
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.TextExpanderUtils
import helium314.keyboard.latin.utils.DeviceProtectedUtils
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.protectedPrefs
import helium314.keyboard.settings.preferences.BackupCategory
import helium314.keyboard.settings.preferences.backupFilePatterns
import helium314.keyboard.settings.preferences.getCategoryForFilePath
import helium314.keyboard.settings.preferences.getCategoryForPrefKey
import helium314.keyboard.settings.preferences.isInBackup
import helium314.keyboard.settings.preferences.restoreMainPreferences
import helium314.keyboard.settings.preferences.settingsToJsonStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BackupPreferencesTest {
    private lateinit var context: Context
    private lateinit var credentialContext: Context
    private lateinit var prefs: SharedPreferences
    private val allCategories = BackupCategory.entries.toSet()
    private val shortcuts = mapOf(";greet" to TextExpanderUtils.ShortcutEntry("Hello\n\"reader\"", ";"))

    @Before
    fun setup() {
        credentialContext = ApplicationProvider.getApplicationContext<Context>()
        context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N)
            credentialContext.createDeviceProtectedStorageContext() else credentialContext
        // Bind the process-wide cache to this test's storage context, not application setup's.
        DeviceProtectedUtils::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(null, null)
        prefs = context.prefs()
        assertTrue(prefs.edit().clear().commit())
        assertTrue(credentialContext.protectedPrefs().edit().clear().commit())
        TextExpanderUtils.clearCache()
    }

    @Test
    fun emptyProtectedArchiveDoesNotEraseRestoredTextExpander() {
        TextExpanderUtils.saveShortcuts(context, shortcuts)
        val saved = requireNotNull(prefs.getString(TextExpanderUtils.PREF_DATA, null))
        // Both accessors resolve to the same file when the activity's default storage is device-protected.
        val protectedPrefs = context.protectedPrefs()
        assertEquals(saved, protectedPrefs.getString(TextExpanderUtils.PREF_DATA, null))
        assertTrue(prefs.edit().clear().commit())
        assertTrue(TextExpanderUtils.getShortcuts(context).isEmpty())
        restoreMainPreferences(context, lines(mapOf(TextExpanderUtils.PREF_DATA to saved)),
            lines(emptyMap()), allCategories)
        assertEquals(shortcuts, TextExpanderUtils.getShortcuts(context))
    }

    @Test
    fun restoreKeepsTheGestureLibraryChecksum() {
        // the keyboard deletes the installed library if its checksum is removed or replaced
        val key = Settings.PREF_LIBRARY_CHECKSUM
        assertTrue(prefs.edit().putString(key, "installed").commit())
        for (backup in listOf(emptyMap(), mapOf(key to "other"))) {
            restoreMainPreferences(context, lines(backup), lines(backup), allCategories)
            assertEquals("installed", prefs.getString(key, null))
        }
    }

    @Test
    fun separateStoresKeepSeparateArchives() {
        val other = credentialContext.protectedPrefs()
        assertFalse(credentialContext.isDeviceProtectedStorage)
        restoreMainPreferences(credentialContext, lines(mapOf("main" to "one")),
            lines(mapOf("protected" to "two")), allCategories)
        assertEquals(mapOf("main" to "one"), prefs.all)
        assertEquals(mapOf("protected" to "two"), other.all)
    }

    @Test
    fun absentArchiveDoesNotClearItsStore() {
        val other = credentialContext.protectedPrefs()
        assertTrue(other.edit().clear().putString("untouched", "keep").commit())
        restoreMainPreferences(credentialContext, lines(mapOf("main" to "one")), null, allCategories)
        assertEquals("keep", other.getString("untouched", null))
    }

    @Test
    fun categoryFilteringIsPreserved() {
        assertTrue(prefs.edit().putString("theme_style", "keep").putString("pref_text_expander_data", "old").commit())
        restoreMainPreferences(context,
            lines(mapOf("pref_text_expander_data" to "{}")), lines(emptyMap()),
            setOf(BackupCategory.TEXT_EXPANDER))
        assertEquals("keep", prefs.getString("theme_style", null))
        assertEquals("{}", prefs.getString(TextExpanderUtils.PREF_DATA, null))
    }

    @Test
    fun dictionariesDoNotRestoreTextExpander() {
        restoreMainPreferences(context, lines(mapOf(TextExpanderUtils.PREF_DATA to "{}")),
            null, setOf(BackupCategory.DICTIONARIES, BackupCategory.PERSONAL_DICTIONARY))
        assertFalse(prefs.contains(TextExpanderUtils.PREF_DATA))
    }

    @Test
    fun dictionaryFilesAndSettingsStayInDictionaries() {
        assertEquals(BackupCategory.DICTIONARIES, getCategoryForPrefKey("block_potentially_offensive"))
        assertEquals(BackupCategory.DICTIONARIES, getCategoryForFilePath("dicts${File.separator}en${File.separator}main_en.dict"))
        assertEquals(BackupCategory.DICTIONARIES, getCategoryForFilePath("blacklists${File.separator}en.txt"))
        assertEquals(BackupCategory.TEXT_EXPANDER, getCategoryForPrefKey(TextExpanderUtils.PREF_ENABLED))
    }

    @Test
    fun generalSettingsDoNotRestoreTextExpander() {
        restoreMainPreferences(context, lines(mapOf(TextExpanderUtils.PREF_DATA to "{}")),
            null, setOf(BackupCategory.GENERAL_SETTINGS))
        assertFalse(prefs.contains(TextExpanderUtils.PREF_DATA))
    }

    @Test
    fun sharedStoreRetainsBothArchivesWithMainValuesTakingPriority() {
        assertTrue(prefs.edit().putString("old", "remove").commit())
        restoreMainPreferences(context, lines(mapOf("common" to "main", "mainOnly" to "one")),
            lines(mapOf("common" to "legacy", "protectedOnly" to "two")), allCategories)
        assertEquals(mapOf("common" to "main", "mainOnly" to "one", "protectedOnly" to "two"), prefs.all)
    }

    @Test
    fun sharedStoreAcceptsProtectedOnlyBackup() {
        restoreMainPreferences(context, null, lines(mapOf("legacy" to "keep")), allCategories)
        assertEquals(mapOf("legacy" to "keep"), prefs.all)
    }

    @Test
    fun missingBothArchivesLeavesPreferencesUntouched() {
        assertTrue(prefs.edit().putString("old", "keep").commit())
        restoreMainPreferences(context, null, null, allCategories)
        assertEquals(mapOf("old" to "keep"), prefs.all)
    }

    @Test
    fun malformedArchiveReportsFailureWithoutClearingStore() {
        assertTrue(prefs.edit().putString("old", "keep").commit())
        assertFailsWith<IllegalStateException> {
            restoreMainPreferences(context, listOf("string settings", "{broken"),
                lines(mapOf("protectedOnly" to "two")), allCategories)
        }
        assertEquals(mapOf("old" to "keep"), prefs.all)
    }

    @Test
    @Config(sdk = [23])
    fun preDirectBootDeviceAlsoPreservesBothArchives() {
        restoreMainPreferences(context, lines(mapOf("main" to "one")),
            lines(mapOf("protected" to "two")), allCategories)
        assertEquals(mapOf("main" to "one", "protected" to "two"), prefs.all)
    }

    @Test
    fun sharedStoreRestoresEveryPreferenceType() {
        val data = listOf(
            "boolean settings", Json.encodeToString(mapOf("enabled" to true)),
            "int settings", Json.encodeToString(mapOf("count" to 2)),
            "long settings", Json.encodeToString(mapOf("time" to 3L)),
            "float settings", Json.encodeToString(mapOf("scale" to 0.5f)),
            "string settings", Json.encodeToString(mapOf("text" to "line\n\"quote\"")),
            "string set settings", Json.encodeToString(mapOf("set" to setOf("one", "two")))
        )
        restoreMainPreferences(context, data, lines(emptyMap()), allCategories)
        assertEquals(mapOf("enabled" to true, "count" to 2, "time" to 3L, "scale" to 0.5f,
            "text" to "line\n\"quote\"", "set" to setOf("one", "two")), prefs.all)
    }

    @Test
    fun textExpanderImagesUseTextExpanderCategoryAndMatchBackupPattern() {
        val samplePath = "text_expander_images${File.separator}img_1700000000_abcd1234.png"
        val tempPath = "text_expander_images${File.separator}pending_1234.tmp"

        assertEquals(BackupCategory.TEXT_EXPANDER, getCategoryForFilePath("text_expander_images/img_1700000000_abcd1234.png"))
        assertTrue(backupFilePatterns.any { it.matches(samplePath) })
        assertFalse(backupFilePatterns.any { it.matches(tempPath) })
    }

    @Test
    fun geminiGlobalAndPerKeyOverridesRoundTripInBackup_andDiagnosticsExcluded() {
        GeminiSettingsStore.setGlobalThinkingLevel(prefs, GeminiThinkingLevel.MINIMAL)
        GeminiSettingsStore.setGlobalTemperaturePref(prefs, "0.2")
        GeminiSettingsStore.setGlobalTopKPref(prefs, "40")
        GeminiSettingsStore.setGlobalTopPPref(prefs, "0.9")
        GeminiSettingsStore.setGlobalTimeoutSeconds(prefs, 20)
        GeminiSettingsStore.setAutoRetryEnabled(prefs, true)
        GeminiSettingsStore.setDiagnosticsEnabled(prefs, true)
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 1,
            GeminiCustomKeyOverrides(
                model = null,
                thinkingLevel = CustomThinkingLevelSetting.MINIMAL,
                maxOutputTokens = 512,
                temperaturePref = "0.1",
                topKPref = GeminiSettingsStore.PARAM_API_DEFAULT,
                topPPref = GeminiSettingsStore.PARAM_API_DEFAULT,
                timeoutSeconds = 10
            )
        )
        GeminiSettingsStore.saveCustomKeyOverrides(
            prefs, 10,
            GeminiCustomKeyOverrides(
                model = "gemini-3.6-flash",
                thinkingLevel = CustomThinkingLevelSetting.LOW,
                maxOutputTokens = 1024,
                temperaturePref = GeminiSettingsStore.PARAM_API_DEFAULT,
                timeoutSeconds = 30
            )
        )
        GeminiDiagnosticsStore.record(
            prefs,
            GeminiRequestStats(
                timestampMs = 123456L,
                customKeyIndex = 1,
                model = "gemini-helium",
                requestedThinkingLevel = "MINIMAL",
                sentThinkingLevel = "MINIMAL",
                durationMs = 950L,
                httpStatus = 200,
                promptTokens = 50,
                outputTokens = 5,
                thoughtsTokens = 0,
                totalTokens = 55,
                finishReason = "STOP",
                attempts = 1,
                errorCategory = null,
                isSuccess = true
            )
        )

        // Export via real backup filter & serializer
        val exported = prefs.all.filter { isInBackup(it.key, setOf(BackupCategory.GENERAL_SETTINGS)) }
        assertFalse(
            "Diagnostics history must never be written to backups",
            exported.containsKey(GeminiDiagnosticsStore.PREF_HISTORY_JSON)
        )
        assertFalse(exported.containsKey(GeminiDiagnosticsStore.PREF_LEGACY_LAST_STATS_JSON))

        val out = ByteArrayOutputStream()
        settingsToJsonStream(exported, out)
        val exportedLines = out.toString(Charsets.UTF_8.name()).split("\n")

        // Wipe prefs and restore
        assertTrue(prefs.edit().clear().commit())
        GeminiDiagnosticsStore.clear(prefs)
        restoreMainPreferences(context, exportedLines, null, setOf(BackupCategory.GENERAL_SETTINGS))

        // Verify all global + key 1 + key 10 settings round-tripped cleanly
        assertEquals(GeminiThinkingLevel.MINIMAL, GeminiSettingsStore.getGlobalThinkingLevel(prefs, "gemini-helium"))
        assertEquals("0.2", GeminiSettingsStore.getGlobalTemperaturePref(prefs))
        assertEquals("40", GeminiSettingsStore.getGlobalTopKPref(prefs))
        assertEquals("0.9", GeminiSettingsStore.getGlobalTopPPref(prefs))
        assertEquals(20, GeminiSettingsStore.getGlobalTimeoutSeconds(prefs))
        assertTrue(GeminiSettingsStore.isAutoRetryEnabled(prefs))
        assertTrue(GeminiSettingsStore.isDiagnosticsEnabled(prefs))

        val k1 = GeminiSettingsStore.getCustomKeyOverrides(prefs, 1)
        assertEquals(CustomThinkingLevelSetting.MINIMAL, k1.thinkingLevel)
        assertEquals(512, k1.maxOutputTokens)
        assertEquals("0.1", k1.temperaturePref)
        assertEquals(10, k1.timeoutSeconds)

        val k10 = GeminiSettingsStore.getCustomKeyOverrides(prefs, 10)
        assertEquals("gemini-3.6-flash", k10.model)
        assertEquals(CustomThinkingLevelSetting.LOW, k10.thinkingLevel)
        assertEquals(1024, k10.maxOutputTokens)
        assertEquals(30, k10.timeoutSeconds)

        // Diagnostics history was NOT restored
        assertTrue(GeminiDiagnosticsStore.getHistory(prefs).isEmpty())
    }

    private fun lines(strings: Map<String, String>) = listOf("string settings", Json.encodeToString(strings))
}

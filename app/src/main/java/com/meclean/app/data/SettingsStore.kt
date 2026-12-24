package com.meclean.app.data

import android.content.Context
import com.meclean.app.model.Category
import com.meclean.app.model.DEFAULT_FILE_TYPES
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UiSettings(
    val similarityPercent: Int = 90,
    /** Folders (MediaStore bucket names) the user switched OFF. */
    val excludedBuckets: Set<String> = emptySet(),
    val aiEnabled: Boolean = true,
    /** Ordered keep rules: RESOLUTION, NEWEST, OLDEST, SHARPEST. */
    val keepRules: List<String> = listOf("RESOLUTION", "SHARPEST"),
    val notifyWhenDone: Boolean = true,
    /** Categories ticked on the home screen. */
    val categories: Set<Category> = setOf(Category.IMAGE),
    /** FILE: lower-case extensions to scan. */
    val fileTypes: Set<String> = DEFAULT_FILE_TYPES,
    /** FILE: look for near versions. */
    val nearVersions: Boolean = true,
    /** FILE: include hidden files. Off by default: hidden files are mostly app caches. */
    val includeHidden: Boolean = false,
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("meclean_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<UiSettings> = _state.asStateFlow()

    private fun load(): UiSettings {
        val rules = prefs.getString("keepRules", null)
            ?.split(",")?.filter { it.isNotBlank() }
            ?: listOf("RESOLUTION", "SHARPEST")
        val cats = prefs.getStringSet("categories", null)
            ?.mapNotNull { name -> Category.values().firstOrNull { it.name == name } }
            ?.toSet()
            ?: setOf(Category.IMAGE)
        val types = prefs.getStringSet("fileTypes", null)?.toSet() ?: DEFAULT_FILE_TYPES
        return UiSettings(
            similarityPercent = prefs.getInt("similarity", 90).coerceIn(70, 100),
            excludedBuckets = prefs.getStringSet("excludedBuckets", emptySet())?.toSet() ?: emptySet(),
            aiEnabled = prefs.getBoolean("aiEnabled", true),
            keepRules = if (rules.isEmpty()) listOf("RESOLUTION") else rules,
            notifyWhenDone = prefs.getBoolean("notifyDone", true),
            categories = cats,
            fileTypes = types.ifEmpty { DEFAULT_FILE_TYPES },
            nearVersions = prefs.getBoolean("nearVersions", true),
            includeHidden = prefs.getBoolean("includeHidden", false),
        )
    }

    fun update(transform: (UiSettings) -> UiSettings) {
        val next = transform(_state.value)
        prefs.edit()
            .putInt("similarity", next.similarityPercent)
            .putStringSet("excludedBuckets", HashSet(next.excludedBuckets))
            .putBoolean("aiEnabled", next.aiEnabled)
            .putString("keepRules", next.keepRules.joinToString(","))
            .putBoolean("notifyDone", next.notifyWhenDone)
            .putStringSet("categories", next.categories.map { it.name }.toHashSet())
            .putStringSet("fileTypes", HashSet(next.fileTypes))
            .putBoolean("nearVersions", next.nearVersions)
            .putBoolean("includeHidden", next.includeHidden)
            .apply()
        _state.value = next
    }

    var lastScanMs: Long
        get() = prefs.getLong("lastScanMs", 0L)
        set(value) { prefs.edit().putLong("lastScanMs", value).apply() }

    var lastScanImages: Int
        get() = prefs.getInt("lastScanImages", 0)
        set(value) { prefs.edit().putInt("lastScanImages", value).apply() }

    /** Last device-cleaning scan: junk (pre-ticked) bytes, score, when (0 = never). */
    var cleanJunkBytes: Long
        get() = prefs.getLong("cleanJunkBytes", 0L)
        set(value) { prefs.edit().putLong("cleanJunkBytes", value).apply() }

    var cleanScore: Int
        get() = prefs.getInt("cleanScore", -1)
        set(value) { prefs.edit().putInt("cleanScore", value).apply() }

    var cleanScannedMs: Long
        get() = prefs.getLong("cleanScannedMs", 0L)
        set(value) { prefs.edit().putLong("cleanScannedMs", value).apply() }

    var lastCleanedMs: Long
        get() = prefs.getLong("lastCleanedMs", 0L)
        set(value) { prefs.edit().putLong("lastCleanedMs", value).apply() }

    /** Junk of the last device clean that still lies in MeClean's trash (counts in the score). */
    var cleanTrashedJunk: Long
        get() = prefs.getLong("cleanTrashedJunk", 0L)
        set(value) { prefs.edit().putLong("cleanTrashedJunk", value).apply() }
}

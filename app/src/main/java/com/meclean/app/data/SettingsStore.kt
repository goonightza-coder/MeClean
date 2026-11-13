package com.meclean.app.data

import android.content.Context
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
)

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("meclean_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<UiSettings> = _state.asStateFlow()

    private fun load(): UiSettings {
        val rules = prefs.getString("keepRules", null)
            ?.split(",")?.filter { it.isNotBlank() }
            ?: listOf("RESOLUTION", "SHARPEST")
        return UiSettings(
            similarityPercent = prefs.getInt("similarity", 90).coerceIn(70, 100),
            excludedBuckets = prefs.getStringSet("excludedBuckets", emptySet())?.toSet() ?: emptySet(),
            aiEnabled = prefs.getBoolean("aiEnabled", true),
            keepRules = if (rules.isEmpty()) listOf("RESOLUTION") else rules,
            notifyWhenDone = prefs.getBoolean("notifyDone", true),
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
            .apply()
        _state.value = next
    }

    var lastScanMs: Long
        get() = prefs.getLong("lastScanMs", 0L)
        set(value) { prefs.edit().putLong("lastScanMs", value).apply() }

    var lastScanImages: Int
        get() = prefs.getInt("lastScanImages", 0)
        set(value) { prefs.edit().putInt("lastScanImages", value).apply() }
}

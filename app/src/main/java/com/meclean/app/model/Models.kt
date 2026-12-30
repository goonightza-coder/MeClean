package com.meclean.app.model

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

/** The four things MeClean can scan (home screen cards / result tabs). */
enum class Category { IMAGE, VIDEO, FILE, FOLDER }

/**
 * One item of any category. The class keeps its old name so the image code is untouched.
 *  - IMAGE / VIDEO: a MediaStore row, [uri] = content:// URI, [id] = MediaStore _ID (> 0).
 *  - FILE: a document on shared storage, [uri] = absolute path, [path] = same, [id] < 0.
 *  - FOLDER: an (apparently) empty folder, [uri] = absolute path, [path] = same, [id] < 0,
 *    [hiddenFiles] = names of hidden files inside (empty = really empty).
 * Ids of FILE/FOLDER items come from [syntheticId] so they never collide with MediaStore ids.
 */
data class MediaImage(
    val id: Long,
    val uri: String,
    val displayName: String,
    val bucket: String,
    val relativePath: String?,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val dateTakenMs: Long,
    val dateModifiedSec: Long,
    val mime: String,
    val category: Category = Category.IMAGE,
    /** VIDEO only: duration in ms. */
    val durationMs: Long = 0L,
    /** FILE / FOLDER only: absolute path on shared storage. */
    val path: String? = null,
    /** FOLDER only: hidden files found inside (relative names), shown to the user. */
    val hiddenFiles: List<String> = emptyList(),
)

/** Stable negative id for FILE / FOLDER items (derived from the absolute path). */
fun syntheticId(path: String): Long {
    var h = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
    for (ch in path) {
        h = h xor ch.code.toLong()
        h *= 0x100000001b3L
    }
    val v = h and Long.MAX_VALUE
    return -(if (v == 0L) 1L else v)
}

/**
 * EXACT       byte-identical (any category)
 * SIMILAR     perceptual-hash match (images, videos)
 * AI_SIMILAR  embedding match (images)
 * EDITED      the same photo with other colours, cropped, with text on it, ..., or two slips / documents
 *             that differ in a detail (not ticked beforehand)
 * BLURRY      lone blurry / dark image
 * CONTENT     FILE: different bytes, same content (same text / same rendered pages)
 * NEAR        FILE: near version (not ticked beforehand)
 * EMPTY       FOLDER: really empty
 * HIDDEN_ONLY FOLDER: looks empty but holds hidden files (only picked one by one)
 */
enum class MatchKind { EXACT, SIMILAR, AI_SIMILAR, EDITED, BLURRY, CONTENT, NEAR, EMPTY, HIDDEN_ONLY }

/** Folders holding hidden files are deleted for good with them: never picked by "select all". */
val MatchKind.bulkSelectable: Boolean
    get() = this != MatchKind.HIDDEN_ONLY

/**
 * Ticked beforehand when "select all" asks what to take. Not ticked: blurry photos (there is no
 * better copy that stays), near versions of a document (their contents differ) and edited copies (the
 * edited one may be the one worth keeping).
 */
val MatchKind.bulkByDefault: Boolean
    get() = bulkSelectable && this != MatchKind.BLURRY && this != MatchKind.NEAR && this != MatchKind.EDITED

/** Kinds where every item may be removed (no "keep one" rule): lone blurry images and folders. */
val MatchKind.singleItems: Boolean
    get() = this == MatchKind.BLURRY || this == MatchKind.EMPTY || this == MatchKind.HIDDEN_ONLY

/** One member of a duplicate group. [recommendedKeep] = engine suggests keeping this one. */
data class GroupItem(
    val image: MediaImage,
    val recommendedKeep: Boolean,
    val sharpness: Float,
)

/**
 * A group of duplicate / similar images. For BLURRY groups there is a single item
 * flagged as blurry or dark and [recommendedKeep] is false.
 */
data class DuplicateGroup(
    val id: Long,
    val kind: MatchKind,
    val similarityPercent: Int,
    val items: List<GroupItem>,
    val category: Category = Category.IMAGE,
) {
    /** Bytes freed if every non-recommended item is removed. */
    val savableBytes: Long
        get() = items.filter { !it.recommendedKeep }.sumOf { it.image.sizeBytes }

    /** Identity used by the "not a duplicate" memory: the sorted uris of the members. */
    val signature: String
        get() = items.map { it.image.uri }.sorted().joinToString("\n")
}

enum class ScanPhase { IDLE, READING_METADATA, HASHING, PERCEPTUAL, AI, BLUR, GROUPING, DONE, CANCELLED, ERROR }

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.IDLE,
    val done: Int = 0,
    val total: Int = 0,
    val groupsFound: Int = 0,
    val savableBytes: Long = 0L,
    val message: String? = null,
    /** How far this phase is (0..1) when it has several steps that each count from 0; null = [done] / [total]. */
    val part: Float? = null,
)

data class ScanSettings(
    /** 70..100. Minimum similarity for SIMILAR / AI_SIMILAR groups. */
    val similarityPercent: Int = 90,
    /** Bucket (folder) display names to scan. Empty set = scan all buckets. */
    val includedBuckets: Set<String> = emptySet(),
    val aiEnabled: Boolean = true,
    /** Auto-select rule priorities, e.g. "RESOLUTION", "NEWEST", "OLDEST", "SHARPEST". */
    val keepRules: List<String> = listOf("RESOLUTION", "SHARPEST"),
    /** VIDEO: bucket names the user switched off (videos ignore [includedBuckets]). */
    val excludedBuckets: Set<String> = emptySet(),
    /** Categories to scan in this run. */
    val categories: Set<Category> = setOf(Category.IMAGE),
    /** FILE: lower-case extensions to include, e.g. "pdf", "docx". */
    val fileTypes: Set<String> = DEFAULT_FILE_TYPES,
    /** FILE: also look for near versions (slower). */
    val nearVersions: Boolean = true,
    /** FILE: include hidden files (names starting with '.') and files in hidden folders. */
    val includeHidden: Boolean = false,
)

val DEFAULT_FILE_TYPES: Set<String> = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv")

/** Result of a whole scan. */
data class ScanResult(
    val groups: List<DuplicateGroup>,
    val totalImages: Int,
    val totalBytes: Long,
    val finishedAtMs: Long,
    /** Categories this result covers (groups of other categories come from earlier scans). */
    val categories: Set<Category> = setOf(Category.IMAGE),
)

/** Implemented by scan/DuplicateEngine. */
interface ImageScanner {
    /**
     * Runs the full pipeline. Must be cancellable via coroutine cancellation and must call
     * [onProgress] regularly (at least once per ~100 ms of work, may be throttled by caller).
     */
    suspend fun scan(settings: ScanSettings, onProgress: (ScanProgress) -> Unit): ScanResult
}

/** Implemented by ai/TfliteImageEmbedder. Never throws; returns null when unavailable. */
interface ImageEmbedder {
    val isAvailable: Boolean

    /** [bitmap] is already scaled to [inputSize] x [inputSize]. Returns an L2-normalised vector. */
    fun embed(bitmap: Bitmap): FloatArray?
    val inputSize: Int
    fun close()
}

/**
 * Scanner for one non-image category (VIDEO / FILE / FOLDER). Same contract as [ImageScanner]:
 * cancellable, reports progress, never throws for a single bad item. Must call
 * [ScanPause.await] between items so the pause button works. Group ids must start at
 * [groupIdBase] so they never collide with other categories.
 */
interface CategoryScanner {
    val category: Category
    suspend fun scan(settings: ScanSettings, groupIdBase: Long, onProgress: (ScanProgress) -> Unit): List<DuplicateGroup>
}

/** Process-wide pause switch for the running scan. Scanners call [await] between work items. */
object ScanPause {
    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()
    fun set(p: Boolean) { _paused.value = p }
    suspend fun await() {
        if (_paused.value) _paused.first { !it }
    }
}

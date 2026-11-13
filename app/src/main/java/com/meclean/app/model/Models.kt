package com.meclean.app.model

import android.graphics.Bitmap

/** One image row read from MediaStore. [uri] is a content:// URI string. */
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
)

enum class MatchKind { EXACT, SIMILAR, AI_SIMILAR, BLURRY }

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
) {
    /** Bytes freed if every non-recommended item is removed. */
    val savableBytes: Long
        get() = items.filter { !it.recommendedKeep }.sumOf { it.image.sizeBytes }
}

enum class ScanPhase { IDLE, READING_METADATA, HASHING, PERCEPTUAL, AI, BLUR, GROUPING, DONE, CANCELLED, ERROR }

data class ScanProgress(
    val phase: ScanPhase = ScanPhase.IDLE,
    val done: Int = 0,
    val total: Int = 0,
    val groupsFound: Int = 0,
    val savableBytes: Long = 0L,
    val message: String? = null,
)

data class ScanSettings(
    /** 70..100. Minimum similarity for SIMILAR / AI_SIMILAR groups. */
    val similarityPercent: Int = 90,
    /** Bucket (folder) display names to scan. Empty set = scan all buckets. */
    val includedBuckets: Set<String> = emptySet(),
    val aiEnabled: Boolean = true,
    /** Auto-select rule priorities, e.g. "RESOLUTION", "NEWEST", "OLDEST", "SHARPEST". */
    val keepRules: List<String> = listOf("RESOLUTION", "SHARPEST"),
)

/** Result of a whole scan. */
data class ScanResult(
    val groups: List<DuplicateGroup>,
    val totalImages: Int,
    val totalBytes: Long,
    val finishedAtMs: Long,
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

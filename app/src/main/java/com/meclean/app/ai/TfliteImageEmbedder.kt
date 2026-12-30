package com.meclean.app.ai

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.meclean.app.model.ImageEmbedder
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-device image embedder backed by TensorFlow Lite (CPU only, no NNAPI / GPU delegates).
 *
 * Model: Google MediaPipe Image Embedder "MobileNet-V3 (small)", float32, input
 * [1, 224, 224, 3] RGB, output a 1024-D float feature vector.
 * Source: https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite
 * (documented at https://ai.google.dev/edge/mediapipe/solutions/vision/image_embedder).
 * License: published by Google for use with the Apache-2.0 licensed MediaPipe Tasks SDK.
 * The model is downloaded at build time by scripts/fetch-model.sh and is optional:
 * when the asset is missing [isAvailable] is false and the app works without AI matching.
 *
 * Second model: photo_copy.tflite (SSCD, finds edited copies, input -1..1), see assets/photo_copy_LICENSE.txt.
 *
 * Input geometry, input/output data types and (when present) the input normalisation from the
 * model's TFLite metadata are read at runtime, so any similar NHWC/NCHW RGB embedding model with
 * float32 / uint8 / int8 input works. Without metadata, float input is scaled to [-1, 1].
 *
 * Never throws: every failure is logged and turns into `null` / `isAvailable == false`.
 * Thread-safe: all interpreter access is serialised on a private lock.
 */
class TfliteImageEmbedder(
    private val context: Context,
    private val assetName: String = "mobilenet_v3_small.tflite",
) : ImageEmbedder {

    private val lock = Any()

    // ---- state guarded by [lock] ----
    private var loadAttempted = false
    private var closed = false
    private var interpreter: Interpreter? = null
    private var modelBuffer: MappedByteBuffer? = null

    private var inputWidth = DEFAULT_INPUT_SIZE
    private var inputHeight = DEFAULT_INPUT_SIZE
    private var channelsFirst = false
    private var inputType: DataType = DataType.FLOAT32
    private var inputScale = 1f
    private var inputZeroPoint = 0
    private var mean = floatArrayOf(127.5f, 127.5f, 127.5f)
    private var std = floatArrayOf(127.5f, 127.5f, 127.5f)

    private var outputType: DataType = DataType.FLOAT32
    private var outputLength = 0
    private var outputScale = 1f
    private var outputZeroPoint = 0

    private var inputBuffer: ByteBuffer? = null
    private var outputBuffer: ByteBuffer? = null
    private var pixels: IntArray? = null

    override val isAvailable: Boolean
        get() = synchronized(lock) {
            ensureLoadedLocked()
            interpreter != null
        }

    override val inputSize: Int
        get() = synchronized(lock) {
            ensureLoadedLocked()
            inputWidth
        }

    override fun embed(bitmap: Bitmap): FloatArray? {
        return try {
            synchronized(lock) { embedLocked(bitmap) }
        } catch (t: Throwable) {
            Log.w(TAG, "embed failed", t)
            null
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            try {
                interpreter?.close()
            } catch (t: Throwable) {
                Log.w(TAG, "close failed", t)
            }
            interpreter = null
            modelBuffer = null
            inputBuffer = null
            outputBuffer = null
            pixels = null
        }
    }

    // ------------------------------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------------------------------

    private fun ensureLoadedLocked() {
        if (loadAttempted || closed) return
        loadAttempted = true
        var created: Interpreter? = null
        try {
            val buffer = mapAsset()
            val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            val options = Interpreter.Options()
            options.setNumThreads(min(4, cores))
            val interp = Interpreter(buffer, options)
            created = interp
            if (configureLocked(interp, buffer)) {
                modelBuffer = buffer
                interpreter = interp
                created = null
                Log.i(
                    TAG,
                    "Loaded $assetName: input ${inputWidth}x$inputHeight $inputType " +
                        "(mean=${mean.joinToString()}, std=${std.joinToString()}), " +
                        "output $outputLength $outputType",
                )
            } else {
                Log.w(TAG, "Unsupported model tensors in $assetName; AI matching disabled")
                resetGeometryLocked()
            }
        } catch (t: Throwable) {
            // Missing asset (FileNotFoundException), OOM, UnsatisfiedLinkError, bad model, ...
            Log.w(TAG, "Model $assetName not available; AI matching disabled", t)
            interpreter = null
            resetGeometryLocked()
        } finally {
            if (created != null) {
                try {
                    created.close()
                } catch (ignored: Throwable) {
                }
            }
        }
    }

    private fun resetGeometryLocked() {
        inputWidth = DEFAULT_INPUT_SIZE
        inputHeight = DEFAULT_INPUT_SIZE
        inputBuffer = null
        outputBuffer = null
        pixels = null
    }

    /** Assets are stored uncompressed (noCompress "tflite"), so they can be memory-mapped. */
    private fun mapAsset(): MappedByteBuffer =
        context.assets.openFd(assetName).use { afd ->
            FileInputStream(afd.fileDescriptor).use { stream ->
                stream.channel.map(
                    FileChannel.MapMode.READ_ONLY,
                    afd.startOffset,
                    afd.declaredLength,
                )
            }
        }

    private fun configureLocked(interp: Interpreter, model: ByteBuffer): Boolean {
        if (interp.inputTensorCount < 1 || interp.outputTensorCount < 1) return false

        // ---- input ----
        val inTensor = interp.getInputTensor(0)
        val shape: IntArray = inTensor.shape()
        if (shape.size != 4) return false
        val h: Int
        val w: Int
        if (shape[3] == 3) {
            channelsFirst = false
            h = shape[1]
            w = shape[2]
        } else if (shape[1] == 3) {
            channelsFirst = true
            h = shape[2]
            w = shape[3]
        } else {
            return false
        }
        if (h <= 0 || w <= 0) return false

        val inType = inTensor.dataType()
        val bytesPerValue = when (inType) {
            DataType.FLOAT32 -> 4
            DataType.UINT8, DataType.INT8 -> 1
            else -> return false
        }
        if (inTensor.numBytes() != w * h * 3 * bytesPerValue) return false

        val inQ = inTensor.quantizationParams()
        inputScale = if (inQ.scale > 0f) inQ.scale else 1f
        inputZeroPoint = inQ.zeroPoint

        // Normalisation (used for FLOAT32 and INT8 input). Default: [-1, 1].
        var m = floatArrayOf(127.5f, 127.5f, 127.5f)
        var s = floatArrayOf(127.5f, 127.5f, 127.5f)
        val norm = try {
            readInputNormalization(model)
        } catch (t: Throwable) {
            Log.d(TAG, "No usable normalisation metadata", t)
            null
        }
        if (norm != null) {
            m = norm.first
            s = norm.second
        }

        // ---- output ----
        val outTensor = interp.getOutputTensor(0)
        val outType = outTensor.dataType()
        if (outType != DataType.FLOAT32 && outType != DataType.UINT8 && outType != DataType.INT8) {
            return false
        }
        val n = outTensor.numElements()
        if (n <= 0) return false
        val outQ = outTensor.quantizationParams()

        // ---- commit ----
        inputWidth = w
        inputHeight = h
        inputType = inType
        mean = m
        std = s
        outputType = outType
        outputLength = n
        outputScale = if (outQ.scale > 0f) outQ.scale else 1f
        outputZeroPoint = outQ.zeroPoint
        inputBuffer = ByteBuffer.allocateDirect(inTensor.numBytes()).order(ByteOrder.nativeOrder())
        outputBuffer = ByteBuffer.allocateDirect(outTensor.numBytes()).order(ByteOrder.nativeOrder())
        pixels = IntArray(w * h)
        return true
    }

    // ------------------------------------------------------------------------------------------
    // Inference
    // ------------------------------------------------------------------------------------------

    private fun embedLocked(bitmap: Bitmap): FloatArray? {
        ensureLoadedLocked()
        val interp = interpreter ?: return null
        val inBuf = inputBuffer ?: return null
        val outBuf = outputBuffer ?: return null
        val px = pixels ?: return null
        if (bitmap.isRecycled) return null

        val w = inputWidth
        val h = inputHeight

        var hwCopy: Bitmap? = null
        var scaled: Bitmap? = null
        try {
            var src: Bitmap = bitmap
            if (src.config == Bitmap.Config.HARDWARE) {
                val copy: Bitmap? = src.copy(Bitmap.Config.ARGB_8888, false)
                if (copy == null) return null
                hwCopy = copy
                src = copy
            }
            if (src.width != w || src.height != h) {
                val s: Bitmap = Bitmap.createScaledBitmap(src, w, h, true)
                if (s !== src) scaled = s
                src = s
            }
            src.getPixels(px, 0, w, 0, 0, w, h)
        } finally {
            scaled?.recycle()
            hwCopy?.recycle()
        }

        fillInput(inBuf, px, w * h)

        try {
            inBuf.rewind()
            outBuf.rewind()
            interp.run(inBuf, outBuf)
        } catch (t: Throwable) {
            // The interpreter itself failed: disable AI for the rest of this session.
            Log.w(TAG, "Interpreter run failed; AI matching disabled", t)
            try {
                interp.close()
            } catch (ignored: Throwable) {
            }
            interpreter = null
            inputBuffer = null
            outputBuffer = null
            pixels = null
            return null
        }

        outBuf.rewind()
        val out = FloatArray(outputLength)
        if (outputType == DataType.FLOAT32) {
            for (i in 0 until outputLength) out[i] = outBuf.getFloat(i * 4)
        } else if (outputType == DataType.UINT8) {
            for (i in 0 until outputLength) {
                val q = outBuf.get(i).toInt() and 0xFF
                out[i] = (q - outputZeroPoint) * outputScale
            }
        } else {
            for (i in 0 until outputLength) {
                val q = outBuf.get(i).toInt()
                out[i] = (q - outputZeroPoint) * outputScale
            }
        }
        return l2Normalize(out)
    }

    private fun fillInput(buf: ByteBuffer, px: IntArray, count: Int) {
        buf.rewind()
        val type = inputType
        if (!channelsFirst) {
            for (i in 0 until count) {
                val p = px[i]
                putValue(buf, type, (p shr 16) and 0xFF, 0)
                putValue(buf, type, (p shr 8) and 0xFF, 1)
                putValue(buf, type, p and 0xFF, 2)
            }
        } else {
            for (c in 0 until 3) {
                val shift = 16 - 8 * c
                for (i in 0 until count) {
                    putValue(buf, type, (px[i] shr shift) and 0xFF, c)
                }
            }
        }
        buf.rewind()
    }

    private fun putValue(buf: ByteBuffer, type: DataType, v: Int, channel: Int) {
        if (type == DataType.FLOAT32) {
            buf.putFloat((v - mean[channel]) / std[channel])
        } else if (type == DataType.UINT8) {
            // Quantised uint8 models take raw pixel values; the quantisation encodes normalisation.
            buf.put(v.toByte())
        } else {
            // INT8: normalise, then quantise with the input tensor's parameters.
            val real = (v - mean[channel]) / std[channel]
            val q = ((real / inputScale).roundToInt() + inputZeroPoint).coerceIn(-128, 127)
            buf.put(q.toByte())
        }
    }

    private fun l2Normalize(v: FloatArray): FloatArray? {
        var sum = 0.0
        for (x in v) sum += x.toDouble() * x.toDouble()
        val norm = sqrt(sum)
        if (!(norm > 1e-12) || norm.isInfinite()) return null
        val inv = (1.0 / norm).toFloat()
        for (i in v.indices) v[i] = v[i] * inv
        return v
    }

    // ------------------------------------------------------------------------------------------
    // Minimal FlatBuffers reader for TFLite metadata ("TFLITE_METADATA" -> NormalizationOptions)
    // ------------------------------------------------------------------------------------------

    /**
     * Returns (mean[3], std[3]) from the first input tensor's NormalizationOptions in the model
     * metadata, or null when there is none. Any malformed data throws and is handled by the caller.
     */
    private fun readInputNormalization(model: ByteBuffer): Pair<FloatArray, FloatArray>? {
        val fb = FlatReader(model.duplicate().order(ByteOrder.LITTLE_ENDIAN))
        val root = fb.root(0)

        // Model.metadata (field 6): [Metadata { name: string (0), buffer: uint (1) }]
        val metaVec = fb.vectorField(root, 6) ?: return null
        var bufferIndex = -1
        for (i in 0 until fb.vectorLength(metaVec)) {
            val entry = fb.tableAt(metaVec, i)
            val namePos = fb.field(entry, 0)
            if (namePos == 0) continue
            if (fb.string(fb.indirect(namePos)) == "TFLITE_METADATA") {
                val bufPos = fb.field(entry, 1)
                if (bufPos != 0) bufferIndex = fb.i32(bufPos)
                break
            }
        }
        if (bufferIndex < 0) return null

        // Model.buffers (field 4): [Buffer { data: [ubyte] (0), offset: ulong (1), size: ulong (2) }]
        val buffers = fb.vectorField(root, 4) ?: return null
        if (bufferIndex >= fb.vectorLength(buffers)) return null
        val buffer = fb.tableAt(buffers, bufferIndex)
        var metaStart = -1
        val dataVec = fb.vectorField(buffer, 0)
        if (dataVec != null && fb.vectorLength(dataVec) > 0) {
            metaStart = dataVec + 4
        } else {
            val offPos = fb.field(buffer, 1)
            val sizePos = fb.field(buffer, 2)
            if (offPos != 0 && sizePos != 0) {
                val off = fb.i64(offPos)
                if (off > 0L && off < Int.MAX_VALUE.toLong()) metaStart = off.toInt()
            }
        }
        if (metaStart < 0) return null

        // ModelMetadata.subgraph_metadata (3) -> [0].input_tensor_metadata (2) -> [0].process_units (4)
        val modelMeta = fb.root(metaStart)
        val subgraphs = fb.vectorField(modelMeta, 3) ?: return null
        if (fb.vectorLength(subgraphs) < 1) return null
        val subgraph = fb.tableAt(subgraphs, 0)
        val inputs = fb.vectorField(subgraph, 2) ?: return null
        if (fb.vectorLength(inputs) < 1) return null
        val tensorMeta = fb.tableAt(inputs, 0)
        val units = fb.vectorField(tensorMeta, 4) ?: return null

        for (i in 0 until fb.vectorLength(units)) {
            val unit = fb.tableAt(units, i)
            // ProcessUnit.options union: type at slot 0 (ubyte), value at slot 1.
            val typePos = fb.field(unit, 0)
            if (typePos == 0 || fb.u8(typePos) != PROCESS_UNIT_NORMALIZATION) continue
            val optPos = fb.field(unit, 1)
            if (optPos == 0) continue
            val opts = fb.indirect(optPos)
            val meanVec = fb.vectorField(opts, 0) ?: return null
            val stdVec = fb.vectorField(opts, 1) ?: return null
            val m = expandTo3(fb.floats(meanVec)) ?: return null
            val s = expandTo3(fb.floats(stdVec)) ?: return null
            for (x in s) if (!(x > 0f) || x.isInfinite()) return null
            for (x in m) if (x.isNaN() || x.isInfinite()) return null
            return Pair(m, s)
        }
        return null
    }

    private fun expandTo3(values: FloatArray): FloatArray? = when (values.size) {
        1 -> floatArrayOf(values[0], values[0], values[0])
        3 -> values
        else -> null
    }

    /** Bounds are enforced by ByteBuffer's absolute getters (IndexOutOfBoundsException). */
    private class FlatReader(private val bb: ByteBuffer) {
        fun i32(pos: Int): Int = bb.getInt(pos)
        fun i64(pos: Int): Long = bb.getLong(pos)
        fun u16(pos: Int): Int = bb.getShort(pos).toInt() and 0xFFFF
        fun u8(pos: Int): Int = bb.get(pos).toInt() and 0xFF

        /** Root table of a FlatBuffer that starts at [base]. */
        fun root(base: Int): Int = base + i32(base)

        /** Follows a uoffset stored at [pos]. */
        fun indirect(pos: Int): Int = pos + i32(pos)

        /** Absolute position of field [index] of [table], or 0 when the field is absent. */
        fun field(table: Int, index: Int): Int {
            val vtable = table - i32(table)
            val vtableSize = u16(vtable)
            val slot = 4 + index * 2
            if (slot + 2 > vtableSize) return 0
            val off = u16(vtable + slot)
            return if (off == 0) 0 else table + off
        }

        /** Position of the vector referenced by field [index] (points at its length), or null. */
        fun vectorField(table: Int, index: Int): Int? {
            val pos = field(table, index)
            return if (pos == 0) null else indirect(pos)
        }

        fun vectorLength(vec: Int): Int {
            val n = i32(vec)
            if (n < 0 || n > MAX_VECTOR) throw IllegalStateException("bad vector length $n")
            return n
        }

        fun tableAt(vec: Int, i: Int): Int = indirect(vec + 4 + 4 * i)

        fun string(strPos: Int): String {
            val n = vectorLength(strPos)
            val bytes = ByteArray(n)
            for (k in 0 until n) bytes[k] = bb.get(strPos + 4 + k)
            return String(bytes, Charsets.UTF_8)
        }

        fun floats(vec: Int): FloatArray {
            val n = vectorLength(vec)
            val out = FloatArray(n)
            for (k in 0 until n) out[k] = bb.getFloat(vec + 4 + 4 * k)
            return out
        }

        private companion object {
            const val MAX_VECTOR = 1 shl 24
        }
    }

    companion object {
        private const val TAG = "TfliteImageEmbedder"
        const val DEFAULT_ASSET_NAME = "mobilenet_v3_small.tflite"
        const val DEFAULT_INPUT_SIZE = 224
        private const val PROCESS_UNIT_NORMALIZATION = 1
    }
}

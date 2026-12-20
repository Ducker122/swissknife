package com.swissknife.engine.vision

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * U²-Net on LiteRT (CPU / XNNPACK, no Play Services). Uses the int8 U²-Net; falls back to the
 * small U²-Netp only if U²-Net fails to load or runs out of memory.
 *
 * Model contract (tools/convert_model.py): input float32 [1,320,320,3] RGB 0..1 (normalisation
 * is baked in), output float32 [1,320,320,1] sigmoid saliency.
 */
class U2NetEngine(private val store: ModelStore) : CutoutEngine {
    override val id = "u2net"
    override val label = "U²-Net"
    override val requiredModels = CutoutModels.U2NET_SET
    override val note = "On-device, Apache-2.0 model"

    private val lock = Mutex()
    private var interpreter: Interpreter? = null
    private var loaded: ModelFile? = null

    override suspend fun segment(image: Bitmap): Segmentation = withContext(Dispatchers.Default) {
        lock.withLock {
            val input = toInput(image)
            try {
                run(CutoutModels.U2NET_INT8, input)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                if (t !is OutOfMemoryError && t !is Exception) throw t
                Log.w(TAG, "U²-Net failed (${t.javaClass.simpleName}: ${t.message}); falling back to U²-Netp", t)
                close()
                input.rewind()
                run(CutoutModels.U2NETP_FP32, input).let { it.copy(engineDetail = it.engineDetail + " (fallback)") }
            }
        }
    }

    private fun run(model: ModelFile, input: ByteBuffer): Segmentation {
        val loadStart = SystemClock.elapsedRealtime()
        val it = interpreterFor(model)
        val loadMs = SystemClock.elapsedRealtime() - loadStart
        val output = ByteBuffer.allocateDirect(SIZE * SIZE * 4).order(ByteOrder.nativeOrder())
        val start = SystemClock.elapsedRealtime()
        it.run(input, output)
        val ms = SystemClock.elapsedRealtime() - start
        output.rewind()
        val raw = FloatArray(SIZE * SIZE).also { output.asFloatBuffer().get(it) }
        val detail = if (model == CutoutModels.U2NET_INT8) "U²-Net int8" else "U²-Netp"
        Log.i(TAG, "$detail: inference ${ms} ms (model load ${loadMs} ms)")
        return Segmentation(Mask(SIZE, SIZE, MaskOps.normalizeMinMax(raw)), detail, ms)
    }

    private fun interpreterFor(model: ModelFile): Interpreter {
        if (loaded == model) interpreter?.let { return it }
        close()
        val file = store.file(model)
        check(store.isInstalled(model)) { "${model.name} isn't downloaded" }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        return Interpreter(file, Interpreter.Options().setNumThreads(threads)).also {
            interpreter = it
            loaded = model
        }
    }

    fun close() {
        interpreter?.close()
        interpreter = null
        loaded = null
    }

    private fun toInput(image: Bitmap): ByteBuffer {
        val scaled = Bitmap.createScaledBitmap(image, SIZE, SIZE, true)
        val px = IntArray(SIZE * SIZE).also { scaled.getPixels(it, 0, SIZE, 0, 0, SIZE, SIZE) }
        if (scaled !== image) scaled.recycle()
        val buf = ByteBuffer.allocateDirect(SIZE * SIZE * 3 * 4).order(ByteOrder.nativeOrder())
        for (p in px) {
            buf.putFloat(((p shr 16) and 0xFF) / 255f)
            buf.putFloat(((p shr 8) and 0xFF) / 255f)
            buf.putFloat((p and 0xFF) / 255f)
        }
        buf.rewind()
        return buf
    }

    companion object {
        const val SIZE = 320
        private const val TAG = "SwissKnife/Vision"
    }
}

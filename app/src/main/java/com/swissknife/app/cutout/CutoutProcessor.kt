package com.swissknife.app.cutout

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import com.swissknife.app.jobs.MediaStoreSaver
import com.swissknife.core.pipeline.CutoutBackground
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.RecipeNotApplicableException
import com.swissknife.core.pipeline.RecipeOutput
import com.swissknife.core.pipeline.Step
import com.swissknife.engine.vision.Background
import com.swissknife.engine.vision.Compositor
import com.swissknife.engine.vision.MaskOps
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** The U²-Net model has to be downloaded before this cutout can run. */
class ModelMissingException : Exception("The background-removal model isn't downloaded yet.")

/**
 * Photo decoding, compositing and saving shared by the cutout editor and recipe runs, so a recipe
 * produces exactly what the editor would (minus touch-up strokes, which belong to one photo).
 */
@Singleton
class CutoutProcessor @Inject constructor(
    @ApplicationContext private val app: Context,
    private val engines: CutoutEngines,
    private val models: CutoutModelManager,
    private val settings: CutoutSettings,
    private val saver: MediaStoreSaver,
) {
    data class Saved(val uri: Uri, val mime: String, val note: String)

    /** Decodes [uri] as sRGB ARGB_8888, scaled down to at most [MAX_SIDE] on the long side. */
    fun decode(uri: Uri): Bitmap {
        val start = SystemClock.elapsedRealtime()
        var originalSize = ""
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            originalSize = "${info.size.width}x${info.size.height}"
            val (w, h) = Compositor.fit(info.size.width, info.size.height, MAX_SIDE)
            if (w != info.size.width || h != info.size.height) decoder.setTargetSize(w, h)
        }
        val src = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else decoded.copy(Bitmap.Config.ARGB_8888, false)
        Log.i(TAG, "decoded $originalSize -> ${src.width}x${src.height} in ${SystemClock.elapsedRealtime() - start} ms")
        return src
    }

    fun displayName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
        }
    }.getOrNull() ?: "image"

    fun scaledPixels(src: Bitmap, w: Int, h: Int): IntArray {
        val b = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
        return IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h); if (b !== src) b.recycle() }
    }

    /** A small blurred copy of the photo, stretched behind the subject for the "Blur" background. */
    fun blurredBackground(src: Bitmap): Background.Blurred {
        val (bw, bh) = Compositor.fit(src.width, src.height, BLUR_SIDE)
        return Background.Blurred(Compositor.blur(scaledPixels(src, bw, bh), bw, bh, radius = 6), bw, bh)
    }

    /** Encodes composited [pixels] (PNG if [transparent], else JPEG 95) and saves to Pictures/SwissKnife. */
    suspend fun save(pixels: IntArray, w: Int, h: Int, transparent: Boolean, fileName: String, startedAt: Long): Saved {
        val out = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        val dir = File(app.cacheDir, "cutout").apply { mkdirs() }
        val ext = if (transparent) "png" else "jpg"
        val mime = if (transparent) "image/png" else "image/jpeg"
        val file = File(dir, "cutout_${System.nanoTime()}.$ext")
        try {
            file.outputStream().use {
                out.compress(if (transparent) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (transparent) 100 else 95, it)
            }
            out.recycle()
            val uri = saver.save(file, "$fileName.$ext", mime)
            val note = "${ext.uppercase(Locale.ROOT)} · ${w}×$h · ${mb(file.length())} · saved in ${secs(SystemClock.elapsedRealtime() - startedAt)}"
            Log.i(TAG, "saved: $note")
            return Saved(uri, mime, note)
        } finally {
            file.delete()
        }
    }

    /** True if [engineId] (or the default) can run now, i.e. its model files are on the phone. */
    fun ready(engineId: String?): Boolean {
        val engine = engines.resolve(engineId)
        if (engine.requiredModels.isEmpty()) return true
        models.refresh()
        return models.state.value is ModelState.Installed
    }

    /** One-tap recipe run: the whole cutout at full resolution with [step]'s settings. */
    suspend fun run(input: MediaRef, step: Step.RemoveBg, fileName: String, onProgress: (Float) -> Unit): RecipeOutput {
        val engine = engines.resolve(step.engineId)
        if (!ready(engine.id)) throw ModelMissingException()
        val start = SystemClock.elapsedRealtime()
        val src = try {
            decode(Uri.parse(input.uri))
        } catch (e: Exception) {
            throw RecipeNotApplicableException("Can't open this photo: ${e.message ?: e.javaClass.simpleName}")
        }
        onProgress(0.15f)
        val seg = engine.segment(src)
        onProgress(0.6f)
        val w = src.width; val h = src.height
        val pixels = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        val hd = step.hd && settings.hdAvailable
        val alpha = if (hd) {
            val (gw, gh) = Compositor.fit(w, h, MaskOps.REFINE_GUIDE_SIDE)
            MaskOps.applyGuided(MaskOps.refineCoefficients(scaledPixels(src, gw, gh), gw, gh, seg.mask), pixels, w, h)
        } else {
            MaskOps.alphaFromMask(seg.mask, w, h)
        }
        onProgress(0.8f)
        val background = when (step.background) {
            CutoutBackground.TRANSPARENT -> Background.Transparent
            CutoutBackground.COLOUR -> Background.Solid(step.colour)
            CutoutBackground.BLUR -> blurredBackground(src)
        }
        Compositor.composite(pixels, alpha, w, h, background, pixels)
        val saved = save(pixels, w, h, step.background == CutoutBackground.TRANSPARENT, fileName, start)
        onProgress(1f)
        val fellBack = step.engineId != null && step.engineId != engine.id
        val detail = buildString {
            append(seg.engineDetail)
            if (fellBack) append(" (recipe's engine isn't in this build)")
            append(" · cutout ${secs(seg.inferenceMs)}")
            if (hd) append(" · HD edges")
        }
        return RecipeOutput(saved.uri.toString(), saved.mime, "${saved.note}\n$detail")
    }

    companion object {
        const val TAG = "SwissKnife/Vision"

        /** Photos are decoded at most this big (≈ 12 MP for 4:3); bigger ones are scaled down. */
        const val MAX_SIDE = 4096
        const val BLUR_SIDE = 256

        fun secs(ms: Long) = String.format(Locale.ROOT, "%.2f s", ms / 1000.0)
        fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
    }
}

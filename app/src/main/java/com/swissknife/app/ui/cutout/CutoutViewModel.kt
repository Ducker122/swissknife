package com.swissknife.app.ui.cutout

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.swissknife.app.cutout.CutoutModelManager
import com.swissknife.app.cutout.CutoutSettings
import com.swissknife.app.cutout.ModelState
import com.swissknife.app.jobs.MediaStoreSaver
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.engine.vision.Background
import com.swissknife.engine.vision.Brush
import com.swissknife.engine.vision.BrushMode
import com.swissknife.engine.vision.Compositor
import com.swissknife.engine.vision.CutoutEditor
import com.swissknife.engine.vision.CutoutEngine
import com.swissknife.engine.vision.MaskOps
import com.swissknife.engine.vision.Segmentation
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import javax.inject.Inject

enum class CutoutPhase { LOADING, NEEDS_MODEL, SEGMENTING, EDITING, SAVING, SAVED, ERROR }

enum class BgChoice { TRANSPARENT, COLOUR, BLUR }

data class EngineOption(val id: String, val label: String, val note: String)

data class CutoutUi(
    val phase: CutoutPhase = CutoutPhase.LOADING,
    val engines: List<EngineOption> = emptyList(),
    val engineId: String = "",
    val model: ModelState? = null,
    /** The original photo (preview size), shown while the subject is being found. */
    val original: Bitmap? = null,
    /** The composited cutout (preview size). Its pixels change in place; [frame] signals a redraw. */
    val preview: Bitmap? = null,
    val frame: Int = 0,
    val bg: BgChoice = BgChoice.TRANSPARENT,
    val colour: Int = SWATCHES.first(),
    val brushOn: Boolean = false,
    val brushMode: BrushMode = BrushMode.ERASE,
    val brushSize: Float = 0.04f,
    val strokes: Int = 0,
    val hd: Boolean = false,
    val hdAvailable: Boolean = true,
    val stats: String? = null,
    val saved: Uri? = null,
    val savedMime: String? = null,
    val savedNote: String? = null,
    val error: String? = null,
) {
    val savesTransparent get() = bg == BgChoice.TRANSPARENT
}

val SWATCHES = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFE8E8E8.toInt(), 0xFF1E88E5.toInt(),
    0xFF43A047.toInt(), 0xFFFDD835.toInt(), 0xFFE91E63.toInt(),
)

/**
 * Image background removal: find the subject (U²-Net, or ML Kit in the store build), optional
 * HD edge refinement, touch-up brush, then composite over transparent / colour / blur and save.
 * All pixel work runs on one worker thread, so the arrays below are never touched concurrently.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class CutoutViewModel @Inject constructor(
    @ApplicationContext private val app: Context,
    engines: Set<@JvmSuppressWildcards CutoutEngine>,
    private val models: CutoutModelManager,
    private val settings: CutoutSettings,
    private val saver: MediaStoreSaver,
) : ViewModel() {

    private val engines = engines.sortedBy { if (it.id == CutoutSettings.DEFAULT_ENGINE) "" else it.id }
    private val worker = Dispatchers.Default.limitedParallelism(1)

    private val _ui = MutableStateFlow(
        CutoutUi(
            engines = this.engines.map { EngineOption(it.id, it.label, it.note) },
            engineId = settings.engineId.takeIf { id -> this.engines.any { it.id == id } } ?: this.engines.first().id,
            hd = settings.hd.value,
            hdAvailable = settings.hdAvailable,
        ),
    )
    val ui: StateFlow<CutoutUi> = _ui.asStateFlow()

    // ---- worker-thread state ----
    private var loadedUri: String? = null
    private var loadedSession: Int? = null
    private var displayName = "image"
    private var source: Bitmap? = null
    private var pw = 0; private var ph = 0
    private lateinit var previewPixels: IntArray
    private lateinit var previewOut: IntArray
    private var gw = 0; private var gh = 0
    private lateinit var guidePixels: IntArray
    private lateinit var blurSmall: Background.Blurred
    private var editor: CutoutEditor? = null
    private var segmentation: Segmentation? = null
    private var coefficients: MaskOps.GuidedCoefficients? = null
    private var loadJob: Job? = null

    private val renderTick = MutableStateFlow(0L)

    init {
        viewModelScope.launch(worker) { renderTick.collect { if (editor != null && segmentation != null) render() } }
        viewModelScope.launch {
            models.state.collect { state ->
                _ui.update { it.copy(model = state) }
                if (state is ModelState.Installed && _ui.value.phase == CutoutPhase.NEEDS_MODEL) segmentAsync()
            }
        }
    }

    /**
     * [session] changes every time a photo is opened, so opening the same photo again starts a fresh
     * cutout instead of showing the last one. Rotation keeps the same session and the same edit.
     */
    fun load(ref: MediaRef, session: Int) {
        if (ref.uri == loadedUri && session == loadedSession) return
        loadedUri = ref.uri
        loadedSession = session
        loadJob?.cancel()
        _ui.update {
            it.copy(
                phase = CutoutPhase.LOADING, original = null, preview = null, saved = null, savedNote = null,
                error = null, stats = null, strokes = 0, brushOn = false, bg = BgChoice.TRANSPARENT,
            )
        }
        loadJob = launchWork {
            decode(Uri.parse(ref.uri))
            segment()
        }
    }

    private fun decode(uri: Uri) {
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
        source = src
        displayName = queryName(uri)

        val (pW, pH) = Compositor.fit(src.width, src.height, PREVIEW_SIDE)
        pw = pW; ph = pH
        val previewSrc = Bitmap.createScaledBitmap(src, pw, ph, true)
        previewPixels = IntArray(pw * ph).also { previewSrc.getPixels(it, 0, pw, 0, 0, pw, ph) }
        previewOut = IntArray(pw * ph)

        val (gW, gH) = Compositor.fit(src.width, src.height, MaskOps.REFINE_GUIDE_SIDE)
        gw = gW; gh = gH
        guidePixels = scaledPixels(src, gw, gh)

        val (bw, bh) = Compositor.fit(src.width, src.height, BLUR_SIDE)
        blurSmall = Background.Blurred(Compositor.blur(scaledPixels(src, bw, bh), bw, bh, radius = 6), bw, bh)

        editor = CutoutEditor(pw, ph)
        segmentation = null
        val preview = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        Log.i(TAG, "decoded $originalSize -> ${src.width}x${src.height} in ${SystemClock.elapsedRealtime() - start} ms")
        _ui.update { it.copy(original = previewSrc, preview = preview) }
    }

    private fun currentEngine() = engines.first { it.id == _ui.value.engineId }

    private fun segmentAsync() = launchWork { segment() }

    private suspend fun segment() {
        val src = source ?: return
        val engine = currentEngine()
        if (engine.requiredModels.isNotEmpty() && models.state.value !is ModelState.Installed) {
            models.refresh()
            if (models.state.value !is ModelState.Installed) {
                _ui.update { it.copy(phase = CutoutPhase.NEEDS_MODEL) }
                return
            }
        }
        _ui.update { it.copy(phase = CutoutPhase.SEGMENTING, error = null) }
        val seg = engine.segment(src)
        segmentation = seg
        rebuildBase()
        _ui.update { it.copy(phase = CutoutPhase.EDITING) }
    }

    /** Recomputes the preview alpha from the mask (plain or HD) and redraws. */
    private fun rebuildBase() {
        val seg = segmentation ?: return
        val ed = editor ?: return
        val src = source ?: return
        val hd = settings.hdActive()
        val start = SystemClock.elapsedRealtime()
        coefficients = if (hd) MaskOps.refineCoefficients(guidePixels, gw, gh, seg.mask) else null
        val refineMs = SystemClock.elapsedRealtime() - start
        val base = coefficients?.let { MaskOps.applyGuided(it, previewPixels, pw, ph) }
            ?: MaskOps.alphaFromMask(seg.mask, pw, ph)
        ed.setBase(base)
        val stats = buildString {
            append("${seg.engineDetail} · cutout ${secs(seg.inferenceMs)}")
            if (hd) append(" · HD edges ${secs(refineMs)}")
            append(" · ${src.width}×${src.height}")
        }
        Log.i(TAG, "segment: $stats")
        _ui.update { it.copy(stats = stats, hd = settings.hd.value) }
        render()
    }

    private fun render() {
        val ed = editor ?: return
        val preview = _ui.value.preview ?: return
        val alpha = ed.render()
        Compositor.composite(previewPixels, alpha, pw, ph, background(), previewOut)
        preview.setPixels(previewOut, 0, pw, 0, 0, pw, ph)
        _ui.update { it.copy(frame = it.frame + 1, strokes = ed.strokeCount) }
    }

    private fun background(): Background = when (_ui.value.bg) {
        BgChoice.TRANSPARENT -> Background.Transparent
        BgChoice.COLOUR -> Background.Solid(_ui.value.colour)
        BgChoice.BLUR -> blurSmall
    }

    private fun requestRender() { renderTick.value++ }

    // ---- user actions (main thread) ----

    fun setEngine(id: String) {
        if (id == _ui.value.engineId) return
        settings.engineId = id
        _ui.update { it.copy(engineId = id) }
        if (source != null) segmentAsync()
    }

    fun setHd(on: Boolean) {
        settings.setHd(on)
        _ui.update { it.copy(hd = on) }
        launchWork { rebuildBase() }
    }

    fun setBackground(bg: BgChoice) { _ui.update { it.copy(bg = bg) }; requestRender() }

    fun setColour(argb: Int) { _ui.update { it.copy(colour = argb, bg = BgChoice.COLOUR) }; requestRender() }

    fun setBrush(on: Boolean, mode: BrushMode = _ui.value.brushMode) = _ui.update { it.copy(brushOn = on, brushMode = mode) }

    fun setBrushSize(size: Float) = _ui.update { it.copy(brushSize = size) }

    fun strokeStart(x: Float, y: Float) {
        val s = _ui.value
        editor?.begin(s.brushMode, s.brushSize, x, y)
        requestRender()
    }

    fun strokeMove(x: Float, y: Float) { editor?.extend(x, y); requestRender() }

    fun strokeEnd() { editor?.end(); requestRender() }

    fun undo() { if (editor?.undo() == true) requestRender() }

    fun downloadModel() = models.download()

    fun cancelDownload() = models.cancel()

    fun retry() {
        val uri = loadedUri ?: return
        if (source == null) { val session = loadedSession ?: 0; loadedUri = null; load(MediaRef(uri, null), session) } else segmentAsync()
    }

    fun editAgain() = _ui.update { it.copy(phase = CutoutPhase.EDITING, saved = null, savedNote = null) }

    fun save() {
        _ui.update { it.copy(phase = CutoutPhase.SAVING) }
        launchWork {
            val src = checkNotNull(source)
            val seg = checkNotNull(segmentation)
            val ed = checkNotNull(editor)
            val start = SystemClock.elapsedRealtime()
            val w = src.width; val h = src.height
            val pixels = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
            val alpha = coefficients?.let { MaskOps.applyGuided(it, pixels, w, h) } ?: MaskOps.alphaFromMask(seg.mask, w, h)
            Brush.applyAll(alpha, w, h, ed.strokes())
            Compositor.composite(pixels, alpha, w, h, background(), pixels)
            val png = _ui.value.savesTransparent
            val out = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
            val dir = File(app.cacheDir, "cutout").apply { mkdirs() }
            val ext = if (png) "png" else "jpg"
            val mime = if (png) "image/png" else "image/jpeg"
            val file = File(dir, "cutout.$ext")
            file.outputStream().use { out.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (png) 100 else 95, it) }
            out.recycle()
            val uri = saver.save(file, "${displayName}_cutout.$ext", mime)
            val bytes = file.length()
            file.delete()
            val ms = SystemClock.elapsedRealtime() - start
            val note = "${ext.uppercase(Locale.ROOT)} · ${w}×$h · ${mb(bytes)} · saved in ${secs(ms)}"
            Log.i(TAG, "saved: $note")
            _ui.update { it.copy(phase = CutoutPhase.SAVED, saved = uri, savedMime = mime, savedNote = note) }
        }
    }

    private fun launchWork(block: suspend () -> Unit): Job = viewModelScope.launch(worker) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "cutout failed", t)
            val msg = if (t is OutOfMemoryError) "This photo is too large for the available memory." else (t.message ?: t.javaClass.simpleName)
            _ui.update { it.copy(phase = CutoutPhase.ERROR, error = msg) }
        }
    }

    private fun queryName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
        }
    }.getOrNull() ?: "image"

    private fun scaledPixels(src: Bitmap, w: Int, h: Int): IntArray {
        val b = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
        return IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h); if (b !== src) b.recycle() }
    }

    override fun onCleared() {
        models.refresh()
    }

    companion object {
        private const val TAG = "SwissKnife/Vision"

        /** Photos are decoded at most this big (≈ 12 MP for 4:3); bigger ones are scaled down. */
        const val MAX_SIDE = 4096
        const val PREVIEW_SIDE = 1280
        const val BLUR_SIDE = 256

        fun secs(ms: Long) = String.format(Locale.ROOT, "%.2f s", ms / 1000.0)
        fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
    }
}

package com.swissknife.app.ui.cutout

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.swissknife.app.cutout.CutoutEngines
import com.swissknife.app.cutout.CutoutModelManager
import com.swissknife.app.cutout.CutoutProcessor
import com.swissknife.app.cutout.CutoutSettings
import com.swissknife.app.cutout.ModelState
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.tool.ToolViewModel
import com.swissknife.core.pipeline.CutoutBackground
import com.swissknife.core.pipeline.Step
import com.swissknife.engine.vision.Background
import com.swissknife.engine.vision.Brush
import com.swissknife.engine.vision.BrushMode
import com.swissknife.engine.vision.Compositor
import com.swissknife.engine.vision.CutoutEditor
import com.swissknife.engine.vision.MaskOps
import com.swissknife.engine.vision.Region
import com.swissknife.engine.vision.RegionLayer
import com.swissknife.engine.vision.Segmentation
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    /** The photo's longer side in saved pixels (for the brush size label). */
    val sourceSide: Int = 0,
    /** A sharp render of the zoomed-in area; drawn only while the view still matches [DetailImage.view]. */
    val detail: DetailImage? = null,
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

/**
 * Full-resolution render of [area] of the photo (normalised), made for the visible part [view]
 * once a zoom settles. Its pixels change in place as strokes land; [frame] signals a redraw.
 */
class DetailImage(val bitmap: Bitmap, val area: ImageRect, val view: ImageRect, val frame: Int)

/** Which part of the photo to render sharply ([view]), at about [width]×[height] screen pixels. */
data class DetailRequest(val view: ImageRect, val width: Int, val height: Int)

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
    private val engines: CutoutEngines,
    private val models: CutoutModelManager,
    private val settings: CutoutSettings,
    private val processor: CutoutProcessor,
) : ToolViewModel() {

    private val worker = Dispatchers.Default.limitedParallelism(1)

    private val _ui = MutableStateFlow(
        CutoutUi(
            engines = engines.all.map { EngineOption(it.id, it.label, it.note) },
            engineId = engines.current().id,
            hd = settings.hd.value,
            hdAvailable = settings.hdAvailable,
        ),
    )
    val ui: StateFlow<CutoutUi> = _ui.asStateFlow()

    // ---- worker-thread state ----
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

    // Zoomed-in detail (worker thread).
    private var tileLayer: RegionLayer? = null
    private var tilePixels = IntArray(0)
    private var tileOut = IntArray(0)
    private var tileBitmap: Bitmap? = null
    private var tileArea: ImageRect? = null
    private var tileView: ImageRect? = null

    private val renderTick = MutableStateFlow(0L)
    private val detailRequest = MutableStateFlow<DetailRequest?>(null)

    private val _view = MutableStateFlow(Viewport())

    /** Zoom and pan of the canvas. Kept here so it survives rotation; reset for each new photo. */
    val view: StateFlow<Viewport> = _view.asStateFlow()

    init {
        viewModelScope.launch(worker) { renderTick.collect { if (editor != null && segmentation != null) render() } }
        viewModelScope.launch(worker) {
            detailRequest.collect { req ->
                try {
                    buildDetail(req)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) { // a missing sharp view is not worth an error screen; the preview still shows
                    Log.w(TAG, "detail render failed", t)
                    dropDetail()
                }
            }
        }
        viewModelScope.launch {
            models.state.collect { state ->
                _ui.update { it.copy(model = state) }
                if (state is ModelState.Installed && _ui.value.phase == CutoutPhase.NEEDS_MODEL) segmentAsync()
            }
        }
    }

    /** A new share (or the same photo shared again): start a fresh cutout. Rotation doesn't get here. */
    override fun onOpen(args: ToolArgs) {
        loadJob?.cancel()
        source = null
        _view.value = Viewport()
        detailRequest.value = null
        _ui.update {
            it.copy(
                phase = CutoutPhase.LOADING, original = null, preview = null, saved = null, savedNote = null,
                error = null, stats = null, strokes = 0, brushOn = false, bg = BgChoice.TRANSPARENT, detail = null,
            )
        }
        loadJob = launchWork {
            decode(Uri.parse(args.input.uri))
            segment()
        }
    }

    private fun decode(uri: Uri) {
        val src = processor.decode(uri)
        source = src
        displayName = processor.displayName(uri)

        val (pW, pH) = Compositor.fit(src.width, src.height, PREVIEW_SIDE)
        pw = pW; ph = pH
        val previewSrc = Bitmap.createScaledBitmap(src, pw, ph, true)
        previewPixels = IntArray(pw * ph).also { previewSrc.getPixels(it, 0, pw, 0, 0, pw, ph) }
        previewOut = IntArray(pw * ph)

        val (gW, gH) = Compositor.fit(src.width, src.height, MaskOps.REFINE_GUIDE_SIDE)
        gw = gW; gh = gH
        guidePixels = processor.scaledPixels(src, gw, gh)
        blurSmall = processor.blurredBackground(src)

        editor = CutoutEditor(pw, ph)
        segmentation = null
        dropDetail()
        val preview = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        _ui.update { it.copy(original = previewSrc, preview = preview, sourceSide = maxOf(src.width, src.height)) }
    }

    private fun currentEngine() = engines.resolve(_ui.value.engineId)

    private fun segmentAsync() = launchWork { segment() }

    private suspend fun segment() {
        val src = source ?: return
        val engine = currentEngine()
        if (!processor.ready(engine.id)) {
            _ui.update { it.copy(phase = CutoutPhase.NEEDS_MODEL) }
            return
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
        buildDetail(detailRequest.value) // its base alpha changed too
    }

    private fun render() {
        val ed = editor ?: return
        val preview = _ui.value.preview ?: return
        val alpha = ed.render()
        Compositor.composite(previewPixels, alpha, pw, ph, background(), previewOut)
        preview.setPixels(previewOut, 0, pw, 0, 0, pw, ph)
        _ui.update { it.copy(frame = it.frame + 1, strokes = ed.strokeCount) }
        renderDetail()
    }

    /**
     * Renders [req]'s part of the full-resolution photo at screen size, so zooming in shows real detail
     * instead of the stretched 1280 px preview. Only called once a pinch settles; while the fingers move
     * the canvas just scales the preview.
     */
    private fun buildDetail(req: DetailRequest?) {
        val src = source
        val seg = segmentation
        if (req == null || src == null || seg == null || editor == null) { dropDetail(); return }
        val w = src.width; val h = src.height
        val l = (req.view.left * w).toInt().coerceIn(0, w - 1)
        val t = (req.view.top * h).toInt().coerceIn(0, h - 1)
        val r = kotlin.math.ceil(req.view.right * w).toInt().coerceIn(l + 1, w)
        val b = kotlin.math.ceil(req.view.bottom * h).toInt().coerceIn(t + 1, h)
        // Never more pixels than the photo has there, nor than the screen shows.
        val scale = minOf(1f, req.width.toFloat() / (r - l), req.height.toFloat() / (b - t))
        val ow = maxOf(1, ((r - l) * scale).toInt())
        val oh = maxOf(1, ((b - t) * scale).toInt())
        val bitmap = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawBitmap(src, Rect(l, t, r, b), RectF(0f, 0f, ow.toFloat(), oh.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        val pixels = IntArray(ow * oh).also { bitmap.getPixels(it, 0, ow, 0, 0, ow, oh) }
        val region = Region(w, h, l.toFloat(), t.toFloat(), ow / (r - l).toFloat(), oh / (b - t).toFloat())
        val base = coefficients?.let { MaskOps.applyGuided(it, pixels, ow, oh, region) } ?: MaskOps.alphaFromMask(seg.mask, ow, oh, region)
        tileLayer = RegionLayer(ow, oh, region, base)
        tilePixels = pixels
        tileOut = IntArray(ow * oh)
        tileBitmap = bitmap
        tileArea = ImageRect(l / w.toFloat(), t / h.toFloat(), r / w.toFloat(), b / h.toFloat())
        tileView = req.view
        renderDetail()
    }

    private fun renderDetail() {
        val layer = tileLayer ?: return
        val bitmap = tileBitmap ?: return
        val ed = editor ?: return
        val (finished, live) = ed.snapshot()
        val alpha = layer.render(finished, live)
        Compositor.composite(tilePixels, alpha, layer.width, layer.height, background(), layer.region, tileOut)
        bitmap.setPixels(tileOut, 0, layer.width, 0, 0, layer.width, layer.height)
        val area = tileArea ?: return
        val view = tileView ?: return
        _ui.update { it.copy(detail = DetailImage(bitmap, area, view, (it.detail?.frame ?: 0) + 1)) }
    }

    private fun dropDetail() {
        tileLayer = null
        tileBitmap = null
        tilePixels = IntArray(0)
        tileOut = IntArray(0)
        _ui.update { it.copy(detail = null) }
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

    // ---- zoom ----

    fun setView(v: Viewport) { _view.value = v }

    fun resetView() { _view.value = Viewport() }

    /** The canvas settled on a zoomed view: render that part sharply (null = not zoomed, drop it). */
    fun requestDetail(req: DetailRequest?) { detailRequest.value = req }

    // ---- touch-up ----

    /** [x], [y] normalised; the brush keeps its on-screen size, so it is finer in the image when zoomed in. */
    fun strokeStart(x: Float, y: Float) {
        val s = _ui.value
        editor?.begin(s.brushMode, _view.value.brushRadius(s.brushSize), x, y)
        requestRender()
    }

    /** A second finger came down: that was the start of a pinch, not a stroke. */
    fun strokeCancel() { if (editor?.cancel() == true) requestRender() }

    fun strokeMove(x: Float, y: Float) { editor?.extend(x, y); requestRender() }

    fun strokeEnd() { editor?.end(); requestRender() }

    fun undo() { if (editor?.undo() == true) requestRender() }

    fun downloadModel() = models.download()

    fun cancelDownload() = models.cancel()

    fun retry() { if (source == null) reopen() else segmentAsync() }

    fun editAgain() = _ui.update { it.copy(phase = CutoutPhase.EDITING, saved = null, savedNote = null) }

    /** The current settings as a recipe step (touch-up strokes belong to this photo and aren't kept). */
    fun recipeStep(): Step.RemoveBg {
        val s = _ui.value
        return Step.RemoveBg(
            hd = s.hd && s.hdAvailable,
            background = when (s.bg) {
                BgChoice.TRANSPARENT -> CutoutBackground.TRANSPARENT
                BgChoice.COLOUR -> CutoutBackground.COLOUR
                BgChoice.BLUR -> CutoutBackground.BLUR
            },
            colour = s.colour,
            engineId = s.engineId,
        )
    }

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
            val saved = processor.save(pixels, w, h, _ui.value.savesTransparent, "${displayName}_cutout", start)
            _ui.update { it.copy(phase = CutoutPhase.SAVED, saved = saved.uri, savedMime = saved.mime, savedNote = saved.note) }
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

    override fun onCleared() {
        models.refresh()
    }

    companion object {
        private const val TAG = CutoutProcessor.TAG
        const val PREVIEW_SIDE = 1280

        fun secs(ms: Long) = CutoutProcessor.secs(ms)
        fun mb(bytes: Long) = CutoutProcessor.mb(bytes)
    }
}

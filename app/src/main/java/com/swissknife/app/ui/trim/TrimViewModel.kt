package com.swissknife.app.ui.trim

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.viewModelScope
import com.swissknife.app.cutout.Entitlements
import com.swissknife.app.jobs.JobExecutor
import com.swissknife.app.reframe.SmartReframeAnalyzer
import com.swissknife.core.pipeline.CropPath
import com.swissknife.core.pipeline.CropRect
import com.swissknife.core.pipeline.GamingLayout
import com.swissknife.core.pipeline.Planner
import com.swissknife.core.pipeline.SmartReframe
import com.swissknife.core.pipeline.SubjectConfidence
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.tool.ToolViewModel
import com.swissknife.core.pipeline.ExportPreset
import com.swissknife.core.pipeline.Job
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Recipes
import com.swissknife.core.pipeline.ReframeMode
import com.swissknife.core.pipeline.RenderSpecResolver
import com.swissknife.core.pipeline.SizeQualityHint
import com.swissknife.core.pipeline.SourceInfo
import com.swissknife.core.pipeline.Step
import com.swissknife.engine.media.MediaProbe
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class TrimUiState(
    val phase: Phase = Phase.LOADING,
    val source: SourceInfo? = null,
    val startMs: Long = 0,
    val endMs: Long = 0,
    val progress: Float = 0f,
    /** Null = keep the original format (plain trim). */
    val preset: ExportPreset? = null,
    val reframeMode: ReframeMode = ReframeMode.CROP,
    /** Smart zoom for clips that already have the preset's shape (the reframe switch is disabled then). */
    val smartZoom: Boolean = false,
    val zoom: Float = Step.Reframe.DEFAULT_ZOOM,
    val isPro: Boolean = false,
    /** Smart crop: analysis progress, then the planned camera path to preview. */
    val analysisProgress: Float = 0f,
    val smartPreview: SmartPreview? = null,
    /** Gaming layout in use (reframeMode GAMING); kept while switching modes so it can be picked again. */
    val gaming: GamingLayout? = null,
    /** Layout editor: the layout being edited, the paused frame it is edited on, and that frame's time. */
    val layoutDraft: GamingLayout? = null,
    val layoutFrame: Bitmap? = null,
    val layoutFrameMs: Long = 0,
    val output: Uri? = null,
    val outputBytes: Long? = null,
    val error: String? = null,
) {
    enum class Phase { LOADING, READY, ANALYSING, PREVIEW, LAYOUT, EXPORTING, DONE, ERROR }

    val durationMs get() = source?.durationMs ?: 0

    /** The reframe switch is shown for every preset with a fixed shape (e.g. 9:16), even when it has nothing to do. */
    val showReframeChoice: Boolean get() = source != null && preset?.aspect != null

    /** The video's displayed shape differs from the preset's, so the reframe mode matters. */
    val reframeNeeded: Boolean
        get() = source != null && preset?.needsReframe(source.width, source.height) == true

    /** Shown under a disabled switch: the video already has the preset's shape. */
    val reframeNote: String?
        get() = preset?.aspect?.takeIf { showReframeChoice && !reframeNeeded }?.let { "Already ${it.width}:${it.height}, no reframe needed" }

    /** Gaming layout can be offered: a 9:16 preset on a video of another shape. */
    val gamingAvailable: Boolean get() = reframeNeeded && preset?.aspect == com.swissknife.core.pipeline.AspectRatio.PORTRAIT_9_16

    /** Smart zoom can be offered: a fixed-shape preset the video already matches. */
    val zoomAvailable: Boolean get() = showReframeChoice && !reframeNeeded

    /** The mode that goes into the job: the switch when reframing, Smart zoom (or nothing) when the shape matches. */
    val effectiveMode: ReframeMode
        get() = when {
            reframeNeeded -> reframeMode
            zoomAvailable && smartZoom -> ReframeMode.SMART_ZOOM
            else -> ReframeMode.CROP
        }

    /** Smart crop / zoom is chosen and matters: export goes through analysis and preview first. */
    val smartActive: Boolean get() = showReframeChoice && effectiveMode.tracks

    /** Warning when the preset's size cap will force a low bitrate for the selected range. */
    val qualityHint: SizeQualityHint?
        get() = preset?.maxSizeBytes?.let { RenderSpecResolver.sizeQualityHint(it, endMs - startMs, source?.hasAudio ?: true) }
}

/** A planned smart crop: where the window goes over time, the output shape, and a summary of what was found. */
data class SmartPreview(
    val path: CropPath,
    val bounds: CropRect,
    val outputWidth: Int,
    val outputHeight: Int,
    /** Share of sampled frames with a face or person. */
    val subjectShare: Float,
    val faceShare: Float,
    val cuts: Int,
    /** Set for Smart zoom. */
    val zoom: Float? = null,
    /** Smart crop found too little steady subject in the clip: offer alternatives instead of the path. */
    val lowConfidence: Boolean = false,
    /** Per-shot result, e.g. "Found a person in 1 of 6 shots (about 7 s)." */
    val coverageText: String = "",
)

@HiltViewModel
class TrimViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val executor: JobExecutor,
    private val analyzer: SmartReframeAnalyzer,
    private val entitlements: Entitlements,
) : ToolViewModel() {

    private val _state = MutableStateFlow(TrimUiState())
    val state: StateFlow<TrimUiState> = _state
    private var input: MediaRef? = null
    private var analysis: CoroutineJob? = null

    /** Opening the clip again while its analysis or export is still running keeps showing the progress. */
    override fun keepCurrentOnReopen() =
        _state.value.phase == TrimUiState.Phase.EXPORTING || _state.value.phase == TrimUiState.Phase.ANALYSING

    /** A fresh edit of the clip (new share or pick); rotation keeps the current one, see [ToolViewModel]. */
    override fun onOpen(args: ToolArgs) {
        val ref = args.input
        input = ref
        analysis?.cancel()
        _state.value = TrimUiState()
        viewModelScope.launch {
            _state.value = runCatching { MediaProbe.probe(context, ref.uri) }.fold(
                onSuccess = { TrimUiState(TrimUiState.Phase.READY, it, 0, it.durationMs, isPro = entitlements.isPro) },
                onFailure = { TrimUiState(TrimUiState.Phase.ERROR, error = "Can't read video: ${it.message}") },
            )
        }
    }

    fun setRange(startMs: Long, endMs: Long) = _state.update { it.copy(startMs = startMs, endMs = endMs) }

    fun setPreset(preset: ExportPreset?) = _state.update { it.copy(preset = preset) }

    fun setReframeMode(mode: ReframeMode) {
        if (mode.tracks && !entitlements.isPro) return
        _state.update { it.copy(reframeMode = mode) }
    }

    fun setSmartZoom(on: Boolean) {
        if (on && !entitlements.isPro) return
        _state.update { it.copy(smartZoom = on) }
    }

    fun setZoom(zoom: Float) = _state.update { it.copy(zoom = zoom.coerceIn(Step.Reframe.MIN_ZOOM, Step.Reframe.MAX_ZOOM)) }

    // Trim + preset (incl. reframe mode) go into ONE job; the planner fuses them into a single encode.
    private fun steps(s: TrimUiState) = listOf(Step.Trim(s.startMs, s.endMs)) + s.preset?.steps(s.effectiveMode, s.zoom, s.gaming).orEmpty()

    private var frameLoad: CoroutineJob? = null

    /** Opens the Gaming layout editor on a paused frame of the selected range (Pro). */
    fun openLayout() {
        if (!entitlements.isPro || _state.value.source == null) return
        val s = _state.value
        val at = s.layoutFrameMs.takeIf { it in s.startMs..s.endMs } ?: ((s.startMs + s.endMs) / 2)
        _state.update { it.copy(phase = TrimUiState.Phase.LAYOUT, layoutDraft = it.gaming ?: GamingLayout(), smartPreview = null) }
        setLayoutFrame(at)
    }

    fun setLayoutDraft(layout: GamingLayout) = _state.update { it.copy(layoutDraft = layout) }

    /** Shows the frame at [ms] in the editor (decoded off the main thread; the latest request wins). */
    fun setLayoutFrame(ms: Long) {
        val ref = input ?: return
        _state.update { it.copy(layoutFrameMs = ms) }
        frameLoad?.cancel()
        frameLoad = viewModelScope.launch {
            delay(60)
            val bmp = withContext(Dispatchers.IO) { frameAt(ref.uri, ms) }
            if (bmp != null) _state.update { it.copy(layoutFrame = bmp) }
        }
    }

    fun applyLayout() = _state.update {
        it.copy(phase = TrimUiState.Phase.READY, gaming = it.layoutDraft, reframeMode = ReframeMode.GAMING, layoutDraft = null)
    }

    fun cancelLayout() = _state.update { it.copy(phase = TrimUiState.Phase.READY, layoutDraft = null) }

    fun removeLayout() = _state.update { it.copy(gaming = null, reframeMode = ReframeMode.CROP) }

    /** A frame in display orientation (MediaMetadataRetriever applies the rotation), at most 1280 px. */
    private fun frameAt(uri: String, ms: Long): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, Uri.parse(uri))
            r.getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1280, 1280)
        } catch (e: Exception) {
            null
        } finally {
            r.release()
        }
    }

    /** Smart crop: find the subject in the selected range (cached per range), plan the camera path, show the preview. */
    fun analyse() {
        val ref = input ?: return
        val s = _state.value
        val source = s.source ?: return
        if (s.endMs <= s.startMs || !s.smartActive) return
        _state.update { it.copy(phase = TrimUiState.Phase.ANALYSING, analysisProgress = 0f, error = null) }
        analysis = viewModelScope.launch {
            runCatching {
                val track = analyzer.analyze(ref.uri, s.startMs, s.endMs) { p -> _state.update { it.copy(analysisProgress = p) } }
                val pass = Planner.plan(Job(ref, steps(s))).first { p -> p.steps.any { it is Step.Reframe } }
                val spec = RenderSpecResolver.resolve(pass, source)
                val path = checkNotNull(SmartReframe.path(track, spec)) { "Nothing to reframe" }
                val n = track.samples.size.coerceAtLeast(1)
                val coverage = SubjectConfidence.coverage(track, spec.smartFacesOnly)
                SmartPreview(
                    path = path,
                    bounds = spec.smartBounds!!,
                    outputWidth = spec.outputWidth,
                    outputHeight = spec.outputHeight,
                    subjectShare = SubjectConfidence.share(track, spec.smartFacesOnly),
                    faceShare = track.samples.count { f -> f.detections.any { it.kind == com.swissknife.core.pipeline.SubjectKind.FACE } } / n.toFloat(),
                    cuts = track.cutsUs.size,
                    zoom = s.zoom.takeIf { s.effectiveMode == ReframeMode.SMART_ZOOM },
                    // Smart zoom without a face is a steady centred punch-in, which is fine; only Smart crop is checked.
                    lowConfidence = s.effectiveMode == ReframeMode.SMART && coverage.isLow,
                    coverageText = SubjectConfidence.describe(coverage),
                )
            }.onSuccess { preview ->
                _state.update { it.copy(phase = TrimUiState.Phase.PREVIEW, smartPreview = preview, analysisProgress = 1f) }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) return@onFailure
                _state.update { it.copy(phase = TrimUiState.Phase.ERROR, error = "Couldn't analyse the video: ${e.message ?: e}") }
            }
        }
    }

    fun cancelAnalysis() {
        analysis?.cancel()
        _state.update { it.copy(phase = TrimUiState.Phase.READY, analysisProgress = 0f) }
    }

    /** Low confidence: show the Smart crop preview after all. */
    fun previewAnyway() = _state.update { s -> s.copy(smartPreview = s.smartPreview?.copy(lowConfidence = false)) }

    /** Low confidence: switch to another reframe mode and go back to the settings to export it. */
    fun useInstead(mode: ReframeMode) = _state.update {
        it.copy(phase = TrimUiState.Phase.READY, smartPreview = null, reframeMode = mode)
    }

    /** From the preview back to the settings (range, preset, mode). */
    fun backToEditing() = _state.update { it.copy(phase = TrimUiState.Phase.READY, smartPreview = null) }

    fun export() {
        val ref = input ?: return
        val s = _state.value
        if (s.endMs <= s.startMs) return
        // Smart crop always goes through the preview first.
        if (s.smartActive && s.phase != TrimUiState.Phase.PREVIEW) return analyse()
        _state.update { it.copy(phase = TrimUiState.Phase.EXPORTING, progress = 0f, error = null) }
        viewModelScope.launch {
            runCatching {
                val steps = steps(s)
                val name = (s.preset?.name?.lowercase() ?: "trim") + "_${System.currentTimeMillis()}"
                // Exported from the preview: the user has seen what Smart crop does and chose it.
                executor.run(Job(ref, steps), name, followAnyway = s.phase == TrimUiState.Phase.PREVIEW) { p ->
                    _state.update { it.copy(progress = p) }
                }
            }.onSuccess { uri ->
                val size = withContext(Dispatchers.IO) { sizeOf(uri) }
                _state.update { it.copy(phase = TrimUiState.Phase.DONE, output = uri, outputBytes = size, progress = 1f) }
            }.onFailure { e ->
                _state.update { it.copy(phase = TrimUiState.Phase.ERROR, error = e.message ?: e.toString()) }
            }
        }
    }

    /** Back to editing the same clip, keeping range, preset and reframe mode, for another version. */
    fun editAgain() = _state.update {
        it.copy(phase = TrimUiState.Phase.READY, progress = 0f, output = null, outputBytes = null, error = null, smartPreview = null)
    }

    /** What this result would save as a recipe: the range (unless it is the whole clip) and the preset. */
    fun recipeSteps(): List<Step> {
        val s = _state.value
        return Recipes.fromTrim(s.startMs, s.endMs, s.durationMs, s.preset, s.effectiveMode, s.zoom, s.gaming)
    }

    fun recipeName(): String = Recipes.trimName(recipeSteps(), _state.value.preset)

    fun retry() = _state.update { it.copy(phase = TrimUiState.Phase.READY, error = null) }

    private fun sizeOf(uri: Uri): Long? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
}

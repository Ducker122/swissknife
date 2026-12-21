package com.swissknife.app.ui.trim

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.viewModelScope
import com.swissknife.app.jobs.JobExecutor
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
    val output: Uri? = null,
    val outputBytes: Long? = null,
    val error: String? = null,
) {
    enum class Phase { LOADING, READY, EXPORTING, DONE, ERROR }

    val durationMs get() = source?.durationMs ?: 0

    /** Show the Crop / Fit / Fit + blur choice only when the preset changes the aspect ratio. */
    val showReframeChoice: Boolean
        get() = source != null && preset?.needsReframe(source.width, source.height) == true

    /** Warning when the preset's size cap will force a low bitrate for the selected range. */
    val qualityHint: SizeQualityHint?
        get() = preset?.maxSizeBytes?.let { RenderSpecResolver.sizeQualityHint(it, endMs - startMs, source?.hasAudio ?: true) }
}

@HiltViewModel
class TrimViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val executor: JobExecutor,
) : ToolViewModel() {

    private val _state = MutableStateFlow(TrimUiState())
    val state: StateFlow<TrimUiState> = _state
    private var input: MediaRef? = null

    /** Opening the clip again while its export is still running keeps showing the progress. */
    override fun keepCurrentOnReopen() = _state.value.phase == TrimUiState.Phase.EXPORTING

    /** A fresh edit of the clip (new share or pick); rotation keeps the current one, see [ToolViewModel]. */
    override fun onOpen(args: ToolArgs) {
        val ref = args.input
        input = ref
        _state.value = TrimUiState()
        viewModelScope.launch {
            _state.value = runCatching { MediaProbe.probe(context, ref.uri) }.fold(
                onSuccess = { TrimUiState(TrimUiState.Phase.READY, it, 0, it.durationMs) },
                onFailure = { TrimUiState(TrimUiState.Phase.ERROR, error = "Can't read video: ${it.message}") },
            )
        }
    }

    fun setRange(startMs: Long, endMs: Long) = _state.update { it.copy(startMs = startMs, endMs = endMs) }

    fun setPreset(preset: ExportPreset?) = _state.update { it.copy(preset = preset) }

    fun setReframeMode(mode: ReframeMode) = _state.update { it.copy(reframeMode = mode) }

    fun export() {
        val ref = input ?: return
        val s = _state.value
        if (s.endMs <= s.startMs) return
        _state.update { it.copy(phase = TrimUiState.Phase.EXPORTING, progress = 0f, error = null) }
        viewModelScope.launch {
            runCatching {
                // Trim + preset (incl. reframe mode) go into ONE job; the planner fuses them into a single encode.
                val steps = listOf(Step.Trim(s.startMs, s.endMs)) + s.preset?.steps(s.reframeMode).orEmpty()
                val name = (s.preset?.name?.lowercase() ?: "trim") + "_${System.currentTimeMillis()}"
                executor.run(Job(ref, steps), name) { p ->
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
        it.copy(phase = TrimUiState.Phase.READY, progress = 0f, output = null, outputBytes = null, error = null)
    }

    /** What this result would save as a recipe: the range (unless it is the whole clip) and the preset. */
    fun recipeSteps(): List<Step> {
        val s = _state.value
        return Recipes.fromTrim(s.startMs, s.endMs, s.durationMs, s.preset, s.reframeMode)
    }

    fun recipeName(): String = Recipes.trimName(recipeSteps(), _state.value.preset)

    fun retry() = _state.update { it.copy(phase = TrimUiState.Phase.READY, error = null) }

    private fun sizeOf(uri: Uri): Long? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
}

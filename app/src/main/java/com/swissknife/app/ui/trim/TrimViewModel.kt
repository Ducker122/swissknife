package com.swissknife.app.ui.trim

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.swissknife.app.jobs.JobExecutor
import com.swissknife.core.pipeline.Job
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Step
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
    val durationMs: Long = 0,
    val startMs: Long = 0,
    val endMs: Long = 0,
    val progress: Float = 0f,
    val output: Uri? = null,
    val error: String? = null,
) {
    enum class Phase { LOADING, READY, EXPORTING, DONE, ERROR }
}

@HiltViewModel
class TrimViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val executor: JobExecutor,
) : ViewModel() {

    private val _state = MutableStateFlow(TrimUiState())
    val state: StateFlow<TrimUiState> = _state
    private var input: MediaRef? = null

    fun load(ref: MediaRef) {
        if (input == ref) return
        input = ref
        viewModelScope.launch {
            val duration = runCatching { withContext(Dispatchers.IO) { readDurationMs(Uri.parse(ref.uri)) } }
            _state.value = duration.fold(
                onSuccess = { TrimUiState(TrimUiState.Phase.READY, it, 0, it) },
                onFailure = { TrimUiState(TrimUiState.Phase.ERROR, error = "Can't read video: ${it.message}") },
            )
        }
    }

    fun setRange(startMs: Long, endMs: Long) = _state.update { it.copy(startMs = startMs, endMs = endMs) }

    fun export() {
        val ref = input ?: return
        val s = _state.value
        if (s.endMs <= s.startMs) return
        _state.update { it.copy(phase = TrimUiState.Phase.EXPORTING, progress = 0f, error = null) }
        viewModelScope.launch {
            runCatching {
                executor.run(Job(ref, listOf(Step.Trim(s.startMs, s.endMs))), "trim_${System.currentTimeMillis()}") { p ->
                    _state.update { it.copy(progress = p) }
                }
            }.onSuccess { uri ->
                _state.update { it.copy(phase = TrimUiState.Phase.DONE, output = uri, progress = 1f) }
            }.onFailure { e ->
                _state.update { it.copy(phase = TrimUiState.Phase.ERROR, error = e.message ?: e.toString()) }
            }
        }
    }

    fun retry() = _state.update { it.copy(phase = TrimUiState.Phase.READY, error = null) }

    private fun readDurationMs(uri: Uri): Long = MediaMetadataRetriever().run {
        try {
            setDataSource(context, uri)
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?: error("unknown duration")
        } finally {
            release()
        }
    }
}

package com.swissknife.app.cutout

import android.util.Log
import com.swissknife.engine.vision.ChecksumMismatchException
import com.swissknife.engine.vision.CutoutModels
import com.swissknife.engine.vision.ModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ModelState {
    val totalBytes: Long

    data class Missing(override val totalBytes: Long) : ModelState
    data class Downloading(val done: Long, override val totalBytes: Long) : ModelState
    data class Failed(val message: String, override val totalBytes: Long) : ModelState
    data class Installed(override val totalBytes: Long) : ModelState
}

/**
 * The downloadable U²-Net model set (U²-Net int8 + U²-Netp fallback). The download runs in an
 * app-wide scope so it keeps going if the user leaves the screen that started it.
 */
@Singleton
class CutoutModelManager @Inject constructor(private val store: ModelStore) {
    private val models = CutoutModels.U2NET_SET
    val totalBytes: Long = models.sumOf { it.bytes }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(current())
    val state: StateFlow<ModelState> = _state.asStateFlow()

    private fun current(): ModelState =
        if (store.allInstalled(models)) ModelState.Installed(totalBytes) else ModelState.Missing(totalBytes)

    fun refresh() {
        if (job?.isActive != true) _state.value = current()
    }

    fun download() {
        if (job?.isActive == true || store.allInstalled(models)) return refresh()
        job = scope.launch {
            try {
                store.download(models) { done, _ -> _state.value = ModelState.Downloading(done, totalBytes) }
                _state.value = ModelState.Installed(totalBytes)
            } catch (e: CancellationException) {
                _state.value = current()
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Model download failed", e)
                val msg = when (e) {
                    is ChecksumMismatchException -> "The download was corrupted (checksum didn't match). Try again."
                    else -> "Download failed: ${e.message ?: e.javaClass.simpleName}"
                }
                _state.value = ModelState.Failed(msg, totalBytes)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun delete() {
        job?.cancel()
        store.delete(models)
        _state.value = current()
    }

    private companion object {
        const val TAG = "SwissKnife/Vision"
    }
}

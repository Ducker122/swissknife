package com.swissknife.engine.media

import android.content.Context
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.swissknife.core.pipeline.EngineKind
import com.swissknife.core.pipeline.Pass
import com.swissknife.core.pipeline.Planner
import com.swissknife.core.pipeline.Step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Runs one fused [Pass] through a single Media3 Transformer export, so all of its steps
 * cost one decode/encode. Hardware encoders are used by default.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Media3Engine(private val context: Context) {

    class UnsupportedStepException(step: Step) : Exception("Media3 engine can't run ${step::class.simpleName} yet")

    suspend fun execute(pass: Pass, inputUri: String, output: File, onProgress: (Float) -> Unit = {}): File =
        withContext(Dispatchers.Main) { // Transformer must be driven from a Looper thread
            require(pass.engine == EngineKind.MEDIA3) { "Not a Media3 pass: ${pass.engine}" }
            output.delete()

            val trim = Planner.effectiveTrim(pass.steps)
            val mediaItem = MediaItem.Builder()
                .setUri(inputUri)
                .apply {
                    if (trim != null) {
                        setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(trim.startMs)
                                .setEndPositionMs(trim.endMs)
                                .build()
                        )
                    }
                }
                .build()

            val videoEffects = mutableListOf<Effect>()
            var bitrate: Int? = null
            var removeVideo = false
            for (step in pass.steps) {
                when (step) {
                    is Step.Trim -> Unit // handled via clipping above
                    is Step.Crop -> videoEffects += Crop(
                        /* left = */ step.left * 2 - 1,
                        /* right = */ step.right * 2 - 1,
                        /* bottom = */ 1 - step.bottom * 2,
                        /* top = */ 1 - step.top * 2,
                    )
                    is Step.Compress -> {
                        bitrate = step.videoBitrate
                        step.maxHeight?.let { videoEffects += Presentation.createForHeight(it) }
                    }
                    is Step.ExtractAudio -> removeVideo = true
                    else -> throw UnsupportedStepException(step) // Reframe/Convert: roadmap 2 & 4
                }
            }

            val edited = EditedMediaItem.Builder(mediaItem)
                .setRemoveVideo(removeVideo)
                .setEffects(Effects(/* audioProcessors = */ emptyList(), videoEffects))
                .build()

            // TODO: when pass.streamCopy, enable Media3 trim optimization (transmux keyframe-aligned middle,
            //  re-encode only the edges) once verified against the pinned Media3 version.
            val transformer = Transformer.Builder(context)
                .apply {
                    bitrate?.let {
                        setEncoderFactory(
                            DefaultEncoderFactory.Builder(context)
                                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(it).build())
                                .build()
                        )
                    }
                }
                .build()

            try {
                coroutineScope {
                    val poller = launch {
                        val holder = ProgressHolder()
                        while (isActive) {
                            if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                                onProgress(holder.progress / 100f)
                            }
                            delay(200)
                        }
                    }
                    try {
                        suspendCancellableCoroutine<Unit> { cont ->
                            transformer.addListener(object : Transformer.Listener {
                                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                    cont.resume(Unit)
                                }

                                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                    cont.resumeWithException(exportException)
                                }
                            })
                            transformer.start(edited, output.absolutePath)
                        }
                    } finally {
                        poller.cancel()
                    }
                }
            } catch (e: CancellationException) {
                transformer.cancel() // we're on Main here, as Transformer requires
                output.delete()
                throw e
            }
            onProgress(1f)
            output
        }
}

package com.swissknife.engine.media

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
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
import com.swissknife.core.pipeline.Pass
import com.swissknife.core.pipeline.RenderSpec
import com.swissknife.core.pipeline.RenderSpecResolver
import com.swissknife.core.pipeline.SourceInfo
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
 * Runs one fused [Pass] as a single Media3 Transformer export. All of the pass's steps are first
 * resolved into one [RenderSpec] (one clip, one crop window, one output size, one bitrate), so the
 * effect chain is at most Crop + Presentation and the media is encoded exactly once.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class Media3Engine(private val context: Context) {

    suspend fun execute(pass: Pass, inputUri: String, output: File, onProgress: (Float) -> Unit = {}): File {
        val source = probe(inputUri)
        var spec = RenderSpecResolver.resolve(pass, source)
        export(spec, inputUri, output, onProgress)

        // Hardware encoders treat bitrate as a target, not a ceiling. If a size cap was overshot,
        // re-encode once with the bitrate scaled down by the overshoot (plus margin).
        val target = spec.targetSizeBytes
        if (target != null && output.length() > target && spec.videoBitrate != null) {
            val ratio = target.toDouble() / output.length() * 0.95
            spec = spec.copy(videoBitrate = (spec.videoBitrate!! * ratio).toInt())
            export(spec, inputUri, output) { onProgress(it) }
            check(output.length() <= target) {
                "Couldn't get the file under %.0f MB. Try a shorter clip.".format(target / 1_000_000.0)
            }
        }
        return output
    }

    /** Reads size (in display orientation), duration and audio presence. */
    private suspend fun probe(uri: String): SourceInfo = withContext(Dispatchers.IO) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, Uri.parse(uri))
            fun int(key: Int) = r.extractMetadata(key)?.toIntOrNull()
            val w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: error("Not a video (no width)")
            val h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: error("Not a video (no height)")
            val rotated = (int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: 0) % 180 != 0
            SourceInfo(
                width = if (rotated) h else w,
                height = if (rotated) w else h,
                durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("Unknown duration"),
                hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
            )
        } finally {
            r.release()
        }
    }

    private suspend fun export(spec: RenderSpec, inputUri: String, output: File, onProgress: (Float) -> Unit) =
        withContext(Dispatchers.Main) { // Transformer must be driven from a Looper thread
            output.delete()

            val mediaItem = MediaItem.Builder()
                .setUri(inputUri)
                .apply {
                    spec.clip?.let { clip ->
                        setClippingConfiguration(
                            MediaItem.ClippingConfiguration.Builder()
                                .setStartPositionMs(clip.startMs)
                                .setEndPositionMs(clip.endMs)
                                .build()
                        )
                    }
                }
                .build()

            val videoEffects = mutableListOf<Effect>()
            if (spec.transformsFrame) {
                val c = spec.crop
                if (!c.isFull) {
                    // Media3 Crop takes NDC: x,y in [-1, 1], y pointing up.
                    videoEffects += Crop(
                        /* left = */ (c.left * 2 - 1).toFloat(),
                        /* right = */ (c.right * 2 - 1).toFloat(),
                        /* bottom = */ (1 - c.bottom * 2).toFloat(),
                        /* top = */ (1 - c.top * 2).toFloat(),
                    )
                }
                // Exact even output size; aspect already matches the crop, so stretch is distortion-free.
                videoEffects += Presentation.createForWidthAndHeight(
                    spec.outputWidth, spec.outputHeight, Presentation.LAYOUT_STRETCH_TO_FIT,
                )
            }

            val edited = EditedMediaItem.Builder(mediaItem)
                .setRemoveVideo(spec.removeVideo)
                .setEffects(Effects(/* audioProcessors = */ emptyList(), videoEffects))
                .build()

            // TODO: for Pass.streamCopy, enable Media3 trim optimization (transmux the keyframe-aligned
            //  middle, re-encode only the edges) once verified against the pinned Media3 version.
            val transformer = Transformer.Builder(context)
                .apply {
                    spec.videoMime?.let { setVideoMimeType(it) }
                    spec.audioMime?.let { setAudioMimeType(it) }
                    spec.videoBitrate?.let { bitrate ->
                        val settings = VideoEncoderSettings.Builder()
                            .setBitrate(bitrate)
                            .apply {
                                // A size cap needs predictable output; CBR overshoots far less than VBR.
                                if (spec.targetSizeBytes != null) {
                                    setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                                }
                            }
                            .build()
                        setEncoderFactory(
                            DefaultEncoderFactory.Builder(context)
                                .setRequestedVideoEncoderSettings(settings)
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
        }
}

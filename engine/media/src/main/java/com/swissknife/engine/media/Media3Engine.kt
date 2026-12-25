package com.swissknife.engine.media

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Format
import androidx.media3.effect.Crop
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.swissknife.core.pipeline.CropPath
import com.swissknife.core.pipeline.CropRect
import com.swissknife.core.pipeline.Keyframe
import com.swissknife.core.pipeline.Keyframes
import com.swissknife.core.pipeline.Pass
import com.swissknife.core.pipeline.ReframeMode
import com.swissknife.core.pipeline.RenderSpec
import com.swissknife.core.pipeline.RenderSpecResolver
import com.swissknife.core.pipeline.SmartReframe
import com.swissknife.core.pipeline.SourceInfo
import com.swissknife.core.pipeline.Step
import com.swissknife.core.pipeline.SubjectTrack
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

    /**
     * [subjects] is the smart-crop analysis of this pass's input (see [com.swissknife.core.pipeline.ReframeMode.SMART]);
     * without it a smart crop falls back to a centred crop. [keyframes] are manual positions of the
     * moving window (Smart crop / Smart zoom / Gaming layout) that override the tracker.
     */
    suspend fun execute(
        pass: Pass,
        inputUri: String,
        output: File,
        subjects: SubjectTrack? = null,
        keyframes: List<Keyframe> = emptyList(),
        onProgress: (Float) -> Unit = {},
    ): File {
        val source = MediaProbe.probe(context, inputUri)
        var spec = RenderSpecResolver.resolve(pass, source)
        val clipStartUs = spec.clip?.startMs?.times(1000) ?: 0
        val clipEndUs = (spec.clip?.endMs ?: source.durationMs) * 1000
        val base = subjects?.let { SmartReframe.path(it, spec) }
            ?: keyframes.takeIf { it.isNotEmpty() }?.let { Keyframes.staticPath(spec, clipStartUs) }
        val path = base?.let { Keyframes.apply(it, keyframes, clipStartUs, clipEndUs) }
        if (keyframes.isNotEmpty()) Log.i(TAG, "manual keyframes: ${keyframes.size} (${if (subjects != null) "over the tracker" else "over a fixed window"}), path keys ${path?.keys?.size}")
        if (spec.smartBounds != null && path == null && pass.steps.any { it is Step.Reframe && it.mode.tracks }) {
            Log.w(TAG, "smart crop without analysis: using a centred crop")
        }
        val moving = path?.let { MovingWindow(it, spec.smartBounds!!, clipStartUs) }
        export(spec, inputUri, output, moving, onProgress)
        var stats = measure(output, spec)

        // Hardware encoders treat bitrate as a target, not a ceiling (especially at low bitrates).
        // If a size cap was overshot, re-encode using what the encoder ACTUALLY produced.
        val target = spec.targetSizeBytes ?: return output
        var retries = 0
        while (output.length() > target) {
            val requested = spec.videoBitrate ?: break
            val next = RenderSpecResolver.correctedVideoBitrate(target, spec.durationMs, requested, stats.videoBytes, stats.audioBytes)
            if (next == null || retries >= MAX_SIZE_RETRIES) throw sizeCapFailure(target, spec, stats)
            retries++
            spec = spec.copy(videoBitrate = next)
            export(spec, inputUri, output, moving, onProgress)
            stats = measure(output, spec)
        }
        return output
    }

    private fun sizeCapFailure(target: Long, spec: RenderSpec, stats: TrackStats): IllegalStateException {
        // Per-second cost at the lowest usable quality, using the measured audio and encoder overshoot.
        val seconds = spec.durationMs / 1000.0
        val audioBps = stats.audioBytes * 8 / seconds
        val overshoot = (stats.videoBytes * 8 / seconds / (spec.videoBitrate ?: 1)).coerceAtLeast(1.0)
        val maxSeconds = target * 8.0 * RenderSpecResolver.SIZE_HEADROOM / (audioBps + RenderSpecResolver.MIN_VIDEO_BITRATE * overshoot)
        return IllegalStateException(
            "Couldn't get this %.0f s clip under %.0f MB (came out at %.1f MB). Trim it to about %.0f s or less."
                .format(seconds, target / 1_000_000.0, stats.totalBytes / 1_000_000.0, maxSeconds)
        )
    }

    private data class TrackStats(val videoBytes: Long, val audioBytes: Long, val totalBytes: Long)

    /** Sums sample sizes per track type, so overshoot can be attributed to video or audio. */
    private suspend fun measure(file: File, spec: RenderSpec): TrackStats = withContext(Dispatchers.IO) {
        val ex = MediaExtractor()
        var video = 0L
        var audio = 0L
        try {
            ex.setDataSource(file.absolutePath)
            val kinds = (0 until ex.trackCount).map { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            kinds.indices.forEach(ex::selectTrack)
            while (true) {
                val track = ex.sampleTrackIndex
                if (track < 0) break
                val size = ex.sampleSize
                if (kinds[track].startsWith("video/")) video += size else if (kinds[track].startsWith("audio/")) audio += size
                ex.advance()
            }
        } finally {
            ex.release()
        }
        val seconds = spec.durationMs / 1000.0
        Log.i(
            TAG,
            "export %dx%d fps<=%s: requested video %s kbps, audio %s; got video %.0f kbps, audio %.0f kbps, file %.2f MB (cap %s)".format(
                spec.outputWidth, spec.outputHeight, spec.maxFrameRate ?: "src",
                spec.videoBitrate?.div(1000) ?: "default", spec.audioBitrate?.let { "${it / 1000} kbps" } ?: "copied",
                video * 8 / seconds / 1000, audio * 8 / seconds / 1000, file.length() / 1_000_000.0,
                spec.targetSizeBytes?.let { "%.1f MB".format(it / 1_000_000.0) } ?: "none",
            )
        )
        TrackStats(video, audio, file.length())
    }

    /** A crop window moving along [path] inside [bounds] (the smart crop, or the gameplay slot of a Gaming layout). */
    private class MovingWindow(val path: CropPath, val bounds: CropRect, val clipStartUs: Long)

    private suspend fun export(spec: RenderSpec, inputUri: String, output: File, moving: MovingWindow?, onProgress: (Float) -> Unit) =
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
            // Drop frames first so crop/scale run on fewer frames (90-120 fps screen recordings -> cap).
            spec.maxFrameRate?.let { videoEffects += FrameDropEffect.createDefaultFrameDropEffect(it.toFloat()) }
            val stack = spec.stack
            if (stack != null) {
                // Gaming layout: all regions drawn into the output in one effect.
                videoEffects += RegionStackEffect(
                    spec.outputWidth, spec.outputHeight, stack,
                    moving?.let { RegionStackEffect.Moving(it.path, it.bounds, it.clipStartUs) },
                )
            } else if (spec.transformsFrame) {
                val c = spec.crop
                if (moving != null) {
                    // Moving window, same size as the static crop (a fresh effect per export: it keeps timing state).
                    videoEffects += SmartCropTransformation(moving.path, moving.bounds, moving.clipStartUs)
                } else if (!c.isFull) {
                    // Media3 Crop takes NDC: x,y in [-1, 1], y pointing up.
                    videoEffects += Crop(
                        /* left = */ (c.left * 2 - 1).toFloat(),
                        /* right = */ (c.right * 2 - 1).toFloat(),
                        /* bottom = */ (1 - c.bottom * 2).toFloat(),
                        /* top = */ (1 - c.top * 2).toFloat(),
                    )
                }
                val pad = spec.padding
                videoEffects += when (pad?.mode) {
                    // Exact even output size; aspect already matches the crop, so stretch is distortion-free.
                    null, ReframeMode.CROP, ReframeMode.SMART, ReframeMode.SMART_ZOOM, ReframeMode.GAMING -> Presentation.createForWidthAndHeight(
                        spec.outputWidth, spec.outputHeight, Presentation.LAYOUT_STRETCH_TO_FIT,
                    )
                    // Scale the whole picture into the frame; Media3 fills the rest with black.
                    ReframeMode.FIT -> Presentation.createForWidthAndHeight(
                        spec.outputWidth, spec.outputHeight, Presentation.LAYOUT_SCALE_TO_FIT,
                    )
                    // Same chain, custom GL step: sharp fitted picture over a blurred zoomed copy.
                    ReframeMode.FIT_BLUR -> BlurredBackdropEffect(
                        spec.outputWidth, spec.outputHeight, pad.contentWidth, pad.contentHeight,
                    )
                }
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
                    setEncoderFactory(encoderFactory(spec))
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

    private fun encoderFactory(spec: RenderSpec): Codec.EncoderFactory {
        val factory = DefaultEncoderFactory.Builder(context)
            .apply {
                spec.videoBitrate?.let { bitrate ->
                    setRequestedVideoEncoderSettings(
                        VideoEncoderSettings.Builder()
                            .setBitrate(bitrate)
                            .apply {
                                // A size cap needs predictable output; CBR overshoots far less than VBR.
                                if (spec.targetSizeBytes != null) setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                            }
                            .build()
                    )
                }
                spec.audioBitrate?.let { setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(it).build()) }
            }
            .build()
        return if (spec.reencodeAudio) ForceAudioEncoding(factory) else factory
    }

    /**
     * Media3 copies an AAC source track untouched unless the encoder factory says audio needs encoding,
     * and DefaultEncoderFactory never does. A copied track keeps the source bitrate, which breaks size budgets.
     */
    private class ForceAudioEncoding(private val delegate: Codec.EncoderFactory) : Codec.EncoderFactory {
        override fun createForAudioEncoding(format: Format): Codec = delegate.createForAudioEncoding(format)
        override fun createForVideoEncoding(format: Format): Codec = delegate.createForVideoEncoding(format)
        override fun audioNeedsEncoding() = true
        override fun videoNeedsEncoding() = delegate.videoNeedsEncoding()
    }

    private companion object {
        const val TAG = "SwissKnife/Media3"
        const val MAX_SIZE_RETRIES = 2
    }
}

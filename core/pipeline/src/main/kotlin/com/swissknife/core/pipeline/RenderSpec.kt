package com.swissknife.core.pipeline

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Facts about the input that geometry and bitrate decisions need. Width/height are the displayed
 * size (pixel aspect ratio and rotation applied, see [DisplayGeometry]); [rotation] and
 * [pixelAspect] are what the file says, for code that reads raw frames.
 */
data class SourceInfo(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val hasAudio: Boolean = true,
    val rotation: Int = 0,
    val pixelAspect: Double = 1.0,
) {
    init { require(width > 0 && height > 0) { "Bad source size ${width}x$height" } }
}

/** Crop window as fractions of the source frame, origin top-left. */
data class CropRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val widthFraction get() = right - left
    val heightFraction get() = bottom - top
    val isFull get() = left <= EPS && top <= EPS && right >= 1 - EPS && bottom >= 1 - EPS

    /** A window given in fractions of THIS window, mapped back to source fractions. */
    fun sub(l: Double, t: Double, r: Double, b: Double) = CropRect(
        left + widthFraction * l,
        top + heightFraction * t,
        left + widthFraction * r,
        top + heightFraction * b,
    )

    companion object {
        val FULL = CropRect(0.0, 0.0, 1.0, 1.0)
        private const val EPS = 1e-6
    }
}

/**
 * Everything one Media3 export needs, resolved from all the steps of a fused [Pass]:
 * one clip range, one crop window, one output size, one bitrate. However many steps went in,
 * the engine applies at most one Crop and one scale effect and encodes once.
 */
data class RenderSpec(
    /** Absolute range in the source, already clamped to its duration. Null = whole file. */
    val clip: Step.Trim?,
    val crop: CropRect,
    /** Final encoded frame size (even numbers). */
    val outputWidth: Int,
    val outputHeight: Int,
    /** True when the frame must go through crop/scale effects (false = untouched geometry). */
    val transformsFrame: Boolean,
    /** Non-null when the picture is fitted inside the output with bars or a blurred backdrop. */
    val padding: Padding?,
    /**
     * Smart crop: the [crop] window's size stays, but its position follows a path over time within
     * these bounds (the frame as it was before the reframe step). Null = a fixed crop.
     * Gaming layout sets it too (the area its gameplay window may be moved in by manual keyframes);
     * the window stays put unless keyframes are given.
     */
    val smartBounds: CropRect? = null,
    /** Smart zoom follows the speaker's face only; people (bodies) are ignored. */
    val smartFacesOnly: Boolean = false,
    /**
     * Gaming layout with stacked regions: each slot's source region (fractions of the full source)
     * is drawn into its part of the output. [crop] is then unused (full frame).
     */
    val stack: List<Slot>? = null,
    val videoBitrate: Int?,
    val maxFrameRate: Int?,
    /**
     * Force audio through the encoder at [audioBitrate] instead of copying the source track.
     * Needed for size caps: a copied track keeps the source's (unknown, often 256-320 kbps) bitrate.
     */
    val reencodeAudio: Boolean,
    val audioBitrate: Int?,
    /** Set when a target size was requested: the engine re-checks the file against it. */
    val targetSizeBytes: Long?,
    val videoMime: String?,
    val audioMime: String?,
    val removeVideo: Boolean,
    val durationMs: Long,
)

/**
 * The cropped picture is scaled to [contentWidth] x [contentHeight] and centred in the output;
 * the rest is black ([ReframeMode.FIT]) or a blurred zoomed copy ([ReframeMode.FIT_BLUR]).
 */
data class Padding(val mode: ReframeMode, val contentWidth: Int, val contentHeight: Int) {
    init { require(!mode.crops) }
}

/** What a size cap will do to quality, so the UI can warn before exporting. */
data class SizeQualityHint(
    /** Short side the export will be limited to, or null if it can't fit at all. */
    val expectedResolution: Int?,
    /** Longest clip that still gets [RenderSpecResolver.GOOD_VIDEO_BITRATE] under the same cap. */
    val maxDurationForGoodQualityMs: Long,
)

/** The requested file size can't be met at a watchable bitrate for this duration. */
class TargetSizeUnreachableException(val targetSizeBytes: Long, val durationMs: Long, val maxDurationMs: Long) :
    IllegalArgumentException(
        "Can't fit %.1f s into %.0f MB at watchable quality. Trim it to %.0f s or less."
            .format(durationMs / 1000.0, targetSizeBytes / 1_000_000.0, maxDurationMs / 1000.0)
    )

object RenderSpecResolver {
    /** Assumed AAC bitrate when budgeting a target size (Media3/MediaCodec default range). */
    const val AUDIO_BITRATE = 128_000

    /** Share of the target size given to audio+video; the rest covers container overhead and encoder overshoot. */
    const val SIZE_HEADROOM = 0.92

    /** Frame-rate cap applied whenever a size budget is set: fewer frames, more bits per frame. */
    const val SIZE_CAPPED_FRAME_RATE = 30

    /** Aspect ratios within 1% count as equal: no reframing, no bars. */
    const val ASPECT_TOLERANCE = 0.01

    /** Video bitrate we consider "looks fine" at 720p; below it the UI warns. */
    const val GOOD_VIDEO_BITRATE = 1_000_000

    /** Below this the picture falls apart; refuse instead of producing mush. */
    const val MIN_VIDEO_BITRATE = 250_000

    fun resolve(pass: Pass, src: SourceInfo): RenderSpec {
        require(pass.engine == EngineKind.MEDIA3) { "Not a Media3 pass: ${pass.engine}" }

        val clip = Planner.effectiveTrim(pass.steps)?.let { t ->
            val end = min(t.endMs, src.durationMs)
            require(t.startMs < end) { "Trim starts after the end of the video" }
            Step.Trim(t.startMs, end)
        }
        val durationMs = clip?.let { it.endMs - it.startMs } ?: src.durationMs

        var crop = CropRect.FULL
        var maxResolution: Int? = null
        var bitrate: Int? = null
        var targetSize: Long? = null
        var frameRate: Int? = null
        var videoMime: String? = null
        var audioMime: String? = null
        var removeVideo = false
        var fitTo: Step.Reframe? = null
        var smartBounds: CropRect? = null
        // Smart zoom crops tighter but keeps the output at the pre-zoom size (it's a punch-in, not a shrink).
        var zoomFactor = 1.0
        var facesOnly = false
        var stackLayout: GamingLayout? = null
        var stackBounds = CropRect.FULL
        var stackAspect: AspectRatio? = null

        fun curW() = src.width * crop.widthFraction
        fun curH() = src.height * crop.heightFraction

        for (step in pass.steps) {
            when (step) {
                is Step.Trim -> Unit // folded into clip above
                is Step.Crop -> {
                    require(fitTo == null && stackLayout == null) { FIT_LAST }
                    crop = crop.sub(step.left.toDouble(), step.top.toDouble(), step.right.toDouble(), step.bottom.toDouble())
                }
                is Step.Reframe -> {
                    require(fitTo == null && stackLayout == null) { FIT_LAST }
                    when (step.mode) {
                        ReframeMode.CROP -> crop = reframe(crop, curW(), curH(), step.aspect)
                        ReframeMode.SMART -> {
                            val bounds = crop
                            crop = reframe(crop, curW(), curH(), step.aspect)
                            smartBounds = bounds.takeIf { crop != bounds } // same aspect: nothing to move
                        }
                        ReframeMode.SMART_ZOOM -> {
                            val bounds = crop
                            val shaped = reframe(crop, curW(), curH(), step.aspect)
                            zoomFactor = step.zoom.toDouble().coerceIn(1.0, 2.0)
                            val m = (1 - 1 / zoomFactor) / 2
                            crop = shaped.sub(m, m, 1 - m, 1 - m)
                            smartBounds = bounds
                            facesOnly = true
                        }
                        ReframeMode.FIT, ReframeMode.FIT_BLUR -> fitTo = step
                        ReframeMode.GAMING -> {
                            val layout = step.layout ?: GamingLayout()
                            when {
                                // Already the target shape: a layout has nothing to rearrange.
                                sameAspect(curW() / curH(), step.aspect.ratio) -> Unit
                                // The gameplay window (or the crop window) can be moved by manual keyframes inside these bounds.
                                layout.stacks -> { stackLayout = layout; stackBounds = crop; stackAspect = step.aspect; smartBounds = crop }
                                layout.fill == GameplayFill.FIT_BLUR -> fitTo = step.copy(mode = ReframeMode.FIT_BLUR)
                                else -> {
                                    val bounds = crop
                                    crop = reframe(crop, curW(), curH(), step.aspect)
                                    smartBounds = bounds
                                }
                            }
                        }
                    }
                }
                is Step.Compress -> {
                    bitrate = minOfNullable(bitrate, step.videoBitrate)
                    maxResolution = minOfNullable(maxResolution, step.maxResolution)
                    targetSize = minOfNullable(targetSize, step.targetSizeBytes)
                    frameRate = minOfNullable(frameRate, step.maxFrameRate)
                }
                is Step.Convert -> {
                    step.videoMime?.let { videoMime = it }
                    step.audioMime?.let { audioMime = it }
                }
                is Step.ExtractAudio -> removeVideo = true
                else -> throw IllegalArgumentException("${step::class.simpleName} can't run in a Media3 pass")
            }
        }

        targetSize?.let { size ->
            val budget = videoBitrateForSize(size, durationMs, if (src.hasAudio) AUDIO_BITRATE else 0)
            if (!removeVideo && budget < MIN_VIDEO_BITRATE) {
                throw TargetSizeUnreachableException(size, durationMs, maxDurationForSize(size, src.hasAudio))
            }
            bitrate = minOfNullable(bitrate, budget.toInt())
            maxResolution = minOfNullable(maxResolution, resolutionForBitrate(bitrate!!))
            frameRate = minOfNullable(frameRate, SIZE_CAPPED_FRAME_RATE)
        }
        val reencodeAudio = targetSize != null && src.hasAudio

        // Picture size after cropping. In FIT modes the output is a canvas of the target aspect that
        // just contains the picture; then everything is scaled down (never up) so the output's short
        // side fits maxResolution.
        val w = curW() * zoomFactor
        val h = curH() * zoomFactor
        val fit = fitTo?.takeIf { !sameAspect(w / h, it.aspect.ratio) }
        val (canvasW, canvasH) = when {
            // Stacked layout: a canvas of the target shape whose short side is the picture's short side.
            stackAspect != null -> stackAspect!!.ratio.let { a -> if (a < 1) min(w, h) to min(w, h) / a else min(w, h) * a to min(w, h) }
            fit == null -> w to h
            w / h > fit.aspect.ratio -> w to w / fit.aspect.ratio // wider: bars top and bottom
            else -> h * fit.aspect.ratio to h                     // taller: bars left and right
        }
        val scale = maxResolution?.let { min(1.0, it / min(canvasW, canvasH)) } ?: 1.0
        val outW = even(canvasW * scale)
        val outH = even(canvasH * scale)
        val padding = fit?.let {
            Padding(it.mode, contentWidth = min(outW, (w * scale).roundToInt()), contentHeight = min(outH, (h * scale).roundToInt()))
        }

        val stack = stackLayout?.let { layout ->
            GamingGeometry.slots(layout, w, h, outW, outH).map { s ->
                val r = s.source
                Slot(stackBounds.sub(r.left, r.top, r.right, r.bottom), s.target)
            }
        }

        return RenderSpec(
            clip = clip,
            crop = if (stack != null) CropRect.FULL else crop,
            outputWidth = outW,
            outputHeight = outH,
            transformsFrame = stack != null || !crop.isFull || padding != null || outW != src.width || outH != src.height,
            padding = padding,
            smartBounds = smartBounds,
            smartFacesOnly = facesOnly,
            stack = stack,
            videoBitrate = bitrate,
            maxFrameRate = frameRate,
            reencodeAudio = reencodeAudio,
            audioBitrate = if (reencodeAudio) AUDIO_BITRATE else null,
            targetSizeBytes = targetSize,
            videoMime = videoMime,
            audioMime = audioMime,
            removeVideo = removeVideo,
            durationMs = durationMs,
        )
    }

    private const val FIT_LAST = "A fit reframe must be the last crop/reframe step"

    fun sameAspect(a: Double, b: Double) = abs(a / b - 1) <= ASPECT_TOLERANCE

    /**
     * Quality preview for a size cap, or null when there's nothing to warn about
     * (the clip gets at least [GOOD_VIDEO_BITRATE]).
     */
    fun sizeQualityHint(sizeBytes: Long, durationMs: Long, hasAudio: Boolean = true): SizeQualityHint? {
        if (durationMs <= 0) return null
        val audio = if (hasAudio) AUDIO_BITRATE else 0
        val budget = videoBitrateForSize(sizeBytes, durationMs, audio)
        if (budget >= GOOD_VIDEO_BITRATE) return null
        val goodMs = (sizeBytes * 8.0 * SIZE_HEADROOM / (GOOD_VIDEO_BITRATE + audio) * 1000).toLong()
        val resolution = if (budget < MIN_VIDEO_BITRATE) null else resolutionForBitrate(budget.toInt()) ?: 1080
        return SizeQualityHint(resolution, goodMs)
    }

    /** Centre-crop the current window to [aspect]. */
    fun reframe(crop: CropRect, curW: Double, curH: Double, aspect: AspectRatio): CropRect {
        val target = aspect.width.toDouble() / aspect.height
        val current = curW / curH
        return if (current > target) {
            val keep = target / current // fraction of current width to keep
            val m = (1 - keep) / 2
            crop.sub(m, 0.0, 1 - m, 1.0)
        } else {
            val keep = current / target
            val m = (1 - keep) / 2
            crop.sub(0.0, m, 1.0, 1 - m)
        }
    }

    fun videoBitrateForSize(sizeBytes: Long, durationMs: Long, audioBitrate: Int): Double {
        require(durationMs > 0) { "Unknown duration" }
        return sizeBytes * 8.0 * SIZE_HEADROOM / (durationMs / 1000.0) - audioBitrate
    }

    fun maxDurationForSize(sizeBytes: Long, hasAudio: Boolean): Long {
        val perSecond = MIN_VIDEO_BITRATE + if (hasAudio) AUDIO_BITRATE else 0
        return (sizeBytes * 8.0 * SIZE_HEADROOM / perSecond * 1000).toLong()
    }

    /**
     * After an export overshot [targetSizeBytes], work out the next video bitrate from what the encoder
     * actually produced: audio is treated as fixed, and the video request is scaled by the encoder's
     * measured overshoot. Returns null when even that can't fit at [MIN_VIDEO_BITRATE].
     */
    fun correctedVideoBitrate(
        targetSizeBytes: Long,
        durationMs: Long,
        requestedVideoBitrate: Int,
        measuredVideoBytes: Long,
        measuredAudioBytes: Long,
    ): Int? {
        val seconds = durationMs / 1000.0
        val actualVideoBps = measuredVideoBytes * 8 / seconds
        val overshoot = (actualVideoBps / requestedVideoBitrate).coerceAtLeast(1.0)
        val videoBudget = targetSizeBytes * 8.0 * SIZE_HEADROOM / seconds - measuredAudioBytes * 8 / seconds
        val next = videoBudget / overshoot
        return if (next < MIN_VIDEO_BITRATE) null else min(next, requestedVideoBitrate * 0.95).toInt()
    }

    /** Lower bitrates look better at lower resolutions; cap the short side accordingly. */
    fun resolutionForBitrate(bitrate: Int): Int? = when {
        bitrate < 700_000 -> 480
        bitrate < 1_500_000 -> 720
        else -> null
    }

    private fun even(x: Double) = max(2, (x.roundToInt() / 2) * 2)

    private fun <T : Comparable<T>> minOfNullable(a: T?, b: T?): T? = when {
        a == null -> b
        b == null -> a
        else -> minOf(a, b)
    }
}

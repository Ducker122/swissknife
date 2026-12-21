package com.swissknife.core.pipeline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Which engine runs a step. */
enum class EngineKind { MEDIA3, FFMPEG, VISION, SPEECH }

enum class Container { MP4, WEBM, MKV, MOV, GIF, M4A, MP3, WAV }

enum class AspectRatio(val width: Int, val height: Int) {
    PORTRAIT_9_16(9, 16), LANDSCAPE_16_9(16, 9), SQUARE_1_1(1, 1), PORTRAIT_4_5(4, 5);

    val ratio: Double get() = width.toDouble() / height
}

/** How [Step.Reframe] handles a source whose aspect ratio differs from the target. */
@Serializable
enum class ReframeMode {
    /** Fill the frame; cut off what doesn't fit (centre crop). */
    @SerialName("crop") CROP,

    /** Show the whole picture; pad with black bars. */
    @SerialName("fit") FIT,

    /** Show the whole picture over a blurred, zoomed-in copy of itself. */
    @SerialName("fit_blur") FIT_BLUR,

    /**
     * Crop that follows the subject (faces, else people) over time, with a calm camera path and
     * jumps at shot cuts. Needs an analysis pass before export (Pro).
     */
    @SerialName("smart") SMART,

    /**
     * Crop to the shape (if needed), then punch in by [Step.Reframe.zoom] and follow the speaker's
     * face with the same camera path as [SMART]; centred at that zoom when there is no face. Meant
     * for videos that already have the right shape (Pro).
     */
    @SerialName("smart_zoom") SMART_ZOOM,

    /**
     * Gaming layout for 9:16: centre crop, fit + blur, two picked regions stacked, or a facecam box
     * on top of the gameplay. Settings live in [Step.Reframe.layout] (Pro).
     */
    @SerialName("gaming") GAMING;

    /** Modes that fill the frame by cropping (static or moving). */
    val crops get() = this == CROP || this == SMART || this == SMART_ZOOM

    /** Modes whose crop moves over time and need the subject analysis. */
    val tracks get() = this == SMART || this == SMART_ZOOM
}

/** What goes behind a cut-out subject. */
@Serializable
enum class CutoutBackground {
    @SerialName("transparent") TRANSPARENT,
    @SerialName("colour") COLOUR,
    @SerialName("blur") BLUR,
}

/**
 * One operation in a [Job] or [Recipe]. Serialized polymorphically (`"type": "trim"` etc.)
 * so recipes stay human-readable and editable.
 */
@Serializable
sealed interface Step {
    /** Engine that executes this step. */
    val engine: EngineKind

    /** True if this step can be merged with neighbours into a single encode pass. */
    val fusable: Boolean get() = true

    /** Keep the segment [startMs, endMs). */
    @Serializable @SerialName("trim")
    data class Trim(val startMs: Long, val endMs: Long) : Step {
        init { require(startMs >= 0 && endMs > startMs) { "Invalid trim range $startMs..$endMs" } }
        override val engine get() = EngineKind.MEDIA3
    }

    /** Crop rectangle as fractions of the frame (0..1, origin top-left). */
    @Serializable @SerialName("crop")
    data class Crop(val left: Float, val top: Float, val right: Float, val bottom: Float) : Step {
        init { require(left in 0f..1f && right in 0f..1f && top in 0f..1f && bottom in 0f..1f && right > left && bottom > top) }
        override val engine get() = EngineKind.MEDIA3
    }

    /**
     * Change aspect ratio. [mode] decides between cropping and fitting with bars/blur. In CROP mode the
     * window is centred for now; with [trackSubject] it will follow the detected subject once
     * :engine:vision tracking lands (roadmap 4). FIT modes must be the last framing step of a pass.
     */
    @Serializable @SerialName("reframe")
    data class Reframe(
        val aspect: AspectRatio,
        val trackSubject: Boolean = true,
        val mode: ReframeMode = ReframeMode.CROP,
        /** Punch-in for [ReframeMode.SMART_ZOOM] (ignored by other modes). */
        val zoom: Float = DEFAULT_ZOOM,
        /** Layout for [ReframeMode.GAMING] (ignored by other modes); null = centre crop. */
        val layout: GamingLayout? = null,
    ) : Step {
        companion object {
            const val DEFAULT_ZOOM = 1.3f
            const val MIN_ZOOM = 1.2f
            const val MAX_ZOOM = 1.5f
        }

        override val engine get() = EngineKind.MEDIA3 // tracking analysis is precomputed by :engine:vision
    }

    /**
     * Re-encode within limits. All fields optional; when several Compress steps fuse into one pass
     * the strictest value of each wins.
     *
     * @param videoBitrate cap in bits/s
     * @param maxResolution cap on the frame's SHORT side in pixels (1080 = "1080p" for both 16:9 and 9:16)
     * @param targetSizeBytes cap on the output file size; the bitrate is derived from the clip duration
     * @param maxFrameRate cap in fps; higher-rate sources (e.g. 90-120 fps screen recordings) drop frames
     */
    @Serializable @SerialName("compress")
    data class Compress(
        val videoBitrate: Int? = null,
        val maxResolution: Int? = null,
        val targetSizeBytes: Long? = null,
        val maxFrameRate: Int? = null,
    ) : Step {
        init {
            require(videoBitrate == null || videoBitrate > 0)
            require(maxResolution == null || maxResolution >= 16)
            require(targetSizeBytes == null || targetSizeBytes > 0)
            require(maxFrameRate == null || maxFrameRate > 0)
        }
        override val engine get() = EngineKind.MEDIA3
    }

    /**
     * Change container and/or codecs. Null codecs mean "keep" (stream copy is possible).
     * Media3 only writes MP4/M4A; other containers need the FFmpeg engine.
     */
    @Serializable @SerialName("convert")
    data class Convert(val container: Container, val videoMime: String? = null, val audioMime: String? = null) : Step {
        val isContainerOnly get() = videoMime == null && audioMime == null
        override val engine get() = if (container in MEDIA3_CONTAINERS) EngineKind.MEDIA3 else EngineKind.FFMPEG

        companion object {
            val MEDIA3_CONTAINERS = setOf(Container.MP4, Container.M4A)
        }
    }

    @Serializable @SerialName("extract_audio")
    data class ExtractAudio(val container: Container = Container.M4A) : Step {
        override val engine get() = EngineKind.MEDIA3
    }

    /** Transcribe speech and add captions (burned in, or as a sidecar SRT). */
    @Serializable @SerialName("caption")
    data class Caption(val language: String? = null, val burnIn: Boolean = true) : Step {
        override val engine get() = EngineKind.SPEECH
        override val fusable get() = false
    }

    /**
     * Cut the subject out of a photo.
     *
     * @param hd guided-filter edge refinement at full resolution (Pro)
     * @param colour ARGB, used when [background] is [CutoutBackground.COLOUR]
     * @param engineId cutout engine id ("u2net", "mlkit"); null = the build's default. A recipe made with an
     *  engine this build lacks (ML Kit in the full build) falls back to the default.
     */
    @Serializable @SerialName("remove_bg")
    data class RemoveBg(
        val hd: Boolean = false,
        val background: CutoutBackground = CutoutBackground.TRANSPARENT,
        val colour: Int = WHITE,
        @SerialName("engine_id") val engineId: String? = null,
    ) : Step {
        companion object {
            const val WHITE = -0x1 // 0xFFFFFFFF
        }

        override val engine get() = EngineKind.VISION
        override val fusable get() = false
    }
}

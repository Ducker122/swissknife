package com.swissknife.core.pipeline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Which engine runs a step. */
enum class EngineKind { MEDIA3, FFMPEG, VISION, SPEECH }

enum class Container { MP4, WEBM, MKV, MOV, GIF, M4A, MP3, WAV }

enum class AspectRatio(val width: Int, val height: Int) {
    PORTRAIT_9_16(9, 16), LANDSCAPE_16_9(16, 9), SQUARE_1_1(1, 1), PORTRAIT_4_5(4, 5)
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

    /** Change aspect ratio; with [trackSubject] the crop window follows the detected subject. */
    @Serializable @SerialName("reframe")
    data class Reframe(val aspect: AspectRatio, val trackSubject: Boolean = true) : Step {
        override val engine get() = EngineKind.MEDIA3 // tracking analysis is precomputed by :engine:vision
    }

    /** Re-encode at a target video bitrate (bits/s) and optional max height. */
    @Serializable @SerialName("compress")
    data class Compress(val videoBitrate: Int? = null, val maxHeight: Int? = null) : Step {
        override val engine get() = EngineKind.MEDIA3
    }

    /** Change container and/or codecs. Null codecs mean "keep" → stream copy is possible. */
    @Serializable @SerialName("convert")
    data class Convert(val container: Container, val videoMime: String? = null, val audioMime: String? = null) : Step {
        val isContainerOnly get() = videoMime == null && audioMime == null && container != Container.GIF
        override val engine get() = if (container == Container.GIF || container == Container.WEBM) EngineKind.FFMPEG else EngineKind.MEDIA3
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

    @Serializable @SerialName("remove_bg")
    data class RemoveBg(val hd: Boolean = false) : Step {
        override val engine get() = EngineKind.VISION
        override val fusable get() = false
    }
}

package com.swissknife.app.ui.recipes

import com.swissknife.core.pipeline.AspectRatio
import com.swissknife.core.pipeline.CutoutBackground
import com.swissknife.core.pipeline.ExportPreset
import com.swissknife.core.pipeline.MediaKind
import com.swissknife.core.pipeline.Recipe
import com.swissknife.core.pipeline.ReframeMode
import com.swissknife.core.pipeline.Step
import java.util.Locale

/** Short title for a step in lists ("Trim", "Reframe 9:16"). */
val Step.title: String
    get() = when (this) {
        is Step.Trim -> "Trim"
        is Step.Crop -> "Crop"
        is Step.Reframe -> "Reframe ${aspect.label}"
        is Step.Compress -> "Compress"
        is Step.Convert -> "Format"
        is Step.ExtractAudio -> "Extract audio"
        is Step.Caption -> "Captions"
        is Step.RemoveBg -> "Remove background"
    }

/** One line with the step's values. */
val Step.detail: String
    get() = when (this) {
        is Step.Trim -> "${clock(startMs)} – ${clock(endMs)}"
        is Step.Crop -> "%.0f%%–%.0f%% × %.0f%%–%.0f%%".format(Locale.ROOT, left * 100, right * 100, top * 100, bottom * 100)
        is Step.Reframe -> when (mode) {
            ReframeMode.SMART_ZOOM -> "${mode.label} ${zoomLabel(zoom)}"
            ReframeMode.GAMING -> "${mode.label}: ${(layout ?: com.swissknife.core.pipeline.GamingLayout()).summary}"
            else -> mode.label
        }
        is Step.Compress -> listOfNotNull(
            maxResolution?.let { "up to ${it}p" },
            videoBitrate?.let { String.format(Locale.ROOT, "%.1f Mbps", it / 1_000_000.0) },
            targetSizeBytes?.let { String.format(Locale.ROOT, "max %.0f MB", it / 1_000_000.0) },
            maxFrameRate?.let { "$it fps" },
        ).joinToString(" · ").ifEmpty { "no limits" }
        is Step.Convert -> buildString {
            append(container.name)
            if (videoMime == ExportPreset.H264) append(" · H.264")
            if (audioMime == ExportPreset.AAC) append(" + AAC")
        }
        is Step.ExtractAudio -> container.name
        is Step.Caption -> language ?: "auto language"
        is Step.RemoveBg -> listOfNotNull(background.label, "HD edges".takeIf { hd }, engineId?.let(::engineLabel)).joinToString(" · ")
    }

val Recipe.summary: String get() = steps.joinToString(" → ") { it.title }

val Recipe.kindLabel: String
    get() = when (kind) {
        MediaKind.IMAGE -> "Photos"
        MediaKind.VIDEO -> "Videos"
        else -> "Can't run"
    }

val AspectRatio.label get() = "$width:$height"

fun zoomLabel(zoom: Float): String = String.format(Locale.ROOT, "%.2f×", zoom).replace("0×", "×")

val ReframeMode.label
    get() = when (this) {
        ReframeMode.CROP -> "Crop"
        ReframeMode.FIT -> "Fit"
        ReframeMode.FIT_BLUR -> "Fit + blur"
        ReframeMode.SMART -> "Smart crop"
        ReframeMode.SMART_ZOOM -> "Smart zoom"
        ReframeMode.GAMING -> "Gaming layout"
    }

val CutoutBackground.label
    get() = when (this) {
        CutoutBackground.TRANSPARENT -> "Transparent"
        CutoutBackground.COLOUR -> "Colour"
        CutoutBackground.BLUR -> "Blur"
    }

fun engineLabel(id: String) = when (id) {
    "u2net" -> "U²-Net"
    "mlkit" -> "ML Kit"
    else -> id
}

fun clock(ms: Long): String {
    val totalSec = ms / 1000
    return String.format(Locale.ROOT, "%d:%02d.%d", totalSec / 60, totalSec % 60, (ms % 1000) / 100)
}

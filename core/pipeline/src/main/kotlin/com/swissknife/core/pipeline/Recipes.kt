package com.swissknife.core.pipeline

/** Turns what the user set up in a tool into recipe steps, and names it. */
object Recipes {

    /** Ranges within this of the clip's ends count as "the whole clip". */
    const val WHOLE_CLIP_TOLERANCE_MS = 100L

    /**
     * The steps of a Trim & export result. A range covering the whole clip is left out, so the recipe
     * doesn't cut longer clips down to this clip's length; the preset (with its reframe mode) is kept.
     */
    fun fromTrim(
        startMs: Long,
        endMs: Long,
        durationMs: Long,
        preset: ExportPreset?,
        reframeMode: ReframeMode,
        zoom: Float = Step.Reframe.DEFAULT_ZOOM,
        layout: GamingLayout? = null,
    ): List<Step> = buildList {
        val whole = startMs <= WHOLE_CLIP_TOLERANCE_MS && endMs >= durationMs - WHOLE_CLIP_TOLERANCE_MS
        if (!whole) add(Step.Trim(startMs, endMs))
        preset?.let { addAll(it.steps(reframeMode, zoom, layout)) }
    }

    fun trimName(steps: List<Step>, preset: ExportPreset?): String =
        listOfNotNull("Trim".takeIf { steps.any { it is Step.Trim } }, preset?.label).joinToString(" + ").ifEmpty { "Trim" }

    fun cutoutName(step: Step.RemoveBg): String {
        val bg = when (step.background) {
            CutoutBackground.TRANSPARENT -> "transparent"
            CutoutBackground.COLOUR -> "colour"
            CutoutBackground.BLUR -> "blurred"
        }
        return "Cutout, $bg" + if (step.hd) " (HD)" else ""
    }
}

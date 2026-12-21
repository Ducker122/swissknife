package com.swissknife.core.pipeline

/**
 * Platform export targets. A preset expands into ordinary steps, so it fuses with whatever
 * comes before it (e.g. Trim) into a single Media3 encode.
 *
 * All presets output H.264 + AAC in MP4: the format every platform accepts without re-processing.
 * Values follow each platform's published upload recommendations; keep them conservative.
 */
enum class ExportPreset(
    val label: String,
    /** Reframe to this aspect; null keeps the source aspect. */
    val aspect: AspectRatio?,
    /** Cap on the short side in pixels. */
    val maxResolution: Int,
    val videoBitrate: Int,
    /** Hard file-size cap, if the platform has one we design around. */
    val maxSizeBytes: Long? = null,
    /** Frame-rate cap: 60 fps for the big platforms, 30 where the size budget is tight. */
    val maxFrameRate: Int = 60,
) {
    /** TikTok, Instagram Reels and YouTube Shorts share the same 1080x1920 vertical format. */
    VERTICAL_SHORT("TikTok / Reels / Shorts", AspectRatio.PORTRAIT_9_16, maxResolution = 1080, videoBitrate = 8_000_000),

    YOUTUBE("YouTube", AspectRatio.LANDSCAPE_16_9, maxResolution = 1080, videoBitrate = 10_000_000),

    /** X accepts landscape, square and portrait; keep the aspect, cap at 1080p and 512 MB. */
    X("X", aspect = null, maxResolution = 1080, videoBitrate = 6_000_000, maxSizeBytes = 512_000_000),

    /** WhatsApp's long-standing 16 MB video limit; 720p keeps quality sane at that size. */
    WHATSAPP("WhatsApp", aspect = null, maxResolution = 720, videoBitrate = 2_000_000, maxSizeBytes = 16_000_000, maxFrameRate = 30);

    /** @param reframeMode how to handle a source whose aspect differs from [aspect] (ignored if null). */
    fun steps(
        reframeMode: ReframeMode = ReframeMode.CROP,
        zoom: Float = Step.Reframe.DEFAULT_ZOOM,
        layout: GamingLayout? = null,
    ): List<Step> = listOfNotNull(
        aspect?.let {
            Step.Reframe(it, trackSubject = false, mode = reframeMode, zoom = zoom, layout = layout.takeIf { reframeMode == ReframeMode.GAMING })
        },
        Step.Compress(videoBitrate = videoBitrate, maxResolution = maxResolution, targetSizeBytes = maxSizeBytes, maxFrameRate = maxFrameRate),
        Step.Convert(Container.MP4, videoMime = H264, audioMime = AAC),
    )

    /** True when the source needs reframing for this preset, i.e. a [ReframeMode] choice matters. */
    fun needsReframe(sourceWidth: Int, sourceHeight: Int): Boolean =
        aspect != null && !RenderSpecResolver.sameAspect(sourceWidth.toDouble() / sourceHeight, aspect.ratio)

    companion object {
        const val H264 = "video/avc"
        const val AAC = "audio/mp4a-latm"
    }
}

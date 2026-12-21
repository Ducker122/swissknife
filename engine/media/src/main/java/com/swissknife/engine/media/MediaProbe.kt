package com.swissknife.engine.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.swissknife.core.pipeline.DisplayGeometry
import com.swissknife.core.pipeline.SourceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object MediaProbe {
    private const val TAG = "SwissKnife/Media3"

    /**
     * Size as displayed (pixel aspect ratio and rotation applied, see [DisplayGeometry]), duration
     * and audio presence. The video track's own format (MediaExtractor) is preferred for size,
     * rotation and pixel aspect; MediaMetadataRetriever fills in the rest and is logged next to it.
     */
    suspend fun probe(context: Context, uri: String): SourceInfo = withContext(Dispatchers.IO) {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, Uri.parse(uri))
            fun meta(key: Int) = r.extractMetadata(key)?.toIntOrNull()
            val track = trackFormat(context, uri)
            fun fmt(key: String) = track?.takeIf { it.containsKey(key) }?.getInteger(key)

            val codedW = fmt(MediaFormat.KEY_WIDTH) ?: meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: error("Not a video (no width)")
            val codedH = fmt(MediaFormat.KEY_HEIGHT) ?: meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: error("Not a video (no height)")
            val trackRotation = fmt(KEY_ROTATION)
            val metaRotation = meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            val rotation = DisplayGeometry.normaliseRotation(trackRotation ?: metaRotation ?: 0)
            val sarW = fmt(KEY_SAR_WIDTH)
            val sarH = fmt(KEY_SAR_HEIGHT)
            val par = if (sarW != null && sarH != null && sarW > 0 && sarH > 0) sarW.toDouble() / sarH else 1.0
            val display = DisplayGeometry.displaySize(codedW, codedH, rotation, par)
            val durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: error("Unknown duration")

            Log.i(
                TAG,
                "probe %s: coded %dx%d (retriever %sx%s), rotation %d (track %s, retriever %s), pixel aspect %s -> displayed %dx%d (%.3f), %d ms, %s".format(
                    Uri.parse(uri).lastPathSegment ?: "?", codedW, codedH,
                    meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                    rotation, trackRotation, metaRotation,
                    if (sarW != null) "$sarW:$sarH" else "square (not set)",
                    display.width, display.height, display.aspect, durationMs, track?.getString(MediaFormat.KEY_MIME),
                )
            )
            SourceInfo(
                width = display.width,
                height = display.height,
                durationMs = durationMs,
                hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
                rotation = rotation,
                pixelAspect = par,
            )
        } finally {
            r.release()
        }
    }

    private fun trackFormat(context: Context, uri: String): MediaFormat? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, Uri.parse(uri), null)
            (0 until ex.trackCount).map(ex::getTrackFormat).firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        } catch (e: Exception) {
            Log.w(TAG, "probe: MediaExtractor couldn't read the file (${e.message}); using the retriever only")
            null
        } finally {
            ex.release()
        }
    }

    /** MediaFormat.KEY_ROTATION / KEY_PIXEL_ASPECT_RATIO_* are API 30 constants; the extractor sets these keys earlier too. */
    private const val KEY_ROTATION = "rotation-degrees"
    private const val KEY_SAR_WIDTH = "sar-width"
    private const val KEY_SAR_HEIGHT = "sar-height"
}

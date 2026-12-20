package com.swissknife.engine.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.swissknife.core.pipeline.SourceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object MediaProbe {
    /** Size in display orientation (rotation applied), duration and audio presence. */
    suspend fun probe(context: Context, uri: String): SourceInfo = withContext(Dispatchers.IO) {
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
                durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    ?: error("Unknown duration"),
                hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes",
            )
        } finally {
            r.release()
        }
    }
}

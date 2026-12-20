package com.swissknife.core.pipeline

import kotlinx.serialization.Serializable

/** A reference to input media: a content:// / file:// URI string plus its MIME type if known. */
@Serializable
data class MediaRef(val uri: String, val mimeType: String? = null) {
    val kind: MediaKind get() = MediaKind.fromMime(mimeType)
}

enum class MediaKind {
    VIDEO, AUDIO, IMAGE, LINK, UNKNOWN;

    companion object {
        fun fromMime(mime: String?): MediaKind = when {
            mime == null -> UNKNOWN
            mime.startsWith("video/") -> VIDEO
            mime.startsWith("audio/") -> AUDIO
            mime.startsWith("image/") -> IMAGE
            mime == "text/plain" -> LINK
            else -> UNKNOWN
        }
    }
}

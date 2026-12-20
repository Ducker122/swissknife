package com.swissknife.core.pipeline

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/** Downloads URLs that point straight at a media file (e.g. https://host/clip.mp4). */
class DirectFileDownloader : Downloader {
    override val supportsSiteExtraction = false

    override fun canHandle(url: String): Boolean {
        val path = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme in setOf("http", "https") }?.path ?: return false
        return MEDIA_EXTENSIONS.any { path.endsWith(".$it", ignoreCase = true) }
    }

    override suspend fun download(url: String, destDir: File, onProgress: (Float) -> Unit): DownloadResult =
        withContext(Dispatchers.IO) {
            if (!canHandle(url)) throw UnsupportedUrlException(url)
            val conn = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                conn.connect()
                if (conn.responseCode !in 200..299) throw DownloadException("Download failed (HTTP ${conn.responseCode})")
                val name = URI(url).path.substringAfterLast('/').ifBlank { "download" }
                val out = File(destDir, name)
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    out.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress(done.toFloat() / total)
                        }
                    }
                }
                DownloadResult(out, conn.contentType)
            } finally {
                conn.disconnect()
            }
        }

    private companion object {
        val MEDIA_EXTENSIONS = listOf("mp4", "mov", "mkv", "webm", "m4a", "mp3", "wav", "ogg", "gif", "jpg", "jpeg", "png", "webp")
    }
}

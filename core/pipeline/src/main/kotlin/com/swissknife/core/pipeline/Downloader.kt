package com.swissknife.core.pipeline

import java.io.File

/**
 * Fetches remote media. The `store` flavor binds [DirectFileDownloader] (plain file URLs only);
 * the `full` flavor binds the yt-dlp implementation from :feature:download.
 */
interface Downloader {
    /** True if this implementation can extract media from site pages (not just direct file links). */
    val supportsSiteExtraction: Boolean

    fun canHandle(url: String): Boolean

    /** @throws DownloadException with a user-facing message when the URL can't be fetched. */
    suspend fun download(url: String, destDir: File, onProgress: (Float) -> Unit = {}): DownloadResult
}

data class DownloadResult(val file: File, val mimeType: String?, val title: String? = null)

/** Base for download failures; [message] is safe to show to the user. */
open class DownloadException(message: String, cause: Throwable? = null) : Exception(message, cause)

class UnsupportedUrlException(url: String) : DownloadException("This build can't download $url")

/** The URL is valid but the feature needed for it isn't built yet. */
class DownloadNotSupportedYetException(what: String) : DownloadException("$what isn't supported yet")

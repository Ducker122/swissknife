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

    suspend fun download(url: String, destDir: File, onProgress: (Float) -> Unit = {}): DownloadResult
}

data class DownloadResult(val file: File, val mimeType: String?, val title: String? = null)

class UnsupportedUrlException(url: String) : Exception("Can't download $url with this build")

package com.swissknife.feature.download

import android.content.Context
import com.swissknife.core.pipeline.DirectFileDownloader
import com.swissknife.core.pipeline.DownloadNotSupportedYetException
import com.swissknife.core.pipeline.DownloadResult
import com.swissknife.core.pipeline.Downloader
import com.swissknife.core.pipeline.UnsupportedUrlException
import java.io.File

/**
 * `full`-flavor downloader. Direct media links work today; site extraction via yt-dlp
 * (youtubedl-android) is roadmap step 5. Until then site links fail with a readable message.
 */
class YtDlpDownloader(@Suppress("unused") private val context: Context) : Downloader {
    private val direct = DirectFileDownloader()

    /** Flip to true when yt-dlp is bundled (roadmap 5). */
    override val supportsSiteExtraction = false

    override fun canHandle(url: String) = url.startsWith("http://") || url.startsWith("https://")

    override suspend fun download(url: String, destDir: File, onProgress: (Float) -> Unit): DownloadResult {
        if (!canHandle(url)) throw UnsupportedUrlException(url)
        if (direct.canHandle(url)) return direct.download(url, destDir, onProgress)
        throw DownloadNotSupportedYetException("Downloading from websites")
    }
}

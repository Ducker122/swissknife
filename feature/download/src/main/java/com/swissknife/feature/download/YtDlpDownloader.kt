package com.swissknife.feature.download

import android.content.Context
import com.swissknife.core.pipeline.DirectFileDownloader
import com.swissknife.core.pipeline.DownloadResult
import com.swissknife.core.pipeline.Downloader
import java.io.File

/**
 * `full`-flavor downloader. Direct media links work today; site extraction via yt-dlp
 * (youtubedl-android) is roadmap step 5.
 */
class YtDlpDownloader(private val context: Context) : Downloader {
    private val direct = DirectFileDownloader()

    override val supportsSiteExtraction = true

    override fun canHandle(url: String) = url.startsWith("http://") || url.startsWith("https://")

    override suspend fun download(url: String, destDir: File, onProgress: (Float) -> Unit): DownloadResult {
        if (direct.canHandle(url)) return direct.download(url, destDir, onProgress)
        TODO("yt-dlp extraction (roadmap 5)")
    }
}

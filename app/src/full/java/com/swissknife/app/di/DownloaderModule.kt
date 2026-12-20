package com.swissknife.app.di

import android.content.Context
import com.swissknife.core.pipeline.Downloader
import com.swissknife.feature.download.YtDlpDownloader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Off-store build: yt-dlp backed downloader (falls back to direct links). */
@Module
@InstallIn(SingletonComponent::class)
object DownloaderModule {
    @Provides @Singleton
    fun downloader(@ApplicationContext context: Context): Downloader = YtDlpDownloader(context)
}

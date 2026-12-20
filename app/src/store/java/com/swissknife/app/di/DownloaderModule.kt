package com.swissknife.app.di

import com.swissknife.core.pipeline.DirectFileDownloader
import com.swissknife.core.pipeline.Downloader
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Play build: direct media-file links only. No site extraction, no downloaded code. */
@Module
@InstallIn(SingletonComponent::class)
object DownloaderModule {
    @Provides @Singleton
    fun downloader(): Downloader = DirectFileDownloader()
}

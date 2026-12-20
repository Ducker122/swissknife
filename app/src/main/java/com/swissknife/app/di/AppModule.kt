package com.swissknife.app.di

import android.content.Context
import com.swissknife.core.pipeline.Downloader
import com.swissknife.core.pipeline.ToolRouter
import com.swissknife.engine.media.Media3Engine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides @Singleton
    fun media3Engine(@ApplicationContext context: Context) = Media3Engine(context)

    @Provides @Singleton
    fun toolRouter(downloader: Downloader) = ToolRouter(downloader)
}

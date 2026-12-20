package com.swissknife.app.di

import android.content.Context
import com.swissknife.app.cutout.MlKitCutoutEngine
import com.swissknife.engine.vision.CutoutEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Singleton

/** Store flavor: adds ML Kit next to U²-Net so the two can be compared on the same photo. */
@Module
@InstallIn(SingletonComponent::class)
object StoreVisionModule {
    @Provides @IntoSet @Singleton
    fun mlKit(@ApplicationContext context: Context): CutoutEngine = MlKitCutoutEngine(context)
}

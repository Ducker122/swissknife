package com.swissknife.app.di

import android.content.Context
import com.swissknife.app.cutout.Entitlements
import com.swissknife.engine.vision.CutoutEngine
import com.swissknife.engine.vision.ModelStore
import com.swissknife.engine.vision.U2NetEngine
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object VisionModule {

    @Provides @Singleton
    fun modelStore(@ApplicationContext context: Context) = ModelStore(File(context.filesDir, "models"))

    /** U²-Net is in both flavors; the store flavor adds ML Kit to this set (StoreVisionModule). */
    @Provides @IntoSet @Singleton
    fun u2net(store: ModelStore): CutoutEngine = U2NetEngine(store)

    // TODO(Pro unlock): back this with Play Billing (store) / always-on (full). Always Pro for now.
    @Provides @Singleton
    fun entitlements(): Entitlements = object : Entitlements {
        override val isPro = true
    }
}

package com.swissknife.app.cutout

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** What the one-time Pro unlock gives. */
interface Entitlements {
    val isPro: Boolean
}

/** Background-removal preferences (Settings screen and the cutout screen share them). */
@Singleton
class CutoutSettings @Inject constructor(
    @ApplicationContext context: Context,
    private val entitlements: Entitlements,
) {
    private val prefs = context.getSharedPreferences("cutout", Context.MODE_PRIVATE)

    private val _hd = MutableStateFlow(prefs.getBoolean(KEY_HD, false))

    /** The user's HD-cutout switch. Only takes effect with Pro, see [hdActive]. */
    val hd: StateFlow<Boolean> = _hd.asStateFlow()

    val hdAvailable: Boolean get() = entitlements.isPro

    fun hdActive(): Boolean = _hd.value && entitlements.isPro

    fun setHd(on: Boolean) {
        prefs.edit().putBoolean(KEY_HD, on).apply()
        _hd.value = on
    }

    /** The engine the user last picked, or null to use the build's default (see [CutoutEngines]). */
    var engineId: String?
        get() = prefs.getString(KEY_ENGINE, null)
        set(value) = prefs.edit().putString(KEY_ENGINE, value).apply()

    companion object {
        private const val KEY_HD = "hd"

        // "engine" held the choice while U²-Net was the default everywhere; a new key lets the store
        // build's new default (ML Kit) apply once to existing installs.
        private const val KEY_ENGINE = "engine_choice"
    }
}

/** The engines in this build, the build's default first. */
@Singleton
class CutoutEngines @Inject constructor(
    engines: Set<@JvmSuppressWildcards com.swissknife.engine.vision.CutoutEngine>,
    private val settings: CutoutSettings,
) {
    val all = engines.sortedWith(compareBy({ !it.preferredDefault }, { it.id }))

    val default get() = all.first()

    /** [id] if this build has it, else the default (e.g. an ML Kit recipe run in the full build). */
    fun resolve(id: String?) = all.firstOrNull { it.id == id } ?: default

    /** What the cutout screen opens with: the user's last pick, else the default. */
    fun current() = resolve(settings.engineId)
}

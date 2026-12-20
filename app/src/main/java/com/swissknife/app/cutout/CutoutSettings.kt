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

    var engineId: String
        get() = prefs.getString(KEY_ENGINE, null) ?: DEFAULT_ENGINE
        set(value) = prefs.edit().putString(KEY_ENGINE, value).apply()

    companion object {
        private const val KEY_HD = "hd"
        private const val KEY_ENGINE = "engine"
        const val DEFAULT_ENGINE = "u2net"
    }
}

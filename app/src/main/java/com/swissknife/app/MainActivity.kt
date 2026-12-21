package com.swissknife.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.swissknife.app.ui.cutout.CutoutScreen
import com.swissknife.app.ui.settings.SettingsScreen
import com.swissknife.app.ui.home.HomeScreen
import com.swissknife.app.ui.picker.ToolPickerScreen
import com.swissknife.app.ui.theme.SwissKnifeTheme
import com.swissknife.app.ui.trim.TrimScreen
import com.swissknife.core.pipeline.Tool
import com.swissknife.core.pipeline.ToolRouter
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var router: ToolRouter

    /** Survives rotation; plain activity fields would be reset when the activity is recreated. */
    private val main: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only a fresh launch carries a new share; after rotation the intent is the old one.
        if (savedInstanceState == null) handle(intent)

        setContent {
            SwissKnifeTheme {
                val session by main.session.collectAsStateWithLifecycle()
                var settingsOpen by rememberSaveable { mutableStateOf(false) }
                val openSettings = { settingsOpen = true }
                val media = session.media
                when {
                    settingsOpen -> SettingsScreen(onBack = { settingsOpen = false })
                    media == null -> HomeScreen(onPicked = main::open, onOpenSettings = openSettings)
                    session.tool == Tool.TRIM -> TrimScreen(
                        input = media, session = session.id, onBack = main::backToPicker, onDone = main::close,
                    )
                    session.tool == Tool.REMOVE_BG -> CutoutScreen(
                        input = media, session = session.id, onBack = main::backToPicker, onDone = main::close, onOpenSettings = openSettings,
                    )
                    else -> ToolPickerScreen(
                        media = media, tools = router.suggest(media), onTool = main::chooseTool, onBack = main::close,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        ShareIntake.parse(intent, contentResolver).firstOrNull()?.let(main::open)
    }
}

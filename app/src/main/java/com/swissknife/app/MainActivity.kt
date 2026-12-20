package com.swissknife.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.swissknife.app.ui.home.HomeScreen
import com.swissknife.app.ui.theme.SwissKnifeTheme
import com.swissknife.app.ui.trim.TrimScreen
import com.swissknife.core.pipeline.MediaKind
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Tool
import com.swissknife.core.pipeline.ToolRouter
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var router: ToolRouter

    /** Media currently being worked on, plus the tool the user picked. */
    private var current by mutableStateOf<MediaRef?>(null)
    private var tool by mutableStateOf<Tool?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)

        setContent {
            SwissKnifeTheme {
                val media = current
                if (media != null && tool == Tool.TRIM) {
                    TrimScreen(input = media, onDone = { tool = null; current = null })
                } else {
                    HomeScreen(
                        shared = media,
                        suggestions = media?.let(router::suggest).orEmpty(),
                        onPicked = { picked -> current = picked; tool = null },
                        onTool = { tool = it },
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
        val first = ShareIntake.parse(intent, contentResolver).firstOrNull() ?: return
        current = first
        // Single obvious tool for video in phase 1: jump straight in.
        tool = if (first.kind == MediaKind.VIDEO) Tool.TRIM else null
    }
}

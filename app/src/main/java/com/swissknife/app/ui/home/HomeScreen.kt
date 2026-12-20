package com.swissknife.app.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.swissknife.app.ShareIntake.toRef
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Tool

/** Tools that are wired up end to end. Others show as "coming soon". */
private val AVAILABLE = setOf(Tool.TRIM)

@Composable
fun HomeScreen(
    shared: MediaRef?,
    suggestions: List<Tool>,
    onPicked: (MediaRef) -> Unit,
    onTool: (Tool) -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let { onPicked(it.toRef(resolver, "video/*")) }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("SwissKnife", style = MaterialTheme.typography.headlineMedium)
            if (shared == null) {
                Text("Share a video, image, audio file or link into the app, or pick a video.")
            } else {
                Text(shared.uri, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                if (suggestions.isEmpty()) Text("Nothing in this build can handle that yet.")
                suggestions.forEach { tool ->
                    val ready = tool in AVAILABLE
                    OutlinedButton(onClick = { onTool(tool) }, enabled = ready, modifier = Modifier.fillMaxWidth()) {
                        Text(tool.label + if (ready) "" else " (coming soon)")
                    }
                }
            }
            Button(
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Pick a video") }
        }
    }
}

private val Tool.label get() = name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }

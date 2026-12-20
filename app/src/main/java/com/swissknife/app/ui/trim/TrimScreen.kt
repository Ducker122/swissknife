package com.swissknife.app.ui.trim

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swissknife.app.ui.trim.TrimUiState.Phase
import com.swissknife.core.pipeline.ExportPreset
import com.swissknife.core.pipeline.MediaRef

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimScreen(input: MediaRef, onDone: () -> Unit, vm: TrimViewModel = hiltViewModel(key = input.uri)) {
    LaunchedEffect(input) { vm.load(input) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    BackHandler(onBack = onDone)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Trim") },
                navigationIcon = {
                    IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(24.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.phase) {
                Phase.LOADING -> CircularProgressIndicator()
                Phase.ERROR -> {
                    Text(state.error ?: "Something went wrong", color = MaterialTheme.colorScheme.error)
                    if (state.durationMs > 0) OutlinedButton(onClick = vm::retry) { Text("Back to editing") }
                }
                Phase.READY, Phase.EXPORTING -> {
                    val total = state.durationMs.toFloat().coerceAtLeast(1f)
                    RangeSlider(
                        value = state.startMs.toFloat()..state.endMs.toFloat(),
                        onValueChange = { r -> vm.setRange(r.start.toLong(), r.endInclusive.toLong()) },
                        valueRange = 0f..total,
                        enabled = state.phase == Phase.READY,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(formatMs(state.startMs))
                        Text("Length ${formatMs(state.endMs - state.startMs)}")
                        Text(formatMs(state.endMs))
                    }
                    Text("Export for", style = MaterialTheme.typography.titleSmall)
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val ready = state.phase == Phase.READY
                        FilterChip(selected = state.preset == null, onClick = { vm.setPreset(null) }, label = { Text("Original") }, enabled = ready)
                        ExportPreset.entries.forEach { p ->
                            FilterChip(selected = state.preset == p, onClick = { vm.setPreset(p) }, label = { Text(p.label) }, enabled = ready)
                        }
                    }
                    state.preset?.let { Text(it.summary, style = MaterialTheme.typography.bodySmall) }
                    if (state.phase == Phase.EXPORTING) {
                        LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                    } else {
                        Button(onClick = vm::export, modifier = Modifier.fillMaxWidth()) {
                            Text(if (state.preset == null) "Trim & save" else "Trim & export")
                        }
                    }
                }
                Phase.DONE -> {
                    Text("Saved to Movies/SwissKnife" + (state.outputBytes?.let { " (%.1f MB)".format(it / 1_000_000.0) } ?: ""))
                    state.output?.let { uri ->
                        Button(onClick = {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            )
                        }) { Text("Open") }
                    }
                    OutlinedButton(onClick = onDone) { Text("Done") }
                }
            }
        }
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = ms / 1000
    return "%d:%02d.%d".format(totalSec / 60, totalSec % 60, (ms % 1000) / 100)
}

private val ExportPreset.summary: String
    get() = buildString {
        append(aspect?.let { "${it.width}:${it.height}, " } ?: "keeps aspect, ")
        append("up to ${maxResolution}p, H.264")
        maxSizeBytes?.let { append(", max %.0f MB".format(it / 1_000_000.0)) }
    }

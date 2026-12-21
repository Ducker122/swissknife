package com.swissknife.app.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swissknife.app.cutout.CutoutModelManager
import com.swissknife.app.cutout.CutoutSettings
import com.swissknife.app.cutout.ModelState
import com.swissknife.app.ui.cutout.CutoutViewModel.Companion.mb
import com.swissknife.engine.vision.CutoutEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    val models: CutoutModelManager,
    val settings: CutoutSettings,
    engines: Set<@JvmSuppressWildcards CutoutEngine>,
) : ViewModel() {
    /** Engines whose model is managed elsewhere (ML Kit via Play services), store build only. */
    val externalEngines = engines.filter { it.requiredModels.isEmpty() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { vm.models.refresh() }
    val model by vm.models.state.collectAsStateWithLifecycle()
    val hd by vm.settings.hd.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                "Background removal",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp, top = 8.dp),
            )

            ListItem(
                headlineContent = { Text("U²-Net model") },
                supportingContent = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        when (val s = model) {
                            is ModelState.Installed -> Text("Downloaded · ${mb(s.totalBytes)} · works offline")
                            is ModelState.Missing -> Text("Not downloaded · ${mb(s.totalBytes)} · downloaded on first use")
                            is ModelState.Downloading -> {
                                Text("Downloading ${mb(s.done)} of ${mb(s.totalBytes)}")
                                LinearProgressIndicator(progress = { s.done.toFloat() / s.totalBytes }, Modifier.fillMaxWidth())
                            }
                            is ModelState.Failed -> Text(s.message, color = MaterialTheme.colorScheme.error)
                        }
                        Text("U²-Net (int8) plus the small U²-Netp fallback", style = MaterialTheme.typography.bodySmall)
                    }
                },
                trailingContent = {
                    when (model) {
                        is ModelState.Installed -> OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
                        is ModelState.Downloading -> TextButton(onClick = vm.models::cancel) { Text("Cancel") }
                        else -> OutlinedButton(onClick = vm.models::download) { Text("Download") }
                    }
                },
            )

            ListItem(
                headlineContent = { Text("HD cutout  ·  Pro") },
                supportingContent = {
                    Text(
                        "Refines the edge at full resolution with a guided filter, so hair and fine detail follow the " +
                            "photo instead of the model's 320 px mask. Takes a little longer to save.",
                    )
                },
                trailingContent = {
                    Switch(checked = hd, onCheckedChange = vm.settings::setHd, enabled = vm.settings.hdAvailable)
                },
            )

            vm.externalEngines.forEach { engine ->
                ListItem(
                    headlineContent = { Text("${engine.label} engine") },
                    supportingContent = { Text("${engine.note}. Its model is downloaded and updated by Google Play services.") },
                )
            }

            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(
                "Licences",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp),
            )
            Text(
                "SwissKnife is free software under the GNU GPL v3.\n" +
                    "U²-Net and U²-Netp: Xuebin Qin et al., code under the Apache License 2.0 " +
                    "(github.com/xuebinqin/U-2-Net).\n" +
                    "Smart crop: MediaPipe BlazeFace (short range) and EfficientDet-Lite0 models, " +
                    "Google, Apache License 2.0.\n" +
                    "LiteRT and Media3: Google, Apache License 2.0.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete the model?") },
            text = { Text("This frees ${mb(model.totalBytes)}. It will be downloaded again the next time you remove a background.") },
            confirmButton = {
                TextButton(onClick = { vm.models.delete(); confirmDelete = false }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

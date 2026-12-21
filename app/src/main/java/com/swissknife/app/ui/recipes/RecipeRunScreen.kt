package com.swissknife.app.ui.recipes

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swissknife.app.ui.cutout.ModelDownloadCard
import com.swissknife.app.ui.recipes.RecipeRunUi.Phase
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.tool.toolViewModel

/** One tap on a recipe in the tool picker lands here: it runs, then offers Open / Done. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecipeRunScreen(args: ToolArgs, onBack: () -> Unit, onDone: () -> Unit) {
    val vm: RecipeRunViewModel = toolViewModel(args)
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(ui.recipe?.name ?: "Recipe", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(horizontal = 24.dp, vertical = 8.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ui.recipe?.let { recipe ->
                recipe.steps.forEach { step ->
                    Column {
                        Text(step.title, style = MaterialTheme.typography.titleSmall)
                        Text(step.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            when (ui.phase) {
                Phase.NEEDS_MODEL -> ModelDownloadCard(ui.model, vm::downloadModel, vm::cancelDownload)
                Phase.RUNNING -> {
                    Text("Running…", style = MaterialTheme.typography.titleMedium)
                    LinearProgressIndicator(progress = { ui.progress }, Modifier.fillMaxWidth())
                    Text("${(ui.progress * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
                Phase.DONE -> {
                    val out = ui.output
                    Text("Done", style = MaterialTheme.typography.titleMedium)
                    out?.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            out ?: return@Button
                            try {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(out.uri), out.mimeType)
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                )
                            } catch (_: ActivityNotFoundException) {
                            }
                        }) { Text("Open") }
                        OutlinedButton(onClick = onDone) { Text("Done") }
                    }
                }
                Phase.ERROR -> {
                    Text(ui.error ?: "Something went wrong", color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ui.recipe != null) Button(onClick = vm::retry) { Text("Try again") }
                        OutlinedButton(onClick = onBack) { Text("Back") }
                    }
                }
            }
        }
    }
}

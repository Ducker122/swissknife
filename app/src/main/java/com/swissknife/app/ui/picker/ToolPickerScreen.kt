package com.swissknife.app.ui.picker

import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.swissknife.app.ui.IMPLEMENTED_TOOLS
import com.swissknife.app.ui.description
import com.swissknife.app.ui.label
import com.swissknife.app.ui.recipes.summary
import com.swissknife.core.pipeline.Recipe
import com.swissknife.core.pipeline.MediaKind
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Tool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "What do you want to do?": every shared or picked item lands here; one tap opens a tool. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolPickerScreen(
    media: MediaRef,
    tools: List<Tool>,
    recipes: List<Recipe>,
    onTool: (Tool) -> Unit,
    onRecipe: (Recipe) -> Unit,
    onManageRecipes: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val resolver = LocalContext.current.contentResolver
    val isFile = media.kind != MediaKind.LINK
    var name by remember(media) { mutableStateOf<String?>(null) }
    var thumb by remember(media) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(media) {
        if (!isFile) {
            name = media.uri
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(media.uri)
            name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
            thumb = runCatching { resolver.loadThumbnail(uri, Size(256, 256), null) }.getOrNull()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("What do you want to do?") },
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
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                thumb?.let {
                    Image(
                        it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(72.dp).clip(RoundedCornerShape(12.dp)),
                    )
                }
                Column {
                    Text(name ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 2)
                    Text(media.kind.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (recipes.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Your recipes", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onManageRecipes) { Text("Manage") }
                }
                recipes.forEach { recipe ->
                    Card(
                        onClick = { onRecipe(recipe) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(recipe.name, style = MaterialTheme.typography.titleMedium)
                                Text(recipe.summary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                Text("Tools", style = MaterialTheme.typography.titleSmall)
            }
            if (tools.isEmpty()) {
                Text("Nothing in this build can handle this yet.", style = MaterialTheme.typography.bodyLarge)
            }
            tools.forEach { tool ->
                val ready = tool in IMPLEMENTED_TOOLS
                Card(
                    onClick = { onTool(tool) },
                    enabled = ready,
                    modifier = Modifier.fillMaxWidth().alpha(if (ready) 1f else 0.5f),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(tool.label + if (ready) "" else "  ·  Coming soon", style = MaterialTheme.typography.titleMedium)
                        Text(tool.description, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

private val MediaKind.label
    get() = when (this) {
        MediaKind.VIDEO -> "Video"
        MediaKind.IMAGE -> "Image"
        MediaKind.AUDIO -> "Audio"
        MediaKind.LINK -> "Link"
        MediaKind.UNKNOWN -> "File"
    }

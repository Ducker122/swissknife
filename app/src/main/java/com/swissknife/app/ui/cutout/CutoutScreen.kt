package com.swissknife.app.ui.cutout

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.FilledTonalButton
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swissknife.app.cutout.ModelState
import com.swissknife.app.ui.recipes.SaveRecipeButton
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.tool.toolViewModel
import com.swissknife.core.pipeline.Recipes
import com.swissknife.engine.vision.BrushMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CutoutScreen(
    args: ToolArgs,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onOpenSettings: () -> Unit,
    onManageRecipes: () -> Unit,
) {
    val vm: CutoutViewModel = toolViewModel(args)
    val ui by vm.ui.collectAsStateWithLifecycle()
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Remove background") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                },
            )
        },
    ) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp)) {
            // In landscape the controls are taller than the screen, so they go beside the photo
            // (scrolling on their own) instead of below it, where they left the photo no room.
            val fullWidth = maxWidth
            val fullHeight = maxHeight
            if (fullWidth > fullHeight) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.weight(1f).fillMaxHeight().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        CutoutArea(ui, vm)
                    }
                    Column(
                        Modifier.width(minOf(360.dp, fullWidth * 0.45f)).fillMaxHeight().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        EngineRow(ui, vm)
                        PhaseControls(ui, vm, onDone, onManageRecipes, scrolls = false)
                        Spacer(Modifier.size(8.dp))
                    }
                }
            } else {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EngineRow(ui, vm)
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CutoutArea(ui, vm) }
                    // Capped so the photo always keeps at least half the screen.
                    Box(Modifier.heightIn(max = fullHeight * 0.5f)) { PhaseControls(ui, vm, onDone, onManageRecipes, scrolls = true) }
                    Spacer(Modifier.size(8.dp))
                }
            }
        }
    }
}

@Composable
private fun EngineRow(ui: CutoutUi, vm: CutoutViewModel) {
    if (ui.engines.size <= 1 || ui.phase == CutoutPhase.SAVED) return
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        ui.engines.forEachIndexed { i, e ->
            SegmentedButton(
                selected = e.id == ui.engineId,
                onClick = { vm.setEngine(e.id) },
                enabled = ui.phase == CutoutPhase.EDITING || ui.phase == CutoutPhase.NEEDS_MODEL || ui.phase == CutoutPhase.ERROR,
                shape = SegmentedButtonDefaults.itemShape(i, ui.engines.size),
            ) { Text(e.label) }
        }
    }
}

@Composable
private fun BoxScope.CutoutArea(ui: CutoutUi, vm: CutoutViewModel) {
    when (ui.phase) {
        CutoutPhase.LOADING -> Busy("Opening photo…")
        CutoutPhase.NEEDS_MODEL -> ModelDownloadCard(ui.model, vm::downloadModel, vm::cancelDownload)
        CutoutPhase.SEGMENTING -> {
            ui.original?.let { CutoutCanvas(it, transparent = false, frame = 0, dim = true) }
            Busy("Finding the subject…")
        }
        CutoutPhase.ERROR -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(ui.error ?: "Something went wrong", color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.size(8.dp))
            Button(onClick = vm::retry) { Text("Try again") }
        }
        else -> ui.preview?.let { preview ->
            val view by vm.view.collectAsStateWithLifecycle()
            val editing = ui.phase == CutoutPhase.EDITING
            CutoutCanvas(
                bitmap = preview,
                transparent = ui.bg == BgChoice.TRANSPARENT,
                frame = ui.frame,
                view = view,
                detail = ui.detail,
                interactive = editing,
                brush = if (ui.brushOn && editing) ui.brushSize else null,
                onView = vm::setView,
                onResetView = vm::resetView,
                onDetail = vm::requestDetail,
                onStrokeStart = vm::strokeStart,
                onStrokeMove = vm::strokeMove,
                onStrokeEnd = vm::strokeEnd,
                onStrokeCancel = vm::strokeCancel,
                onUndo = vm::undo,
            )
            if (view.zoomed && editing) {
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        String.format(java.util.Locale.ROOT, "%.1f×", view.scale),
                        Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    FilledTonalButton(onClick = vm::resetView, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Fit") }
                }
            }
            if (ui.phase == CutoutPhase.SAVING) Busy("Saving full resolution…")
        }
    }
}

/** The brush diameter in photo pixels: it shrinks as you zoom in, since the circle keeps its size on screen. */
@Composable
private fun BrushPixels(ui: CutoutUi, vm: CutoutViewModel) {
    val view by vm.view.collectAsStateWithLifecycle()
    val px = (2 * view.brushRadius(ui.brushSize) * ui.sourceSide).toInt().coerceAtLeast(1)
    Text("Ø $px px", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(64.dp))
}

@Composable
private fun PhaseControls(ui: CutoutUi, vm: CutoutViewModel, onDone: () -> Unit, onManageRecipes: () -> Unit, scrolls: Boolean) {
    when (ui.phase) {
        CutoutPhase.EDITING -> EditControls(ui, vm, scrolls)
        CutoutPhase.SAVED -> Column(
            if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SavedControls(ui, vm::editAgain, onDone)
            val step = vm.recipeStep()
            SaveRecipeButton(
                resultKey = ui.saved.toString(),
                defaultName = Recipes.cutoutName(step),
                steps = listOf(step),
                forWhat = "a photo",
                onManageRecipes = onManageRecipes,
            )
        }
        else -> ui.stats?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun Busy(label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
        Spacer(Modifier.size(8.dp))
        Text(label, Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)).padding(4.dp))
    }
}

@Composable
internal fun ModelDownloadCard(state: ModelState?, onDownload: () -> Unit, onCancel: () -> Unit) {
    val total = state?.totalBytes ?: 0L
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("One-time download", style = MaterialTheme.typography.titleMedium)
            Text(
                "Background removal runs on your phone with the U²-Net model (${CutoutViewModel.mb(total)}). " +
                    "It's downloaded once from GitHub and checked before use; after that it works offline.",
            )
            when (state) {
                is ModelState.Downloading -> {
                    LinearProgressIndicator(progress = { if (total > 0) state.done.toFloat() / total else 0f }, Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${CutoutViewModel.mb(state.done)} of ${CutoutViewModel.mb(total)}", Modifier.weight(1f))
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
                is ModelState.Failed -> {
                    Text(state.message, color = MaterialTheme.colorScheme.error)
                    Button(onClick = onDownload, Modifier.fillMaxWidth()) { Text("Try again") }
                }
                else -> Button(onClick = onDownload, Modifier.fillMaxWidth()) { Text("Download ${CutoutViewModel.mb(total)}") }
            }
        }
    }
}

@Composable
private fun EditControls(ui: CutoutUi, vm: CutoutViewModel, scrolls: Boolean) {
    Column(
        if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ui.stats?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("HD edges" + if (ui.hdAvailable) "  ·  Pro" else "  ·  Pro only")
                Text("Refine the edge at full resolution", style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = ui.hd, onCheckedChange = vm::setHd, enabled = ui.hdAvailable)
        }

        Text("Background", style = MaterialTheme.typography.labelLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val options = listOf(BgChoice.TRANSPARENT to "Transparent", BgChoice.COLOUR to "Colour", BgChoice.BLUR to "Blur")
            options.forEachIndexed { i, (bg, label) ->
                SegmentedButton(
                    selected = ui.bg == bg,
                    onClick = { vm.setBackground(bg) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(label) }
            }
        }
        if (ui.bg == BgChoice.COLOUR) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SWATCHES.forEach { c ->
                    Box(
                        Modifier.size(32.dp).clip(CircleShape).background(Color(c))
                            .border(if (c == ui.colour) 3.dp else 1.dp, if (c == ui.colour) MaterialTheme.colorScheme.primary else Color.Gray, CircleShape)
                            .clickable { vm.setColour(c) },
                    )
                }
            }
        }

        Text("Touch up", style = MaterialTheme.typography.labelLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val options = listOf<Pair<BrushMode?, String>>(null to "Off", BrushMode.ERASE to "Erase", BrushMode.RESTORE to "Restore")
            options.forEachIndexed { i, (mode, label) ->
                SegmentedButton(
                    selected = if (mode == null) !ui.brushOn else ui.brushOn && ui.brushMode == mode,
                    onClick = { if (mode == null) vm.setBrush(false) else vm.setBrush(true, mode) },
                    shape = SegmentedButtonDefaults.itemShape(i, options.size),
                ) { Text(label) }
            }
        }
        if (ui.brushOn) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Size", Modifier.width(40.dp))
                Slider(value = ui.brushSize, onValueChange = vm::setBrushSize, valueRange = 0.01f..0.12f, modifier = Modifier.weight(1f))
                BrushPixels(ui, vm)
                TextButton(onClick = vm::undo, enabled = ui.strokes > 0) { Text("Undo") }
            }
        }

        Button(onClick = vm::save, modifier = Modifier.fillMaxWidth()) {
            Text(if (ui.savesTransparent) "Save PNG" else "Save JPEG")
        }
    }
}

@Composable
private fun SavedControls(ui: CutoutUi, onEditAgain: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Saved to Pictures/SwissKnife", style = MaterialTheme.typography.titleMedium)
        ui.savedNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        ui.stats?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                val uri = ui.saved ?: return@Button
                try {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW).setDataAndType(uri, ui.savedMime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    )
                } catch (_: ActivityNotFoundException) {
                }
            }) { Text("Open") }
            OutlinedButton(onClick = onEditAgain) { Text("Edit again") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDone) { Text("Done") }
        }
    }
}

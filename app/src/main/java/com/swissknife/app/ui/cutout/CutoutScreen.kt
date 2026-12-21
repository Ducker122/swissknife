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
private fun CutoutArea(ui: CutoutUi, vm: CutoutViewModel) {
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
            CutoutCanvas(
                bitmap = preview,
                transparent = ui.bg == BgChoice.TRANSPARENT,
                frame = ui.frame,
                brush = if (ui.brushOn && ui.phase == CutoutPhase.EDITING) ui.brushSize else null,
                onStrokeStart = vm::strokeStart,
                onStrokeMove = vm::strokeMove,
                onStrokeEnd = vm::strokeEnd,
            )
            if (ui.phase == CutoutPhase.SAVING) Busy("Saving full resolution…")
        }
    }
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

/**
 * Shows the cutout fitted into the available space, over a checkerboard when transparent.
 * With [brush] set (a radius fraction), drags become touch-up strokes in normalised coordinates.
 */
@Composable
private fun CutoutCanvas(
    bitmap: android.graphics.Bitmap,
    transparent: Boolean,
    frame: Int,
    dim: Boolean = false,
    brush: Float? = null,
    onStrokeStart: (Float, Float) -> Unit = { _, _ -> },
    onStrokeMove: (Float, Float) -> Unit = { _, _ -> },
    onStrokeEnd: () -> Unit = {},
) {
    var area by remember { mutableStateOf(Rect.Zero) }
    var cursor by remember { mutableStateOf<Offset?>(null) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val light = Color(0xFFFFFFFF)
    val dark = Color(0xFFDDDDDD)

    fun norm(p: Offset): Pair<Float, Float> =
        ((p.x - area.left) / area.width).coerceIn(0f, 1f) to ((p.y - area.top) / area.height).coerceIn(0f, 1f)

    val input = if (brush == null) Modifier else Modifier.pointerInput(brush) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            norm(down.position).let { (x, y) -> onStrokeStart(x, y) }
            cursor = down.position
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                change.consume()
                cursor = change.position
                norm(change.position).let { (x, y) -> onStrokeMove(x, y) }
            }
            onStrokeEnd()
            cursor = null
        }
    }

    Canvas(Modifier.fillMaxSize().then(input)) {
        val scale = min(size.width / bitmap.width, size.height / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        val rect = Rect(Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h))
        if (rect != area) area = rect
        @Suppress("UNUSED_EXPRESSION") frame // read so each new frame redraws the in-place-updated bitmap
        if (transparent) {
            val cell = 12.dp.toPx()
            clipRect(rect.left, rect.top, rect.right, rect.bottom) {
                var y = rect.top; var row = 0
                while (y < rect.bottom) {
                    var x = rect.left; var col = row % 2
                    while (x < rect.right) {
                        drawRect(if (col % 2 == 0) light else dark, Offset(x, y), Size(cell, cell))
                        x += cell; col++
                    }
                    y += cell; row++
                }
            }
        }
        drawImage(
            image,
            dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
            dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
            alpha = if (dim) 0.5f else 1f,
            filterQuality = FilterQuality.Medium,
        )
        val c = cursor
        if (brush != null && c != null) {
            val r = brush * max(rect.width, rect.height)
            drawCircle(Color.White, r, c, style = Stroke(3.dp.toPx()))
            drawCircle(Color.Black, r, c, style = Stroke(1.dp.toPx()))
        }
    }
}

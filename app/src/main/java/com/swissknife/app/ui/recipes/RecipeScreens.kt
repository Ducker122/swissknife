package com.swissknife.app.ui.recipes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swissknife.app.ui.cutout.EngineOption
import com.swissknife.app.ui.cutout.SWATCHES
import com.swissknife.core.pipeline.AspectRatio
import com.swissknife.core.pipeline.CutoutBackground
import com.swissknife.core.pipeline.ReframeMode
import kotlin.math.roundToInt
import com.swissknife.core.pipeline.Step
import java.util.Locale

/** Saved recipes: tap to edit, bin to delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecipeListScreen(onBack: () -> Unit, onEdit: (String) -> Unit, vm: RecipeListViewModel = hiltViewModel()) {
    val recipes by vm.recipes.collectAsStateWithLifecycle()
    var confirmDelete by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Recipes") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(horizontal = 24.dp, vertical = 8.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            vm.limit?.let { Text("${recipes.size} of $it free recipes", style = MaterialTheme.typography.bodySmall) }
            if (recipes.isEmpty()) {
                Text(
                    "No recipes yet. After you export a video or save a cutout, tap “Save as recipe” to run the same steps " +
                        "on other files with one tap.",
                )
            }
            recipes.forEach { recipe ->
                Card(onClick = { onEdit(recipe.id) }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(recipe.name, style = MaterialTheme.typography.titleMedium)
                            Text("${recipe.kindLabel} · ${recipe.summary}", style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton(onClick = { confirmDelete = recipe.id }) { Icon(Icons.Filled.Delete, contentDescription = "Delete ${recipe.name}") }
                    }
                }
            }
        }
    }

    confirmDelete?.let { id ->
        val name = recipes.firstOrNull { it.id == id }?.name ?: "this recipe"
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete “$name”?") },
            text = { Text("Files you already made with it stay where they are.") },
            confirmButton = { TextButton(onClick = { vm.delete(id); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/** Rename, reorder steps, edit their values, or delete the recipe. Changes apply on Save. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecipeEditorScreen(recipeId: String, onBack: () -> Unit, vm: RecipeEditViewModel = hiltViewModel(key = "edit-recipe:$recipeId")) {
    LaunchedEffect(recipeId) { vm.load(recipeId) }
    val draft by vm.draft.collectAsStateWithLifecycle()
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    val back = { if (draft.dirty) confirmDiscard = true else onBack() }
    BackHandler(onBack = back)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Edit recipe") },
                navigationIcon = { IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    TextButton(onClick = { vm.save(onBack) }, enabled = draft.dirty && draft.problem == null) { Text("Save") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(horizontal = 24.dp, vertical = 8.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (draft.missing) {
                Text("This recipe was deleted.", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            OutlinedTextField(draft.name, vm::rename, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            draft.recipe?.let { Text("Runs on: ${it.kindLabel.lowercase(Locale.ROOT)}", style = MaterialTheme.typography.bodySmall) }
            Text("Steps", style = MaterialTheme.typography.titleSmall)
            draft.steps.forEachIndexed { i, step ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${i + 1}. ${step.title}", style = MaterialTheme.typography.titleSmall)
                            Text(step.detail, style = MaterialTheme.typography.bodySmall)
                        }
                        if (step.editable) IconButton(onClick = { editing = i }) { Icon(Icons.Filled.Edit, contentDescription = "Edit ${step.title}") }
                        IconButton(onClick = { vm.move(i, -1) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Move up") }
                        IconButton(onClick = { vm.move(i, +1) }, enabled = i < draft.steps.lastIndex) {
                            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Move down")
                        }
                        IconButton(onClick = { vm.deleteStep(i) }, enabled = draft.steps.size > 1) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove step")
                        }
                    }
                }
            }
            draft.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.size(8.dp))
            OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) { Text("Delete recipe") }
        }
    }

    editing?.let { i ->
        draft.steps.getOrNull(i)?.let { step ->
            StepEditDialog(
                step = step,
                engines = vm.engines,
                hdAvailable = vm.hdAvailable,
                onDismiss = { editing = null },
                onDone = { vm.replaceStep(i, it); editing = null },
            )
        } ?: run { editing = null }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Discard changes?") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; vm.discard(); onBack() }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text("Keep editing") } },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${draft.original?.name ?: ""}”?") },
            text = { Text("Files you already made with it stay where they are.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; vm.delete(onBack) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

private val Step.editable get() = this is Step.Trim || this is Step.Reframe || this is Step.Compress || this is Step.RemoveBg

/** Edits one step's values; Done stays disabled until they make a valid step. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StepEditDialog(step: Step, engines: List<EngineOption>, hdAvailable: Boolean, onDismiss: () -> Unit, onDone: (Step) -> Unit) {
    var result by rememberSaveable(stateSaver = StepSaver) { mutableStateOf<Step?>(step) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(step.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when (step) {
                    is Step.Trim -> TrimFields(step) { result = it }
                    is Step.Reframe -> ReframeFields(result as? Step.Reframe ?: step) { result = it }
                    is Step.Compress -> CompressFields(step) { result = it }
                    is Step.RemoveBg -> CutoutFields(result as? Step.RemoveBg ?: step, engines, hdAvailable) { result = it }
                    else -> Text("This step comes from the export preset and can't be changed here.")
                }
            }
        },
        confirmButton = { TextButton(onClick = { result?.let(onDone) }, enabled = result != null) { Text("Done") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Keeps the half-edited step across rotation, as recipe JSON. */
private val StepSaver = androidx.compose.runtime.saveable.Saver<Step?, String>(
    save = { step -> step?.let { com.swissknife.core.pipeline.Recipe("s", listOf(it)).toJson() } ?: "" },
    restore = { text -> text.takeIf { it.isNotEmpty() }?.let { com.swissknife.core.pipeline.Recipe.fromJson(it).steps.single() } },
)

@Composable
private fun TrimFields(step: Step.Trim, onChange: (Step?) -> Unit) {
    var start by rememberSaveable { mutableStateOf(secondsText(step.startMs)) }
    var end by rememberSaveable { mutableStateOf(secondsText(step.endMs)) }
    val startMs = parseSeconds(start)
    val endMs = parseSeconds(end)
    val valid = startMs != null && endMs != null && startMs >= 0 && endMs > startMs
    LaunchedEffect(start, end) { onChange(if (valid) Step.Trim(startMs!!, endMs!!) else null) }
    NumberField("Start (seconds)", start, startMs == null) { start = it }
    NumberField("End (seconds)", end, endMs == null || (startMs != null && endMs <= startMs)) { end = it }
    Text("On a shorter clip the end is cut to the clip's length.", style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReframeFields(step: Step.Reframe, onChange: (Step) -> Unit) {
    Text("Aspect ratio", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AspectRatio.entries.forEach { a ->
            FilterChip(selected = step.aspect == a, onClick = { onChange(step.copy(aspect = a)) }, label = { Text(a.label) })
        }
    }
    Text("If the shape differs", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ReframeMode.entries.forEach { m ->
            FilterChip(selected = step.mode == m, onClick = { onChange(step.copy(mode = m)) }, label = { Text(m.label) })
        }
    }
    if (step.mode == ReframeMode.GAMING) {
        Text("Layout: ${(step.layout ?: com.swissknife.core.pipeline.GamingLayout()).summary}", style = MaterialTheme.typography.labelLarge)
        Text(
            "The facecam and region boxes are set on a video frame: use Gaming layout on the Trim screen and save the result as a recipe.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (step.mode == ReframeMode.SMART_ZOOM) {
        Text("Zoom ${zoomLabel(step.zoom)}", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = step.zoom,
            onValueChange = { onChange(step.copy(zoom = (it * 20).roundToInt() / 20f)) },
            valueRange = Step.Reframe.MIN_ZOOM..Step.Reframe.MAX_ZOOM,
            steps = 5,
        )
        Text("Smart zoom also punches in on clips that already have this shape.", style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompressFields(step: Step.Compress, onChange: (Step?) -> Unit) {
    var resolution by rememberSaveable { mutableStateOf(step.maxResolution) }
    var fps by rememberSaveable { mutableStateOf(step.maxFrameRate) }
    var mbps by rememberSaveable { mutableStateOf(step.videoBitrate?.let { trimZeros(it / 1_000_000.0) } ?: "") }
    var sizeMb by rememberSaveable { mutableStateOf(step.targetSizeBytes?.let { trimZeros(it / 1_000_000.0) } ?: "") }
    val bitrate = optionalPositive(mbps)
    val size = optionalPositive(sizeMb)
    LaunchedEffect(resolution, fps, mbps, sizeMb) {
        onChange(
            if (bitrate == INVALID || size == INVALID) null
            else Step.Compress(
                videoBitrate = bitrate?.let { (it * 1_000_000).toInt() },
                maxResolution = resolution,
                targetSizeBytes = size?.let { (it * 1_000_000).toLong() },
                maxFrameRate = fps,
            ),
        )
    }
    Text("Max resolution (short side)", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(null, 480, 720, 1080, 1440, 2160).forEach { r ->
            FilterChip(selected = resolution == r, onClick = { resolution = r }, label = { Text(r?.let { "${it}p" } ?: "Any") })
        }
    }
    Text("Max frame rate", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(null, 24, 30, 60).forEach { f ->
            FilterChip(selected = fps == f, onClick = { fps = f }, label = { Text(f?.let { "$it fps" } ?: "Any") })
        }
    }
    NumberField("Video bitrate (Mbps, blank = automatic)", mbps, bitrate == INVALID) { mbps = it }
    NumberField("Max file size (MB, blank = none)", sizeMb, size == INVALID) { sizeMb = it }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CutoutFields(step: Step.RemoveBg, engines: List<EngineOption>, hdAvailable: Boolean, onChange: (Step) -> Unit) {
    Text("Background", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CutoutBackground.entries.forEach { b ->
            FilterChip(selected = step.background == b, onClick = { onChange(step.copy(background = b)) }, label = { Text(b.label) })
        }
    }
    if (step.background == CutoutBackground.COLOUR) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SWATCHES.forEach { c ->
                Box(
                    Modifier.size(32.dp).background(Color(c), CircleShape)
                        .border(if (c == step.colour) 3.dp else 1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { onChange(step.copy(colour = c)) },
                )
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("HD edges · Pro", Modifier.weight(1f))
        Switch(checked = step.hd && hdAvailable, onCheckedChange = { onChange(step.copy(hd = it)) }, enabled = hdAvailable)
    }
    if (engines.size > 1) {
        Text("Engine", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            engines.forEach { e ->
                FilterChip(selected = step.engineId == e.id, onClick = { onChange(step.copy(engineId = e.id)) }, label = { Text(e.label) })
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, error: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, label = { Text(label) }, singleLine = true, isError = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth(),
    )
}

private const val INVALID = -1.0

/** Blank → null, a positive number → it, anything else → [INVALID]. */
private fun optionalPositive(text: String): Double? {
    if (text.isBlank()) return null
    val v = text.trim().replace(',', '.').toDoubleOrNull() ?: return INVALID
    return if (v > 0) v else INVALID
}

private fun parseSeconds(text: String): Long? =
    text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it >= 0 }?.let { (it * 1000).toLong() }

private fun secondsText(ms: Long) = trimZeros(ms / 1000.0)

private fun trimZeros(v: Double): String =
    if (v == Math.floor(v)) v.toLong().toString() else String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')

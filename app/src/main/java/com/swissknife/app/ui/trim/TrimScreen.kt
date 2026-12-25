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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import com.swissknife.app.ui.recipes.zoomLabel
import com.swissknife.core.pipeline.Step
import com.swissknife.core.pipeline.SubjectConfidence
import kotlin.math.roundToInt
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.swissknife.app.ui.trim.TrimUiState.Phase
import com.swissknife.core.pipeline.ExportPreset
import com.swissknife.app.ui.recipes.SaveRecipeButton
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.tool.toolViewModel
import com.swissknife.core.pipeline.ReframeMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimScreen(args: ToolArgs, onBack: () -> Unit, onDone: () -> Unit, onManageRecipes: () -> Unit) {
    val vm: TrimViewModel = toolViewModel(args)
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    BackHandler(onBack = onBack)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Trim") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.phase) {
                Phase.LOADING -> CircularProgressIndicator()
                Phase.ERROR -> {
                    Text(state.error ?: "Something went wrong", color = MaterialTheme.colorScheme.error)
                    if (state.durationMs > 0) OutlinedButton(onClick = vm::retry) { Text("Back to editing") }
                }
                Phase.LAYOUT -> state.source?.let { src ->
                    GamingLayoutEditor(
                        source = src,
                        layout = state.layoutDraft ?: com.swissknife.core.pipeline.GamingLayout(),
                        frame = state.layoutFrame,
                        frameMs = state.layoutFrameMs,
                        startMs = state.startMs,
                        endMs = state.endMs,
                        onLayout = vm::setLayoutDraft,
                        onFrame = vm::setLayoutFrame,
                        onApply = vm::applyLayout,
                        onCancel = vm::cancelLayout,
                    )
                }
                Phase.PREVIEW -> state.smartPreview?.takeIf { it.lowConfidence }?.let { p ->
                    Text("Smart crop", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Couldn't find a person to follow. This looks like gameplay or a screen recording.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(p.coverageText, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Smart crop needs someone on screen steadily for at least %.0f%% of the clip; otherwise it would mostly sit in the centre and jump now and then."
                            .format(SubjectConfidence.MIN_STEADY_SHARE * 100),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (state.isPro) {
                        Button(onClick = vm::openLayout, modifier = Modifier.fillMaxWidth()) { Text("Use Gaming layout") }
                    }
                    OutlinedButton(onClick = { vm.useInstead(ReframeMode.CROP) }, modifier = Modifier.fillMaxWidth()) { Text("Use centre crop") }
                    OutlinedButton(onClick = { vm.useInstead(ReframeMode.FIT_BLUR) }, modifier = Modifier.fillMaxWidth()) { Text("Use Fit + blur") }
                    OutlinedButton(onClick = vm::keyframesInstead, modifier = Modifier.fillMaxWidth()) { Text("Set keyframes by hand") }
                    TextButton(onClick = vm::previewAnyway, modifier = Modifier.fillMaxWidth()) { Text("Preview Smart crop anyway") }
                    TextButton(onClick = vm::backToEditing, modifier = Modifier.fillMaxWidth()) { Text("Back to settings") }
                } ?: state.smartPreview?.let { p ->
                    Text(
                        when {
                            p.gaming -> "Gaming layout preview"
                            p.zoom != null -> "Smart zoom preview"
                            else -> "Smart crop preview"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    SmartCropPreview(
                        uri = args.input.uri,
                        startMs = state.startMs,
                        endMs = state.endMs,
                        preview = p,
                        path = state.framedPath ?: p.path,
                        sourceAspect = state.source?.let { it.width / it.height.toFloat() } ?: (16f / 9f),
                        keyframes = state.keyframes.filter { it.timeUs in state.startMs * 1000..state.endMs * 1000 },
                        framing = state.framing,
                        onFraming = vm::setFraming,
                        onKeyframe = vm::setKeyframe,
                        onDeleteKeyframe = vm::deleteKeyframe,
                        onClearKeyframes = vm::clearKeyframes,
                    )
                    Text(
                        buildString {
                            append(
                                when {
                                    p.gaming && p.topBox != null -> "Result shows the gameplay slot; the top region stays where you put it (yellow)."
                                    p.gaming -> "The crop stays put except where you set keyframes."
                                    p.fixed -> "The tracker is off: the window stays centred except where you set keyframes."
                                    p.zoom != null && p.subjectShare == 0f -> "No face found, so it stays centred at ${zoomLabel(p.zoom)}."
                                    p.zoom != null -> "Following the face at ${zoomLabel(p.zoom)} (found in %.0f%% of the clip).".format(p.subjectShare * 100)
                                    p.subjectShare == 0f -> "No face or person found, so the crop stays centred."
                                    p.faceShare >= p.subjectShare * 0.5f -> "Following faces (found in %.0f%% of the clip).".format(p.faceShare * 100)
                                    else -> "Following people (found in %.0f%% of the clip).".format(p.subjectShare * 100)
                                }
                            )
                            append(
                                when {
                                    p.fixed -> ""
                                    p.cuts == 0 -> " No shot cuts."
                                    p.cuts == 1 -> " 1 shot cut."
                                    else -> " ${p.cuts} shot cuts."
                                }
                            )
                            if (!p.fixed && state.keyframes.isNotEmpty()) append(" Your keyframes override the tracker around them.")
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = vm::export, modifier = Modifier.fillMaxWidth()) { Text("Export") }
                    OutlinedButton(onClick = vm::backToEditing, modifier = Modifier.fillMaxWidth()) { Text("Back to settings") }
                }
                Phase.READY, Phase.EXPORTING, Phase.ANALYSING -> {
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
                    state.source?.let { src ->
                        Text("Video ${src.width} × ${src.height} as shown", style = MaterialTheme.typography.bodySmall)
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
                    if (state.showReframeChoice) {
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            val modes = ReframeMode.entries.filter { it != ReframeMode.SMART_ZOOM && it != ReframeMode.GAMING }
                            modes.forEachIndexed { i, mode ->
                                SegmentedButton(
                                    selected = state.reframeMode == mode,
                                    onClick = { vm.setReframeMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                                    enabled = state.phase == Phase.READY && state.reframeNeeded && (mode != ReframeMode.SMART || state.isPro),
                                    // The default draws disabled, unselected segments in full colour, so they look tappable.
                                    colors = SegmentedButtonDefaults.colors(
                                        disabledInactiveContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                        disabledInactiveBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                                    ),
                                ) { Text(if (mode == ReframeMode.SMART && !state.isPro) "Smart (Pro)" else mode.label, maxLines = 1) }
                            }
                        }
                        state.reframeNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (state.zoomAvailable) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(if (state.isPro) "Smart zoom" else "Smart zoom (Pro)")
                                    Text("Gentle punch-in that follows the speaker's face", style = MaterialTheme.typography.bodySmall)
                                }
                                Switch(
                                    checked = state.smartZoom,
                                    onCheckedChange = vm::setSmartZoom,
                                    enabled = state.phase == Phase.READY && state.isPro,
                                )
                            }
                            if (state.smartZoom) {
                                Text("Zoom ${zoomLabel(state.zoom)}", style = MaterialTheme.typography.bodySmall)
                                Slider(
                                    value = state.zoom,
                                    onValueChange = { vm.setZoom((it * 20).roundToInt() / 20f) },
                                    valueRange = Step.Reframe.MIN_ZOOM..Step.Reframe.MAX_ZOOM,
                                    steps = 5,
                                    enabled = state.phase == Phase.READY,
                                )
                            }
                        }
                        if (state.gamingAvailable) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(if (state.isPro) "Gaming layout" else "Gaming layout (Pro)")
                                    Text(
                                        state.gaming?.takeIf { state.reframeMode == ReframeMode.GAMING }?.summary
                                            ?: "Facecam on top, split regions, or a centre crop",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (state.reframeMode == ReframeMode.GAMING) {
                                    TextButton(onClick = vm::removeLayout, enabled = state.phase == Phase.READY) { Text("Remove") }
                                }
                                OutlinedButton(onClick = vm::openLayout, enabled = state.phase == Phase.READY && state.isPro) {
                                    Text(if (state.reframeMode == ReframeMode.GAMING) "Edit" else "Set up")
                                }
                            }
                        }
                        if (state.reframeNeeded && state.reframeMode == ReframeMode.SMART) {
                            Text(
                                "Follows faces (or people when there's no face) and jumps with the video's own cuts. " +
                                    "The clip is analysed on your phone first, then you can preview it.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    state.qualityHint?.let { hint ->
                        val mb = "%.0f MB".format((state.preset?.maxSizeBytes ?: 0) / 1_000_000.0)
                        Text(
                            if (hint.expectedResolution == null) {
                                "Too long to fit in $mb. Trim to ${formatMs(hint.maxDurationForGoodQualityMs)} or less."
                            } else {
                                "At $mb this will be about ${hint.expectedResolution}p and look rough. " +
                                    "Trim to ${formatMs(hint.maxDurationForGoodQualityMs)} or less for clearer video."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    when {
                        state.phase == Phase.EXPORTING -> LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                        state.phase == Phase.ANALYSING -> {
                            Text("Finding faces and shot cuts… %.0f%%".format(state.analysisProgress * 100), style = MaterialTheme.typography.bodySmall)
                            LinearProgressIndicator(progress = { state.analysisProgress }, modifier = Modifier.fillMaxWidth())
                            OutlinedButton(onClick = vm::cancelAnalysis) { Text("Cancel") }
                        }
                        state.smartActive -> Button(onClick = vm::analyse, modifier = Modifier.fillMaxWidth()) { Text("Analyse & preview") }
                        state.gamingMovable -> {
                            Button(onClick = vm::previewGaming, modifier = Modifier.fillMaxWidth()) { Text("Preview & keyframes") }
                            OutlinedButton(onClick = vm::export, modifier = Modifier.fillMaxWidth()) {
                                Text(if (state.keyframes.isEmpty()) "Export without preview" else "Export (${state.keyframes.size} keyframes)")
                            }
                        }
                        else -> Button(onClick = vm::export, modifier = Modifier.fillMaxWidth()) {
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
                    Button(onClick = vm::editAgain) { Text("Make another edit") }
                    SaveRecipeButton(
                        resultKey = state.output.toString(),
                        defaultName = vm.recipeName(),
                        steps = vm.recipeSteps(),
                        forWhat = "a video",
                        onManageRecipes = onManageRecipes,
                    )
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

private val ReframeMode.label: String
    get() = when (this) {
        ReframeMode.CROP -> "Crop"
        ReframeMode.FIT -> "Fit"
        ReframeMode.FIT_BLUR -> "Fit + blur"
        ReframeMode.SMART -> "Smart"
        ReframeMode.SMART_ZOOM -> "Smart zoom"
        ReframeMode.GAMING -> "Gaming"
    }

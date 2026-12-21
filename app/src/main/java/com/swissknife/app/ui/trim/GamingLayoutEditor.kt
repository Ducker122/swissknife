package com.swissknife.app.ui.trim

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.swissknife.core.pipeline.AspectRatio
import com.swissknife.core.pipeline.GameplayFill
import com.swissknife.core.pipeline.GamingGeometry
import com.swissknife.core.pipeline.GamingLayout
import com.swissknife.core.pipeline.LayoutBox
import com.swissknife.core.pipeline.SourceInfo
import com.swissknife.core.pipeline.StackRatio
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Which box of the layout is being edited. */
private enum class BoxRole(val label: String, val colour: Color) {
    TOP("Top", Color(0xFFFFC107)),
    BOTTOM("Bottom", Color(0xFF4FC3F7)),
}

/**
 * Gaming layout editor: facecam on/off, fill (centre crop / fit + blur / split), ratio, and the
 * boxes, picked on a paused frame of the clip. Boxes move by dragging inside them and resize from
 * their corner handles, always keeping the shape of the slot they fill, so what you frame is
 * exactly what ends up in the video. A live 9:16 preview of the frame shows the result.
 */
@Composable
fun GamingLayoutEditor(
    source: SourceInfo,
    layout: GamingLayout,
    frame: Bitmap?,
    frameMs: Long,
    startMs: Long,
    endMs: Long,
    onLayout: (GamingLayout) -> Unit,
    onFrame: (Long) -> Unit,
    onApply: () -> Unit,
    onCancel: () -> Unit,
) {
    val srcW = source.width.toDouble()
    val srcH = source.height.toDouble()
    val (topAspect, bottomAspect) = GamingGeometry.slotAspects(layout.ratio, AspectRatio.PORTRAIT_9_16)

    /** The layout with both boxes present and trimmed to their slots' shapes (the editor always shows them). */
    fun normalised(l: GamingLayout): GamingLayout {
        if (!l.stacks) return l
        val (ta, ba) = GamingGeometry.slotAspects(l.ratio, AspectRatio.PORTRAIT_9_16)
        val top = l.facecam ?: l.secondary ?: GamingGeometry.defaultSecondary(srcW, srcH, ta)
        val bottom = l.gameplay ?: GamingGeometry.centredBox(srcW, srcH, ba)
        // Reshape keeps each box's centre and area, so switching ratios back and forth doesn't shrink it.
        val topFit = GamingGeometry.reshape(top, srcW, srcH, ta)
        val bottomFit = GamingGeometry.reshape(bottom, srcW, srcH, ba)
        return if (l.facecam != null) l.copy(facecam = topFit, gameplay = bottomFit) else l.copy(secondary = topFit, gameplay = bottomFit)
    }

    fun change(l: GamingLayout) = onLayout(normalised(l))

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Gaming layout", style = MaterialTheme.typography.titleMedium)

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Facecam")
                Text("Drag a box around it once; it goes on top", style = MaterialTheme.typography.bodySmall)
            }
            Switch(
                checked = layout.facecam != null,
                onCheckedChange = { on ->
                    change(
                        if (on) layout.copy(
                            facecam = layout.secondary ?: GamingGeometry.defaultSecondary(srcW, srcH, topAspect),
                            secondary = null,
                            ratio = if (layout.ratio == StackRatio.EVEN) StackRatio.ONE_TO_TWO else layout.ratio,
                        ) else layout.copy(facecam = null, gameplay = null, fill = GameplayFill.CENTRE_CROP)
                    )
                },
            )
        }

        if (layout.facecam == null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(GameplayFill.CENTRE_CROP to "Centre crop", GameplayFill.FIT_BLUR to "Fit + blur", GameplayFill.SPLIT to "Split regions").forEach { (f, label) ->
                    FilterChip(selected = layout.fill == f, onClick = { change(layout.copy(fill = f)) }, label = { Text(label) })
                }
            }
        }

        if (layout.stacks) {
            val ratios = if (layout.facecam != null) listOf(StackRatio.ONE_TO_TWO, StackRatio.ONE_TO_THREE) else StackRatio.entries
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Top : bottom", style = MaterialTheme.typography.bodySmall)
                ratios.forEach { r ->
                    FilterChip(selected = layout.ratio == r, onClick = { change(layout.copy(ratio = r)) }, label = { Text(r.label) })
                }
            }
            Text(
                if (layout.facecam != null) "Yellow: facecam (top). Blue: gameplay (bottom). Drag inside a box to move it, drag a corner to resize."
                else "Yellow: top region, e.g. the minimap. Blue: main view (bottom). Drag inside a box to move it, drag a corner to resize.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // Paused frame to pick boxes on.
        Text("Frame at ${clockMs(frameMs)}", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = frameMs.toFloat().coerceIn(startMs.toFloat(), endMs.toFloat()),
            onValueChange = { onFrame(it.toLong()) },
            valueRange = startMs.toFloat()..endMs.toFloat().coerceAtLeast(startMs + 1f),
        )
        val image = remember(frame) { frame?.asImageBitmap() }
        BoxEditor(
            image = image,
            sourceAspect = (srcW / srcH).toFloat(),
            layout = layout,
            topAspect = topAspect,
            bottomAspect = bottomAspect,
            srcW = srcW,
            srcH = srcH,
            onLayout = onLayout,
        )

        Text("Result", style = MaterialTheme.typography.bodySmall)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val previewH = minOf(320f, LocalConfiguration.current.screenHeightDp * 0.6f).dp
            LayoutPreview(image, layout, srcW, srcH, Modifier.height(previewH).aspectRatio(9f / 16f))
        }

        Button(onClick = onApply, modifier = Modifier.fillMaxWidth(), enabled = frame != null) { Text("Use this layout") }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

/** The paused frame with the layout's boxes; drag inside a box to move it, from a corner to resize it. */
@Composable
private fun BoxEditor(
    image: ImageBitmap?,
    sourceAspect: Float,
    layout: GamingLayout,
    topAspect: Double,
    bottomAspect: Double,
    srcW: Double,
    srcH: Double,
    onLayout: (GamingLayout) -> Unit,
) {
    val current by rememberUpdatedState(layout)
    val handlePx = with(LocalDensity.current) { 28.dp.toPx() }
    var active by remember { mutableStateOf<Pair<BoxRole, GamingGeometry.Corner?>?>(null) }

    fun boxOf(l: GamingLayout, role: BoxRole): LayoutBox? = when (role) {
        BoxRole.TOP -> l.facecam ?: l.secondary
        BoxRole.BOTTOM -> l.gameplay
    }

    fun withBox(l: GamingLayout, role: BoxRole, b: LayoutBox): GamingLayout = when (role) {
        BoxRole.TOP -> if (l.facecam != null) l.copy(facecam = b) else l.copy(secondary = b)
        BoxRole.BOTTOM -> l.copy(gameplay = b)
    }

    // Capped height: in landscape a full-width frame would fill the screen and leave nothing to scroll by.
    val maxH = (LocalConfiguration.current.screenHeightDp * 0.6f).dp
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
    BoxWithConstraints(Modifier.heightIn(max = maxH).aspectRatio(sourceAspect).background(Color.Black)) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        Canvas(
            Modifier
                .matchParentSize()
                .pointerInput(layout.stacks, layout.ratio, layout.facecam != null) {
                    if (!current.stacks) return@pointerInput
                    fun hit(p: Offset): Pair<BoxRole, GamingGeometry.Corner?>? {
                            val l = current
                            // Corners first (either box), then insides; the top-slot box wins ties (it's usually the small one).
                            return BoxRole.entries.firstNotNullOfOrNull { role ->
                                val b = boxOf(l, role) ?: return@firstNotNullOfOrNull null
                                GamingGeometry.Corner.entries.firstOrNull { c ->
                                    val cx = (if (c.right) b.right else b.left) * w
                                    val cy = (if (c.bottom) b.bottom else b.top) * h
                                    hypot(p.x - cx, p.y - cy) <= handlePx
                                }?.let { role to it }
                            } ?: BoxRole.entries.firstOrNull { role ->
                                val b = boxOf(l, role) ?: return@firstOrNull false
                                p.x / w in b.left..b.right && p.y / h in b.top..b.bottom
                            }?.let { it to null }
                    }
                    fun apply(target: Pair<BoxRole, GamingGeometry.Corner?>, drag: Offset) {
                        val (role, corner) = target
                        val l = current
                        val b = boxOf(l, role) ?: return
                        val aspect = if (role == BoxRole.TOP) topAspect else bottomAspect
                        val moved = if (corner == null) GamingGeometry.moveInside(b, drag.x / w, drag.y / h)
                        else GamingGeometry.resizeFromCorner(b, corner, drag.x / w, drag.y / h, srcW, srcH, aspect)
                        onLayout(withBox(l, role, moved))
                    }
                    // Only drags that start on a box or a handle are taken; any other drag is left to the
                    // page, so it can still scroll (in landscape the frame fills most of the screen).
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val target = hit(down.position) ?: return@awaitEachGesture
                        active = target
                        try {
                            val slop = awaitTouchSlopOrCancellation(down.id) { change, over ->
                                change.consume()
                                apply(target, over)
                            }
                            if (slop != null) {
                                drag(slop.id) { change ->
                                    apply(target, change.positionChange())
                                    change.consume()
                                }
                            }
                        } finally {
                            active = null
                        }
                    }
                },
        ) {
            image?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
            if (!layout.stacks) {
                // Centre crop / fit + blur: show what a plain 9:16 crop keeps.
                val keep = GamingGeometry.centredBox(srcW, srcH, 9.0 / 16)
                drawDim(keep)
                drawRect(Color.White, Offset(keep.left * size.width, keep.top * size.height), Size(keep.width * size.width, keep.height * size.height), style = Stroke(2.dp.toPx()))
                return@Canvas
            }
            BoxRole.entries.forEach { role ->
                val b = boxOf(layout, role) ?: return@forEach
                val selected = active?.first == role
                val tl = Offset(b.left * size.width, b.top * size.height)
                val sz = Size(b.width * size.width, b.height * size.height)
                drawRect(role.colour.copy(alpha = if (selected) 0.25f else 0.12f), tl, sz)
                drawRect(role.colour, tl, sz, style = Stroke((if (selected) 3 else 2).dp.toPx()))
                GamingGeometry.Corner.entries.forEach { c ->
                    val x = if (c.right) tl.x + sz.width else tl.x
                    val y = if (c.bottom) tl.y + sz.height else tl.y
                    drawCircle(role.colour, radius = 7.dp.toPx(), center = Offset(x, y))
                    drawCircle(Color.Black, radius = 7.dp.toPx(), center = Offset(x, y), style = Stroke(1.dp.toPx()))
                }
            }
        }
        if (image == null) Text("Loading frame…", color = Color.White, modifier = Modifier.align(Alignment.Center))
    }
    }
}

private fun DrawScope.drawDim(keep: LayoutBox) {
    val dim = Color.Black.copy(alpha = 0.5f)
    drawRect(dim, Offset.Zero, Size(keep.left * size.width, size.height))
    drawRect(dim, Offset(keep.right * size.width, 0f), Size((1 - keep.right) * size.width, size.height))
}

/** The 9:16 result for the paused frame, drawn the same way as the export (slot by slot). */
@Composable
private fun LayoutPreview(image: ImageBitmap?, layout: GamingLayout, srcW: Double, srcH: Double, modifier: Modifier) {
    Canvas(modifier.background(Color.Black)) {
        val img = image ?: return@Canvas
        fun drawRegion(src: LayoutBox, top: Float, bottom: Float) {
            drawImage(
                img,
                srcOffset = IntOffset((src.left * img.width).roundToInt(), (src.top * img.height).roundToInt()),
                srcSize = IntSize((src.width * img.width).roundToInt().coerceAtLeast(1), (src.height * img.height).roundToInt().coerceAtLeast(1)),
                dstOffset = IntOffset(0, (top * size.height).roundToInt()),
                dstSize = IntSize(size.width.roundToInt(), ((bottom - top) * size.height).roundToInt().coerceAtLeast(1)),
            )
        }
        when {
            layout.stacks -> {
                val slots = GamingGeometry.slots(layout, srcW, srcH, size.width.roundToInt(), size.height.roundToInt())
                slots.forEach { s ->
                    val r = s.source
                    drawRegion(LayoutBox(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat()), s.target.top.toFloat(), s.target.bottom.toFloat())
                }
            }
            layout.fill == GameplayFill.FIT_BLUR -> {
                // Blurred backdrop is approximated by a dimmed fill; the whole picture sits in the middle.
                drawRegion(GamingGeometry.centredBox(srcW, srcH, size.width / size.height.toDouble()), 0f, 1f)
                drawRect(Color.Black.copy(alpha = 0.55f))
                val contentH = (size.width / (srcW / srcH)).toFloat() / size.height
                drawRegion(LayoutBox(0f, 0f, 1f, 1f), 0.5f - contentH / 2, 0.5f + contentH / 2)
            }
            else -> drawRegion(GamingGeometry.centredBox(srcW, srcH, size.width / size.height.toDouble()), 0f, 1f)
        }
    }
}

private fun clockMs(ms: Long): String {
    val s = ms / 1000
    return "%d:%02d.%d".format(s / 60, s % 60, (ms % 1000) / 100)
}


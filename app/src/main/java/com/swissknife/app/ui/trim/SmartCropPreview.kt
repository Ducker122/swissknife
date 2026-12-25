package com.swissknife.app.ui.trim

import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.swissknife.core.pipeline.CropPath
import com.swissknife.core.pipeline.CropRect
import com.swissknife.core.pipeline.Keyframe
import com.swissknife.core.pipeline.Keyframes
import com.swissknife.core.pipeline.SmartReframe
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The Smart crop / Smart zoom / Gaming layout preview, with manual keyframes.
 *
 * - **Result:** plays the selected range, looped, through a window of the output's shape that moves
 *   along the path (the export applies the same path in the Media3 effects chain; here the video view
 *   is just shifted under a clipping window). Tap to pause / play.
 * - **Adjust framing:** the whole frame with the window on it. Drag the window at any moment to set a
 *   keyframe there (playback pauses); the path then runs smoothly through the keyframes.
 * - **Timeline:** keyframe markers; tap one to jump to it, long-press to delete it; drag to scrub.
 */
@OptIn(UnstableApi::class)
@Composable
fun SmartCropPreview(
    uri: String,
    startMs: Long,
    endMs: Long,
    preview: SmartPreview,
    path: CropPath,
    sourceAspect: Float,
    keyframes: List<Keyframe>,
    framing: Boolean,
    onFraming: (Boolean) -> Unit,
    onKeyframe: (timeMs: Long, cx: Float, cy: Float) -> Unit,
    onDeleteKeyframe: (Keyframe) -> Unit,
    onClearKeyframes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Survives rotation: the player is rebuilt with the activity, so it resumes from here (paused).
    var savedMs by rememberSaveable(uri, startMs, endMs) { mutableLongStateOf(startMs) }
    val player = remember(uri, startMs, endMs) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(
                MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
                ).build()
            )
            repeatMode = Player.REPEAT_MODE_ALL
            prepare()
            seekTo((savedMs - startMs).coerceIn(0, endMs - startMs))
            playWhenReady = !framing && savedMs == startMs
            // A paused player doesn't draw on a new surface (after rotation or switching view) until it
            // seeks or plays: re-seek to the same spot so the paused frame shows.
            addListener(object : Player.Listener {
                override fun onSurfaceSizeChanged(width: Int, height: Int) {
                    if (width > 0 && height > 0 && !playWhenReady) seekTo(currentPosition)
                }
            })
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    var timeMs by remember(player) { mutableLongStateOf(startMs) }
    var playing by remember(player) { mutableStateOf(player.playWhenReady) }
    LaunchedEffect(player) {
        while (true) withFrameNanos {
            timeMs = startMs + player.currentPosition
            savedMs = timeMs
            playing = player.playWhenReady
        }
    }
    fun seek(ms: Long) {
        player.playWhenReady = false
        player.seekTo((ms - startMs).coerceIn(0, endMs - startMs))
        timeMs = ms
    }
    val maxH = minOf(380f, LocalConfiguration.current.screenHeightDp * 0.6f).dp

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !framing, onClick = { onFraming(false) }, label = { Text("Result") })
            FilterChip(selected = framing, onClick = { onFraming(true) }, label = { Text("Adjust framing") })
        }

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (framing) {
                FramingView(player, path, preview, sourceAspect, timeMs, keyframes, maxH) { cx, cy ->
                    player.playWhenReady = false
                    onKeyframe(timeMs, cx, cy)
                }
            } else {
                ResultView(player, path, preview, startMs, timeMs, maxH)
            }
        }

        Timeline(startMs, endMs, timeMs, keyframes, onSeek = ::seek, onDelete = onDeleteKeyframe)

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { player.playWhenReady = !player.playWhenReady }) { Text(if (playing) "Pause" else "Play") }
            Text(
                when (keyframes.size) {
                    0 -> "No keyframes"
                    1 -> "1 keyframe"
                    else -> "${keyframes.size} keyframes"
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            if (keyframes.isNotEmpty()) TextButton(onClick = onClearKeyframes) { Text("Clear all") }
        }
        Text(
            if (framing) "Pause where the framing is off and drag the white window to set a keyframe. " +
                "Tap a marker to jump to it, long-press it to delete it."
            else "Switch to Adjust framing to move the window by hand.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** The output: the whole frame scaled so the window fills the box, shifted to the window's position. */
@OptIn(UnstableApi::class)
@Composable
private fun ResultView(player: ExoPlayer, path: CropPath, preview: SmartPreview, startMs: Long, timeMs: Long, maxH: androidx.compose.ui.unit.Dp) {
    val currentPath by rememberUpdatedState(path)
    Box(
        Modifier
            .heightIn(max = maxH)
            .aspectRatio(preview.outputWidth / preview.outputHeight.toFloat(), matchHeightConstraintsFirst = true)
            .clipToBounds()
            .background(Color.Black)
            .clickable { player.playWhenReady = !player.playWhenReady },
    ) {
        AndroidView(
            factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
            modifier = Modifier.layout { measurable, constraints ->
                val boxW = constraints.maxWidth
                val boxH = constraints.maxHeight
                val win0 = SmartReframe.window(currentPath, preview.bounds, startMs * 1000)
                val fullW = (boxW / win0.widthFraction).roundToInt()
                val fullH = (boxH / win0.heightFraction).roundToInt()
                val placeable = measurable.measure(Constraints.fixed(fullW, fullH))
                layout(boxW, boxH) {
                    val win = SmartReframe.window(currentPath, preview.bounds, timeMs * 1000)
                    placeable.place((-win.left * fullW).roundToInt(), (-win.top * fullH).roundToInt())
                }
            },
        )
    }
}

/** The whole frame with the moving window; drag the window to set a keyframe at the current moment. */
@OptIn(UnstableApi::class)
@Composable
private fun FramingView(
    player: ExoPlayer,
    path: CropPath,
    preview: SmartPreview,
    sourceAspect: Float,
    timeMs: Long,
    keyframes: List<Keyframe>,
    maxH: androidx.compose.ui.unit.Dp,
    onMove: (cx: Float, cy: Float) -> Unit,
) {
    val currentPath by rememberUpdatedState(path)
    val currentTime by rememberUpdatedState(timeMs)
    val currentMove by rememberUpdatedState(onMove)
    val bounds = preview.bounds
    var dragging by remember { mutableStateOf(false) }
    val onKeyframe = keyframes.any { abs(it.timeUs - timeMs * 1000) <= Keyframes.SAME_KEYFRAME_US }

    Box(Modifier.heightIn(max = maxH).aspectRatio(sourceAspect).background(Color.Black)) {
        AndroidView(
            factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
            modifier = Modifier.fillMaxSize(),
        )
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(bounds) {
                    // Only drags that start on the window are taken, so the page can still scroll.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val win = SmartReframe.window(currentPath, bounds, currentTime * 1000)
                        val p = down.position
                        if (p.x / w !in win.left..win.right || p.y / h !in win.top..win.bottom) return@awaitEachGesture
                        player.playWhenReady = false
                        // Centre in source fractions, moved by the drag, then into the bounds' fractions.
                        var x = (win.left + win.right) / 2
                        var y = (win.top + win.bottom) / 2
                        fun emit(d: Offset) {
                            x += d.x / w
                            y += d.y / h
                            currentMove(
                                ((x - bounds.left) / bounds.widthFraction).toFloat(),
                                ((y - bounds.top) / bounds.heightFraction).toFloat(),
                            )
                        }
                        dragging = true
                        try {
                            val slop = awaitTouchSlopOrCancellation(down.id) { change, over -> change.consume(); emit(over) }
                            if (slop != null) drag(slop.id) { change -> emit(change.positionChange()); change.consume() }
                        } finally {
                            dragging = false
                        }
                    }
                },
        ) {
            val win = SmartReframe.window(path, bounds, timeMs * 1000)
            val tl = Offset((win.left * size.width).toFloat(), (win.top * size.height).toFloat())
            val sz = Size((win.widthFraction * size.width).toFloat(), (win.heightFraction * size.height).toFloat())
            // Dim what the window leaves out.
            val dim = Color.Black.copy(alpha = 0.55f)
            drawRect(dim, Offset.Zero, Size(size.width, tl.y))
            drawRect(dim, Offset(0f, tl.y + sz.height), Size(size.width, size.height - tl.y - sz.height))
            drawRect(dim, Offset(0f, tl.y), Size(tl.x, sz.height))
            drawRect(dim, Offset(tl.x + sz.width, tl.y), Size(size.width - tl.x - sz.width, sz.height))
            preview.topBox?.let { b -> drawBox(b, Color(0xFFFFC107)) }
            val colour = if (onKeyframe || dragging) Color(0xFF4FC3F7) else Color.White
            drawRect(colour, tl, sz, style = Stroke((if (dragging) 3 else 2).dp.toPx()))
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBox(b: CropRect, colour: Color) {
    drawRect(
        colour,
        Offset((b.left * size.width).toFloat(), (b.top * size.height).toFloat()),
        Size((b.widthFraction * size.width).toFloat(), (b.heightFraction * size.height).toFloat()),
        style = Stroke(2.dp.toPx()),
    )
}

/** Playhead and keyframe markers. Tap: jump (to a marker if one is under the finger). Long-press a marker: delete. Drag: scrub. */
@Composable
private fun Timeline(startMs: Long, endMs: Long, timeMs: Long, keyframes: List<Keyframe>, onSeek: (Long) -> Unit, onDelete: (Keyframe) -> Unit) {
    val span = (endMs - startMs).coerceAtLeast(1)
    val hitPx = with(LocalDensity.current) { 16.dp.toPx() }
    val current by rememberUpdatedState(keyframes)
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outlineVariant

    fun xOf(ms: Long, w: Float) = (ms - startMs).toFloat() / span * w
    fun msAt(x: Float, w: Float) = startMs + (x / w * span).toLong().coerceIn(0, span)

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(44.dp)
            .pointerInput(startMs, endMs) {
                detectTapGestures(
                    onTap = { p ->
                        val w = size.width.toFloat()
                        val hit = current.minByOrNull { abs(xOf(it.timeUs / 1000, w) - p.x) }?.takeIf { abs(xOf(it.timeUs / 1000, w) - p.x) <= hitPx }
                        onSeek(hit?.let { it.timeUs / 1000 } ?: msAt(p.x, w))
                    },
                    onLongPress = { p ->
                        val w = size.width.toFloat()
                        current.minByOrNull { abs(xOf(it.timeUs / 1000, w) - p.x) }
                            ?.takeIf { abs(xOf(it.timeUs / 1000, w) - p.x) <= hitPx }
                            ?.let(onDelete)
                    },
                )
            }
            .pointerInput(startMs, endMs) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    onSeek(msAt(change.position.x, size.width.toFloat()))
                }
            },
    ) {
        val mid = size.height / 2
        drawLine(track, Offset(0f, mid), Offset(size.width, mid), strokeWidth = 4.dp.toPx())
        keyframes.forEach { k ->
            val x = xOf(k.timeUs / 1000, size.width)
            val r = 7.dp.toPx()
            val diamond = Path().apply {
                moveTo(x, mid - r); lineTo(x + r, mid); lineTo(x, mid + r); lineTo(x - r, mid); close()
            }
            drawPath(diamond, accent)
        }
        val px = xOf(timeMs, size.width)
        drawLine(Color.Black, Offset(px, 0f), Offset(px, size.height), strokeWidth = 3.dp.toPx())
        drawLine(Color.White, Offset(px, 0f), Offset(px, size.height), strokeWidth = 1.5.dp.toPx())
    }
}

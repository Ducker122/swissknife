package com.swissknife.app.ui.cutout

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The cutout, fitted to the space and zoomable.
 *
 * Gestures: one finger paints (with [brush] set; otherwise it pans when zoomed in), two fingers always
 * pinch-zoom and pan, double-tap goes back to fit. A stroke that a second finger interrupts is dropped,
 * so starting a pinch never leaves a mark. While painting, a loupe in the top corner away from the
 * finger shows what is under it.
 *
 * Drawing: while the view moves only the screen-sized preview is scaled (cheap at any photo size);
 * once it settles, [onDetail] asks for a sharp full-resolution render of the visible part, drawn on top
 * as long as the view still matches it.
 */
@Composable
internal fun CutoutCanvas(
    bitmap: Bitmap,
    transparent: Boolean,
    frame: Int,
    dim: Boolean = false,
    view: Viewport = Viewport(),
    detail: DetailImage? = null,
    interactive: Boolean = false,
    brush: Float? = null,
    onView: (Viewport) -> Unit = {},
    onResetView: () -> Unit = {},
    onDetail: (DetailRequest?) -> Unit = {},
    onStrokeStart: (Float, Float) -> Unit = { _, _ -> },
    onStrokeMove: (Float, Float) -> Unit = { _, _ -> },
    onStrokeEnd: () -> Unit = {},
    onStrokeCancel: () -> Unit = {},
    onUndo: () -> Unit = {},
) {
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var cursor by remember { mutableStateOf<Offset?>(null) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val detailImage = remember(detail?.bitmap) { detail?.bitmap?.asImageBitmap() }

    // Gesture code runs in a long-lived coroutine: read the latest values through these.
    val currentView by rememberUpdatedState(view)
    val currentBrush by rememberUpdatedState(brush)
    val callbacks by rememberUpdatedState(
        Callbacks(onView, onResetView, onStrokeStart, onStrokeMove, onStrokeEnd, onStrokeCancel, onUndo),
    )

    fun fit(): ScreenRect = Viewport.fitRect(bitmap.width, bitmap.height, canvasSize.width.toFloat(), canvasSize.height.toFloat())

    // Ask for a sharp render once the view has been still for a moment (and after rotation).
    LaunchedEffect(bitmap, interactive) {
        if (!interactive) return@LaunchedEffect
        snapshotFlow { currentView to canvasSize }.collectLatest { (v, size) ->
            if (size.width == 0 || size.height == 0) return@collectLatest
            if (!v.zoomed) { onDetail(null); return@collectLatest }
            delay(DETAIL_SETTLE_MS)
            val f = Viewport.fitRect(bitmap.width, bitmap.height, size.width.toFloat(), size.height.toFloat())
            val visible = v.visible(f, size.width.toFloat(), size.height.toFloat())
            val w = (visible.width * f.width * v.scale).roundToInt()
            val h = (visible.height * f.height * v.scale).roundToInt()
            onDetail(DetailRequest(visible, max(1, w), max(1, h)))
        }
    }

    val input = if (!interactive) Modifier else Modifier.pointerInput(bitmap) {
        var lastTapAt = 0L
        var lastTapPos = Offset.Zero
        var lastTapPainted = false
        val doubleTapDistance = 48.dp.toPx()

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val cw = size.width.toFloat()
            val ch = size.height.toFloat()
            val f = Viewport.fitRect(bitmap.width, bitmap.height, cw, ch)
            var v = currentView
            val painter = currentBrush != null
            var mode = Mode.PENDING

            fun norm(p: Offset): Pair<Float, Float> {
                val n = v.toImage(p.x, p.y, f, cw, ch)
                return n.x.coerceIn(0f, 1f) to n.y.coerceIn(0f, 1f)
            }

            while (true) {
                val event = awaitPointerEvent()
                val pressed = event.changes.filter { it.pressed }
                if (pressed.isEmpty()) break

                if (pressed.size >= 2) {
                    if (mode == Mode.PAINT) { callbacks.strokeCancel(); cursor = null }
                    mode = Mode.TRANSFORM
                    val c = event.calculateCentroid(useCurrent = true)
                    val pan = event.calculatePan()
                    v = v.pan(pan.x, pan.y, f, cw, ch).zoom(event.calculateZoom(), c.x, c.y, f, cw, ch)
                    callbacks.view(v)
                    event.changes.forEach { it.consume() }
                    continue
                }
                if (mode == Mode.TRANSFORM) { event.changes.forEach { it.consume() }; continue } // wait for all fingers up

                val change = pressed.firstOrNull { it.id == down.id } ?: pressed.first()
                if (mode == Mode.PENDING && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    mode = if (painter) Mode.PAINT else Mode.PAN
                    if (mode == Mode.PAINT) {
                        norm(down.position).let { (x, y) -> callbacks.strokeStart(x, y) }
                    }
                }
                when (mode) {
                    Mode.PAINT -> {
                        cursor = change.position
                        norm(change.position).let { (x, y) -> callbacks.strokeMove(x, y) }
                    }
                    Mode.PAN -> if (v.zoomed) {
                        val d = change.positionChange()
                        v = v.pan(d.x, d.y, f, cw, ch)
                        callbacks.view(v)
                    }
                    else -> Unit
                }
                change.consume()
            }

            when (mode) {
                Mode.PAINT -> { callbacks.strokeEnd(); cursor = null }
                Mode.PENDING -> { // a tap
                    val now = down.uptimeMillis
                    val isDouble = now - lastTapAt < viewConfiguration.doubleTapTimeoutMillis &&
                        (down.position - lastTapPos).getDistance() < doubleTapDistance
                    if (isDouble) {
                        if (lastTapPainted) callbacks.undo() // the first tap's dot wasn't meant as paint
                        callbacks.resetView()
                        lastTapAt = 0L
                    } else {
                        lastTapPainted = painter
                        if (painter) {
                            norm(down.position).let { (x, y) -> callbacks.strokeStart(x, y) }
                            callbacks.strokeEnd()
                        }
                        lastTapAt = now
                        lastTapPos = down.position
                    }
                }
                else -> Unit
            }
        }
    }

    Canvas(Modifier.fillMaxSize().onSizeChanged { canvasSize = it }.then(input)) {
        if (canvasSize.width == 0) return@Canvas
        @Suppress("UNUSED_EXPRESSION") frame // read so each new frame redraws the in-place-updated bitmaps
        @Suppress("UNUSED_EXPRESSION") detail?.frame
        val cw = size.width
        val ch = size.height
        val f = fit()
        val shown = view.imageOnScreen(f, cw, ch)
        val sharp = detail?.takeIf { view.zoomed && it.view.near(view.visible(f, cw, ch)) }

        fun DrawScope.photo() {
            drawImage(
                image,
                dstOffset = IntOffset(shown.left.roundToInt(), shown.top.roundToInt()),
                dstSize = IntSize(shown.width.roundToInt(), shown.height.roundToInt()),
                alpha = if (dim) 0.5f else 1f,
                filterQuality = FilterQuality.Medium,
            )
            if (sharp != null && detailImage != null) {
                val tl = view.toScreen(sharp.area.left, sharp.area.top, f, cw, ch)
                val br = view.toScreen(sharp.area.right, sharp.area.bottom, f, cw, ch)
                drawImage(
                    detailImage,
                    dstOffset = IntOffset(tl.x.roundToInt(), tl.y.roundToInt()),
                    dstSize = IntSize((br.x - tl.x).roundToInt(), (br.y - tl.y).roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            }
        }

        clipRect(0f, 0f, cw, ch) {
            if (transparent) {
                val l = max(0f, shown.left); val t = max(0f, shown.top)
                checkerboard(Rect(l, t, min(cw, shown.right), min(ch, shown.bottom)), 12.dp.toPx())
            }
            photo()
        }

        val c = cursor
        val b = brush
        if (b != null && c != null) {
            val r = b * max(f.width, f.height) // same size on screen at any zoom
            ring(c, r)

            // Loupe in the top corner away from the finger.
            val d = LOUPE_SIZE.dp.toPx()
            val margin = 12.dp.toPx()
            val centre = Offset(if (c.x > cw / 2) margin + d / 2 else cw - margin - d / 2, margin + d / 2)
            val circle = Path().apply { addOval(Rect(centre, d / 2)) }
            clipPath(circle) {
                if (transparent) checkerboard(Rect(centre, d / 2), 8.dp.toPx()) else drawRect(Color.Black, centre - Offset(d / 2, d / 2), Size(d, d))
                withTransform({
                    translate(centre.x, centre.y)
                    scale(LOUPE_ZOOM, LOUPE_ZOOM, pivot = Offset.Zero)
                    translate(-c.x, -c.y)
                }) { photo() }
            }
            ring(centre, r * LOUPE_ZOOM)
            drawLine(Color.White, centre - Offset(6.dp.toPx(), 0f), centre + Offset(6.dp.toPx(), 0f), 1.dp.toPx())
            drawLine(Color.White, centre - Offset(0f, 6.dp.toPx()), centre + Offset(0f, 6.dp.toPx()), 1.dp.toPx())
            drawCircle(Color.White, d / 2, centre, style = Stroke(3.dp.toPx()))
            drawCircle(Color.Black.copy(alpha = 0.4f), d / 2 + 1.5.dp.toPx(), centre, style = Stroke(1.dp.toPx()))
        }
    }
}

private enum class Mode { PENDING, PAINT, PAN, TRANSFORM }

private class Callbacks(
    val view: (Viewport) -> Unit,
    val resetView: () -> Unit,
    val strokeStart: (Float, Float) -> Unit,
    val strokeMove: (Float, Float) -> Unit,
    val strokeEnd: () -> Unit,
    val strokeCancel: () -> Unit,
    val undo: () -> Unit,
)

/** Checkerboard in screen space (it doesn't zoom), clipped to [area]. */
private fun DrawScope.checkerboard(area: Rect, cell: Float) {
    if (area.width <= 0f || area.height <= 0f) return
    clipRect(area.left, area.top, area.right, area.bottom) {
        drawRect(Color(0xFFFFFFFF), area.topLeft, area.size)
        val dark = Color(0xFFDDDDDD)
        var y = area.top; var row = 0
        while (y < area.bottom) {
            var x = area.left + if (row % 2 == 0) 0f else cell
            while (x < area.right) {
                drawRect(dark, Offset(x, y), Size(cell, cell))
                x += 2 * cell
            }
            y += cell; row++
        }
    }
}

private fun DrawScope.ring(centre: Offset, r: Float) {
    drawCircle(Color.White, r, centre, style = Stroke(3.dp.toPx()))
    drawCircle(Color.Black, r, centre, style = Stroke(1.dp.toPx()))
}

private const val DETAIL_SETTLE_MS = 150L
private const val LOUPE_SIZE = 120
private const val LOUPE_ZOOM = 2f


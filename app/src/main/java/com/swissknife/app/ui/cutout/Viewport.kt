package com.swissknife.app.ui.cutout

import kotlin.math.max
import kotlin.math.min

/** A rectangle in screen pixels. */
data class ScreenRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
}

/** A rectangle in normalised image coordinates (0..1). */
data class ImageRect(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top

    fun near(o: ImageRect, eps: Float = 1e-4f) =
        kotlin.math.abs(left - o.left) < eps && kotlin.math.abs(top - o.top) < eps &&
            kotlin.math.abs(right - o.right) < eps && kotlin.math.abs(bottom - o.bottom) < eps
}

data class ScreenPoint(val x: Float, val y: Float)

/**
 * Zoom and pan of the cutout canvas: [scale] (1 = whole photo fitted to the canvas, up to [MAX_SCALE])
 * and the normalised image point shown at the canvas centre. Keeping the centre in image coordinates
 * (not pixels) means a rotation, which changes the canvas size, keeps showing the same part of the photo.
 *
 * All functions take the canvas size ([cw]×[ch]) and the photo's [fit] rectangle at scale 1 ([fitRect]).
 */
data class Viewport(val scale: Float = 1f, val centerX: Float = 0.5f, val centerY: Float = 0.5f) {

    val zoomed: Boolean get() = scale > 1.01f

    fun toScreen(nx: Float, ny: Float, fit: ScreenRect, cw: Float, ch: Float) = ScreenPoint(
        cw / 2 + (nx - centerX) * fit.width * scale,
        ch / 2 + (ny - centerY) * fit.height * scale,
    )

    fun toImage(sx: Float, sy: Float, fit: ScreenRect, cw: Float, ch: Float) = ScreenPoint(
        centerX + (sx - cw / 2) / (fit.width * scale),
        centerY + (sy - ch / 2) / (fit.height * scale),
    )

    /** Where the whole photo is drawn on screen (mostly off-screen when zoomed in). */
    fun imageOnScreen(fit: ScreenRect, cw: Float, ch: Float): ScreenRect {
        val tl = toScreen(0f, 0f, fit, cw, ch)
        return ScreenRect(tl.x, tl.y, fit.width * scale, fit.height * scale)
    }

    /** The part of the photo that is visible, clipped to the photo. */
    fun visible(fit: ScreenRect, cw: Float, ch: Float): ImageRect {
        val a = toImage(0f, 0f, fit, cw, ch)
        val b = toImage(cw, ch, fit, cw, ch)
        return ImageRect(max(0f, a.x), max(0f, a.y), min(1f, b.x), min(1f, b.y))
    }

    /** Zooms by [factor] about the screen point ([fx], [fy]): the photo under the fingers stays put. */
    fun zoom(factor: Float, fx: Float, fy: Float, fit: ScreenRect, cw: Float, ch: Float): Viewport {
        val s = (scale * factor).coerceIn(1f, MAX_SCALE)
        val p = toImage(fx, fy, fit, cw, ch)
        return Viewport(
            s,
            p.x - (fx - cw / 2) / (fit.width * s),
            p.y - (fy - ch / 2) / (fit.height * s),
        ).constrained(fit, cw, ch)
    }

    /** Moves the view with the fingers by ([dx], [dy]) screen pixels. */
    fun pan(dx: Float, dy: Float, fit: ScreenRect, cw: Float, ch: Float) =
        copy(centerX = centerX - dx / (fit.width * scale), centerY = centerY - dy / (fit.height * scale)).constrained(fit, cw, ch)

    /** Keeps the photo on screen: centred along an axis where it is smaller than the canvas, else edge to edge. */
    fun constrained(fit: ScreenRect, cw: Float, ch: Float): Viewport {
        fun axis(center: Float, canvas: Float, size: Float): Float {
            val half = canvas / (2 * size * scale)
            return if (half >= 0.5f) 0.5f else center.coerceIn(half, 1 - half)
        }
        return copy(centerX = axis(centerX, cw, fit.width), centerY = axis(centerY, ch, fit.height))
    }

    /**
     * A brush that is [screenFraction] of the fitted photo's longer side on screen, as a fraction of the
     * photo's longer side: it shrinks in the image as you zoom in, so the circle stays the same on screen.
     */
    fun brushRadius(screenFraction: Float) = screenFraction / scale

    companion object {
        const val MAX_SCALE = 8f

        /** The photo ([imageWidth]×[imageHeight]) fitted and centred in the canvas. */
        fun fitRect(imageWidth: Int, imageHeight: Int, cw: Float, ch: Float): ScreenRect {
            val s = min(cw / imageWidth, ch / imageHeight)
            val w = imageWidth * s
            val h = imageHeight * s
            return ScreenRect((cw - w) / 2, (ch - h) / 2, w, h)
        }
    }
}

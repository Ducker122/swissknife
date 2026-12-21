package com.swissknife.engine.vision

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class BrushMode { ERASE, RESTORE }

/**
 * One touch-up stroke in resolution-independent coordinates, so the same strokes can be
 * replayed on the small preview and on the full-size photo when saving.
 *
 * @param radius brush radius as a fraction of the image's longer side
 * @param points x0, y0, x1, y1, ... normalised to 0..1
 */
data class Stroke(val mode: BrushMode, val radius: Float, val points: List<Float>) {
    init { require(points.size % 2 == 0 && points.isNotEmpty()) }
}

object Brush {

    /** Fraction of the radius that is fully hard; the rest fades out smoothly. */
    private const val HARD = 0.6f

    /**
     * Applies a stroke to [alpha] in place. Coverage is the maximum over all stamps, so
     * overlapping stamps along one stroke don't compound: one stroke = one even pass.
     */
    fun apply(alpha: ByteArray, w: Int, h: Int, stroke: Stroke) = apply(alpha, w, h, stroke, Region.whole(w, h))

    /** Applies [stroke] to an [alpha] buffer that covers [region] of the image (zoomed-in detail). */
    fun apply(alpha: ByteArray, w: Int, h: Int, stroke: Stroke, region: Region) {
        val r = max(1f, stroke.radius * region.longSideOut)
        val px = FloatArray(stroke.points.size / 2) { region.outX(stroke.points[it * 2]) }
        val py = FloatArray(stroke.points.size / 2) { region.outY(stroke.points[it * 2 + 1]) }

        val left = max(0, (px.min() - r).toInt())
        val top = max(0, (py.min() - r).toInt())
        val right = min(w - 1, ceil(px.max() + r).toInt())
        val bottom = min(h - 1, ceil(py.max() + r).toInt())
        if (left > right || top > bottom) return
        val bw = right - left + 1
        val coverage = FloatArray(bw * (bottom - top + 1))

        fun stamp(cx: Float, cy: Float) {
            val x0 = max(left, (cx - r).toInt()); val x1 = min(right, ceil(cx + r).toInt())
            val y0 = max(top, (cy - r).toInt()); val y1 = min(bottom, ceil(cy + r).toInt())
            for (y in y0..y1) for (x in x0..x1) {
                val d = hypot(x + 0.5f - cx, y + 0.5f - cy) / r
                if (d >= 1f) continue
                val c = if (d <= HARD) 1f else smooth(1f - (d - HARD) / (1f - HARD))
                val i = (y - top) * bw + (x - left)
                if (c > coverage[i]) coverage[i] = c
            }
        }

        stamp(px[0], py[0])
        val step = max(1f, r / 3f)
        for (s in 1 until px.size) {
            val len = hypot(px[s] - px[s - 1], py[s] - py[s - 1])
            val n = max(1, ceil(len / step).toInt())
            for (k in 1..n) {
                val t = k.toFloat() / n
                stamp(px[s - 1] + (px[s] - px[s - 1]) * t, py[s - 1] + (py[s] - py[s - 1]) * t)
            }
        }

        for (y in top..bottom) for (x in left..right) {
            val c = coverage[(y - top) * bw + (x - left)]
            if (c == 0f) continue
            val i = y * w + x
            val a = MaskOps.alphaOf(alpha[i])
            val next = when (stroke.mode) {
                BrushMode.ERASE -> a * (1f - c)
                BrushMode.RESTORE -> a + (255 - a) * c
            }
            alpha[i] = next.roundToInt().coerceIn(0, 255).toByte()
        }
    }

    fun applyAll(alpha: ByteArray, w: Int, h: Int, strokes: List<Stroke>) {
        for (s in strokes) apply(alpha, w, h, s)
    }

    fun applyAll(alpha: ByteArray, w: Int, h: Int, strokes: List<Stroke>, region: Region) {
        for (s in strokes) apply(alpha, w, h, s, region)
    }

    private fun smooth(t: Float) = t * t * (3 - 2 * t)
}

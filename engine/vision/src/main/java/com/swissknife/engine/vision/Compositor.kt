package com.swissknife.engine.vision

import kotlin.math.max
import kotlin.math.roundToInt

/** What goes behind the cut-out subject. */
sealed interface Background {
    /** Keep the transparency (PNG). */
    data object Transparent : Background

    data class Solid(val argb: Int) : Background

    /** A small, already-blurred copy of the photo, stretched to fill the frame. */
    class Blurred(val pixels: IntArray, val width: Int, val height: Int) : Background
}

object Compositor {

    /**
     * Combines the photo with its alpha mask over [background]. Writes into [out]
     * (may be the same array as [pixels]). Output ints are non-premultiplied ARGB.
     */
    fun composite(pixels: IntArray, alpha: ByteArray, w: Int, h: Int, background: Background, out: IntArray = IntArray(w * h)): IntArray =
        composite(pixels, alpha, w, h, background, Region.whole(w, h), out)

    /** [composite] for a buffer covering [region] of the image; only matters for the blurred background. */
    fun composite(pixels: IntArray, alpha: ByteArray, w: Int, h: Int, background: Background, region: Region, out: IntArray): IntArray {
        when (background) {
            Background.Transparent -> for (i in 0 until w * h) {
                out[i] = (MaskOps.alphaOf(alpha[i]) shl 24) or (pixels[i] and 0xFFFFFF)
            }
            is Background.Solid -> for (i in 0 until w * h) {
                out[i] = blend(pixels[i], background.argb, MaskOps.alphaOf(alpha[i]))
            }
            is Background.Blurred -> {
                val xs = region.xAxis(background.width, w)
                val ys = region.yAxis(background.height, h)
                val bp = background.pixels
                val bw = background.width
                for (y in 0 until h) {
                    val r0 = ys.i0[y] * bw; val r1 = ys.i1[y] * bw; val fy = ys.f[y]
                    for (x in 0 until w) {
                        val fx = xs.f[x]
                        val bg = bilinear(bp[r0 + xs.i0[x]], bp[r0 + xs.i1[x]], bp[r1 + xs.i0[x]], bp[r1 + xs.i1[x]], fx, fy)
                        val i = y * w + x
                        out[i] = blend(pixels[i], bg, MaskOps.alphaOf(alpha[i]))
                    }
                }
            }
        }
        return out
    }

    /** Opaque blend of [fg] over [bg] with coverage [a] (0..255). */
    fun blend(fg: Int, bg: Int, a: Int): Int {
        fun ch(shift: Int) = (((fg shr shift) and 0xFF) * a + ((bg shr shift) and 0xFF) * (255 - a) + 127) / 255
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun bilinear(c00: Int, c10: Int, c01: Int, c11: Int, fx: Float, fy: Float): Int {
        fun ch(shift: Int): Int {
            val top = ((c00 shr shift) and 0xFF) * (1 - fx) + ((c10 shr shift) and 0xFF) * fx
            val bottom = ((c01 shr shift) and 0xFF) * (1 - fx) + ((c11 shr shift) and 0xFF) * fx
            return (top * (1 - fy) + bottom * fy).roundToInt()
        }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** Three passes of a separable box blur (≈ Gaussian). Meant for a small (~256 px) image. */
    fun blur(pixels: IntArray, w: Int, h: Int, radius: Int, passes: Int = 3): IntArray {
        var cur = pixels.copyOf()
        val tmp = IntArray(w * h)
        repeat(passes) {
            boxPass(cur, tmp, w, h, radius, horizontal = true)
            boxPass(tmp, cur, w, h, radius, horizontal = false)
        }
        return cur
    }

    private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        val span = 2 * r + 1
        for (line in 0 until lines) {
            fun at(k: Int): Int {
                val c = k.coerceIn(0, len - 1)
                return if (horizontal) src[line * w + c] else src[c * w + line]
            }
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) { val p = at(k); sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF }
            for (k in 0 until len) {
                val v = (0xFF shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
                if (horizontal) dst[line * w + k] = v else dst[k * w + line] = v
                val add = at(k + r + 1); val sub = at(k - r)
                sr += ((add shr 16) and 0xFF) - ((sub shr 16) and 0xFF)
                sg += ((add shr 8) and 0xFF) - ((sub shr 8) and 0xFF)
                sb += (add and 0xFF) - (sub and 0xFF)
            }
        }
    }

    /** Size that fits [w]x[h] inside [maxSide] keeping the aspect ratio (never upscales). */
    fun fit(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        val s = maxSide.toFloat() / max(w, h)
        if (s >= 1f) return w to h
        return max(1, (w * s).roundToInt()) to max(1, (h * s).roundToInt())
    }
}

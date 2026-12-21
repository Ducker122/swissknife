package com.swissknife.engine.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A single-channel float mask (0..1), row-major. */
class Mask(val width: Int, val height: Int, val values: FloatArray) {
    init {
        require(values.size == width * height) { "mask is ${values.size}, expected ${width}x$height" }
    }
}

/**
 * Pure mask maths (no Android types) so it can be unit-tested on the JVM.
 *
 * Images are ARGB_8888 ints (non-premultiplied, as Bitmap.getPixels returns them),
 * alpha masks are ByteArrays holding 0..255.
 */
object MaskOps {

    /** Stretches values to 0..1 like the U²-Net reference code does ((x - min) / (max - min)). */
    fun normalizeMinMax(values: FloatArray): FloatArray {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (v in values) { if (v < lo) lo = v; if (v > hi) hi = v }
        val range = hi - lo
        if (range < 1e-6f) return FloatArray(values.size) { values[it].coerceIn(0f, 1f) }
        return FloatArray(values.size) { (values[it] - lo) / range }
    }

    /** Precomputed bilinear sampling positions along one axis (pixel-centre aligned, like align_corners=false). */
    /**
     * Bilinear sampling positions along one axis: output pixel d covers full-image coordinate
     * `start + (d + 0.5) / scale`, read from a [src]-sized grid that spans the [full] image.
     */
    class Axis(src: Int, full: Int, start: Float, scale: Float, count: Int) {
        /** The whole image: [dst] output pixels over a [src]-sized grid. */
        constructor(src: Int, dst: Int) : this(src, dst, 0f, 1f, dst)

        val i0 = IntArray(count)
        val i1 = IntArray(count)
        val f = FloatArray(count)

        init {
            val toSrc = src.toFloat() / full
            for (d in 0 until count) {
                val s = ((start + (d + 0.5f) / scale) * toSrc - 0.5f).coerceIn(0f, (src - 1).toFloat())
                val lo = s.toInt()
                i0[d] = lo
                i1[d] = min(lo + 1, src - 1)
                f[d] = s - lo
            }
        }
    }

    fun resizeBilinear(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val xs = Axis(sw, dw)
        val ys = Axis(sh, dh)
        val out = FloatArray(dw * dh)
        for (y in 0 until dh) {
            val r0 = ys.i0[y] * sw
            val r1 = ys.i1[y] * sw
            val fy = ys.f[y]
            for (x in 0 until dw) {
                val fx = xs.f[x]
                val top = src[r0 + xs.i0[x]] * (1 - fx) + src[r0 + xs.i1[x]] * fx
                val bottom = src[r1 + xs.i0[x]] * (1 - fx) + src[r1 + xs.i1[x]] * fx
                out[y * dw + x] = top * (1 - fy) + bottom * fy
            }
        }
        return out
    }

    /** Plain upsampled alpha: what the cutout looks like without edge refinement. */
    fun alphaFromMask(mask: Mask, width: Int, height: Int): ByteArray {
        val v = resizeBilinear(mask.values, mask.width, mask.height, width, height)
        return ByteArray(v.size) { toByte(v[it]) }
    }

    /** [alphaFromMask] for just [region] of the image, [width]×[height] output pixels. */
    fun alphaFromMask(mask: Mask, width: Int, height: Int, region: Region): ByteArray {
        val xs = region.xAxis(mask.width, width)
        val ys = region.yAxis(mask.height, height)
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            val r0 = ys.i0[y] * mask.width; val r1 = ys.i1[y] * mask.width; val fy = ys.f[y]
            for (x in 0 until width) out[y * width + x] = toByte(lerp2(mask.values, r0, r1, xs.i0[x], xs.i1[x], xs.f[x], fy))
        }
        return out
    }

    fun luma(argb: Int): Float =
        (0.299f * ((argb shr 16) and 0xFF) + 0.587f * ((argb shr 8) and 0xFF) + 0.114f * (argb and 0xFF)) / 255f

    fun luma(pixels: IntArray): FloatArray = FloatArray(pixels.size) { luma(pixels[it]) }

    /** Mean over a (2r+1)² window, clamped at the borders, via an integral image. */
    fun boxMean(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val stride = w + 1
        val sat = DoubleArray(stride * (h + 1))
        for (y in 0 until h) {
            var row = 0.0
            for (x in 0 until w) {
                row += src[y * w + x]
                sat[(y + 1) * stride + x + 1] = sat[y * stride + x + 1] + row
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - r); val y1 = min(h - 1, y + r)
            for (x in 0 until w) {
                val x0 = max(0, x - r); val x1 = min(w - 1, x + r)
                val sum = sat[(y1 + 1) * stride + x1 + 1] - sat[y0 * stride + x1 + 1] -
                    sat[(y1 + 1) * stride + x0] + sat[y0 * stride + x0]
                out[y * w + x] = (sum / ((y1 - y0 + 1) * (x1 - x0 + 1))).toFloat()
            }
        }
        return out
    }

    /** Smoothed linear coefficients of a guided filter: output = a * guide + b. */
    class GuidedCoefficients(val width: Int, val height: Int, val a: FloatArray, val b: FloatArray)

    /**
     * He et al.'s guided filter (grey guide). The coefficients are computed at the guide's
     * (reduced) resolution and later applied at any resolution: the "fast guided filter".
     */
    fun guidedCoefficients(guide: FloatArray, p: FloatArray, w: Int, h: Int, r: Int, eps: Float): GuidedCoefficients {
        val meanI = boxMean(guide, w, h, r)
        val meanP = boxMean(p, w, h, r)
        val corrI = boxMean(FloatArray(w * h) { guide[it] * guide[it] }, w, h, r)
        val corrIp = boxMean(FloatArray(w * h) { guide[it] * p[it] }, w, h, r)
        val a = FloatArray(w * h)
        val b = FloatArray(w * h)
        for (i in 0 until w * h) {
            val varI = corrI[i] - meanI[i] * meanI[i]
            val covIp = corrIp[i] - meanI[i] * meanP[i]
            a[i] = covIp / (varI + eps)
            b[i] = meanP[i] - a[i] * meanI[i]
        }
        return GuidedCoefficients(w, h, boxMean(a, w, h, r), boxMean(b, w, h, r))
    }

    /** Long side of the guide image the HD refinement computes its coefficients at. */
    const val REFINE_GUIDE_SIDE = 1024

    /**
     * "HD cutout": guided-filter coefficients from a reduced copy of the photo ([guidePixels],
     * ~[REFINE_GUIDE_SIDE] px) and the model's low-res mask. Apply them with [applyGuided] at
     * full resolution so the alpha edge follows the real edges in the photo.
     */
    fun refineCoefficients(guidePixels: IntArray, gw: Int, gh: Int, mask: Mask): GuidedCoefficients {
        val p = resizeBilinear(mask.values, mask.width, mask.height, gw, gh)
        val r = max(1, max(gw, gh) / 512)
        return guidedCoefficients(luma(guidePixels), p, gw, gh, r, REFINE_EPS)
    }

    private const val REFINE_EPS = 1e-3f

    /**
     * Mild contrast curve after the guided filter: the filter's averaging leaves faint tails of
     * the model's soft edge on both sides; values under 10 % / over 90 % are snapped to 0 / 1,
     * the partial transparency in between (hair, fur) is kept.
     */
    fun contrast(v: Float): Float = ((v - REFINE_LOW) / (REFINE_HIGH - REFINE_LOW)).coerceIn(0f, 1f)

    private const val REFINE_LOW = 0.1f
    private const val REFINE_HIGH = 0.9f

    /** Applies guided-filter coefficients at the pixels' own resolution (e.g. the full photo). */
    fun applyGuided(c: GuidedCoefficients, pixels: IntArray, width: Int, height: Int): ByteArray =
        applyGuided(c, pixels, width, height, Region.whole(width, height))

    /** HD alpha for [region] only; [pixels] are that region of the photo at [width]×[height]. */
    fun applyGuided(c: GuidedCoefficients, pixels: IntArray, width: Int, height: Int, region: Region): ByteArray {
        val xs = region.xAxis(c.width, width)
        val ys = region.yAxis(c.height, height)
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            val r0 = ys.i0[y] * c.width
            val r1 = ys.i1[y] * c.width
            val fy = ys.f[y]
            for (x in 0 until width) {
                val fx = xs.f[x]
                val a = lerp2(c.a, r0, r1, xs.i0[x], xs.i1[x], fx, fy)
                val b = lerp2(c.b, r0, r1, xs.i0[x], xs.i1[x], fx, fy)
                val i = y * width + x
                out[i] = toByte(contrast(a * luma(pixels[i]) + b))
            }
        }
        return out
    }

    private fun lerp2(v: FloatArray, r0: Int, r1: Int, x0: Int, x1: Int, fx: Float, fy: Float): Float {
        val top = v[r0 + x0] * (1 - fx) + v[r0 + x1] * fx
        val bottom = v[r1 + x0] * (1 - fx) + v[r1 + x1] * fx
        return top * (1 - fy) + bottom * fy
    }

    fun toByte(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f).roundToInt().toByte()

    fun alphaOf(b: Byte): Int = b.toInt() and 0xFF
}

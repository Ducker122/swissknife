package com.swissknife.engine.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MaskOpsTest {

    @Test fun `min-max normalisation stretches to 0-1`() {
        val out = MaskOps.normalizeMinMax(floatArrayOf(0.2f, 0.4f, 0.6f))
        assertArrayEquals(floatArrayOf(0f, 0.5f, 1f), out, 1e-6f)
    }

    @Test fun `flat mask is left as is instead of dividing by zero`() {
        val out = MaskOps.normalizeMinMax(floatArrayOf(0.3f, 0.3f))
        assertArrayEquals(floatArrayOf(0.3f, 0.3f), out, 1e-6f)
    }

    @Test fun `bilinear resize keeps constants and corners`() {
        val src = floatArrayOf(0f, 1f, 0f, 1f) // 2x2: left column 0, right column 1
        val out = MaskOps.resizeBilinear(src, 2, 2, 8, 4)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(1f, out[7], 1e-6f)
        for (y in 0 until 4) for (x in 0 until 7) assertTrue("monotonic", out[y * 8 + x] <= out[y * 8 + x + 1])
        assertArrayEquals(FloatArray(12) { 0.7f }, MaskOps.resizeBilinear(FloatArray(4) { 0.7f }, 2, 2, 4, 3), 1e-6f)
    }

    @Test fun `alpha from mask is full resolution 0-255`() {
        val mask = Mask(2, 1, floatArrayOf(0f, 1f))
        val a = MaskOps.alphaFromMask(mask, 6, 3)
        assertEquals(18, a.size)
        assertEquals(0, MaskOps.alphaOf(a[0]))
        assertEquals(255, MaskOps.alphaOf(a[5]))
    }

    @Test fun `box mean matches brute force including borders`() {
        val w = 7; val h = 5
        val src = FloatArray(w * h) { ((it * 37) % 11) / 10f }
        val out = MaskOps.boxMean(src, w, h, 2)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f; var n = 0
            for (yy in maxOf(0, y - 2)..minOf(h - 1, y + 2)) for (xx in maxOf(0, x - 2)..minOf(w - 1, x + 2)) { sum += src[yy * w + xx]; n++ }
            assertEquals(sum / n, out[y * w + x], 1e-5f)
        }
    }

    /** The whole point of "HD": a blurry mask snaps to the real edge in the photo. */
    /**
     * The whole point of "HD", at the real pipeline's scales: a 4096 px photo, a 320 px model
     * mask and a 1024 px guide. Plain upsampling smears the edge over many pixels; the refined
     * alpha snaps to the photo's own edge.
     */
    @Test fun `HD refinement snaps a low-res mask onto the photo edge at full resolution`() {
        val fw = 4096; val fh = 8; val edge = 2500
        fun photo(w: Int, h: Int, e: Int) = IntArray(w * h) { if (it % w < e) 0xFF303030.toInt() else 0xFFD0D0D0.toInt() }
        val full = photo(fw, fh, edge)
        val gw = 1024; val guide = photo(gw, 2, edge / 4)
        // Model output at 320 px: a step at the edge, softened by one pixel like a real network.
        val mw = 320; val me = edge * mw / fw.toFloat()
        val mask = Mask(mw, 1, FloatArray(mw) { ((it + 0.5f - me) / 2f + 0.5f).coerceIn(0f, 1f) })

        val plain = MaskOps.alphaFromMask(mask, fw, fh)
        val hd = MaskOps.applyGuided(MaskOps.refineCoefficients(guide, gw, 2, mask), full, fw, fh)

        fun at(a: ByteArray, x: Int) = MaskOps.alphaOf(a[4 * fw + x])
        fun band(a: ByteArray) = (0 until fw).count { at(a, it) in 26..229 }
        fun biggestStep(a: ByteArray) = (1 until fw).maxOf { at(a, it) - at(a, it - 1) }
        // Plain upsampling: a gentle ramp, no single pixel decides the edge.
        assertTrue("plain step ${biggestStep(plain)}", biggestStep(plain) < 15)
        // HD: most of the transition happens exactly at the photo's edge pixel...
        assertTrue("HD step at the edge ${at(hd, edge) - at(hd, edge - 1)}", at(hd, edge) - at(hd, edge - 1) >= 100)
        // ...and what's left of the soft band is narrower than plain upsampling's.
        assertTrue("HD band ${band(hd)} px vs plain ${band(plain)} px", band(hd) < band(plain))
        // Far from the edge it's cleanly background / subject.
        assertTrue(at(hd, edge - 40) == 0 && at(hd, edge + 40) == 255)
    }

    @Test fun `guided coefficients applied at a higher resolution keep the structure`() {
        val w = 32; val h = 8
        val pixels = IntArray(w * h) { if (it % w < 16) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val p = FloatArray(w * h) { if (it % w < 16) 0f else 1f }
        val c = MaskOps.guidedCoefficients(MaskOps.luma(pixels), p, w, h, 2, 1e-3f)
        val big = 4
        val bigPixels = IntArray(w * big * h * big) { if (it % (w * big) < 16 * big) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val alpha = MaskOps.applyGuided(c, bigPixels, w * big, h * big)
        val row = 4 * big * w * big
        assertTrue(MaskOps.alphaOf(alpha[row + 2]) < 10)
        assertTrue(MaskOps.alphaOf(alpha[row + w * big - 3]) > 245)
    }

    @Test fun `luma of white and black`() {
        assertTrue(abs(MaskOps.luma(0xFFFFFFFF.toInt()) - 1f) < 1e-4f)
        assertEquals(0f, MaskOps.luma(0xFF000000.toInt()), 0f)
    }
}

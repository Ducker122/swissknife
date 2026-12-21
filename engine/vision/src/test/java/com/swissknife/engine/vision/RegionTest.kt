package com.swissknife.engine.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** A zoomed-in region must show exactly what the full-size image shows there. */
class RegionTest {
    private val w = 200
    private val h = 120
    private val rnd = Random(7)
    private val mask = Mask(32, 20, FloatArray(32 * 20) { rnd.nextFloat() })
    private val pixels = IntArray(w * h) { (0xFF shl 24) or rnd.nextInt(0xFFFFFF) }

    // Region = full pixels 50..149 × 24..95 at 1:1, so it must equal a plain crop.
    private val rx = 50; private val ry = 24; private val rw = 100; private val rh = 72
    private val region = Region.of(w, h, rx / w.toFloat(), ry / h.toFloat(), (rx + rw) / w.toFloat(), (ry + rh) / h.toFloat(), rw, rh)

    private fun <T> crop(full: T, get: (T, Int) -> Byte): ByteArray = ByteArray(rw * rh) { i -> get(full, (ry + i / rw) * w + rx + i % rw) }

    @Test fun `mask alpha of a region equals the crop of the full alpha`() {
        val full = MaskOps.alphaFromMask(mask, w, h)
        assertArrayEquals(crop(full) { a, i -> a[i] }, MaskOps.alphaFromMask(mask, rw, rh, region))
    }

    @Test fun `HD alpha of a region equals the crop of the full HD alpha`() {
        val c = MaskOps.refineCoefficients(pixels, w, h, mask)
        val full = MaskOps.applyGuided(c, pixels, w, h)
        val regionPixels = IntArray(rw * rh) { i -> pixels[(ry + i / rw) * w + rx + i % rw] }
        assertArrayEquals(crop(full) { a, i -> a[i] }, MaskOps.applyGuided(c, regionPixels, rw, rh, region))
    }

    @Test fun `a stroke lands on the same pixels in a region as in the full image`() {
        val stroke = Stroke(BrushMode.ERASE, 0.05f, listOf(0.3f, 0.3f, 0.6f, 0.55f))
        val full = ByteArray(w * h) { -1 }.also { Brush.apply(it, w, h, stroke) }
        val part = ByteArray(rw * rh) { -1 }.also { Brush.apply(it, rw, rh, stroke, region) }
        assertArrayEquals(crop(full) { a, i -> a[i] }, part)
    }

    @Test fun `zoomed 4x, a dot is centred and 4x wider in output pixels`() {
        // Region around the image centre, 50×30 full pixels drawn at 200×120 (4×).
        val zoom = Region.of(w, h, 0.375f, 0.375f, 0.625f, 0.625f, 200, 120)
        val dot = Stroke(BrushMode.ERASE, 0.02f, listOf(0.5f, 0.5f)) // radius 4 px in the full image
        val a = ByteArray(200 * 120) { -1 }.also { Brush.apply(it, 200, 120, dot, zoom) }
        assertEquals("centre erased", 0, MaskOps.alphaOf(a[60 * 200 + 100]))
        assertEquals("corner untouched", 255, MaskOps.alphaOf(a[0]))
        // Hard core is 60 % of the 16 px output radius: 9 px off-centre is still fully erased, 17 px is not touched.
        assertEquals(0, MaskOps.alphaOf(a[60 * 200 + 109]))
        assertEquals(255, MaskOps.alphaOf(a[60 * 200 + 117]))
    }

    @Test fun `blurred background of a region equals the crop of the full composite`() {
        val bg = Background.Blurred(IntArray(16 * 10) { (0xFF shl 24) or rnd.nextInt(0xFFFFFF) }, 16, 10)
        val alpha = MaskOps.alphaFromMask(mask, w, h)
        val full = Compositor.composite(pixels, alpha, w, h, bg)
        val regionPixels = IntArray(rw * rh) { i -> pixels[(ry + i / rw) * w + rx + i % rw] }
        val regionAlpha = MaskOps.alphaFromMask(mask, rw, rh, region)
        val part = Compositor.composite(regionPixels, regionAlpha, rw, rh, bg, region, IntArray(rw * rh))
        assertArrayEquals(IntArray(rw * rh) { i -> full[(ry + i / rw) * w + rx + i % rw] }, part)
    }

    @Test fun `region layer caches strokes, and undo or a replaced stroke replays from the base`() {
        val base = MaskOps.alphaFromMask(mask, rw, rh, region)
        val layer = RegionLayer(rw, rh, region, base)
        val s1 = Stroke(BrushMode.ERASE, 0.05f, listOf(0.4f, 0.4f))
        val s2 = Stroke(BrushMode.ERASE, 0.05f, listOf(0.6f, 0.6f))
        fun expected(vararg s: Stroke) = base.copyOf().also { a -> s.forEach { Brush.apply(a, rw, rh, it, region) } }

        assertArrayEquals(expected(s1), layer.render(listOf(s1), null))
        assertArrayEquals(expected(s1, s2), layer.render(listOf(s1), s2)) // s2 still being drawn
        assertArrayEquals(expected(s1, s2), layer.render(listOf(s1, s2), null))
        assertArrayEquals("undo", expected(s1), layer.render(listOf(s1), null))
        val s3 = Stroke(BrushMode.RESTORE, 0.1f, listOf(0.5f, 0.5f))
        assertArrayEquals("undo + new stroke between renders", expected(s1, s3), layer.render(listOf(s1, s3), null))
        assertNotEquals(expected(s1, s2).toList(), expected(s1, s3).toList())
    }

    @Test fun `editor cancel drops only the stroke in progress`() {
        val ed = CutoutEditor(10, 10).apply { setBase(ByteArray(100) { -1 }) }
        ed.begin(BrushMode.ERASE, 0.2f, 0.5f, 0.5f); ed.end()
        ed.begin(BrushMode.ERASE, 0.2f, 0.1f, 0.1f); ed.extend(0.2f, 0.2f)
        assertTrue(ed.cancel())
        val (finished, live) = ed.snapshot()
        assertEquals(1, finished.size)
        assertEquals(null, live)
        assertEquals(false, ed.cancel())
    }
}

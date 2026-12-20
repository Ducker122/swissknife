package com.swissknife.engine.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrushAndCompositorTest {

    private fun full(w: Int, h: Int) = ByteArray(w * h) { 255.toByte() }
    private fun a(alpha: ByteArray, w: Int, x: Int, y: Int) = MaskOps.alphaOf(alpha[y * w + x])

    @Test fun `erase clears the centre and leaves far pixels alone`() {
        val w = 100; val h = 100
        val alpha = full(w, h)
        Brush.apply(alpha, w, h, Stroke(BrushMode.ERASE, radius = 0.1f, points = listOf(0.5f, 0.5f)))
        assertEquals(0, a(alpha, w, 50, 50))
        assertEquals(255, a(alpha, w, 5, 5))
        val edge = a(alpha, w, 58, 50) // between the hard core (6 px) and the rim (10 px)
        assertTrue("soft edge: $edge", edge in 1..254)
    }

    @Test fun `restore brings back erased pixels`() {
        val w = 50; val h = 50
        val alpha = ByteArray(w * h)
        Brush.apply(alpha, w, h, Stroke(BrushMode.RESTORE, 0.2f, listOf(0.5f, 0.5f)))
        assertEquals(255, a(alpha, w, 25, 25))
        assertEquals(0, a(alpha, w, 0, 0))
    }

    @Test fun `a drag covers the whole line evenly without compounding`() {
        val w = 200; val h = 50
        val alpha = full(w, h)
        Brush.apply(alpha, w, h, Stroke(BrushMode.ERASE, 0.03f, listOf(0.1f, 0.5f, 0.9f, 0.5f)))
        for (x in 20..180) assertEquals("x=$x", 0, a(alpha, w, x, 25))
        // Same distance from the line everywhere along it -> same soft-edge value.
        val samples = (40..160 step 20).map { a(alpha, w, it, 25 + 5) }.toSet()
        assertEquals("even edge $samples", 1, samples.size)
    }

    @Test fun `strokes replay identically at any resolution`() {
        val strokes = listOf(
            Stroke(BrushMode.ERASE, 0.1f, listOf(0.2f, 0.2f, 0.8f, 0.8f)),
            Stroke(BrushMode.RESTORE, 0.05f, listOf(0.5f, 0.5f)),
        )
        val small = full(100, 100).also { Brush.applyAll(it, 100, 100, strokes) }
        val big = full(400, 400).also { Brush.applyAll(it, 400, 400, strokes) }
        for ((x, y) in listOf(0.5f to 0.5f, 0.3f to 0.3f, 0.9f to 0.1f)) {
            assertEquals(a(small, 100, (x * 100).toInt(), (y * 100).toInt()).toFloat(),
                a(big, 400, (x * 400).toInt(), (y * 400).toInt()).toFloat(), 30f)
        }
    }

    @Test fun `transparent background keeps colour and puts mask in alpha`() {
        val out = Compositor.composite(intArrayOf(0xFF336699.toInt()), byteArrayOf(128.toByte()), 1, 1, Background.Transparent)
        assertEquals(0x80336699.toInt(), out[0])
    }

    @Test fun `solid background blends and is opaque`() {
        val px = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt())
        val alpha = byteArrayOf(255.toByte(), 0, 128.toByte())
        val out = Compositor.composite(px, alpha, 3, 1, Background.Solid(0xFF000000.toInt()))
        assertEquals(0xFFFFFFFF.toInt(), out[0])
        assertEquals(0xFF000000.toInt(), out[1])
        assertEquals(0xFF808080.toInt(), out[2])
    }

    @Test fun `blurred background is stretched to the photo size`() {
        val bg = Background.Blurred(intArrayOf(0xFFFF0000.toInt(), 0xFF0000FF.toInt()), 2, 1)
        val out = Compositor.composite(IntArray(8), ByteArray(8), 8, 1, bg)
        assertEquals(0xFFFF0000.toInt(), out[0])
        assertEquals(0xFF0000FF.toInt(), out[7])
        assertTrue((out[4] shr 16 and 0xFF) in 1..254)
    }

    @Test fun `blur smooths a hard edge and keeps flat areas`() {
        val w = 20; val h = 3
        val px = IntArray(w * h) { if (it % w < 10) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val out = Compositor.blur(px, w, h, radius = 2)
        assertEquals(0xFF000000.toInt(), out[w + 0])
        assertEquals(0xFFFFFFFF.toInt(), out[w + 19])
        assertTrue((out[w + 9] and 0xFF) in 1..254)
    }

    @Test fun `fit never upscales and keeps aspect`() {
        assertEquals(1280 to 960, Compositor.fit(4000, 3000, 1280))
        assertEquals(300 to 200, Compositor.fit(300, 200, 1280))
        assertEquals(720 to 1280, Compositor.fit(2160, 3840, 1280))
    }
}

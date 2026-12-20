package com.swissknife.engine.vision

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CutoutEditorTest {
    private val w = 40
    private val h = 30
    private fun opaque() = ByteArray(w * h) { 255.toByte() }
    private fun a(alpha: ByteArray, x: Int, y: Int) = MaskOps.alphaOf(alpha[y * w + x])

    @Test fun `stroke in progress shows live and is kept on end`() {
        val e = CutoutEditor(w, h).apply { setBase(opaque()) }
        e.begin(BrushMode.ERASE, 0.1f, 0.5f, 0.5f)
        assertEquals(0, a(e.render(), 20, 15))
        assertEquals(0, e.strokeCount)
        e.end()
        assertEquals(1, e.strokeCount)
        assertEquals(0, a(e.render(), 20, 15))
    }

    @Test fun `undo removes the last stroke only`() {
        val e = CutoutEditor(w, h).apply { setBase(opaque()) }
        e.begin(BrushMode.ERASE, 0.05f, 0.2f, 0.5f); e.end()
        e.begin(BrushMode.ERASE, 0.05f, 0.8f, 0.5f); e.end()
        assertTrue(e.undo())
        val out = e.render()
        assertEquals(0, a(out, 8, 15))
        assertEquals(255, a(out, 32, 15))
        assertTrue(e.undo())
        assertFalse(e.undo())
        assertArrayEquals(opaque(), e.render())
    }

    @Test fun `strokes survive a new base, e g switching HD or engine`() {
        val e = CutoutEditor(w, h).apply { setBase(ByteArray(w * h)) }
        e.begin(BrushMode.RESTORE, 0.1f, 0.5f, 0.5f); e.end()
        assertEquals(255, a(e.render(), 20, 15))
        e.setBase(ByteArray(w * h) { 100 })
        val out = e.render()
        assertEquals(255, a(out, 20, 15))
        assertEquals(100, a(out, 1, 1))
    }

    @Test fun `extend draws a line`() {
        val e = CutoutEditor(w, h).apply { setBase(opaque()) }
        e.begin(BrushMode.ERASE, 0.03f, 0.1f, 0.5f)
        e.extend(0.9f, 0.5f)
        e.end()
        val out = e.render()
        for (x in 6..34) assertEquals("x=$x", 0, a(out, x, 15))
        assertEquals(listOf(0.1f, 0.5f, 0.9f, 0.5f), e.strokes().single().points)
    }

    @Test fun `render returns a copy the caller may keep`() {
        val e = CutoutEditor(w, h).apply { setBase(opaque()) }
        val first = e.render()
        e.begin(BrushMode.ERASE, 0.1f, 0.5f, 0.5f); e.end()
        e.render()
        assertEquals(255, a(first, 20, 15))
    }
}

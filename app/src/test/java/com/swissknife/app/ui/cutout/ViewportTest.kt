package com.swissknife.app.ui.cutout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportTest {
    // A 4000×3000 photo on a 1080×1600 portrait canvas: fitted to 1080×810, centred vertically.
    private val cw = 1080f
    private val ch = 1600f
    private val fit = Viewport.fitRect(4000, 3000, cw, ch)
    private val eps = 1e-3f

    private fun assertPoint(x: Float, y: Float, p: ScreenPoint) {
        assertEquals("x", x, p.x, eps)
        assertEquals("y", y, p.y, eps)
    }

    @Test fun `fit rect centres the photo`() {
        assertEquals(0f, fit.left, eps); assertEquals(395f, fit.top, eps)
        assertEquals(1080f, fit.width, eps); assertEquals(810f, fit.height, eps)
    }

    @Test fun `at fit, screen maps to the fitted rectangle`() {
        val v = Viewport()
        assertPoint(0f, 0f, v.toImage(0f, 395f, fit, cw, ch))
        assertPoint(1f, 1f, v.toImage(1080f, 1205f, fit, cw, ch))
        assertPoint(0.25f, 0.5f, v.toImage(270f, 800f, fit, cw, ch))
        assertEquals(ImageRect(0f, 0f, 1f, 1f), v.visible(fit, cw, ch))
    }

    @Test fun `screen and image mapping round-trip at many zooms and pans`() {
        for (scale in listOf(1f, 1.5f, 2f, 3.7f, 8f)) for (cx in listOf(0.2f, 0.5f, 0.81f)) for (cy in listOf(0.1f, 0.5f, 0.9f)) {
            val v = Viewport(scale, cx, cy)
            for ((sx, sy) in listOf(0f to 0f, 540f to 800f, 1079f to 1599f, 123f to 1456f)) {
                val n = v.toImage(sx, sy, fit, cw, ch)
                assertPoint(sx, sy, v.toScreen(n.x, n.y, fit, cw, ch))
            }
            // The canvas centre always shows the view's centre point.
            assertPoint(cx, cy, v.toImage(cw / 2, ch / 2, fit, cw, ch))
        }
    }

    @Test fun `zoom keeps the image point under the fingers in place`() {
        val focus = ScreenPoint(700f, 900f)
        var v = Viewport()
        val before = v.toImage(focus.x, focus.y, fit, cw, ch)
        v = v.zoom(3f, focus.x, focus.y, fit, cw, ch)
        assertEquals(3f, v.scale, eps)
        assertPoint(before.x, before.y, v.toImage(focus.x, focus.y, fit, cw, ch))
        // and again from a zoomed state
        val f2 = ScreenPoint(200f, 600f)
        val b2 = v.toImage(f2.x, f2.y, fit, cw, ch)
        v = v.zoom(1.5f, f2.x, f2.y, fit, cw, ch)
        assertPoint(b2.x, b2.y, v.toImage(f2.x, f2.y, fit, cw, ch))
    }

    @Test fun `zoom is limited to 1x to 8x`() {
        assertEquals(8f, Viewport().zoom(100f, 540f, 800f, fit, cw, ch).scale, eps)
        assertEquals(Viewport(), Viewport(4f, 0.3f, 0.3f).zoom(0.01f, 540f, 800f, fit, cw, ch))
    }

    @Test fun `pan moves the photo with the fingers`() {
        val v = Viewport(4f, 0.5f, 0.5f)
        val p = v.toImage(500f, 700f, fit, cw, ch)
        val moved = v.pan(-120f, 40f, fit, cw, ch)
        assertPoint(p.x, p.y, moved.toImage(500f - 120f, 700f + 40f, fit, cw, ch))
    }

    @Test fun `the photo can't be dragged off screen`() {
        // Zoomed 2x: half the photo's width is visible, so the centre stays within 0.25..0.75.
        val v = Viewport(2f, 0.5f, 0.5f).pan(100_000f, 0f, fit, cw, ch)
        assertEquals(0.25f, v.centerX, eps)
        val left = v.imageOnScreen(fit, cw, ch)
        assertEquals("photo's left edge at the canvas edge", 0f, left.left, eps)
        // Vertically the 2x photo (1620 px) just exceeds the canvas (1600 px): only 10 px of play.
        val up = Viewport(2f, 0.5f, 0.5f).pan(0f, 100_000f, fit, cw, ch).imageOnScreen(fit, cw, ch)
        assertEquals(0f, up.top, eps)
        // At 1x the photo is smaller than the canvas vertically: it stays centred.
        assertEquals(0.5f, Viewport(1f, 0.5f, 0.5f).pan(0f, 500f, fit, cw, ch).centerY, eps)
    }

    @Test fun `visible part shrinks with zoom and follows the pan`() {
        val v = Viewport(4f, 0.3f, 0.6f).constrained(fit, cw, ch)
        val r = v.visible(fit, cw, ch)
        assertEquals(0.25f, r.width, eps) // 1080 px of a 4320 px-wide photo
        assertEquals(0.3f, (r.left + r.right) / 2, eps)
        assertTrue(r.height < 0.5f)
    }

    @Test fun `brush stays the same size on screen, so it gets finer in the image`() {
        val screenFraction = 0.05f
        for (scale in listOf(1f, 2f, 8f)) {
            val v = Viewport(scale)
            val imageRadius = v.brushRadius(screenFraction)
            // Radius on screen = image radius × the photo's longer side on screen.
            assertEquals(screenFraction * fit.width, imageRadius * fit.width * scale, eps)
        }
        assertEquals(0.05f / 8, Viewport(8f).brushRadius(0.05f), 1e-6f)
    }

    @Test fun `rotation keeps showing the same part of the photo`() {
        val v = Viewport(3f, 0.62f, 0.4f)
        val landscape = Viewport.fitRect(4000, 3000, 1600f, 1080f)
        val c1 = v.toImage(cw / 2, ch / 2, fit, cw, ch)
        val c2 = v.constrained(landscape, 1600f, 1080f).toImage(800f, 540f, landscape, 1600f, 1080f)
        assertPoint(c1.x, c1.y, c2)
    }
}

package com.swissknife.core.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DisplayGeometryTest {
    private fun size(w: Int, h: Int, rot: Int, par: Double = 1.0) = DisplayGeometry.displaySize(w, h, rot, par)

    @Test fun `rotation swaps width and height for quarter turns only`() {
        assertEquals(DisplayGeometry.Size(1920, 1080), size(1920, 1080, 0))
        assertEquals(DisplayGeometry.Size(1080, 1920), size(1920, 1080, 90))
        assertEquals(DisplayGeometry.Size(1920, 1080), size(1920, 1080, 180))
        assertEquals(DisplayGeometry.Size(1080, 1920), size(1920, 1080, 270))
        assertEquals(DisplayGeometry.Size(1080, 1920), size(1920, 1080, -90))
    }

    @Test fun `pixel aspect widens or heightens the picture before rotating`() {
        // Anamorphic 16:9 stored as 1440x1080 with 4:3 pixels.
        assertEquals(DisplayGeometry.Size(1920, 1080), size(1440, 1080, 0, 4.0 / 3))
        // Tall pixels: height grows instead of width shrinking.
        assertEquals(DisplayGeometry.Size(1080, 1440), size(1080, 1080, 0, 0.75))
        // PAR applies to the coded frame, then rotation.
        assertEquals(DisplayGeometry.Size(1080, 1920), size(1440, 1080, 90, 4.0 / 3))
        // Nonsense PAR is ignored.
        assertEquals(DisplayGeometry.Size(640, 480), size(640, 480, 0, 0.0))
        assertEquals(DisplayGeometry.Size(640, 480), size(640, 480, 0, Double.NaN))
    }

    @Test fun `a landscape video is never treated as 9x16`() {
        val vertical = ExportPreset.VERTICAL_SHORT
        // Coded portrait-looking but anamorphic: 1080x1920 storage with 3.16:1 pixels shows wide.
        val anamorphic = size(1080, 1920, 0, 3.16)
        assertTrue(anamorphic.width > anamorphic.height)
        assertTrue(vertical.needsReframe(anamorphic.width, anamorphic.height))
        // A phone clip filmed sideways: coded 1080x1920, rotated 90 → shown landscape.
        val sideways = size(1080, 1920, 90)
        assertTrue(vertical.needsReframe(sideways.width, sideways.height))
        // A real vertical clip, coded landscape with rotation 90.
        val upright = size(1920, 1080, 90)
        assertFalse(vertical.needsReframe(upright.width, upright.height))
    }

    @Test fun `odd rotations snap to the nearest quarter turn`() {
        assertEquals(0, DisplayGeometry.normaliseRotation(360))
        assertEquals(90, DisplayGeometry.normaliseRotation(450))
        assertEquals(270, DisplayGeometry.normaliseRotation(-90))
        assertEquals(180, DisplayGeometry.normaliseRotation(179))
    }
}

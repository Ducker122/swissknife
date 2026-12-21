package com.swissknife.app.ui.trim

import com.swissknife.core.pipeline.ExportPreset
import com.swissknife.core.pipeline.ReframeMode
import com.swissknife.core.pipeline.SourceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimUiStateTest {
    private fun state(w: Int, h: Int, preset: ExportPreset?, mode: ReframeMode = ReframeMode.CROP) =
        TrimUiState(TrimUiState.Phase.READY, SourceInfo(w, h, 10_000), 0, 10_000, preset = preset, reframeMode = mode)

    @Test fun `landscape into 9x16 shows an active switch`() {
        val s = state(1920, 1080, ExportPreset.VERTICAL_SHORT)
        assertTrue(s.showReframeChoice)
        assertTrue(s.reframeNeeded)
        assertNull(s.reframeNote)
    }

    @Test fun `vertical into 9x16 still shows the switch, disabled, with a note`() {
        val s = state(1080, 1920, ExportPreset.VERTICAL_SHORT, ReframeMode.SMART)
        assertTrue(s.showReframeChoice)
        assertFalse(s.reframeNeeded)
        assertEquals("Already 9:16, no reframe needed", s.reframeNote)
        assertFalse("no analysis when nothing needs reframing", s.smartActive)
    }

    @Test fun `smart zoom is offered only when the shape already matches`() {
        val vertical = state(1080, 1920, ExportPreset.VERTICAL_SHORT).copy(smartZoom = true, zoom = 1.4f)
        assertTrue(vertical.zoomAvailable)
        assertEquals(ReframeMode.SMART_ZOOM, vertical.effectiveMode)
        assertTrue(vertical.smartActive)
        // Off: nothing to analyse, plain export.
        assertFalse(vertical.copy(smartZoom = false).smartActive)
        // Landscape: the four-way switch decides, smart zoom is ignored.
        val landscape = state(1920, 1080, ExportPreset.VERTICAL_SHORT, ReframeMode.FIT).copy(smartZoom = true)
        assertFalse(landscape.zoomAvailable)
        assertEquals(ReframeMode.FIT, landscape.effectiveMode)
    }

    @Test fun `gaming layout is offered for landscape into 9x16 only`() {
        assertTrue(state(1920, 1080, ExportPreset.VERTICAL_SHORT).gamingAvailable)
        assertFalse(state(1080, 1920, ExportPreset.VERTICAL_SHORT).gamingAvailable)
        assertFalse(state(1080, 1920, ExportPreset.YOUTUBE).gamingAvailable)
        // Not a smart mode: no analysis before export.
        assertFalse(state(1920, 1080, ExportPreset.VERTICAL_SHORT, ReframeMode.GAMING).smartActive)
    }

    @Test fun `presets that keep the shape have no switch`() {
        assertFalse(state(1920, 1080, ExportPreset.WHATSAPP).showReframeChoice)
        assertFalse(state(1920, 1080, null).showReframeChoice)
    }

    @Test fun `smart crop needs analysis only when the shape changes`() {
        assertTrue(state(1920, 1080, ExportPreset.VERTICAL_SHORT, ReframeMode.SMART).smartActive)
        assertFalse(state(1920, 1080, ExportPreset.VERTICAL_SHORT, ReframeMode.FIT).smartActive)
    }
}

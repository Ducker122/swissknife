package com.swissknife.engine.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionDecodersTest {

    @Test fun `anchor counts match the model outputs`() {
        assertEquals(896 * 2, DetectionDecoders.blazeAnchors.size)
        assertEquals(19206 * 4, DetectionDecoders.efficientDetAnchors().size)
    }

    @Test fun `blaze face box is offset from its anchor and scaled by the input size`() {
        val regs = FloatArray(896 * 16)
        val logits = FloatArray(896) { -10f }
        // Anchor 0 sits at (1/32, 1/32); move it by 64 px and make it 32 px wide.
        logits[0] = 3f
        regs[0] = 64f; regs[1] = 32f; regs[2] = 32f; regs[3] = 40f
        val boxes = DetectionDecoders.decodeBlazeFace(regs, logits, 0.5f)
        assertEquals(1, boxes.size)
        val b = boxes.single()
        assertEquals(1 / 32f + 0.5f, b.cx, 1e-5f)
        assertEquals(1 / 32f + 0.25f, b.cy, 1e-5f)
        assertEquals(0.25f, b.w, 1e-5f)
        assertEquals(40f / 128, b.h, 1e-5f)
    }

    @Test fun `efficientdet zero encoding gives the anchor itself`() {
        val anchors = DetectionDecoders.efficientDetAnchors()
        val n = anchors.size / 4
        val scores = FloatArray(n * 90)
        val enc = FloatArray(n * 4)
        val i = 1234
        scores[i * 90] = 0.9f
        scores[i * 90 + 5] = 0.95f // another class: ignored
        val b = DetectionDecoders.decodeEfficientDet(scores, enc, 90, 0, 0.4f).single()
        assertEquals(anchors[i * 4] / 320, b.cx, 1e-5f)
        assertEquals(anchors[i * 4 + 2] / 320, b.w, 1e-5f)
        assertEquals(0.9f, b.score, 0f)
    }

    @Test fun `nms keeps the best of overlapping boxes and separate ones`() {
        val kept = DetectionDecoders.nms(
            listOf(Box(0.5f, 0.5f, 0.2f, 0.2f, 0.6f), Box(0.51f, 0.5f, 0.2f, 0.2f, 0.9f), Box(0.1f, 0.1f, 0.1f, 0.1f, 0.7f)),
            0.3f,
        )
        assertEquals(listOf(0.9f, 0.7f), kept.map { it.score })
    }

    @Test fun `square tiles cover landscape, portrait and square frames with overlap`() {
        assertEquals(listOf(0 to 0), DetectionDecoders.squareTiles(256, 256))
        val land = DetectionDecoders.squareTiles(455, 256)
        assertEquals(listOf(0 to 0, 99 to 0, 199 to 0), land)
        val port = DetectionDecoders.squareTiles(256, 455)
        assertEquals(listOf(0 to 0, 0 to 99, 0 to 199), port)
        // Neighbouring tiles overlap by at least half a tile.
        land.zipWithNext().forEach { (a, b) -> assertTrue(b.first - a.first <= 128) }
    }
}

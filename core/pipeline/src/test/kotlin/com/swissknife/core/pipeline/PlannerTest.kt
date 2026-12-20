package com.swissknife.core.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlannerTest {
    private val input = MediaRef("content://x/1", "video/mp4")

    @Test fun `consecutive video steps fuse into one pass`() {
        val job = Job(input, listOf(Step.Trim(0, 5_000), Step.Crop(0f, 0f, 0.5f, 1f), Step.Compress(2_000_000)))
        val passes = Planner.plan(job)
        assertEquals(1, passes.size)
        assertEquals(EngineKind.MEDIA3, passes.single().engine)
        assertFalse(passes.single().streamCopy)
    }

    @Test fun `non fusable step splits passes`() {
        val job = Job(input, listOf(Step.Trim(0, 5_000), Step.Caption(), Step.Compress(1_000_000)))
        assertEquals(listOf(EngineKind.MEDIA3, EngineKind.SPEECH, EngineKind.MEDIA3), Planner.plan(job).map { it.engine })
    }

    @Test fun `trim only is stream copy`() {
        val job = Job(input, listOf(Step.Trim(1_000, 4_000), Step.Convert(Container.MKV)))
        assertTrue(Planner.plan(job).single().streamCopy)
    }

    @Test fun `successive trims collapse`() {
        val t = Planner.effectiveTrim(listOf(Step.Trim(1_000, 10_000), Step.Trim(2_000, 4_000)))
        assertEquals(Step.Trim(3_000, 5_000), t)
    }
}

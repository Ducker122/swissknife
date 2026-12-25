package com.swissknife.core.pipeline

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KeyframesTest {
    private val s = 1_000_000L

    /** A tracker path that drifts from x 0.3 to 0.7 over 10 s (window 0.3 wide), with optional cuts. */
    private fun tracker(vararg cutsS: Long): CropPath {
        val keys = (0..100).map { i -> PathKey(i * s / 10, 0.3f + 0.4f * i / 100, 0.5f) }
            .map { k -> k.copy(cut = cutsS.any { it * s == k.timeUs }) }
        return CropPath(keys, 0.3f, 1f)
    }

    @Test fun `no keyframes leaves the tracker path untouched`() {
        val base = tracker()
        assertSame(base, Keyframes.apply(base, emptyList(), 0, 10 * s))
        assertSame(base, Keyframes.apply(base, listOf(Keyframe(20 * s, 0.5f, 0.5f)), 0, 10 * s), "keyframes outside the clip")
    }

    @Test fun `a keyframe overrides the tracker at its time and eases back after`() {
        val base = tracker()
        val path = Keyframes.apply(base, listOf(Keyframe(5 * s, 0.2f, 0.5f)), 0, 10 * s)
        assertEquals(0.2f, path.at(5 * s).first, 1e-4f)
        // Beyond the blend the tracker is back in charge.
        val far = 5 * s + Keyframes.BLEND_US + 100_000
        assertEquals(base.at(far).first, path.at(far).first, 1e-4f)
        assertEquals(base.at(3 * s).first, path.at(3 * s).first, 1e-4f)
        // Halfway through the blend it's in between.
        val mid = path.at(5 * s + Keyframes.BLEND_US / 2).first
        assertTrue(mid > 0.2f && mid < base.at(5 * s + Keyframes.BLEND_US / 2).first, "mid $mid")
    }

    @Test fun `between two keyframes only the keyframes count`() {
        // Tracker drifts right; keyframes hold the window left. The path must not follow the tracker in between.
        val path = Keyframes.apply(tracker(), listOf(Keyframe(2 * s, 0.2f, 0.5f), Keyframe(8 * s, 0.25f, 0.5f)), 0, 10 * s)
        for (t in (2 * s)..(8 * s) step 100_000) {
            val x = path.at(t).first
            assertTrue(x in 0.2f - 1e-4f..0.25f + 1e-4f, "at $t: $x")
        }
    }

    @Test fun `keyframed path is smooth (no jumps between frames)`() {
        val path = Keyframes.apply(tracker(), listOf(Keyframe(3 * s, 0.8f, 0.5f), Keyframe(6 * s, 0.2f, 0.5f)), 0, 10 * s)
        var prev = path.at(0).first
        for (t in 33_333L..(10 * s) step 33_333L) {
            val x = path.at(t).first
            assertTrue(abs(x - prev) < 0.03f, "jump of ${abs(x - prev)} at $t")
            prev = x
        }
    }

    @Test fun `keyframes stay in their shot and cuts still jump`() {
        val base = tracker(5)
        val path = Keyframes.apply(base, listOf(Keyframe(5 * s + 200_000, 0.2f, 0.5f)), 0, 10 * s)
        // The shot before the cut is untouched, even within the blend distance.
        assertEquals(base.at(4_900_000).first, path.at(4_900_000).first, 1e-4f)
        // From the cut on, the keyframe's shot starts near the keyframe (within the blend, not the tracker).
        assertEquals(0.2f, path.at(5 * s + 200_000).first, 1e-4f)
        assertTrue(path.keys.any { it.cut && it.timeUs == 5 * s }, "cut kept")
    }

    @Test fun `keyframes keep the window inside the frame`() {
        val path = Keyframes.apply(tracker(), listOf(Keyframe(5 * s, 0.01f, 0.9f)), 0, 10 * s)
        val (x, y) = path.at(5 * s)
        assertEquals(0.15f, x, 1e-4f) // half the 0.3 window
        assertEquals(0.5f, y, 1e-4f)  // full-height window can't move vertically
    }

    @Test fun `setting a keyframe again at the same moment moves it`() {
        var list = Keyframes.put(emptyList(), Keyframe(2 * s, 0.3f, 0.5f))
        list = Keyframes.put(list, Keyframe(2 * s + 50_000, 0.6f, 0.5f))
        list = Keyframes.put(list, Keyframe(4 * s, 0.4f, 0.5f))
        assertEquals(listOf(2 * s + 50_000, 4 * s), list.map { it.timeUs })
        assertEquals(0.6f, list[0].cx)
    }

    @Test fun `gaming layouts get a fixed path for keyframes, at their box`() {
        val video = MediaRef("content://media/1", "video/mp4")
        val src = SourceInfo(1920, 1080, 60_000)
        fun spec(layout: GamingLayout) = RenderSpecResolver.resolve(
            Planner.plan(Job(video, listOf(Step.Reframe(AspectRatio.PORTRAIT_9_16, mode = ReframeMode.GAMING, layout = layout)))).single(), src,
        )
        // Centre crop: a 9:16 window in the middle of the frame.
        val crop = assertNotNull(Keyframes.staticPath(spec(GamingLayout()), 0))
        assertEquals(0.5f, crop.at(0).first, 1e-4f)
        assertEquals(1080 * 9 / 16.0 / 1920, crop.windowW.toDouble(), 1e-3)
        // Facecam layout: the gameplay box (bottom slot) moves; it starts where the box is.
        val stacked = spec(GamingLayout(facecam = LayoutBox(0f, 0f, 0.2f, 0.3f), gameplay = LayoutBox(0.1f, 0f, 0.6f, 1f)))
        val path = assertNotNull(Keyframes.staticPath(stacked, 0))
        assertEquals(0.35f, path.at(0).first, 1e-3f)
        val win = SmartReframe.window(path, stacked.smartBounds!!, 0)
        assertEquals(stacked.stack!!.last().source.left, win.left, 1e-4)
        // Fit + blur has nothing to move.
        assertEquals(null, Keyframes.staticPath(spec(GamingLayout(fill = GameplayFill.FIT_BLUR)), 0))
    }
}

package com.swissknife.core.pipeline

import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SmartReframeTest {
    // 16:9 → 9:16: the crop window is 0.316 of the frame's width, full height.
    private val ww = (9f / 16f) / (16f / 9f)
    private val wh = 1f
    private val fps = 5
    private val stepUs = 1_000_000L / fps

    private fun face(x: Float, y: Float = 0.4f, size: Float = 0.12f) = Detection(x, y, size, size * 16 / 9, 0.9f, SubjectKind.FACE)

    private fun track(seconds: Float, cuts: List<Long> = emptyList(), subject: (Long) -> List<Detection>): SubjectTrack {
        val n = (seconds * fps).toInt()
        val samples = (0 until n).map { i -> val t = i * stepUs; FrameDetections(t, subject(t)) }
        return SubjectTrack(0, n * stepUs, samples, cuts)
    }

    /** The path sampled at 30 fps, as the export reads it. */
    private fun xs(path: CropPath, seconds: Float) = (0 until (seconds * 30).toInt()).map { path.at(it * 1_000_000L / 30).first }

    @Test fun `detector jitter around a still subject doesn't move the window`() {
        val rnd = Random(1)
        val path = CameraPath.plan(track(10f) { listOf(face(0.6f + (rnd.nextFloat() - 0.5f) * 0.04f)) }, ww, wh)
        val x = xs(path, 10f)
        val spread = x.max() - x.min()
        assertTrue(spread < 0.002f, "window should stay put, moved $spread")
        assertEquals(0.6f, x[0], 0.03f)
    }

    @Test fun `a subject crossing the frame is followed smoothly, without overshoot or a lagging start`() {
        // Walks from 0.2 to 0.8 of the width over 6 s, then stands still for 3 s.
        val path = CameraPath.plan(track(9f) { t -> listOf(face((0.2f + 0.1f * t / 1_000_000f).coerceAtMost(0.8f))) }, ww, wh)
        val x = xs(path, 9f)
        // Starts on the subject (clamped to the frame), ends centred on it.
        assertEquals(0.2f, x.first(), 0.02f)
        assertEquals(0.8f, x.last(), 0.03f)
        // Moves one way only: no back-and-forth hunting.
        assertTrue(x.zipWithNext().all { (a, b) -> b >= a - 1e-4f }, "path must not reverse")
        // Never jumps: per-frame steps stay small (max speed 1.6 window widths/s ≈ 0.017 per frame at 30 fps).
        val maxStep = x.zipWithNext().maxOf { (a, b) -> abs(b - a) }
        assertTrue(maxStep < 0.02f, "max step per frame $maxStep")
        // Keeps the subject inside the window throughout.
        x.forEachIndexed { i, c ->
            val subject = (0.2f + 0.1f * i / 30f).coerceAtMost(0.8f)
            assertTrue(abs(subject - c) < ww / 2, "subject left the window at frame $i: subject $subject, window centre $c")
        }
    }

    @Test fun `a shot cut jumps straight to the new subject instead of panning`() {
        val cutUs = 4_000_000L
        val path = CameraPath.plan(track(8f, cuts = listOf(cutUs)) { t -> listOf(face(if (t < cutUs) 0.25f else 0.75f)) }, ww, wh)
        val before = path.at(cutUs - 1).first
        val after = path.at(cutUs).first
        assertEquals(0.25f, before, 0.02f)
        assertEquals(0.75f, after, 0.02f)
        // Nothing in between: still on the old shot 1 ms before, already on the new one at the cut.
        val window = (0 until 100).map { path.at(cutUs - 500_000 + it * 10_000L).first }
        assertTrue(window.none { it in 0.3f..0.7f }, "no frame should show a pan between the shots")
        // And no pan inside the new shot either.
        assertEquals(0.75f, path.at(cutUs + 2_000_000).first, 0.02f)
    }

    @Test fun `no subject at all stays centred`() {
        val path = CameraPath.plan(track(5f) { emptyList() }, ww, wh)
        xs(path, 5f).forEach { assertEquals(0.5f, it, 1e-4f) }
        assertEquals(0.5f, path.at(0).second, 1e-4f)
    }

    @Test fun `a brief dropout holds the position, a long absence returns to the centre`() {
        // Subject at 0.75; lost 2.0–2.6 s (brief), then lost from 5 s on (long).
        val path = CameraPath.plan(
            track(9f) { t -> if (t in 2_000_000 until 2_600_000 || t >= 5_000_000) emptyList() else listOf(face(0.75f)) },
            ww, wh,
        )
        assertEquals(0.75f, path.at(2_300_000).first, 0.02f)
        assertEquals(0.5f, path.at(8_900_000).first, 0.02f)
    }

    @Test fun `with several faces it follows the bigger, central one and doesn't flip between them`() {
        val rnd = Random(3)
        // A big face near the centre and a small one at the edge, both jittering.
        val path = CameraPath.plan(
            track(6f) { listOf(face(0.85f + rnd.nextFloat() * 0.02f, size = 0.06f), face(0.45f + rnd.nextFloat() * 0.02f, size = 0.14f)) },
            ww, wh,
        )
        xs(path, 6f).forEach { assertEquals(0.46f, it, 0.03f) }
        // Two equal faces: the one followed so far wins over its twin.
        val a = face(0.3f, size = 0.1f)
        val b = face(0.7f, size = 0.1f)
        assertEquals(b, SubjectPicker.pick(listOf(a, b), previous = b))
        assertEquals(a, SubjectPicker.pick(listOf(a, b), previous = a))
    }

    @Test fun `faces win over people, people are used when there is no face`() {
        val person = Detection(0.8f, 0.5f, 0.3f, 0.8f, 0.9f, SubjectKind.PERSON)
        val f = face(0.2f, size = 0.05f)
        assertEquals(f, SubjectPicker.pick(listOf(person, f), null))
        assertEquals(person, SubjectPicker.pick(listOf(person), null))
        // A person is followed at head height, not at the belly.
        assertTrue(person.focusY < person.cy)
    }

    @Test fun `the window never leaves the frame`() {
        val path = CameraPath.plan(track(4f) { t -> listOf(face(if (t < 2_000_000) 0.01f else 0.99f)) }, ww, wh)
        xs(path, 4f).forEach { assertTrue(it >= ww / 2 - 1e-4f && it <= 1 - ww / 2 + 1e-4f, "centre $it out of bounds") }
        assertEquals(ww / 2, path.at(0).first, 1e-4f)
    }

    @Test fun `a full-height window never moves vertically`() {
        val path = CameraPath.plan(track(3f) { t -> listOf(face(0.5f, y = if (t < 1_500_000) 0.2f else 0.8f)) }, ww, wh)
        (0 until 90).forEach { assertEquals(0.5f, path.at(it * 33_333L).second, 1e-4f) }
    }

    @Test fun `shot cut detector finds hard cuts but not motion, fades or a single flash`() {
        val rnd = Random(5)
        fun scene(base: Float) = FloatArray(192) { (base + (it % 7) * 0.05f).coerceIn(0f, 1f) }
        val a = scene(0.2f)
        val b = scene(0.6f)
        val d = ShotCutDetector()
        var t = 0L
        fun feed(frame: FloatArray) { d.add(t, frame); t += 33_333 }
        // Shot A with noise and a slow pan-like drift.
        repeat(60) { i -> feed(FloatArray(192) { j -> (a[j] + i * 0.002f + (rnd.nextFloat() - 0.5f) * 0.02f).coerceIn(0f, 1f) }) }
        val cutAt = t
        // Hard cut to shot B.
        repeat(60) { feed(FloatArray(192) { j -> (b[j] + (rnd.nextFloat() - 0.5f) * 0.02f).coerceIn(0f, 1f) }) }
        // A 1-second fade back to A (30 frames): small steps, no cut.
        repeat(30) { i -> val k = i / 29f; feed(FloatArray(192) { j -> b[j] * (1 - k) + a[j] * k }) }
        assertEquals(listOf(cutAt), d.cuts)
    }

    @Test fun `the path is planned inside the bounds left by an earlier crop`() {
        val src = SourceInfo(1920, 1080, 10_000)
        val passes = Planner.plan(Job(MediaRef("content://v", "video/mp4"), listOf(Step.Crop(0.5f, 0f, 1f, 1f)) + ExportPreset.VERTICAL_SHORT.steps(ReframeMode.SMART)))
        val spec = RenderSpecResolver.resolve(passes.single(), src)
        // Subject at 0.8 of the full frame = 0.6 of the right half; a subject in the cut-off left half is ignored.
        val t = track(3f) { listOf(face(0.8f), face(0.2f, size = 0.3f)) }
        val path = SmartReframe.path(t, spec)!!
        val win = SmartReframe.window(path, spec.smartBounds!!, 1_000_000)
        assertEquals(0.8, (win.left + win.right) / 2, 0.02)
        assertEquals(spec.crop.widthFraction, win.widthFraction, 1e-4)
        assertTrue(win.left >= 0.5 - 1e-6 && win.right <= 1 + 1e-6)
    }

    @Test fun `crop path holds until a cut and interpolates smoothly within a shot`() {
        val path = CropPath(
            listOf(PathKey(0, 0.3f, 0.5f), PathKey(1_000_000, 0.4f, 0.5f), PathKey(2_000_000, 0.7f, 0.5f, cut = true), PathKey(3_000_000, 0.7f, 0.5f)),
            ww, wh,
        )
        assertEquals(0.3f, path.at(0).first, 1e-5f)
        val mid = path.at(500_000).first
        assertTrue(mid in 0.3f..0.4f)
        assertEquals(0.4f, path.at(1_999_999).first, 1e-5f) // holds, no pan into the cut
        assertEquals(0.7f, path.at(2_000_000).first, 1e-5f)
        assertEquals(0.7f, path.at(9_000_000).first, 1e-5f)
    }
}

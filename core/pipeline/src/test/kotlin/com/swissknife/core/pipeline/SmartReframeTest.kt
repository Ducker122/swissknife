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

    // Smart zoom on a vertical clip at 1.3x: the window is 1/1.3 of the frame both ways.
    private val zw = 1 / 1.3f

    @Test fun `zoom path ignores small face movement`() {
        val rnd = Random(7)
        val path = CameraPath.plan(track(8f) { listOf(face(0.5f + (rnd.nextFloat() - 0.5f) * 0.04f, y = 0.35f + (rnd.nextFloat() - 0.5f) * 0.03f, size = 0.25f)) }, zw, zw)
        val pts = (0 until 240).map { path.at(it * 33_333L) }
        assertTrue(pts.maxOf { it.first } - pts.minOf { it.first } < 0.002f)
        assertTrue(pts.maxOf { it.second } - pts.minOf { it.second } < 0.002f)
    }

    @Test fun `zoom path keeps the face in the upper part of the frame`() {
        val path = CameraPath.plan(track(4f) { listOf(face(0.5f, y = 0.4f, size = 0.25f)) }, zw, zw)
        val (_, cy) = path.at(2_000_000)
        val faceInWindow = (0.4f - (cy - zw / 2)) / zw // 0 = top of the output, 1 = bottom
        assertTrue(faceInWindow in 0.35f..0.47f, "face at $faceInWindow of the output height")
    }

    @Test fun `zoom path follows a speaker who moves, smoothly and on both axes`() {
        // Walks from left to right and moves down (beyond the dead zone on both axes) over 3 s.
        val path = CameraPath.plan(track(6f) { t ->
            val k = (t / 3_000_000f).coerceAtMost(1f)
            listOf(face(0.3f + 0.4f * k, y = 0.3f + 0.25f * k, size = 0.25f))
        }, zw, zw)
        val pts = (0 until 180).map { path.at(it * 33_333L) }
        assertTrue(pts.zipWithNext().maxOf { (a, b) -> abs(b.first - a.first) } < 0.02f)
        assertTrue(pts.zipWithNext().all { (a, b) -> b.first >= a.first - 1e-4f }, "no hunting")
        assertTrue(pts.last().first > pts.first().first + 0.2f, "followed to the right")
        assertTrue(pts.last().second > pts.first().second, "followed down")
        // Always inside the frame.
        pts.forEach { (x, y) -> assertTrue(x in zw / 2 - 1e-4f..1 - zw / 2 + 1e-4f && y in zw / 2 - 1e-4f..1 - zw / 2 + 1e-4f) }
    }

    @Test fun `zoom with no face stays centred`() {
        val path = CameraPath.plan(track(4f) { emptyList() }, zw, zw)
        (0 until 120).forEach { assertEquals(0.5f to 0.5f, path.at(it * 33_333L)) }
    }

    @Test fun `one-sample detections are dropped, steady ones kept`() {
        val rnd = Random(11)
        // A steady face, plus noise: a "face" somewhere random in every third sample only.
        val t = track(6f) { tt ->
            val i = (tt / stepUs).toInt()
            listOfNotNull(face(0.5f, size = 0.15f), if (i % 3 == 0) face(rnd.nextFloat(), rnd.nextFloat(), 0.05f) else null)
        }
        val f = DetectionFilter.dropFlickers(t)
        assertTrue(f.samples.all { s -> s.detections.size == 1 && abs(s.detections[0].cx - 0.5f) < 1e-6 })
    }

    @Test fun `a face that only flickers in gameplay leaves the crop centred`() {
        val rnd = Random(12)
        // Like the HUD false positives: weak hits in scattered places, never twice in a row.
        val noisy = track(10f) { tt -> if ((tt / stepUs) % 2 == 0L) listOf(face(rnd.nextFloat(), rnd.nextFloat(), 0.08f)) else emptyList() }
        val path = CameraPath.plan(DetectionFilter.dropFlickers(noisy), zw, zw)
        (0 until 300).forEach { assertEquals(0.5f to 0.5f, path.at(it * 33_333L)) }
    }

    @Test fun `a face seen in only the first sample of a shot is kept if it is there in the next`() {
        val cut = 2_000_000L
        val t = track(4f, cuts = listOf(cut)) { tt -> if (tt >= cut) listOf(face(0.7f)) else listOf(face(0.2f)) }
        val f = DetectionFilter.dropFlickers(t)
        assertTrue(f.samples.all { it.detections.size == 1 })
        // But a match across a cut doesn't count: one sample at the end of a shot, gone after the cut.
        val lonely = track(4f, cuts = listOf(cut)) { tt -> if (tt == cut - stepUs || tt == cut) listOf(face(0.5f)) else emptyList() }
        assertTrue(DetectionFilter.dropFlickers(lonely).samples.all { it.detections.isEmpty() })
    }

    @Test fun `smart zoom ignores people, smart crop follows them`() {
        val person = Detection(0.75f, 0.5f, 0.2f, 0.6f, 0.9f, SubjectKind.PERSON)
        val t = track(4f) { listOf(person) }
        fun spec(mode: ReframeMode, w: Int, h: Int) = RenderSpecResolver.resolve(
            Planner.plan(Job(MediaRef("content://v", "video/mp4"), ExportPreset.VERTICAL_SHORT.steps(mode))).single(),
            SourceInfo(w, h, 4_000),
        )
        val zoom = SmartReframe.path(t, spec(ReframeMode.SMART_ZOOM, 1080, 1920))!!
        assertEquals(0.5f, zoom.at(2_000_000).first, 1e-4f)
        val crop = SmartReframe.path(t, spec(ReframeMode.SMART, 1920, 1080))!!
        assertTrue(crop.at(2_000_000).first > 0.6f)
    }

    private fun assertNear(expected: Long, actual: Long, tolerance: Long) =
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected ± $tolerance, got $actual")

    private fun person(x: Float, y: Float = 0.5f) = Detection(x, y, 0.2f, 0.6f, 0.9f, SubjectKind.PERSON)

    /** Samples every 200 ms over [seconds], cuts every [shotSeconds]. */
    private fun shots(seconds: Int, shotSeconds: Int, subject: (shot: Int, t: Long) -> List<Detection>) =
        track(seconds.toFloat(), cuts = (1 until seconds / shotSeconds).map { it * shotSeconds * 1_000_000L }) { t ->
            subject((t / (shotSeconds * 1_000_000L)).toInt(), t)
        }

    @Test fun `a vlog on camera in some shots and B-roll in others is not flagged`() {
        // 10 shots of 3 s; the speaker is in 4 of them, B-roll (nothing) in the rest.
        val vlog = shots(30, 3) { shot, _ -> if (shot in setOf(0, 3, 4, 8)) listOf(face(0.45f)) else emptyList() }
        val c = SubjectConfidence.coverage(vlog)
        assertEquals(10, c.shots)
        assertEquals(4, c.shotsWithSubject)
        assertNear(12_000_000L, c.steadyUs, 300_000L)
        assertTrue(!c.isLow)
        assertEquals("Found a face in 4 of 10 shots (about 12 s).", SubjectConfidence.describe(c))
    }

    @Test fun `gameplay with flickers and a short kill-cam is flagged`() {
        val rnd = Random(21)
        // 73 s, cuts at 25 s and 50 s, then a kill-cam at 66.5-70 s; HUD/hand flickers scattered everywhere.
        val t = track(73f, cuts = listOf(25_000_000L, 50_000_000L, 66_500_000L)) { tt ->
            when {
                tt in 66_500_000 until 70_000_000 -> listOf(person(0.55f))
                rnd.nextFloat() < 0.15f -> listOf(person(rnd.nextFloat(), rnd.nextFloat()))
                else -> emptyList()
            }
        }
        val c = SubjectConfidence.coverage(t)
        assertEquals(4, c.shots)
        assertEquals(1, c.shotsWithSubject)
        assertNear(3_500_000L, c.steadyUs, 300_000L)
        assertTrue(c.isLow)
        assertEquals("Found a person in 1 of 4 shots (about 4 s).", SubjectConfidence.describe(c))
    }

    @Test fun `one long subject shot in an otherwise empty clip counts`() {
        // 40 s, cuts at 10 s and 18 s; a person only in the 8 s middle shot (20% of the clip).
        val t = track(40f, cuts = listOf(10_000_000L, 18_000_000L)) { tt -> if (tt in 10_000_000 until 18_000_000) listOf(person(0.3f)) else emptyList() }
        val c = SubjectConfidence.coverage(t)
        assertEquals(1, c.shotsWithSubject)
        assertEquals(0.2f, c.share, 0.01f)
        assertTrue(!c.isLow)
    }

    @Test fun `several short different flickers in a row are not a steady subject`() {
        // A detection in EVERY sample for 10 s, but each in a different place: never the same subject twice.
        val places = listOf(0.1f, 0.8f, 0.35f, 0.65f, 0.2f, 0.9f, 0.5f)
        val t = track(10f) { tt -> val i = (tt / stepUs).toInt(); listOf(face(places[i % places.size], y = if (i % 2 == 0) 0.2f else 0.8f, size = 0.08f)) }
        assertEquals(1f, SubjectConfidence.share(t), 0f) // the raw count would call this 100%
        val c = SubjectConfidence.coverage(t)
        assertEquals(0L, c.steadyUs)
        assertTrue(c.isLow)
        assertEquals("No steady face or person in the clip.", SubjectConfidence.describe(c))
    }

    @Test fun `an appearance must last the minimum, and one missed sample doesn't break it`() {
        fun steadyFor(ms: Long, gapAt: Long? = null) = SubjectConfidence.coverage(
            track(10f) { tt -> if (tt < ms * 1000 && tt != gapAt) listOf(face(0.5f)) else emptyList() }
        ).steadyUs
        assertEquals(0L, steadyFor(1_200)) // 6 samples = 1.2 s: too short
        assertTrue(steadyFor(1_600) >= SubjectConfidence.MIN_STEADY_US)
        assertTrue(steadyFor(3_000, gapAt = 1_000_000) >= 2_800_000L)
        // Moving steadily (a walk across the frame) is still the same subject.
        val walk = track(4f) { tt -> listOf(person(0.2f + 0.15f * tt / 1_000_000f)) }
        assertNear(4_000_000L, SubjectConfidence.coverage(walk).steadyUs, 200_000L)
    }

    @Test fun `steady coverage threshold sits at 15 percent of the clip`() {
        fun clip(subjectSeconds: Int) = track(20f) { tt -> if (tt < subjectSeconds * 1_000_000L) listOf(face(0.5f)) else emptyList() }
        assertTrue(SubjectConfidence.coverage(clip(2)).isLow)   // 10%
        assertTrue(!SubjectConfidence.coverage(clip(3)).isLow)  // 15%
        assertEquals(0.15f, SubjectConfidence.MIN_STEADY_SHARE)
        assertEquals(1_500_000L, SubjectConfidence.MIN_STEADY_US)
    }

    @Test fun `people count for smart crop but not for smart zoom`() {
        val bodies = track(10f) { listOf(person(0.5f)) }
        assertTrue(!SubjectConfidence.isLow(bodies))
        assertTrue(SubjectConfidence.isLow(bodies, facesOnly = true))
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

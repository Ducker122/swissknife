package com.swissknife.core.pipeline

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Smart crop: follow the subject with a crop window that moves like a calm camera operator.
 *
 * Analysis (on the device) produces a [SubjectTrack]: what was detected in frames sampled ~5 times a
 * second, plus where the video cuts to a new shot. [CameraPath.plan] turns that into a [CropPath],
 * which the export effect reads for every frame.
 *
 * All coordinates are normalised to the source frame in display orientation (0..1, origin top-left).
 */

enum class SubjectKind { FACE, PERSON }

/** A small RGB picture of one video frame in display orientation (ARGB_8888 ints), for detectors. */
class RgbFrame(val width: Int, val height: Int, val argb: IntArray) {
    init { require(argb.size == width * height) }
}

/** Finds faces and people in a sampled frame. */
fun interface SubjectDetector {
    fun detect(frame: RgbFrame): List<Detection>
}

/** A detected face or person: centre and size as fractions of the frame. */
data class Detection(val cx: Float, val cy: Float, val w: Float, val h: Float, val score: Float, val kind: SubjectKind) {
    val area get() = w * h

    /** The point to keep in frame: a face's centre, or roughly the head of a person. */
    val focusX get() = cx
    val focusY get() = if (kind == SubjectKind.FACE) cy else cy - h * 0.3f
}

/** What was found in one sampled frame at [timeUs] (source timeline). */
data class FrameDetections(val timeUs: Long, val detections: List<Detection>)

/**
 * The analysis of one clip range: samples in time order, shot cuts (times where a new shot starts),
 * and the analysed range [startUs, endUs) of the source.
 */
data class SubjectTrack(
    val startUs: Long,
    val endUs: Long,
    val samples: List<FrameDetections>,
    val cutsUs: List<Long>,
) {
    fun covers(fromUs: Long, toUs: Long) = startUs <= fromUs && toUs <= endUs
}

/**
 * Removes detections that flicker: a real face or person shows up in neighbouring samples (5 a
 * second) at about the same place, while detector noise on HUDs, text or blur appears in one sample
 * and is gone in the next. A detection is kept only if a sample next to it, in the same shot, has a
 * detection of the same kind whose centre is within [reach] of its size.
 */
object DetectionFilter {
    fun dropFlickers(track: SubjectTrack, reach: Float = 1.0f): SubjectTrack {
        val s = track.samples
        val cuts = track.cutsUs.sorted()
        fun sameShot(a: Long, b: Long) = cuts.none { it > minOf(a, b) && it <= maxOf(a, b) }
        fun matches(d: Detection, other: FrameDetections?, t: Long) = other != null && sameShot(t, other.timeUs) &&
            other.detections.any { o -> o.kind == d.kind && hypot(o.cx - d.cx, o.cy - d.cy) <= reach * max(d.w, o.w) }
        val kept = s.mapIndexed { i, f ->
            f.copy(detections = f.detections.filter { d -> matches(d, s.getOrNull(i - 1), f.timeUs) || matches(d, s.getOrNull(i + 1), f.timeUs) })
        }
        return track.copy(samples = kept)
    }
}

/**
 * Is there a real subject to follow? Judged per shot from steady appearances: the same subject
 * (same kind, centre within [SAME_PLACE_REACH] of its size from one sample to the next) seen for
 * at least [MIN_STEADY_US] in a row. Scattered detections (HUD icons, a first-person hand, a logo)
 * never form one, so they don't count however many there are, while a vlog that is on camera in
 * some shots and B-roll in others still counts.
 *
 * Smart crop is offered when steady appearances cover at least [MIN_STEADY_SHARE] of the clip.
 */
object SubjectConfidence {
    /** A steady appearance lasts at least this long (source time). */
    const val MIN_STEADY_US = 1_500_000L

    /** Steady appearances must cover at least this share of the clip. */
    const val MIN_STEADY_SHARE = 0.15f

    /** "Same place": next centre within this many subject sizes of the previous one. */
    const val SAME_PLACE_REACH = 0.6f

    /** One missed sample (blink, motion blur) doesn't break an appearance. */
    const val MAX_MISSED_SAMPLES = 1

    data class Coverage(
        val shots: Int,
        val shotsWithSubject: Int,
        /** Total time covered by steady appearances. */
        val steadyUs: Long,
        val share: Float,
        /** What the steady appearances were (faces, people). */
        val kinds: Set<SubjectKind>,
    ) {
        val isLow get() = share < MIN_STEADY_SHARE
    }

    /** Share of samples with any subject (raw, for the preview text); [facesOnly] counts faces only. */
    fun share(track: SubjectTrack, facesOnly: Boolean = false): Float {
        if (track.samples.isEmpty()) return 0f
        return track.samples.count { s -> s.detections.any { !facesOnly || it.kind == SubjectKind.FACE } } / track.samples.size.toFloat()
    }

    fun coverage(track: SubjectTrack, facesOnly: Boolean = false): Coverage {
        val samples = track.samples.sortedBy { it.timeUs }
        val clipUs = (track.endUs - track.startUs).coerceAtLeast(1)
        val cuts = track.cutsUs.filter { it > track.startUs && it < track.endUs }.sorted()
        val bounds = listOf(track.startUs) + cuts + track.endUs
        val step = typicalStep(samples)
        var steadyUs = 0L
        var withSubject = 0
        val kinds = mutableSetOf<SubjectKind>()
        for (i in 0 until bounds.size - 1) {
            val shot = samples.filter { it.timeUs >= bounds[i] && it.timeUs < bounds[i + 1] }
            val runs = steadyRuns(shot, facesOnly, step, bounds[i + 1])
            if (runs.isEmpty()) continue
            withSubject++
            kinds += runs.map { it.kind }
            steadyUs += union(runs.map { it.fromUs to it.toUs })
        }
        return Coverage(bounds.size - 1, withSubject, steadyUs, (steadyUs.toDouble() / clipUs).toFloat(), kinds)
    }

    fun isLow(track: SubjectTrack, facesOnly: Boolean = false) = coverage(track, facesOnly).isLow

    /** Identity equality on purpose: runs are mutated while tracked in sets. */
    private class Run(val kind: SubjectKind, val fromUs: Long, var toUs: Long, var last: Detection, var lastIndex: Int)

    /** Chains of the same subject in roughly the same place within one shot, at least [MIN_STEADY_US] long. */
    private fun steadyRuns(shot: List<FrameDetections>, facesOnly: Boolean, step: Long, shotEndUs: Long): List<Run> {
        val open = mutableListOf<Run>()
        val done = mutableListOf<Run>()
        shot.forEachIndexed { i, s ->
            // Close chains that missed too many samples.
            open.removeAll { r -> (i - r.lastIndex > MAX_MISSED_SAMPLES + 1).also { if (it) done += r } }
            val claimed = mutableSetOf<Run>()
            for (d in s.detections) {
                if (facesOnly && d.kind != SubjectKind.FACE) continue
                val run = open.filter { it !in claimed && it.kind == d.kind && near(it.last, d) }
                    .minByOrNull { hypot(it.last.cx - d.cx, it.last.cy - d.cy) }
                if (run != null) {
                    run.last = d; run.lastIndex = i; run.toUs = minOf(s.timeUs + step, shotEndUs)
                    claimed += run
                } else {
                    open += Run(d.kind, s.timeUs, minOf(s.timeUs + step, shotEndUs), d, i).also { claimed += it }
                }
            }
        }
        done += open
        return done.filter { it.toUs - it.fromUs >= MIN_STEADY_US }
    }

    private fun near(a: Detection, b: Detection) = hypot(a.cx - b.cx, a.cy - b.cy) <= SAME_PLACE_REACH * max(max(a.w, a.h), max(b.w, b.h))

    private fun typicalStep(samples: List<FrameDetections>): Long {
        val gaps = samples.zipWithNext { a, b -> b.timeUs - a.timeUs }.filter { it > 0 }.sorted()
        return if (gaps.isEmpty()) 200_000L else gaps[gaps.size / 2]
    }

    private fun union(spans: List<Pair<Long, Long>>): Long {
        var total = 0L
        var curStart = Long.MIN_VALUE
        var curEnd = Long.MIN_VALUE
        for ((a, b) in spans.sortedBy { it.first }) {
            if (a > curEnd) { if (curEnd > curStart) total += curEnd - curStart; curStart = a; curEnd = b } else curEnd = max(curEnd, b)
        }
        if (curEnd > curStart) total += curEnd - curStart
        return total
    }

    /** "Found a person in 1 of 6 shots (about 7 s)." for the preview. */
    fun describe(c: Coverage): String {
        val what = when {
            c.kinds == setOf(SubjectKind.FACE) -> "a face"
            c.kinds == setOf(SubjectKind.PERSON) -> "a person"
            else -> "a face or person"
        }
        val shots = if (c.shots == 1) "the only shot" else "${c.shotsWithSubject} of ${c.shots} shots"
        if (c.shotsWithSubject == 0) return if (c.shots == 1) "No steady face or person in the clip." else "No steady face or person in any of the ${c.shots} shots."
        return "Found $what in $shots (about ${(c.steadyUs + 500_000) / 1_000_000} s)."
    }
}

/** Picks the one subject to follow in a frame: faces before people, then the largest / most central, sticking with the previous one. */
object SubjectPicker {
    /** How much the subject followed so far is favoured over a similar-sized newcomer. */
    private const val STICKINESS = 1.6f

    fun pick(detections: List<Detection>, previous: Detection?): Detection? {
        val faces = detections.filter { it.kind == SubjectKind.FACE }
        val pool = faces.ifEmpty { detections }
        return pool.maxByOrNull { d ->
            val offCentre = hypot(d.cx - 0.5f, d.cy - 0.5f) / 0.7071f // 0 at centre, 1 in a corner
            var s = d.area * (1.2f - 0.7f * offCentre)
            if (previous != null && hypot(d.cx - previous.cx, d.cy - previous.cy) < max(previous.w, d.w)) s *= STICKINESS
            s
        }
    }
}

/**
 * Finds hard cuts from a tiny colour thumbnail of every decoded frame (e.g. 8×8 cells × Y, U, V).
 * A cut is a frame whose difference from the previous one is both large in absolute terms and far
 * above the recent level of motion, so fast pans and flicker don't count.
 */
class ShotCutDetector(
    private val minDifference: Float = 0.10f,
    private val ratioToRecent: Float = 4f,
    /** No two cuts closer than this (a flash is not two cuts). */
    private val minShotUs: Long = 400_000,
) {
    private var previous: FloatArray? = null
    private val recent = ArrayDeque<Float>()
    private var lastCutUs = Long.MIN_VALUE / 2
    val cuts = mutableListOf<Long>()

    /** [thumb] values in 0..1; same length every frame. */
    fun add(timeUs: Long, thumb: FloatArray) {
        val prev = previous
        previous = thumb
        if (prev == null) return
        var sum = 0f
        for (i in thumb.indices) sum += abs(thumb[i] - prev[i])
        val diff = sum / thumb.size
        val level = if (recent.isEmpty()) 0.02f else max(0.02f, recent.sorted()[recent.size / 2])
        if (diff > minDifference && diff > level * ratioToRecent && timeUs - lastCutUs >= minShotUs) {
            cuts += timeUs
            lastCutUs = timeUs
            recent.clear() // the new shot starts its own motion history
        } else {
            recent.addLast(diff)
            if (recent.size > RECENT_FRAMES) recent.removeFirst()
        }
    }

    private companion object {
        const val RECENT_FRAMES = 15
    }
}

object SmartReframe {
    /**
     * The camera path for a resolved smart-crop [spec], planned inside its [RenderSpec.smartBounds]
     * (the frame left after any crop before the reframe). Path coordinates are fractions of those
     * bounds. Null when the spec has nothing to follow.
     */
    fun path(track: SubjectTrack, spec: RenderSpec, params: CameraPath.Params = CameraPath.Params()): CropPath? {
        val b = spec.smartBounds ?: return null
        val bw = b.widthFraction.toFloat()
        val bh = b.heightFraction.toFloat()
        val inside = track.copy(samples = track.samples.map { s ->
            s.copy(detections = s.detections.mapNotNull { d ->
                val x = (d.cx - b.left.toFloat()) / bw
                val y = (d.cy - b.top.toFloat()) / bh
                if (x !in 0f..1f || y !in 0f..1f || (spec.smartFacesOnly && d.kind != SubjectKind.FACE)) null
                else d.copy(cx = x, cy = y, w = d.w / bw, h = d.h / bh)
            })
        })
        val ww = (spec.crop.widthFraction / b.widthFraction).toFloat().coerceAtMost(1f)
        val wh = (spec.crop.heightFraction / b.heightFraction).toFloat().coerceAtMost(1f)
        return CameraPath.plan(inside, ww, wh, params)
    }

    /** Where the crop window is at [timeUs], in source-frame fractions. */
    fun window(path: CropPath, bounds: CropRect, timeUs: Long): CropRect {
        val (cx, cy) = path.at(timeUs)
        val w = bounds.widthFraction * path.windowW
        val h = bounds.heightFraction * path.windowH
        val x = bounds.left + cx * bounds.widthFraction
        val y = bounds.top + cy * bounds.heightFraction
        return CropRect(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
    }
}

/** A position of the crop window's centre at [timeUs]; [cut] = jump here instead of moving from the previous key. */
data class PathKey(val timeUs: Long, val cx: Float, val cy: Float, val cut: Boolean = false)

/** The crop window's centre over time (source timeline). Smooth between keys, a hard step at cuts. */
class CropPath(val keys: List<PathKey>, val windowW: Float, val windowH: Float) {
    init { require(keys.isNotEmpty()) }

    /** Centre at [timeUs]: interpolated between keys (Catmull-Rom within a shot, never across a cut). */
    fun at(timeUs: Long): Pair<Float, Float> {
        if (timeUs <= keys.first().timeUs) return keys.first().cx to keys.first().cy
        if (timeUs >= keys.last().timeUs) return keys.last().cx to keys.last().cy
        var hi = keys.binarySearchBy(timeUs) { it.timeUs }
        if (hi >= 0) return keys[hi].cx to keys[hi].cy
        hi = -hi - 1
        val lo = hi - 1
        val b = keys[hi]
        if (b.cut) return keys[lo].cx to keys[lo].cy // hold until the cut, then jump
        val a = keys[lo]
        val t = (timeUs - a.timeUs).toFloat() / (b.timeUs - a.timeUs)
        val p0 = if (lo > 0 && !a.cut) keys[lo - 1] else a
        val p3 = if (hi + 1 < keys.size && !keys[hi + 1].cut) keys[hi + 1] else b
        fun cr(v0: Float, v1: Float, v2: Float, v3: Float): Float {
            val t2 = t * t; val t3 = t2 * t
            return 0.5f * (2 * v1 + (-v0 + v2) * t + (2 * v0 - 5 * v1 + 4 * v2 - v3) * t2 + (-v0 + 3 * v1 - 3 * v2 + v3) * t3)
        }
        // Catmull-Rom can overshoot slightly; keep it between the two keys it connects.
        val x = cr(p0.cx, a.cx, b.cx, p3.cx).coerceIn(min(a.cx, b.cx), max(a.cx, b.cx))
        val y = cr(p0.cy, a.cy, b.cy, p3.cy).coerceIn(min(a.cy, b.cy), max(a.cy, b.cy))
        return x to y
    }

    companion object {
        fun centred(startUs: Long, windowW: Float, windowH: Float) = CropPath(listOf(PathKey(startUs, 0.5f, 0.5f)), windowW, windowH)
    }
}

/**
 * Turns detections into a calm camera move for a crop window of [windowW]×[windowH] (fractions of the frame).
 *
 * - **Dead zone:** while the subject stays within [Params.deadZone] (a fraction of the window) of the
 *   window centre, the window doesn't move, so small movements and detector jitter don't shake it.
 * - **Smooth follow:** once the subject leaves the dead zone, the window eases towards it (time
 *   constant [Params.followTau], speed limit [Params.maxSpeed] window-widths per second) until it is
 *   re-centred, then rests again.
 * - **Cuts:** each shot is planned on its own and starts already on its subject: a jump, not a pan.
 * - **No subject:** short gaps hold the last position; longer ones (or none at all) go to the centre.
 */
object CameraPath {

    data class Params(
        val deadZone: Float = 0.18f,
        val settle: Float = 0.04f,
        val followTau: Float = 0.35f,
        val maxSpeed: Float = 1.6f,
        /** Keep following the last position for this long after the subject is lost. */
        val holdUs: Long = 1_000_000,
        /** At a shot start, look this far ahead for a subject before settling for the centre. */
        val lookaheadUs: Long = 600_000,
        /** Final zero-phase smoothing of the path (seconds); softens starts and stops. */
        val smoothTau: Float = 0.12f,
        /**
         * Headroom: the window centre sits this fraction of the window height below the face, so the
         * face lands in the upper part of the frame. No effect when the window is full height.
         */
        val headroom: Float = 0.08f,
    )

    fun plan(track: SubjectTrack, windowW: Float, windowH: Float, params: Params = Params()): CropPath {
        val samples = track.samples.sortedBy { it.timeUs }
        if (samples.isEmpty()) return CropPath.centred(track.startUs, windowW, windowH)

        // 1. One subject per sample.
        var prev: Detection? = null
        val picked = samples.map { s -> SubjectPicker.pick(s.detections, prev).also { if (it != null) prev = it } }

        // 2. Split into shots at the cuts.
        val cuts = track.cutsUs.sorted()
        val shots = mutableListOf<IntRange>()
        var start = 0
        for (i in 1 until samples.size) {
            val cutBetween = cuts.any { it > samples[i - 1].timeUs && it <= samples[i].timeUs }
            if (cutBetween) { shots += start until i; start = i }
        }
        shots += start until samples.size

        val keys = mutableListOf<PathKey>()
        shots.forEachIndexed { n, shot ->
            val times = shot.map { samples[it].timeUs }
            val tx = targets(times, shot.map { picked[it]?.focusX }, params)
            val ty = targets(times, shot.map { picked[it]?.let { d -> d.focusY + params.headroom * windowH } }, params)
            val x = smooth(times, follow(times, tx, windowW, params), params.smoothTau)
            val y = smooth(times, follow(times, ty, windowH, params), params.smoothTau)
            // The first key of a later shot sits at the cut itself, so the jump lands on the shot's first frame.
            val cutAt = if (n == 0) null else cuts.firstOrNull { it > samples[shot.first - 1].timeUs && it <= times.first() }
            times.indices.forEach { i ->
                val t = if (i == 0 && cutAt != null) cutAt else times[i]
                keys += PathKey(t, clampAxis(x[i], windowW), clampAxis(y[i], windowH), cut = i == 0 && n > 0)
            }
        }
        if (keys.first().timeUs > track.startUs) keys.add(0, keys.first().copy(timeUs = track.startUs, cut = false))
        return CropPath(keys, windowW, windowH)
    }

    /** Per-sample target on one axis: the subject, held through short gaps, centre otherwise. */
    private fun targets(times: List<Long>, focus: List<Float?>, p: Params): FloatArray {
        val out = FloatArray(times.size)
        // Look ahead at the start of the shot so it opens on the subject, not on a pan towards it.
        val first = focus.indexOfFirst { it != null }
        val opening = if (first >= 0 && times[first] - times[0] <= p.lookaheadUs) focus[first] else null
        var last: Float? = opening
        var lastSeen = times[0]
        for (i in times.indices) {
            val f = focus[i]
            if (f != null) { last = f; lastSeen = times[i] }
            out[i] = when {
                f != null -> f
                last != null && times[i] - lastSeen <= p.holdUs -> last
                else -> 0.5f
            }
        }
        return out
    }

    /** Dead zone + eased, speed-limited follow along one axis, in window units. */
    private fun follow(times: List<Long>, target: FloatArray, window: Float, p: Params): FloatArray {
        val out = FloatArray(target.size)
        if (window >= 0.999f) { out.fill(0.5f); return out }
        var c = clampAxis(target[0], window)
        var moving = false
        out[0] = c
        for (i in 1 until target.size) {
            val dt = (times[i] - times[i - 1]) / 1_000_000f
            val goal = clampAxis(target[i], window)
            val d = goal - c
            if (!moving && abs(d) > p.deadZone * window) moving = true
            if (moving) {
                val step = d * (1 - exp(-dt / p.followTau))
                val limit = p.maxSpeed * window * dt
                c += step.coerceIn(-limit, limit)
                if (abs(goal - c) < p.settle * window) moving = false
            }
            out[i] = c
        }
        return out
    }

    /** Forward + backward exponential smoothing: no lag, no added jitter, static stretches stay static. */
    private fun smooth(times: List<Long>, v: FloatArray, tau: Float): FloatArray {
        if (v.size < 3 || tau <= 0f) return v
        val f = v.copyOf()
        for (i in 1 until f.size) {
            val a = 1 - exp(-((times[i] - times[i - 1]) / 1_000_000f) / tau)
            f[i] = f[i - 1] + (v[i] - f[i - 1]) * a
        }
        val b = f.copyOf()
        for (i in b.size - 2 downTo 0) {
            val a = 1 - exp(-((times[i + 1] - times[i]) / 1_000_000f) / tau)
            b[i] = b[i + 1] + (f[i] - b[i + 1]) * a
        }
        return b
    }

    private fun clampAxis(c: Float, window: Float) = if (window >= 1f) 0.5f else c.coerceIn(window / 2, 1 - window / 2)
}

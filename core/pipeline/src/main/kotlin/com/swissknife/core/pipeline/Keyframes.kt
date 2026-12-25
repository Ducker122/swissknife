package com.swissknife.core.pipeline

import kotlin.math.abs

/**
 * A manual position of the moving crop window: its centre at [timeUs] (source timeline), as
 * fractions of the area the window moves in (the same coordinates as [PathKey]). Per clip only,
 * never saved in recipes: they only fit the video they were set on.
 */
data class Keyframe(val timeUs: Long, val cx: Float, val cy: Float)

/**
 * Manual keyframes on top of an automatic path (the tracker for Smart crop / Smart zoom, a fixed
 * position for Gaming layout):
 *
 * - **Keyframes override the tracker.** Between the first and last keyframe of a shot the window
 *   follows only the keyframes, smoothly (the same Catmull-Rom as the tracker path).
 * - **Easing in and out.** Before the first and after the last keyframe of a shot, the window eases
 *   between the keyframe and the tracker over [BLEND_US], so it hands over without a jump.
 * - **Cuts.** Keyframes only act in their own shot; a cut still jumps.
 */
object Keyframes {
    /** How long the window takes to hand over between a keyframe and the tracker. */
    const val BLEND_US = 1_000_000L

    /** Keyframes this close together are the same keyframe (dragging again at the same moment moves it). */
    const val SAME_KEYFRAME_US = 120_000L

    /** Path keys per second in a keyframed path (one per frame at 30 fps). */
    private const val STEP_US = 33_333L

    /** [base] with [keyframes] applied over the clip [startUs]..[endUs]. */
    fun apply(base: CropPath, keyframes: List<Keyframe>, startUs: Long, endUs: Long): CropPath {
        val inRange = keyframes.filter { it.timeUs in startUs..endUs }
        if (inRange.isEmpty() || endUs <= startUs) return base
        val cuts = base.keys.filter { it.cut }.map { it.timeUs }.sorted()
        val clamped = inRange.map { clamp(it, base.windowW, base.windowH) }.sortedBy { it.timeUs }
        // Per shot: the keyframes in it as their own smooth path.
        val shotPaths = clamped.groupBy { shotOf(it.timeUs, cuts) }.mapValues { (_, ks) ->
            CropPath(ks.map { PathKey(it.timeUs, it.cx, it.cy) }, base.windowW, base.windowH)
        }

        fun at(t: Long): Pair<Float, Float> {
            val kp = shotPaths[shotOf(t, cuts)] ?: return base.at(t)
            val first = kp.keys.first()
            val last = kp.keys.last()
            val (bx, by) = base.at(t)
            val towardsBase = when {
                t < first.timeUs -> smoothstep((first.timeUs - t).toFloat() / BLEND_US)
                t > last.timeUs -> smoothstep((t - last.timeUs).toFloat() / BLEND_US)
                else -> 0f
            }
            val (kx, ky) = kp.at(t)
            return lerp(kx, bx, towardsBase) to lerp(ky, by, towardsBase)
        }

        val times = sortedSetOf<Long>()
        var t = startUs
        while (t < endUs) { times += t; t += STEP_US }
        times += endUs
        times += clamped.map { it.timeUs }
        cuts.filter { it in startUs..endUs }.forEach { times += it }
        val cutSet = cuts.toSet()
        val keys = times.map { time -> at(time).let { (x, y) -> PathKey(time, x, y, cut = time in cutSet && time != startUs) } }
        return CropPath(keys, base.windowW, base.windowH)
    }

    /** Keeps the window inside the area it moves in. */
    fun clamp(k: Keyframe, windowW: Float, windowH: Float) = k.copy(
        cx = k.cx.coerceIn(windowW / 2, 1 - windowW / 2),
        cy = k.cy.coerceIn(windowH / 2, 1 - windowH / 2),
    )

    /** [list] with a keyframe at [k]'s time: replaces one within [SAME_KEYFRAME_US], else adds it. */
    fun put(list: List<Keyframe>, k: Keyframe): List<Keyframe> =
        (list.filterNot { abs(it.timeUs - k.timeUs) <= SAME_KEYFRAME_US } + k).sortedBy { it.timeUs }

    /**
     * The fixed path of a layout's moving window when there is no tracker: the Gaming layout's
     * gameplay box (stacked) or crop window, or a centred Smart crop window. Null when nothing moves.
     */
    fun staticPath(spec: RenderSpec, startUs: Long): CropPath? {
        val bounds = spec.smartBounds ?: return null
        val window = spec.stack?.last()?.source ?: spec.crop
        val ww = (window.widthFraction / bounds.widthFraction).toFloat().coerceAtMost(1f)
        val wh = (window.heightFraction / bounds.heightFraction).toFloat().coerceAtMost(1f)
        val cx = (((window.left + window.right) / 2 - bounds.left) / bounds.widthFraction).toFloat()
        val cy = (((window.top + window.bottom) / 2 - bounds.top) / bounds.heightFraction).toFloat()
        return CropPath(listOf(PathKey(startUs, cx, cy)), ww, wh)
    }

    private fun shotOf(t: Long, cuts: List<Long>) = cuts.count { it <= t }

    private fun smoothstep(u: Float): Float {
        val x = u.coerceIn(0f, 1f)
        return x * x * (3 - 2 * x)
    }

    private fun lerp(a: Float, b: Float, w: Float) = a + (b - a) * w
}

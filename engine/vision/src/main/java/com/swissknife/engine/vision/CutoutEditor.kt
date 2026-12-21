package com.swissknife.engine.vision

/**
 * Touch-up state for one cutout at preview resolution: the engine's alpha ("base"), the finished
 * strokes on top of it, and the stroke being drawn. Thread-safe: touch events arrive on the main
 * thread, rendering happens on a worker.
 *
 * Strokes are resolution independent; [strokes] is replayed on the full-size alpha when saving.
 */
class CutoutEditor(val width: Int, val height: Int) {
    private var base = ByteArray(width * height)
    private var committed = base.copyOf()
    private var applied = 0
    private val finished = mutableListOf<Stroke>()
    private var current: Stroke? = null

    @Synchronized fun setBase(alpha: ByteArray) {
        require(alpha.size == width * height)
        base = alpha
        applied = -1 // replay everything on the next render
    }

    /** Starts a stroke at normalised (x, y); [radius] is a fraction of the longer side. */
    @Synchronized fun begin(mode: BrushMode, radius: Float, x: Float, y: Float) {
        current = Stroke(mode, radius, listOf(x, y))
    }

    @Synchronized fun extend(x: Float, y: Float) {
        val c = current ?: return
        current = c.copy(points = c.points + listOf(x, y))
    }

    @Synchronized fun end() {
        current?.let(finished::add)
        current = null
    }

    /** Drops the stroke in progress (a second finger turned the gesture into a zoom). */
    @Synchronized fun cancel(): Boolean {
        val had = current != null
        current = null
        return had
    }

    /** Finished strokes and the one in progress, read together. */
    @Synchronized fun snapshot(): Pair<List<Stroke>, Stroke?> = finished.toList() to current

    @Synchronized fun undo(): Boolean {
        if (finished.isEmpty()) return false
        finished.removeAt(finished.lastIndex)
        applied = -1
        return true
    }

    @Synchronized fun clearStrokes() {
        finished.clear()
        current = null
        applied = -1
    }

    val strokeCount: Int @Synchronized get() = finished.size

    @Synchronized fun strokes(): List<Stroke> = finished.toList()

    /** The alpha to show right now: base + finished strokes + the stroke in progress. */
    @Synchronized fun render(): ByteArray {
        if (applied < 0 || applied > finished.size) {
            committed = base.copyOf()
            applied = 0
        }
        while (applied < finished.size) Brush.apply(committed, width, height, finished[applied++])
        val live = current ?: return committed.copyOf()
        return committed.copyOf().also { Brush.apply(it, width, height, live) }
    }
}

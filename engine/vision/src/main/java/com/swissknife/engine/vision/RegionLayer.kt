package com.swissknife.engine.vision

/**
 * The alpha of a zoomed-in part of the photo ([region], [width]×[height] output pixels) with the
 * touch-up strokes on top. Finished strokes are applied once and cached; undo (or anything that
 * changes the stroke list other than appending) replays from [base].
 */
class RegionLayer(val width: Int, val height: Int, val region: Region, private val base: ByteArray) {
    init { require(base.size == width * height) }

    private var committed = base.copyOf()
    private val applied = mutableListOf<Stroke>()

    fun render(finished: List<Stroke>, live: Stroke?): ByteArray {
        val extendsCache = finished.size >= applied.size && applied.indices.all { finished[it] === applied[it] }
        if (!extendsCache) {
            committed = base.copyOf()
            applied.clear()
        }
        for (i in applied.size until finished.size) {
            Brush.apply(committed, width, height, finished[i], region)
            applied += finished[i]
        }
        val out = committed.copyOf()
        if (live != null) Brush.apply(out, width, height, live, region)
        return out
    }
}

package com.swissknife.engine.vision

import kotlin.math.max

/**
 * Which part of a [fullWidth]×[fullHeight] image an output buffer covers: output pixel (x, y) shows
 * full-image pixel (`left + (x + 0.5) / scaleX`, `top + (y + 0.5) / scaleY`). [whole] is the plain
 * "whole image at some size" case; a zoomed-in view uses a small region at a large scale.
 */
data class Region(
    val fullWidth: Int,
    val fullHeight: Int,
    val left: Float,
    val top: Float,
    val scaleX: Float,
    val scaleY: Float,
) {
    /** The image's longer side, in output pixels (brush radii are fractions of it). */
    val longSideOut: Float get() = max(fullWidth * scaleX, fullHeight * scaleY)

    /** Normalised image x (0..1) → output x in pixels. */
    fun outX(nx: Float) = (nx * fullWidth - left) * scaleX

    fun outY(ny: Float) = (ny * fullHeight - top) * scaleY

    fun xAxis(src: Int, count: Int) = MaskOps.Axis(src, fullWidth, left, scaleX, count)

    fun yAxis(src: Int, count: Int) = MaskOps.Axis(src, fullHeight, top, scaleY, count)

    companion object {
        /** The whole image drawn at [width]×[height]. */
        fun whole(width: Int, height: Int) = Region(width, height, 0f, 0f, 1f, 1f)

        /**
         * The normalised rectangle [nLeft]..[nRight] × [nTop]..[nBottom] of a [fullWidth]×[fullHeight] image,
         * drawn at [outWidth]×[outHeight].
         */
        fun of(fullWidth: Int, fullHeight: Int, nLeft: Float, nTop: Float, nRight: Float, nBottom: Float, outWidth: Int, outHeight: Int) =
            Region(
                fullWidth, fullHeight,
                left = nLeft * fullWidth, top = nTop * fullHeight,
                scaleX = outWidth / ((nRight - nLeft) * fullWidth),
                scaleY = outHeight / ((nBottom - nTop) * fullHeight),
            )
    }
}

package com.swissknife.core.pipeline

import kotlin.math.roundToInt

/**
 * The size a video is actually shown at, from what the container says about it:
 * coded size → pixel aspect ratio (non-square pixels, e.g. anamorphic or DV footage) → rotation.
 * Every shape decision (presets, reframe, smart crop) must use this, never the coded size.
 */
object DisplayGeometry {
    data class Size(val width: Int, val height: Int) {
        val aspect get() = width.toDouble() / height
    }

    /**
     * [pixelAspect] = width / height of one pixel (container SAR). Like Media3, a ratio above 1
     * widens the picture and one below 1 makes it taller, so no detail is thrown away.
     * [rotationDegrees] is the clockwise display rotation (0, 90, 180, 270; others are normalised).
     */
    fun displaySize(codedWidth: Int, codedHeight: Int, rotationDegrees: Int, pixelAspect: Double = 1.0): Size {
        require(codedWidth > 0 && codedHeight > 0) { "Bad coded size ${codedWidth}x$codedHeight" }
        val par = if (pixelAspect.isFinite() && pixelAspect > 0) pixelAspect else 1.0
        val (w, h) = when {
            par > 1 -> (codedWidth * par).roundToInt() to codedHeight
            par < 1 -> codedWidth to (codedHeight / par).roundToInt()
            else -> codedWidth to codedHeight
        }
        return if (normaliseRotation(rotationDegrees) % 180 != 0) Size(h, w) else Size(w, h)
    }

    /** Any angle to 0, 90, 180 or 270 (nearest quarter turn). */
    fun normaliseRotation(degrees: Int): Int = ((Math.floorMod(degrees, 360) + 45) / 90 % 4) * 90
}

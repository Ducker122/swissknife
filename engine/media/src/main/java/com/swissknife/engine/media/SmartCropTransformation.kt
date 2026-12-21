package com.swissknife.engine.media

import android.graphics.Matrix
import android.util.Log
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.MatrixTransformation
import com.swissknife.core.pipeline.CropPath
import com.swissknife.core.pipeline.CropRect
import com.swissknife.core.pipeline.SmartReframe
import kotlin.math.roundToInt

/**
 * Smart crop as a Media3 effect: a crop window of fixed size whose position follows [path] frame by
 * frame. It is a plain [MatrixTransformation], so it runs in the same GL effects chain as the scale
 * to the output size and the video is still encoded once.
 *
 * Timing: frames arrive in order from the start of the clip, so the first frame seen is the clip
 * start ([clipStartUs] in the source). Later frames are placed by their distance from it, whether
 * Media3 hands out source or clip-relative timestamps.
 */
@UnstableApi
class SmartCropTransformation(
    private val path: CropPath,
    private val bounds: CropRect,
    private val clipStartUs: Long,
) : MatrixTransformation {
    private val matrix = Matrix()
    private var firstUs = Long.MIN_VALUE
    private var frames = 0

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val w = (inputWidth * bounds.widthFraction * path.windowW).roundToInt().coerceAtLeast(2)
        val h = (inputHeight * bounds.heightFraction * path.windowH).roundToInt().coerceAtLeast(2)
        Log.i(TAG, "smart crop: input ${inputWidth}x$inputHeight -> window ${w}x$h, ${path.keys.size} path keys")
        return Size(w, h)
    }

    override fun getMatrix(presentationTimeUs: Long): Matrix {
        if (firstUs == Long.MIN_VALUE) {
            firstUs = presentationTimeUs
            Log.i(TAG, "smart crop: first frame timestamp $presentationTimeUs us, clip starts at $clipStartUs us in the source")
        }
        frames++
        val win = SmartReframe.window(path, bounds, clipStartUs + (presentationTimeUs - firstUs))
        // Same maths as Media3's Crop, in NDC (x, y in [-1, 1], y up).
        val l = (win.left * 2 - 1).toFloat()
        val r = (win.right * 2 - 1).toFloat()
        val t = (1 - win.top * 2).toFloat()
        val b = (1 - win.bottom * 2).toFloat()
        matrix.reset()
        matrix.postTranslate(-(l + r) / 2, -(b + t) / 2)
        matrix.postScale(2 / (r - l), 2 / (t - b))
        return matrix
    }

    private companion object {
        const val TAG = "SwissKnife/Media3"
    }
}

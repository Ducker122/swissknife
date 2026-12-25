package com.swissknife.engine.media

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.swissknife.core.pipeline.CropPath
import com.swissknife.core.pipeline.CropRect
import com.swissknife.core.pipeline.Slot
import com.swissknife.core.pipeline.SmartReframe
import kotlin.math.roundToInt

/**
 * Gaming layout: draws several regions of the input frame into their own parts of an
 * [outputWidth]×[outputHeight] frame (e.g. facecam on top, gameplay below), in one GL pass per slot
 * inside a single effect, so the layout stays one step in the Media3 chain and one encode.
 *
 * Slot rectangles are fractions with the origin at the top-left of the displayed picture; GL
 * textures and viewports have it at the bottom-left, so y is flipped here.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class RegionStackEffect(
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val slots: List<Slot>,
    /** Manual keyframes: the last slot's source (the gameplay) moves along this path. */
    private val moving: Moving? = null,
) : GlEffect {

    /** The last slot's source window follows [path] inside [bounds]; timed from the first frame like [SmartCropTransformation]. */
    class Moving(val path: CropPath, val bounds: CropRect, val clipStartUs: Long)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = Program(useHdr)

    private inner class Program(useHdr: Boolean) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity = */ 1) {
        private val program = try {
            GlProgram(VERTEX, FRAGMENT).apply {
                setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }

        private var firstUs = Long.MIN_VALUE

        override fun configure(inputWidth: Int, inputHeight: Int): Size = Size(outputWidth, outputHeight)

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                GLES20.glClearColor(0f, 0f, 0f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                program.use()
                program.setSamplerTexIdUniform("uTex", inputTexId, 0)
                if (firstUs == Long.MIN_VALUE) firstUs = presentationTimeUs
                for ((i, slot) in slots.withIndex()) {
                    val t = slot.target
                    val x = (t.left * outputWidth).roundToInt()
                    val y = ((1 - t.bottom) * outputHeight).roundToInt()
                    val w = (t.right * outputWidth).roundToInt() - x
                    val h = ((1 - t.top) * outputHeight).roundToInt() - y
                    GLES20.glViewport(x, y, w, h)
                    val s = if (moving != null && i == slots.lastIndex) {
                        SmartReframe.window(moving.path, moving.bounds, moving.clipStartUs + (presentationTimeUs - firstUs))
                    } else slot.source
                    // Texture space: x as is, y flipped (v = 0 at the bottom of the picture).
                    program.setFloatsUniform(
                        "uSource",
                        floatArrayOf(s.left.toFloat(), (1 - s.bottom).toFloat(), s.widthFraction.toFloat(), s.heightFraction.toFloat()),
                    )
                    program.bindAttributesAndUniforms()
                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    GlUtil.checkGlError()
                }
                GLES20.glViewport(0, 0, outputWidth, outputHeight)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        override fun release() {
            super.release()
            try {
                program.delete()
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }
    }

    private companion object {
        const val VERTEX = """
            attribute vec4 aFramePosition;
            varying vec2 vTexCoords;
            void main() {
                gl_Position = aFramePosition;
                vTexCoords = (aFramePosition.xy + 1.0) * 0.5;
            }
        """

        const val FRAGMENT = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
            uniform sampler2D uTex;
            uniform vec4 uSource; // x, y (bottom-left, texture space), width, height
            varying vec2 vTexCoords;
            void main() {
                gl_FragColor = texture2D(uTex, uSource.xy + vTexCoords * uSource.zw);
            }
        """
    }
}

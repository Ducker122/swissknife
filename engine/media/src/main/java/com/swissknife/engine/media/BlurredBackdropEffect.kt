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
import kotlin.math.max

/**
 * "Fit with blur": draws the whole picture, scaled to [contentWidth] x [contentHeight] and centred,
 * on top of a blurred, zoomed-in (fill) copy of the same frame, in an [outputWidth] x [outputHeight] frame.
 *
 * Media3's GaussianBlurWithFrameOverlaid can only overlay a scaled copy of the frame it blurs, so its
 * backdrop would be the picture stretched to the output aspect. This effect samples the input twice
 * (fill for the backdrop, fit for the foreground) inside one shader program, so it stays a single
 * step in the Media3 effects chain and the video is still encoded once.
 *
 * Backdrop cost is kept low by working at 1/[DOWNSCALE] resolution: downsample -> 2x separable blur ->
 * bilinear upscale in the final composite.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class BlurredBackdropEffect(
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val contentWidth: Int,
    private val contentHeight: Int,
    private val backdropDim: Float = 0.75f,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        Program(useHdr)

    private inner class Program(private val useHdr: Boolean) : BaseGlShaderProgram(useHdr, /* texturePoolCapacity = */ 1) {
        private val down = program(DOWNSAMPLE_FRAG)
        private val blur = program(BLUR_FRAG)
        private val composite = program(COMPOSITE_FRAG)

        private val smallW = max(2, outputWidth / DOWNSCALE)
        private val smallH = max(2, outputHeight / DOWNSCALE)
        private var texA = -1
        private var fboA = -1
        private var texB = -1
        private var fboB = -1
        private var coverScale = floatArrayOf(1f, 1f)

        override fun configure(inputWidth: Int, inputHeight: Int): Size {
            // Fill (cover) mapping: which fraction of the input the zoomed backdrop shows.
            val inAspect = inputWidth.toFloat() / inputHeight
            val outAspect = outputWidth.toFloat() / outputHeight
            coverScale = if (inAspect > outAspect) floatArrayOf(outAspect / inAspect, 1f) else floatArrayOf(1f, inAspect / outAspect)
            try {
                if (texA == -1) {
                    texA = GlUtil.createTexture(smallW, smallH, useHdr)
                    fboA = GlUtil.createFboForTexture(texA)
                    texB = GlUtil.createTexture(smallW, smallH, useHdr)
                    fboB = GlUtil.createFboForTexture(texB)
                }
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
            return Size(outputWidth, outputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            try {
                // BaseGlShaderProgram has focused the output texture's FBO; remember it.
                val outputFbo = IntArray(1).also { GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, it, 0) }[0]

                // 1. Zoomed (fill) copy of the input at low resolution, 4-tap box filtered.
                GlUtil.focusFramebufferUsingCurrentContext(fboA, smallW, smallH)
                down.use()
                down.setSamplerTexIdUniform("uTex", inputTexId, 0)
                down.setFloatsUniform("uCoverScale", coverScale)
                down.setFloatsUniform("uSpread", floatArrayOf(coverScale[0] / smallW * 0.25f, coverScale[1] / smallH * 0.25f))
                draw(down)

                // 2. Separable Gaussian blur, twice (A -> B horizontal, B -> A vertical).
                repeat(BLUR_ITERATIONS) {
                    blurPass(texA, fboB, BLUR_SPACING / smallW, 0f)
                    blurPass(texB, fboA, 0f, BLUR_SPACING / smallH)
                }

                // 3. Composite into the output: sharp fitted picture over the dimmed backdrop.
                GlUtil.focusFramebufferUsingCurrentContext(outputFbo, outputWidth, outputHeight)
                composite.use()
                composite.setSamplerTexIdUniform("uTex", inputTexId, 0)
                composite.setSamplerTexIdUniform("uBg", texA, 1)
                composite.setFloatsUniform(
                    "uContentScale",
                    floatArrayOf(contentWidth.toFloat() / outputWidth, contentHeight.toFloat() / outputHeight),
                )
                composite.setFloatUniform("uDim", backdropDim)
                draw(composite)
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e, presentationTimeUs)
            }
        }

        private fun blurPass(src: Int, dstFbo: Int, dx: Float, dy: Float) {
            GlUtil.focusFramebufferUsingCurrentContext(dstFbo, smallW, smallH)
            blur.use()
            blur.setSamplerTexIdUniform("uTex", src, 0)
            blur.setFloatsUniform("uDir", floatArrayOf(dx, dy))
            draw(blur)
        }

        private fun draw(p: GlProgram) {
            p.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        }

        override fun release() {
            super.release()
            try {
                listOf(down, blur, composite).forEach { it.delete() }
                if (texA != -1) {
                    GlUtil.deleteFbo(fboA); GlUtil.deleteTexture(texA)
                    GlUtil.deleteFbo(fboB); GlUtil.deleteTexture(texB)
                }
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
        }

        private fun program(fragment: String): GlProgram =
            try {
                GlProgram(VERTEX, fragment).apply {
                    setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
                }
            } catch (e: GlUtil.GlException) {
                throw VideoFrameProcessingException(e)
            }
    }

    private companion object {
        const val DOWNSCALE = 8
        const val BLUR_ITERATIONS = 2
        const val BLUR_SPACING = 1.5f

        const val PRECISION = """
            #ifdef GL_FRAGMENT_PRECISION_HIGH
            precision highp float;
            #else
            precision mediump float;
            #endif
        """

        const val VERTEX = """
            attribute vec4 aFramePosition;
            varying vec2 vTexCoords;
            void main() {
                gl_Position = aFramePosition;
                vTexCoords = (aFramePosition.xy + 1.0) * 0.5;
            }
        """

        // Fill mapping is symmetric about the centre, so texture-origin conventions don't matter.
        const val DOWNSAMPLE_FRAG = PRECISION + """
            uniform sampler2D uTex;
            uniform vec2 uCoverScale;
            uniform vec2 uSpread;
            varying vec2 vTexCoords;
            void main() {
                vec2 uv = 0.5 + (vTexCoords - 0.5) * uCoverScale;
                gl_FragColor = 0.25 * (
                    texture2D(uTex, uv + vec2(-uSpread.x, -uSpread.y)) +
                    texture2D(uTex, uv + vec2( uSpread.x, -uSpread.y)) +
                    texture2D(uTex, uv + vec2(-uSpread.x,  uSpread.y)) +
                    texture2D(uTex, uv + vec2( uSpread.x,  uSpread.y)));
            }
        """

        // 9-tap Gaussian (sigma ~2 texels) along uDir.
        const val BLUR_FRAG = PRECISION + """
            uniform sampler2D uTex;
            uniform vec2 uDir;
            varying vec2 vTexCoords;
            void main() {
                vec4 c = texture2D(uTex, vTexCoords) * 0.2270270270;
                c += (texture2D(uTex, vTexCoords + uDir * 1.0) + texture2D(uTex, vTexCoords - uDir * 1.0)) * 0.1945945946;
                c += (texture2D(uTex, vTexCoords + uDir * 2.0) + texture2D(uTex, vTexCoords - uDir * 2.0)) * 0.1216216216;
                c += (texture2D(uTex, vTexCoords + uDir * 3.0) + texture2D(uTex, vTexCoords - uDir * 3.0)) * 0.0540540541;
                c += (texture2D(uTex, vTexCoords + uDir * 4.0) + texture2D(uTex, vTexCoords - uDir * 4.0)) * 0.0162162162;
                gl_FragColor = c;
            }
        """

        const val COMPOSITE_FRAG = PRECISION + """
            uniform sampler2D uTex;
            uniform sampler2D uBg;
            uniform vec2 uContentScale;
            uniform float uDim;
            varying vec2 vTexCoords;
            void main() {
                vec2 d = (vTexCoords - 0.5) / uContentScale;
                if (abs(d.x) <= 0.5 && abs(d.y) <= 0.5) {
                    gl_FragColor = texture2D(uTex, d + 0.5);
                } else {
                    gl_FragColor = vec4(texture2D(uBg, vTexCoords).rgb * uDim, 1.0);
                }
            }
        """
    }
}

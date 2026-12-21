package com.swissknife.engine.media

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.swissknife.core.pipeline.DisplayGeometry
import com.swissknife.core.pipeline.RgbFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Decodes a range of a video once, front to back, without rendering it, and hands out
 * - a tiny colour thumbnail of every frame (for shot-cut detection), and
 * - a small RGB picture in display orientation of the frames the caller asks for (for detection).
 *
 * Uses the hardware decoder with CPU-readable YUV output ([MediaCodec.getOutputImage]); no GL.
 */
class FrameSampler(private val context: Context) {

    interface Visitor {
        /** Every decoded frame in range, in order. Return true to get [onSample] for this frame. */
        fun onFrame(timeUs: Long, thumb: FloatArray): Boolean
        fun onSample(timeUs: Long, frame: RgbFrame)
        fun onProgress(fraction: Float) {}
    }

    data class Stats(val frames: Int, val samples: Int, val decodeMs: Long, val convertMs: Long, val width: Int, val height: Int, val rotation: Int)

    /**
     * Visits frames with presentation time in [startUs, endUs). Samples have [sampleShortSide]
     * pixels on their short side (never more than the video).
     */
    suspend fun run(uri: String, startUs: Long, endUs: Long, sampleShortSide: Int, visitor: Visitor): Stats = withContext(Dispatchers.Default) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, Uri.parse(uri), null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: error("No video track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val rotation = if (format.containsKey(KEY_ROTATION)) format.getInteger(KEY_ROTATION) else 0
            val pixelAspect = if (format.containsKey("sar-width") && format.containsKey("sar-height")) {
                format.getInteger("sar-width").toDouble() / format.getInteger("sar-height").coerceAtLeast(1)
            } else 1.0
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec = MediaCodec.createDecoderByType(mime).apply { configure(format, null, null, 0); start() }
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var frames = 0
            var samples = 0
            var w = 0
            var h = 0
            val t0 = System.nanoTime()
            var detectNs = 0L
            var convertNs = 0L
            val span = (endUs - startUs).coerceAtLeast(1)
            while (true) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        val time = extractor.sampleTime
                        if (size < 0 || time >= endUs + LOOK_PAST_END_US) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, size, time, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (outIdx < 0) continue
                val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                val t = info.presentationTimeUs
                if (info.size > 0 && t in startUs until endUs) {
                    val image = codec.getOutputImage(outIdx)
                    if (image != null) {
                        w = image.cropRect.width(); h = image.cropRect.height()
                        frames++
                        if (visitor.onFrame(t, thumbnail(image))) {
                            val s0 = System.nanoTime()
                            val frame = sample(image, rotation, pixelAspect, sampleShortSide)
                            convertNs += System.nanoTime() - s0
                            visitor.onSample(t, frame)
                            detectNs += System.nanoTime() - s0
                            samples++
                        }
                        image.close()
                        visitor.onProgress(((t - startUs).toFloat() / span).coerceIn(0f, 1f))
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if (eos || t >= endUs) break
            }
            visitor.onProgress(1f)
            Stats(frames, samples, (System.nanoTime() - t0 - detectNs) / 1_000_000, convertNs / 1_000_000, w, h, rotation)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            extractor.release()
        }
    }

    /** 8×8 grid of cells × (Y, U, V) averages, 0..1, over the coded frame (orientation doesn't matter here). */
    private fun thumbnail(image: Image): FloatArray {
        val out = FloatArray(GRID * GRID * 3)
        val crop = image.cropRect
        val planes = image.planes
        for (p in 0 until 3) {
            val plane = planes[p]
            val buf = plane.buffer
            val sub = if (p == 0) 1 else 2
            val pw = crop.width() / sub
            val ph = crop.height() / sub
            val x0 = crop.left / sub
            val y0 = crop.top / sub
            val per = if (p == 0) 4 else 2
            for (gy in 0 until GRID) for (gx in 0 until GRID) {
                var sum = 0
                for (sy in 0 until per) for (sx in 0 until per) {
                    val x = x0 + (gx * pw) / GRID + ((sx * 2 + 1) * pw) / (GRID * per * 2)
                    val y = y0 + (gy * ph) / GRID + ((sy * 2 + 1) * ph) / (GRID * per * 2)
                    sum += buf.get(y * plane.rowStride + x * plane.pixelStride).toInt() and 0xFF
                }
                out[(p * GRID + gy) * GRID + gx] = sum / (per * per * 255f)
            }
        }
        return out
    }

    /**
     * Small RGB picture in display orientation and shape (rotation and pixel aspect applied),
     * nearest-neighbour from the YUV planes. Index maps are built per output row/column so the
     * per-pixel work is three buffer reads and integer maths, no allocation.
     */
    private fun sample(image: Image, rotation: Int, pixelAspect: Double, shortSide: Int): RgbFrame {
        val crop = image.cropRect
        val cw = crop.width()
        val ch = crop.height()
        val rot = DisplayGeometry.normaliseRotation(rotation)
        val display = DisplayGeometry.displaySize(cw, ch, rot, pixelAspect)
        val scale = (shortSide.toFloat() / minOf(display.width, display.height)).coerceAtMost(1f)
        val ow = max(1, (display.width * scale).roundToInt())
        val oh = max(1, (display.height * scale).roundToInt())
        // Display axes in coded pixels: for a quarter turn, display x runs along coded y.
        val swapped = rot % 180 != 0
        val alongX = if (swapped) ch else cw
        val alongY = if (swapped) cw else ch
        val dxs = IntArray(ow) { ((it + 0.5f) / ow * alongX).toInt().coerceIn(0, alongX - 1) }
        val dys = IntArray(oh) { ((it + 0.5f) / oh * alongY).toInt().coerceIn(0, alongY - 1) }
        val out = IntArray(ow * oh)
        val planes = image.planes
        val yP = planes[0]; val uP = planes[1]; val vP = planes[2]
        val yB = yP.buffer; val uB = uP.buffer; val vB = vP.buffer
        val yRow = yP.rowStride; val yPix = yP.pixelStride
        val uRow = uP.rowStride; val uPix = uP.pixelStride
        val vRow = vP.rowStride; val vPix = vP.pixelStride
        for (oy in 0 until oh) {
            val dy = dys[oy]
            for (ox in 0 until ow) {
                val dx = dxs[ox]
                val cx: Int
                val cy: Int
                when (rot) {
                    90 -> { cx = dy; cy = ch - 1 - dx }
                    180 -> { cx = cw - 1 - dx; cy = ch - 1 - dy }
                    270 -> { cx = cw - 1 - dy; cy = dx }
                    else -> { cx = dx; cy = dy }
                }
                val x = crop.left + cx
                val y = crop.top + cy
                val yy = (yB.get(y * yRow + x * yPix).toInt() and 0xFF) - 16
                val u = (uB.get((y shr 1) * uRow + (x shr 1) * uPix).toInt() and 0xFF) - 128
                val v = (vB.get((y shr 1) * vRow + (x shr 1) * vPix).toInt() and 0xFF) - 128
                // BT.601 limited range, fixed point (x1024).
                val c = 1192 * yy
                val r = ((c + 1634 * v) shr 10).coerceIn(0, 255)
                val g = ((c - 401 * u - 833 * v) shr 10).coerceIn(0, 255)
                val b = ((c + 2066 * u) shr 10).coerceIn(0, 255)
                out[oy * ow + ox] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return RgbFrame(ow, oh, out)
    }

    private companion object {
        const val GRID = 8
        const val TIMEOUT_US = 10_000L
        /** Feed a little past the end so B-frames up to endUs come out before end of stream. */
        const val LOOK_PAST_END_US = 500_000L
        /** MediaFormat.KEY_ROTATION is API 30; the extractor sets this key on older versions too. */
        const val KEY_ROTATION = "rotation-degrees"
    }
}

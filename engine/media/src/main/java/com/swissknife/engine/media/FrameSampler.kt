package com.swissknife.engine.media

import android.content.Context
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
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

    data class Stats(val frames: Int, val samples: Int, val decodeMs: Long, val width: Int, val height: Int, val rotation: Int)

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
                            visitor.onSample(t, sample(image, rotation, sampleShortSide))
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
            Stats(frames, samples, (System.nanoTime() - t0 - detectNs) / 1_000_000, w, h, rotation)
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

    /** Small RGB picture, rotated to display orientation (nearest-neighbour from the YUV planes). */
    private fun sample(image: Image, rotation: Int, shortSide: Int): RgbFrame {
        val crop = image.cropRect
        val cw = crop.width()
        val ch = crop.height()
        val rotated = rotation % 180 != 0
        val dispW = if (rotated) ch else cw
        val dispH = if (rotated) cw else ch
        val scale = (shortSide.toFloat() / minOf(dispW, dispH)).coerceAtMost(1f)
        val ow = max(1, (dispW * scale).roundToInt())
        val oh = max(1, (dispH * scale).roundToInt())
        val out = IntArray(ow * oh)
        val (yP, uP, vP) = image.planes.let { Triple(it[0], it[1], it[2]) }
        val yB = yP.buffer; val uB = uP.buffer; val vB = vP.buffer
        for (oy in 0 until oh) {
            for (ox in 0 until ow) {
                // Display pixel → coded pixel.
                val dx = ((ox + 0.5f) / ow * dispW).toInt().coerceIn(0, dispW - 1)
                val dy = ((oy + 0.5f) / oh * dispH).toInt().coerceIn(0, dispH - 1)
                val (cx, cy) = when ((rotation % 360 + 360) % 360) {
                    90 -> dy to (ch - 1 - dx)
                    180 -> (cw - 1 - dx) to (ch - 1 - dy)
                    270 -> (cw - 1 - dy) to dx
                    else -> dx to dy
                }
                val x = crop.left + cx
                val y = crop.top + cy
                val yy = (yB.get(y * yP.rowStride + x * yP.pixelStride).toInt() and 0xFF) - 16
                val u = (uB.get((y / 2) * uP.rowStride + (x / 2) * uP.pixelStride).toInt() and 0xFF) - 128
                val v = (vB.get((y / 2) * vP.rowStride + (x / 2) * vP.pixelStride).toInt() and 0xFF) - 128
                // BT.601 limited range.
                val c = 1.164f * yy
                val r = (c + 1.596f * v).toInt().coerceIn(0, 255)
                val g = (c - 0.392f * u - 0.813f * v).toInt().coerceIn(0, 255)
                val b = (c + 2.017f * u).toInt().coerceIn(0, 255)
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

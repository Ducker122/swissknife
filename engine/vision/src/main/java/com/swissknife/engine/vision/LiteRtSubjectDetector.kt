package com.swissknife.engine.vision

import android.content.Context
import android.os.SystemClock
import com.swissknife.core.pipeline.Detection
import com.swissknife.core.pipeline.RgbFrame
import com.swissknife.core.pipeline.SubjectDetector
import com.swissknife.core.pipeline.SubjectKind
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Faces (BlazeFace short range), falling back to people (EfficientDet-Lite0, COCO "person") when a
 * frame has no face. Both models are MediaPipe's Apache-2.0 releases, bundled in the APK
 * (assets/detect, ~4.8 MB) and run on LiteRT's CPU interpreter, so they work the same in the
 * store and F-Droid builds without Play Services. Not thread-safe: one analysis at a time.
 *
 * See [DetectionDecoders] for the tensor layouts.
 */
class LiteRtSubjectDetector(context: Context) : SubjectDetector, Closeable {
    private val options = Interpreter.Options().setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
    private val face = Interpreter(asset(context, FACE_MODEL), options)
    private val person = Interpreter(asset(context, PERSON_MODEL), options)

    private val faceIn = ByteBuffer.allocateDirect(4 * S_FACE * S_FACE * 3).order(ByteOrder.nativeOrder())
    private val faceReg = ByteBuffer.allocateDirect(4 * 896 * 16).order(ByteOrder.nativeOrder())
    private val faceCls = ByteBuffer.allocateDirect(4 * 896).order(ByteOrder.nativeOrder())
    private val faceRegIdx = outputIndex(face, "regressors")
    private val faceClsIdx = outputIndex(face, "classificators")

    private val personIn = ByteBuffer.allocateDirect(S_PERSON * S_PERSON * 3).order(ByteOrder.nativeOrder())
    private val anchors = 19206
    private val classes = 90
    private val personScores = ByteBuffer.allocateDirect(4 * anchors * classes).order(ByteOrder.nativeOrder())
    private val personBoxes = ByteBuffer.allocateDirect(4 * anchors * 4).order(ByteOrder.nativeOrder())
    private val personScoresIdx = outputIndex(person, "StatefulPartitionedCall:1")
    private val personBoxesIdx = outputIndex(person, "StatefulPartitionedCall:0")

    private val regs = FloatArray(896 * 16)
    private val logits = FloatArray(896)
    private val scoreArr = FloatArray(anchors * classes)
    private val boxArr = FloatArray(anchors * 4)

    /** Time spent in each model, for the analysis log. */
    var faceMs = 0L; private set
    var personMs = 0L; private set
    var personRuns = 0; private set

    override fun detect(frame: RgbFrame): List<Detection> {
        val faces = detectFaces(frame)
        return faces.ifEmpty { detectPeople(frame) }
    }

    private fun detectFaces(frame: RgbFrame): List<Detection> {
        val t0 = SystemClock.elapsedRealtime()
        val side = min(frame.width, frame.height)
        val found = ArrayList<Box>()
        for ((ox, oy) in DetectionDecoders.squareTiles(frame.width, frame.height)) {
            faceIn.rewind()
            resample(frame, ox.toFloat(), oy.toFloat(), side.toFloat(), side.toFloat(), S_FACE) { r, g, b ->
                faceIn.putFloat(r / 127.5f - 1f); faceIn.putFloat(g / 127.5f - 1f); faceIn.putFloat(b / 127.5f - 1f)
            }
            faceIn.rewind(); faceReg.rewind(); faceCls.rewind()
            face.runForMultipleInputsOutputs(arrayOf(faceIn), mapOf(faceRegIdx to faceReg, faceClsIdx to faceCls))
            faceReg.rewind(); faceReg.asFloatBuffer().get(regs)
            faceCls.rewind(); faceCls.asFloatBuffer().get(logits)
            DetectionDecoders.decodeBlazeFace(regs, logits, FACE_MIN_SCORE).forEach { b ->
                found += Box((ox + b.cx * side) / frame.width, (oy + b.cy * side) / frame.height, b.w * side / frame.width, b.h * side / frame.height, b.score)
            }
        }
        faceMs += SystemClock.elapsedRealtime() - t0
        return DetectionDecoders.nms(found, 0.3f).map { Detection(it.cx, it.cy, it.w, it.h, it.score, SubjectKind.FACE) }
    }

    private fun detectPeople(frame: RgbFrame): List<Detection> {
        val t0 = SystemClock.elapsedRealtime()
        // Letterbox: whole frame, aspect kept, centred in the square input.
        val long = max(frame.width, frame.height).toFloat()
        val ox = (frame.width - long) / 2
        val oy = (frame.height - long) / 2
        personIn.rewind()
        resample(frame, ox, oy, long, long, S_PERSON) { r, g, b ->
            personIn.put(r.toInt().toByte()); personIn.put(g.toInt().toByte()); personIn.put(b.toInt().toByte())
        }
        personIn.rewind(); personScores.rewind(); personBoxes.rewind()
        person.runForMultipleInputsOutputs(arrayOf(personIn), mapOf(personScoresIdx to personScores, personBoxesIdx to personBoxes))
        personScores.rewind(); personScores.asFloatBuffer().get(scoreArr)
        personBoxes.rewind(); personBoxes.asFloatBuffer().get(boxArr)
        val boxes = DetectionDecoders.decodeEfficientDet(scoreArr, boxArr, classes, DetectionDecoders.EFFDET_PERSON, PERSON_MIN_SCORE)
        personMs += SystemClock.elapsedRealtime() - t0
        personRuns++
        return boxes.map { b ->
            Detection(
                cx = (ox + b.cx * long) / frame.width,
                cy = (oy + b.cy * long) / frame.height,
                w = b.w * long / frame.width,
                h = b.h * long / frame.height,
                score = b.score,
                kind = SubjectKind.PERSON,
            )
        }
    }

    /**
     * Bilinear resample of the square [sx, sy, sw, sh] (frame pixels; may reach outside the frame,
     * which reads as black) into size×size, row by row.
     */
    private inline fun resample(frame: RgbFrame, sx: Float, sy: Float, sw: Float, sh: Float, size: Int, put: (Float, Float, Float) -> Unit) {
        val px = frame.argb
        val w = frame.width
        val h = frame.height
        for (y in 0 until size) {
            val fy = sy + (y + 0.5f) * sh / size - 0.5f
            for (x in 0 until size) {
                val fx = sx + (x + 0.5f) * sw / size - 0.5f
                if (fx < -0.5f || fy < -0.5f || fx > w - 0.5f || fy > h - 0.5f) { put(0f, 0f, 0f); continue }
                val x0 = fx.toInt().coerceIn(0, w - 1)
                val y0 = fy.toInt().coerceIn(0, h - 1)
                val x1 = min(x0 + 1, w - 1)
                val y1 = min(y0 + 1, h - 1)
                val ax = (fx - x0).coerceIn(0f, 1f)
                val ay = (fy - y0).coerceIn(0f, 1f)
                val p00 = px[y0 * w + x0]; val p10 = px[y0 * w + x1]; val p01 = px[y1 * w + x0]; val p11 = px[y1 * w + x1]
                put(lerp(p00, p10, p01, p11, 16, ax, ay), lerp(p00, p10, p01, p11, 8, ax, ay), lerp(p00, p10, p01, p11, 0, ax, ay))
            }
        }
    }

    private fun lerp(p00: Int, p10: Int, p01: Int, p11: Int, shift: Int, ax: Float, ay: Float): Float {
        val top = ((p00 shr shift) and 0xFF) * (1 - ax) + ((p10 shr shift) and 0xFF) * ax
        val bot = ((p01 shr shift) and 0xFF) * (1 - ax) + ((p11 shr shift) and 0xFF) * ax
        return top * (1 - ay) + bot * ay
    }

    override fun close() {
        face.close()
        person.close()
    }

    companion object {
        const val FACE_MODEL = "detect/blaze_face_short_range.tflite"
        const val PERSON_MODEL = "detect/efficientdet_lite0_int8.tflite"
        private const val S_FACE = DetectionDecoders.BLAZE_SIZE
        private const val S_PERSON = DetectionDecoders.EFFDET_SIZE
        /**
         * Real faces score 0.90-0.96 on test clips; HUDs, text and blurred backdrops in gameplay
         * reached 0.73 at most. 0.75 separates them (MediaPipe's default of 0.5 lets the noise in).
         */
        private const val FACE_MIN_SCORE = 0.75f
        /**
         * On a gameplay test clip, real player models scored 0.80-0.93 while first-person hands,
         * guns and scopes reached 0.50-0.74; 0.7 drops most of the latter.
         */
        private const val PERSON_MIN_SCORE = 0.7f

        private fun asset(context: Context, name: String): MappedByteBuffer =
            context.assets.openFd(name).use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use { ch ->
                    ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
                }
            }

        private fun outputIndex(it: Interpreter, name: String): Int =
            (0 until it.outputTensorCount).firstOrNull { i -> it.getOutputTensor(i).name() == name }
                ?: error("Detector model has no output '$name'")
    }
}

package com.swissknife.engine.vision

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/** A box in some pixel or normalised space, with its score. */
data class Box(val cx: Float, val cy: Float, val w: Float, val h: Float, val score: Float) {
    val left get() = cx - w / 2
    val right get() = cx + w / 2
    val top get() = cy - h / 2
    val bottom get() = cy + h / 2

    fun iou(o: Box): Float {
        val iw = min(right, o.right) - max(left, o.left)
        val ih = min(bottom, o.bottom) - max(top, o.top)
        if (iw <= 0 || ih <= 0) return 0f
        val inter = iw * ih
        return inter / (w * h + o.w * o.h - inter)
    }
}

/**
 * Turns the raw outputs of the bundled detectors into boxes. Pure Kotlin so it is unit-tested on the JVM.
 *
 * - **BlazeFace short range** (MediaPipe face detector, Apache-2.0): input 128×128 RGB in [-1, 1];
 *   outputs 896 anchors × 16 regressors (box + 6 keypoints) and 896 logits. SSD anchors from
 *   strides 8, 16, 16, 16 (2 anchors per 16×16 cell, 6 per 8×8 cell), fixed anchor size.
 * - **EfficientDet-Lite0 int8** (MediaPipe object detector, Apache-2.0, COCO): input 320×320 uint8
 *   RGB; outputs 19206 anchors × 90 class probabilities and 19206 × [ty, tx, th, tw] box encodings.
 *   AutoML anchors: levels 3–7, 3 scales × 3 aspect ratios, anchor scale 4. Class 0 = person.
 */
object DetectionDecoders {

    const val BLAZE_SIZE = 128
    const val EFFDET_SIZE = 320
    const val EFFDET_PERSON = 0

    /** Anchor centres (x, y) in 0..1, interleaved: 896 anchors → 1792 floats. */
    val blazeAnchors: FloatArray by lazy {
        val out = ArrayList<Float>(1792)
        for ((cells, perCell) in listOf(16 to 2, 8 to 6)) {
            for (y in 0 until cells) for (x in 0 until cells) repeat(perCell) {
                out += (x + 0.5f) / cells
                out += (y + 0.5f) / cells
            }
        }
        out.toFloatArray()
    }

    /**
     * Faces in normalised input coordinates (0..1 of the 128×128 input). [regressors] is 896×16,
     * [logits] is 896.
     */
    fun decodeBlazeFace(regressors: FloatArray, logits: FloatArray, minScore: Float): List<Box> {
        val a = blazeAnchors
        val n = logits.size
        require(n * 2 == a.size && regressors.size == n * 16)
        val out = ArrayList<Box>()
        for (i in 0 until n) {
            val score = sigmoid(logits[i].coerceIn(-100f, 100f))
            if (score < minScore) continue
            val r = i * 16
            out += Box(
                cx = regressors[r] / BLAZE_SIZE + a[i * 2],
                cy = regressors[r + 1] / BLAZE_SIZE + a[i * 2 + 1],
                w = regressors[r + 2] / BLAZE_SIZE,
                h = regressors[r + 3] / BLAZE_SIZE,
                score = score,
            )
        }
        return nms(out, 0.3f)
    }

    /** Anchors (cx, cy, w, h) in input pixels, interleaved: 19206 anchors for a 320 input. */
    fun efficientDetAnchors(size: Int = EFFDET_SIZE): FloatArray {
        val out = ArrayList<Float>()
        for (level in 3..7) {
            val stride = 1 shl level
            val cells = (size + stride - 1) / stride
            for (y in 0 until cells) for (x in 0 until cells) {
                for (octave in 0..2) {
                    val base = 4f * stride * Math.pow(2.0, octave / 3.0).toFloat()
                    for ((ax, ay) in ASPECTS) {
                        out += (x + 0.5f) * stride
                        out += (y + 0.5f) * stride
                        out += base * ax
                        out += base * ay
                    }
                }
            }
        }
        return out.toFloatArray()
    }

    private val ASPECTS = listOf(1f to 1f, 1.4f to 0.7f, 0.7f to 1.4f)
    private val effDetAnchors320 by lazy { efficientDetAnchors(EFFDET_SIZE) }

    /**
     * Boxes of class [classIndex] in normalised input coordinates. [scores] is anchors×[classes]
     * probabilities, [encodings] is anchors×4 ([ty, tx, th, tw]).
     */
    fun decodeEfficientDet(
        scores: FloatArray,
        encodings: FloatArray,
        classes: Int,
        classIndex: Int,
        minScore: Float,
        size: Int = EFFDET_SIZE,
    ): List<Box> {
        val a = if (size == EFFDET_SIZE) effDetAnchors320 else efficientDetAnchors(size)
        val n = a.size / 4
        require(scores.size == n * classes && encodings.size == n * 4) { "Unexpected detector output size" }
        val out = ArrayList<Box>()
        for (i in 0 until n) {
            val score = scores[i * classes + classIndex]
            if (score < minScore) continue
            val ty = encodings[i * 4]
            val tx = encodings[i * 4 + 1]
            val th = encodings[i * 4 + 2]
            val tw = encodings[i * 4 + 3]
            val wa = a[i * 4 + 2]
            val ha = a[i * 4 + 3]
            out += Box(
                cx = (tx * wa + a[i * 4]) / size,
                cy = (ty * ha + a[i * 4 + 1]) / size,
                w = exp(tw) * wa / size,
                h = exp(th) * ha / size,
                score = score,
            )
        }
        return nms(out, 0.5f)
    }

    /** Greedy non-maximum suppression, best first. */
    fun nms(boxes: List<Box>, iouThreshold: Float, max: Int = 20): List<Box> {
        val kept = ArrayList<Box>()
        for (b in boxes.sortedByDescending { it.score }) {
            if (kept.none { it.iou(b) > iouThreshold }) kept += b
            if (kept.size == max) break
        }
        return kept
    }

    /**
     * Square tiles (side = the frame's short side) covering a [width]×[height] frame with at least
     * half a tile of overlap, as (left, top) pixel offsets. BlazeFace short range wants faces that
     * fill a fair part of its input; squares of the short side keep them twice as big as squashing a
     * 16:9 frame into one square would.
     */
    fun squareTiles(width: Int, height: Int): List<Pair<Int, Int>> {
        val side = min(width, height)
        val long = max(width, height)
        val n = if (long - side <= 1) 1 else ((long - side) * 2 + side - 1) / side + 1
        return (0 until n).map { i ->
            val off = if (n == 1) 0 else (long - side) * i / (n - 1)
            if (width >= height) off to 0 else 0 to off
        }
    }

    private fun sigmoid(x: Float) = 1f / (1f + exp(-x))
}

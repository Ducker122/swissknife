package com.swissknife.core.pipeline

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

/** A box on the source frame as fractions of the displayed picture, origin top-left. */
@Serializable
data class LayoutBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val cx get() = (left + right) / 2
    val cy get() = (top + bottom) / 2

    init {
        require(left < right && top < bottom) { "Empty box $this" }
    }

    fun toCropRect() = CropRect(left.toDouble(), top.toDouble(), right.toDouble(), bottom.toDouble())

    companion object {
        fun centred(cx: Float, cy: Float, w: Float, h: Float) = LayoutBox(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }
}

/** Height split between the top and bottom slot of a stacked 9:16 layout. */
@Serializable
enum class StackRatio(val top: Int, val bottom: Int) {
    @SerialName("1:1") EVEN(1, 1),
    @SerialName("1:2") ONE_TO_TWO(1, 2),
    @SerialName("1:3") ONE_TO_THREE(1, 3);

    val topShare get() = top.toFloat() / (top + bottom)
    val label get() = "$top:$bottom"
}

/** What fills the frame when there is no facecam. */
@Serializable
enum class GameplayFill {
    /** Plain centre crop of the gameplay. */
    @SerialName("crop") CENTRE_CROP,

    /** Whole gameplay over a blurred copy of itself. */
    @SerialName("fit_blur") FIT_BLUR,

    /** Two boxes picked on the gameplay (e.g. minimap on top, main view below), stacked. */
    @SerialName("split") SPLIT,
}

/**
 * The Gaming layout of a [Step.Reframe] in [ReframeMode.GAMING]. Saved in recipes, so a streamer's
 * setup (facecam position, ratio, boxes) is one tap next time.
 *
 * - With a [facecam]: the facecam box goes on top, gameplay below ([gameplay] box, or a centre crop).
 * - Without: [fill] decides; for [GameplayFill.SPLIT], [secondary] goes on top and [gameplay] below.
 * Boxes are stretched to nothing: [GamingGeometry] trims each one to its slot's shape around its centre.
 */
@Serializable
data class GamingLayout(
    val facecam: LayoutBox? = null,
    val ratio: StackRatio = StackRatio.ONE_TO_TWO,
    val fill: GameplayFill = GameplayFill.CENTRE_CROP,
    /** Main gameplay box (bottom slot); null = centre crop. */
    val gameplay: LayoutBox? = null,
    /** Split only: the second region (top slot), e.g. the minimap; null = top-left corner. */
    val secondary: LayoutBox? = null,
) {
    /** True when the layout stacks two regions (facecam or split) rather than a plain crop / fit. */
    val stacks get() = facecam != null || fill == GameplayFill.SPLIT

    val summary: String
        get() = when {
            facecam != null -> "Facecam on top, ${ratio.label}"
            fill == GameplayFill.SPLIT -> "Split regions, ${ratio.label}"
            fill == GameplayFill.FIT_BLUR -> "Fit + blur"
            else -> "Centre crop"
        }
}

/** One region of the source drawn into one slot of the output (both as fractions, origin top-left). */
data class Slot(val source: CropRect, val target: CropRect)

object GamingGeometry {

    /**
     * Slots for a stacked layout on a source picture of [srcW]×[srcH] px (the frame left after any
     * earlier crop), into an output of [outW]×[outH] px. Every source box is trimmed to its slot's
     * shape so nothing is stretched. Empty for layouts that don't stack.
     */
    fun slots(layout: GamingLayout, srcW: Double, srcH: Double, outW: Int, outH: Int): List<Slot> {
        if (!layout.stacks) return emptyList()
        val split = layout.ratio.topShare.toDouble()
        val top = CropRect(0.0, 0.0, 1.0, split)
        val bottom = CropRect(0.0, split, 1.0, 1.0)
        val topAspect = outW * top.widthFraction / (outH * top.heightFraction)
        val bottomAspect = outW * bottom.widthFraction / (outH * bottom.heightFraction)
        val topBox = layout.facecam ?: layout.secondary ?: defaultSecondary(srcW, srcH, topAspect)
        val bottomBox = layout.gameplay ?: centredBox(srcW, srcH, bottomAspect)
        return listOf(
            Slot(fitToAspect(topBox, srcW, srcH, topAspect).toCropRect(), top),
            Slot(fitToAspect(bottomBox, srcW, srcH, bottomAspect).toCropRect(), bottom),
        )
    }

    /** Output aspect (w/h) of the top and bottom slot for [ratio] in a [canvas] frame. */
    fun slotAspects(ratio: StackRatio, canvas: AspectRatio): Pair<Double, Double> {
        val s = ratio.topShare.toDouble()
        return canvas.ratio / s to canvas.ratio / (1 - s)
    }

    /**
     * The largest part of [box] with pixel aspect [aspect] (w/h), keeping its centre: a wider box
     * loses its sides, a taller one its top and bottom.
     */
    fun fitToAspect(box: LayoutBox, srcW: Double, srcH: Double, aspect: Double): LayoutBox {
        val bw = box.width * srcW
        val bh = box.height * srcH
        return if (bw / bh > aspect) {
            val w = (bh * aspect / srcW).toFloat()
            LayoutBox.centred(box.cx, box.cy, w, box.height)
        } else {
            val h = (bw / aspect / srcH).toFloat()
            LayoutBox.centred(box.cx, box.cy, box.width, h)
        }
    }

    /**
     * [box] given pixel aspect [aspect] for a new slot shape, keeping its centre and its area (so
     * switching ratios back and forth returns the same box, unlike trimming), then made to fit the
     * picture: scaled down only if it is too big, moved back inside if it sticks out.
     */
    fun reshape(box: LayoutBox, srcW: Double, srcH: Double, aspect: Double): LayoutBox {
        val area = box.width * srcW * box.height * srcH
        var w = kotlin.math.sqrt(area * aspect)
        var h = w / aspect
        val shrink = min(1.0, min(srcW / w, srcH / h))
        w *= shrink; h *= shrink
        val nw = (w / srcW).toFloat()
        val nh = (h / srcH).toFloat()
        val left = (box.cx - nw / 2).coerceIn(0f, 1f - nw)
        val top = (box.cy - nh / 2).coerceIn(0f, 1f - nh)
        return LayoutBox(left, top, left + nw, top + nh)
    }

    /** The largest box of pixel aspect [aspect] centred on the picture. */
    fun centredBox(srcW: Double, srcH: Double, aspect: Double): LayoutBox = fitToAspect(LayoutBox(0f, 0f, 1f, 1f), srcW, srcH, aspect)

    /** A box of [aspect] in the top-left corner, a quarter of the picture's height: where minimaps often sit. */
    fun defaultSecondary(srcW: Double, srcH: Double, aspect: Double): LayoutBox {
        val h = 0.25f
        val w = min(1f, (h * srcH * aspect / srcW).toFloat())
        return LayoutBox(0f, 0f, w, if (w < 1f) h else (w * srcW / aspect / srcH).toFloat())
    }

    /** Moves [box] by (dx, dy) and keeps it inside the picture without changing its size. */
    fun moveInside(box: LayoutBox, dx: Float, dy: Float): LayoutBox {
        val x = (box.left + dx).coerceIn(0f, 1f - box.width)
        val y = (box.top + dy).coerceIn(0f, 1f - box.height)
        return LayoutBox(x, y, x + box.width, y + box.height)
    }

    /**
     * Resizes [box] by dragging one corner, keeping its pixel [aspect] and the opposite corner fixed,
     * with at least [minSize] of the picture's width and inside the picture.
     */
    fun resizeFromCorner(box: LayoutBox, corner: Corner, dx: Float, dy: Float, srcW: Double, srcH: Double, aspect: Double, minSize: Float = 0.05f): LayoutBox {
        val fixedX = if (corner.right) box.left else box.right
        val fixedY = if (corner.bottom) box.top else box.bottom
        val wantW = (if (corner.right) box.width + dx else box.width - dx)
        val wantH = (if (corner.bottom) box.height + dy else box.height - dy)
        // Follow whichever drag direction moved more, in pixels; derive the other side from the aspect.
        var w = max(wantW * srcW, wantH * srcH * aspect)
        val maxW = min(
            (if (corner.right) 1f - fixedX else fixedX) * srcW,
            (if (corner.bottom) 1f - fixedY else fixedY) * srcH * aspect,
        )
        w = w.coerceIn(min(minSize * srcW, maxW), maxW)
        val nw = (w / srcW).toFloat()
        val nh = (w / aspect / srcH).toFloat()
        val left = if (corner.right) fixedX else fixedX - nw
        val top = if (corner.bottom) fixedY else fixedY - nh
        return LayoutBox(left, top, left + nw, top + nh)
    }

    enum class Corner(val right: Boolean, val bottom: Boolean) { TOP_LEFT(false, false), TOP_RIGHT(true, false), BOTTOM_LEFT(false, true), BOTTOM_RIGHT(true, true) }
}

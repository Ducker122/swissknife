package com.swissknife.engine.vision

import android.graphics.Bitmap

/** The result of finding the subject: a low-resolution mask plus what actually produced it. */
data class Segmentation(val mask: Mask, val engineDetail: String, val inferenceMs: Long)

/** Something that finds the foreground subject in a photo (U²-Net on LiteRT, ML Kit in the store build). */
interface CutoutEngine {
    val id: String
    val label: String

    /** Files that must be downloaded (via [ModelStore]) before [segment] works; empty if none. */
    val requiredModels: List<ModelFile>

    /** A one-line note shown in the UI, e.g. where the model comes from. */
    val note: String

    /** True if this engine should be picked when the user hasn't chosen one (ML Kit in the store build). */
    val preferredDefault: Boolean get() = false

    suspend fun segment(image: Bitmap): Segmentation
}

/** Built by tools/convert_model.py and published to the `models-v1` GitHub release (sizes/hashes from its models.json). */
object CutoutModels {
    private const val BASE = "https://github.com/Ducker122/swissknife/releases/download/models-v1/"

    /** U²-Net (Apache-2.0 code, xuebinqin/U-2-Net), int8 dynamic-range weights. Default engine. */
    val U2NET_INT8 = ModelFile(
        name = "u2net_int8.tflite",
        url = BASE + "u2net_int8.tflite",
        bytes = 44_274_960L,
        sha256 = "9ffc3b125f374febf28954fe5a4cdc32b3ed3b76c1b104c7dfabec82e7c10569",
    )

    /** U²-Netp, float32. Only used if U²-Net can't be loaded or runs out of memory. */
    val U2NETP_FP32 = ModelFile(
        name = "u2netp_fp32.tflite",
        url = BASE + "u2netp_fp32.tflite",
        bytes = 4_577_052L,
        sha256 = "77eb9155a8b801dcb604b1feb92ada542510a7c627bfe087ed60d830992e177d",
    )

    val U2NET_SET = listOf(U2NET_INT8, U2NETP_FP32)
}

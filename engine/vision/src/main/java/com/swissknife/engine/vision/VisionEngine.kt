package com.swissknife.engine.vision

import com.swissknife.core.pipeline.Pass

/** Background removal and subject tracking (roadmap 3–4). */
interface VisionEngine {
    suspend fun execute(pass: Pass, inputUri: String, output: java.io.File, onProgress: (Float) -> Unit = {}): java.io.File
}

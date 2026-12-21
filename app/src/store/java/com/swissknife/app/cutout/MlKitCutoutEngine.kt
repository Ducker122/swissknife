package com.swissknife.app.cutout

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import com.swissknife.engine.vision.Compositor
import com.swissknife.engine.vision.CutoutEngine
import com.swissknife.engine.vision.Mask
import com.swissknife.engine.vision.ModelFile
import com.swissknife.engine.vision.Segmentation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Store build only: ML Kit Subject Segmentation via Google Play services, as a comparison
 * engine for U²-Net. Its model is delivered by Play (install-time meta-data, or on first use).
 */
class MlKitCutoutEngine(private val context: Context) : CutoutEngine {
    override val id = "mlkit"
    override val label = "ML Kit"
    override val preferredDefault = true
    override val requiredModels = emptyList<ModelFile>()
    override val note = "Google Play services · store build only"

    private val segmenter by lazy {
        SubjectSegmentation.getClient(SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build())
    }

    override suspend fun segment(image: Bitmap): Segmentation = withContext(Dispatchers.Default) {
        ensureModule()
        val (w, h) = Compositor.fit(image.width, image.height, MAX_SIDE)
        val input = if (w == image.width && h == image.height) image else Bitmap.createScaledBitmap(image, w, h, true)
        val start = SystemClock.elapsedRealtime()
        val result = segmenter.process(InputImage.fromBitmap(input, 0)).await()
        val ms = SystemClock.elapsedRealtime() - start
        if (input !== image) input.recycle()
        val buf = checkNotNull(result.foregroundConfidenceMask) { "ML Kit returned no mask" }
        val values = FloatArray(w * h)
        buf.rewind()
        buf.get(values)
        Log.i(TAG, "ML Kit: inference $ms ms at ${w}x$h")
        Segmentation(Mask(w, h, values), "ML Kit", ms)
    }

    /** Asks Play services for the segmentation module if it isn't there yet (sideloaded installs). */
    private suspend fun ensureModule() {
        val client = ModuleInstall.getClient(context)
        if (client.areModulesAvailable(segmenter).await().areModulesAvailable()) return
        Log.i(TAG, "ML Kit subject segmentation module missing, requesting it from Play services")
        client.installModules(ModuleInstallRequest.Builder().addApi(segmenter).build()).await()
        repeat(120) {
            if (client.areModulesAvailable(segmenter).await().areModulesAvailable()) return
            delay(500)
        }
        error("Google Play services didn't deliver the ML Kit model in time. Check the connection and try again.")
    }

    private companion object {
        const val TAG = "SwissKnife/Vision"
        const val MAX_SIDE = 1024
    }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}

package com.swissknife.app.jobs

import android.content.Context
import android.net.Uri
import com.swissknife.core.pipeline.EngineKind
import com.swissknife.core.pipeline.Job
import com.swissknife.core.pipeline.Planner
import com.swissknife.core.pipeline.Step
import com.swissknife.engine.media.Media3Engine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Plans a [Job] into fused passes, runs each pass on its engine with intermediates in cache,
 * then saves the final file to MediaStore.
 *
 * TODO(roadmap 1): run from a WorkManager CoroutineWorker with a foreground progress notification
 *  so exports survive the user leaving the app. For now it runs in the caller's scope.
 */
@Singleton
class JobExecutor @Inject constructor(
    @ApplicationContext private val context: Context,
    private val media3: Media3Engine,
    private val saver: MediaStoreSaver,
) {
    suspend fun run(job: Job, displayName: String, onProgress: (Float) -> Unit = {}): Uri {
        val passes = Planner.plan(job)
        val workDir = File(context.cacheDir, "jobs/${job.id}").apply { mkdirs() }
        try {
            var input = job.input.uri
            var last: File? = null
            passes.forEachIndexed { i, pass ->
                val audioOnly = pass.steps.any { it is Step.ExtractAudio }
                val out = File(workDir, "pass$i.${if (audioOnly) "m4a" else "mp4"}")
                when (pass.engine) {
                    EngineKind.MEDIA3 -> media3.execute(pass, input, out) { p -> onProgress((i + p) / passes.size) }
                    else -> throw UnsupportedOperationException("${pass.engine} engine not implemented yet")
                }
                input = Uri.fromFile(out).toString()
                last = out
            }
            val result = checkNotNull(last)
            val mime = if (result.extension == "m4a") "audio/mp4" else "video/mp4"
            return saver.save(result, "$displayName.${result.extension}", mime)
        } finally {
            workDir.deleteRecursively()
        }
    }
}

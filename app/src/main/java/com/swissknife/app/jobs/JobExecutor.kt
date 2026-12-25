package com.swissknife.app.jobs

import android.content.Context
import android.net.Uri
import com.swissknife.app.cutout.Entitlements
import com.swissknife.app.reframe.SmartReframeAnalyzer
import com.swissknife.core.pipeline.EngineKind
import com.swissknife.core.pipeline.Job
import com.swissknife.core.pipeline.Keyframe
import com.swissknife.core.pipeline.Planner
import com.swissknife.core.pipeline.ReframeMode
import com.swissknife.core.pipeline.Step
import com.swissknife.core.pipeline.SubjectConfidence
import android.util.Log
import com.swissknife.engine.media.Media3Engine
import com.swissknife.engine.media.MediaProbe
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
    private val analyzer: SmartReframeAnalyzer,
    private val entitlements: Entitlements,
) {
    /**
     * @param followAnyway export Smart crop as planned even when it found little to follow (the user
     *  saw the preview and chose it); otherwise such clips get a steady centre crop.
     * @param keyframes manual positions of the moving window for this clip (never part of a recipe).
     */
    suspend fun run(
        job: Job,
        displayName: String,
        followAnyway: Boolean = false,
        keyframes: List<Keyframe> = emptyList(),
        onProgress: (Float) -> Unit = {},
    ): Uri {
        val passes = Planner.plan(if (entitlements.isPro) job else job.withoutSmartCrop())
        val workDir = File(context.cacheDir, "jobs/${job.id}").apply { mkdirs() }
        try {
            var input = job.input.uri
            var last: File? = null
            passes.forEachIndexed { i, pass ->
                val audioOnly = pass.steps.any { it is Step.ExtractAudio }
                val out = File(workDir, "pass$i.${if (audioOnly) "m4a" else "mp4"}")
                when (pass.engine) {
                    EngineKind.MEDIA3 -> {
                        // Smart crop needs the subject analysis; the Trim preview usually ran it already (cached).
                        val smart = pass.steps.any { it is Step.Reframe && it.mode.tracks }
                        val range = Planner.effectiveTrim(pass.steps)
                        val cached = if (smart) analyzer.cached(input, range?.startMs ?: 0, range?.endMs ?: -1) else null
                        val share = if (smart && cached == null) 0.5f else 0f
                        val subjects = when {
                            !smart -> null
                            cached != null -> cached
                            else -> analyzer.analyze(input, range?.startMs ?: 0, range?.endMs?.let { minOf(it, probeMs(input)) }) { a ->
                                onProgress((i + a * share) / passes.size)
                            }
                        }
                        // A recipe can't ask: with no real subject for most of the clip, Smart crop exports a steady centre crop.
                        val coverage = subjects?.takeIf { pass.steps.any { it is Step.Reframe && it.mode == ReframeMode.SMART } }
                            ?.let { SubjectConfidence.coverage(it) }
                        val lowConfidence = !followAnyway && coverage?.isLow == true
                        if (lowConfidence) Log.i("SwissKnife/Reframe", "smart crop: ${SubjectConfidence.describe(coverage!!)} Steady share %.0f%%, exporting a centre crop".format(coverage.share * 100))
                        val moves = pass.steps.any { it is Step.Reframe && (it.mode.tracks || it.mode == ReframeMode.GAMING) }
                        media3.execute(pass, input, out, subjects.takeUnless { lowConfidence }, if (moves && entitlements.isPro) keyframes else emptyList()) { p ->
                            onProgress((i + share + p * (1 - share)) / passes.size)
                        }
                    }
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

    private suspend fun probeMs(uri: String) = MediaProbe.probe(context, uri).durationMs

    /** Without Pro a smart crop, smart zoom or gaming layout (e.g. in a shared recipe) runs as a plain centred crop. */
    private fun Job.withoutSmartCrop() = copy(steps = steps.map { s ->
        if (s is Step.Reframe && (s.mode.tracks || s.mode == ReframeMode.GAMING)) s.copy(mode = ReframeMode.CROP, layout = null) else s
    })
}

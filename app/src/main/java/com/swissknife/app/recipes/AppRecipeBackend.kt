package com.swissknife.app.recipes

import android.content.Context
import android.provider.OpenableColumns
import com.swissknife.app.cutout.CutoutProcessor
import com.swissknife.app.jobs.JobExecutor
import com.swissknife.core.pipeline.Job
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.RecipeBackend
import com.swissknife.core.pipeline.RecipeNotApplicableException
import com.swissknife.core.pipeline.RecipeOutput
import com.swissknife.core.pipeline.Step
import com.swissknife.engine.media.MediaProbe
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Runs recipe steps on the same engines the Trim and Remove background screens use. */
@Singleton
class AppRecipeBackend @Inject constructor(
    @ApplicationContext private val context: Context,
    private val executor: JobExecutor,
    private val cutout: CutoutProcessor,
) : RecipeBackend {

    override suspend fun durationMs(input: MediaRef): Long = try {
        MediaProbe.probe(context, input.uri).durationMs
    } catch (e: Exception) {
        throw RecipeNotApplicableException("Can't read this video: ${e.message ?: e.javaClass.simpleName}")
    }

    override suspend fun exportVideo(job: Job, displayName: String, onProgress: (Float) -> Unit): RecipeOutput {
        val uri = executor.run(job, displayName, onProgress = onProgress)
        val bytes = withContext(Dispatchers.IO) {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
        }
        val mime = if (job.steps.any { it is Step.ExtractAudio }) "audio/mp4" else "video/mp4"
        val note = "Saved to Movies/SwissKnife" + (bytes?.let { String.format(Locale.ROOT, " · %.1f MB", it / 1_000_000.0) } ?: "")
        return RecipeOutput(uri.toString(), mime, note)
    }

    override suspend fun cutout(input: MediaRef, step: Step.RemoveBg, displayName: String, onProgress: (Float) -> Unit): RecipeOutput =
        withContext(Dispatchers.Default) { cutout.run(input, step, displayName, onProgress) }
}

package com.swissknife.core.pipeline

/** What running a recipe produced: the saved file plus a short line for the result screen. */
data class RecipeOutput(val uri: String, val mimeType: String, val note: String? = null)

/** The recipe doesn't fit this file (wrong kind, clip too short, a step not supported yet). The message is for the user. */
class RecipeNotApplicableException(message: String) : Exception(message)

/** The app-side engines a recipe runs on; faked in tests. */
interface RecipeBackend {
    suspend fun durationMs(input: MediaRef): Long

    suspend fun exportVideo(job: Job, displayName: String, onProgress: (Float) -> Unit): RecipeOutput

    suspend fun cutout(input: MediaRef, step: Step.RemoveBg, displayName: String, onProgress: (Float) -> Unit): RecipeOutput
}

/** Runs a saved [Recipe] on a shared file in one go. */
class RecipeRunner(private val backend: RecipeBackend, private val clock: () -> Long = System::currentTimeMillis) {

    suspend fun run(recipe: Recipe, input: MediaRef, onProgress: (Float) -> Unit = {}): RecipeOutput {
        recipe.problem()?.let { throw RecipeNotApplicableException(it) }
        if (!recipe.appliesTo(input)) {
            throw RecipeNotApplicableException("“${recipe.name}” is for ${recipe.kind.noun}s; this is ${input.kind.article}.")
        }
        val name = displayName(recipe, clock())
        return when (recipe.kind) {
            MediaKind.IMAGE -> backend.cutout(input, recipe.steps.filterIsInstance<Step.RemoveBg>().last(), name, onProgress)
            else -> {
                val steps = fitToClip(recipe.steps, backend.durationMs(input))
                val job = Job(input, steps)
                Planner.plan(job).firstOrNull { it.engine != EngineKind.MEDIA3 }?.let {
                    throw RecipeNotApplicableException("This recipe has a step that isn't available yet (${it.engine.name.lowercase()}).")
                }
                backend.exportVideo(job, name, onProgress)
            }
        }
    }

    companion object {
        /**
         * Adapts a recipe made on one clip to another: the first trim (the only absolute one) is cut short
         * at the end of a shorter clip, and a trim starting after the end is refused with a clear message.
         */
        fun fitToClip(steps: List<Step>, durationMs: Long): List<Step> {
            val first = steps.indexOfFirst { it is Step.Trim }
            if (first < 0) return steps
            val trim = steps[first] as Step.Trim
            if (trim.startMs >= durationMs) {
                throw RecipeNotApplicableException(
                    "This clip is only ${seconds(durationMs)} long, but the recipe starts its trim at ${seconds(trim.startMs)}.",
                )
            }
            if (trim.endMs <= durationMs) return steps
            return steps.toMutableList().also { it[first] = Step.Trim(trim.startMs, durationMs) }
        }

        /** "WhatsApp + trim" → "whatsapp_trim_1734700000000": a safe file name. */
        fun displayName(recipe: Recipe, nowMs: Long): String {
            val base = recipe.name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40).ifEmpty { "recipe" }
            return "${base}_$nowMs"
        }

        private fun seconds(ms: Long): String {
            val s = ms / 1000.0
            return if (s == Math.floor(s)) "${s.toLong()} s" else String.format(java.util.Locale.ROOT, "%.1f s", s)
        }

        private val MediaKind.noun get() = when (this) {
            MediaKind.IMAGE -> "photo"
            MediaKind.VIDEO -> "video"
            MediaKind.AUDIO -> "audio file"
            else -> "file"
        }

        private val MediaKind.article get() = when (this) {
            MediaKind.IMAGE -> "a photo"
            MediaKind.VIDEO -> "a video"
            MediaKind.AUDIO -> "an audio file"
            MediaKind.LINK -> "a link"
            MediaKind.UNKNOWN -> "an unknown file"
        }
    }
}

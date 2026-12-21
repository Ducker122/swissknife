package com.swissknife.core.pipeline

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RecipeRunnerTest {
    private class FakeBackend(val duration: Long = 30_000) : RecipeBackend {
        val jobs = mutableListOf<Job>()
        val cutouts = mutableListOf<Step.RemoveBg>()
        val names = mutableListOf<String>()

        override suspend fun durationMs(input: MediaRef) = duration

        override suspend fun exportVideo(job: Job, displayName: String, onProgress: (Float) -> Unit): RecipeOutput {
            jobs += job; names += displayName; onProgress(1f)
            return RecipeOutput("content://out/1", "video/mp4")
        }

        override suspend fun cutout(input: MediaRef, step: Step.RemoveBg, displayName: String, onProgress: (Float) -> Unit): RecipeOutput {
            cutouts += step; names += displayName
            return RecipeOutput("content://out/2", "image/png")
        }
    }

    private val video = MediaRef("content://media/video/1", "video/mp4")
    private val photo = MediaRef("content://media/images/1", "image/jpeg")

    @Test fun `video recipe runs its steps as one job on the shared file`() = runBlocking {
        val backend = FakeBackend()
        val recipe = Recipe("WhatsApp", listOf(Step.Trim(1_000, 10_000)) + ExportPreset.WHATSAPP.steps())
        val out = RecipeRunner(backend) { 42 }.run(recipe, video)
        assertEquals("video/mp4", out.mimeType)
        val job = backend.jobs.single()
        assertEquals(video, job.input)
        assertEquals(recipe.steps, job.steps)
        assertEquals(1, Planner.plan(job).size, "still one fused encode")
        assertEquals("whatsapp_42", backend.names.single())
    }

    @Test fun `photo recipe runs the cutout with its settings`() = runBlocking {
        val backend = FakeBackend()
        val step = Step.RemoveBg(hd = true, background = CutoutBackground.BLUR, engineId = "u2net")
        RecipeRunner(backend).run(Recipe("Blur", listOf(step)), photo)
        assertEquals(listOf(step), backend.cutouts)
        assertTrue(backend.jobs.isEmpty())
    }

    @Test fun `trim is cut short on a shorter clip`() = runBlocking {
        val backend = FakeBackend(duration = 8_000)
        RecipeRunner(backend).run(Recipe("Long", listOf(Step.Trim(2_000, 60_000))), video)
        assertEquals(Step.Trim(2_000, 8_000), backend.jobs.single().steps.single())
    }

    @Test fun `trim starting after the clip ends is refused with a clear message`() {
        val e = assertFailsWith<RecipeNotApplicableException> {
            runBlocking { RecipeRunner(FakeBackend(duration = 5_000)).run(Recipe("Late", listOf(Step.Trim(12_500, 20_000))), video) }
        }
        assertEquals("This clip is only 5 s long, but the recipe starts its trim at 12.5 s.", e.message)
    }

    @Test fun `wrong file kind is refused`() {
        val e = assertFailsWith<RecipeNotApplicableException> {
            runBlocking { RecipeRunner(FakeBackend()).run(Recipe("Cutout", listOf(Step.RemoveBg())), video) }
        }
        assertEquals("“Cutout” is for photos; this is a video.", e.message)
    }

    @Test fun `steps not available yet are refused before anything runs`() {
        val backend = FakeBackend()
        assertFailsWith<RecipeNotApplicableException> {
            runBlocking { RecipeRunner(backend).run(Recipe("Captions", listOf(Step.Caption("en"))), video) }
        }
        assertTrue(backend.jobs.isEmpty())
    }

    @Test fun `recipes match files of their kind only`() {
        val trim = Recipe("t", listOf(Step.Trim(0, 1_000)))
        val cut = Recipe("c", listOf(Step.RemoveBg()))
        val mixed = Recipe("m", listOf(Step.Trim(0, 1_000), Step.RemoveBg()))
        assertTrue(trim.appliesTo(video) && !trim.appliesTo(photo))
        assertTrue(cut.appliesTo(photo) && !cut.appliesTo(video))
        assertTrue(!mixed.appliesTo(video) && !mixed.appliesTo(photo))
        assertEquals("A recipe can't mix photo and video steps.", mixed.problem())
        assertEquals("A recipe needs at least one step.", Recipe("e", emptyList()).problem())
    }

    @Test fun `trim result becomes steps, leaving out a whole-clip range`() {
        val whole = Recipes.fromTrim(0, 30_000, 30_000, ExportPreset.YOUTUBE, ReframeMode.FIT)
        assertEquals(ExportPreset.YOUTUBE.steps(ReframeMode.FIT), whole)
        assertEquals("YouTube", Recipes.trimName(whole, ExportPreset.YOUTUBE))

        val cut = Recipes.fromTrim(3_000, 9_000, 30_000, null, ReframeMode.CROP)
        assertEquals(listOf(Step.Trim(3_000, 9_000)), cut)
        assertEquals("Trim", Recipes.trimName(cut, null))
        assertEquals("Trim + WhatsApp", Recipes.trimName(Recipes.fromTrim(3_000, 9_000, 30_000, ExportPreset.WHATSAPP, ReframeMode.CROP), ExportPreset.WHATSAPP))
        assertTrue(Recipes.fromTrim(0, 30_000, 30_000, null, ReframeMode.CROP).isEmpty(), "nothing to save")
    }
}

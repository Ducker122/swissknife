package com.swissknife.core.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Output geometry of CROP / FIT / FIT_BLUR, all resolved into a single pass. */
class ReframeModeTest {
    private val video = MediaRef("content://media/1", "video/mp4")
    private val landscape1080 = SourceInfo(1920, 1080, 60_000)
    private val landscape4k = SourceInfo(3840, 2160, 60_000)
    private val portrait1080 = SourceInfo(1080, 1920, 60_000)

    private fun resolve(src: SourceInfo, vararg steps: Step): RenderSpec {
        val passes = Planner.plan(Job(video, steps.toList()))
        assertEquals(1, passes.size, "reframe modes must stay in one fused pass")
        return RenderSpecResolver.resolve(passes.single(), src)
    }

    private fun vertical(mode: ReframeMode) = ExportPreset.VERTICAL_SHORT.steps(mode).toTypedArray()

    @Test fun `CROP fills 9x16 by cutting the sides`() {
        val spec = resolve(landscape1080, *vertical(ReframeMode.CROP))
        assertNull(spec.padding)
        assertEquals(608 to 1080, spec.outputWidth to spec.outputHeight)
        assertTrue(spec.crop.widthFraction < 0.32)
    }

    @Test fun `SMART has CROP's geometry plus bounds the window can move in`() {
        val crop = resolve(landscape1080, *vertical(ReframeMode.CROP))
        val smart = resolve(landscape1080, *vertical(ReframeMode.SMART))
        assertEquals(crop.outputWidth to crop.outputHeight, smart.outputWidth to smart.outputHeight)
        assertEquals(crop.crop, smart.crop)
        assertNull(smart.padding)
        assertEquals(CropRect.FULL, smart.smartBounds)
        assertNull(crop.smartBounds)
        // Same aspect already: nothing to follow.
        assertNull(resolve(portrait1080, *vertical(ReframeMode.SMART)).smartBounds)
        // A crop before it limits where the window can go.
        val inner = resolve(landscape1080, Step.Crop(0.1f, 0f, 0.9f, 1f), *vertical(ReframeMode.SMART))
        assertEquals(0.1, inner.smartBounds!!.left, 1e-6)
    }

    @Test fun `SMART_ZOOM on a vertical clip punches in but keeps the output size`() {
        val spec = resolve(portrait1080, *ExportPreset.VERTICAL_SHORT.steps(ReframeMode.SMART_ZOOM, zoom = 1.25f).toTypedArray())
        assertEquals(1080 to 1920, spec.outputWidth to spec.outputHeight)
        assertEquals(0.8, spec.crop.widthFraction, 1e-6)
        assertEquals(0.8, spec.crop.heightFraction, 1e-6)
        assertEquals(CropRect.FULL, spec.smartBounds)
        assertTrue(spec.transformsFrame)
    }

    @Test fun `SMART_ZOOM on landscape crops to 9x16 first, then zooms`() {
        val spec = resolve(landscape1080, *ExportPreset.VERTICAL_SHORT.steps(ReframeMode.SMART_ZOOM, zoom = 1.5f).toTypedArray())
        val crop = resolve(landscape1080, *vertical(ReframeMode.CROP))
        assertEquals(crop.outputWidth to crop.outputHeight, spec.outputWidth to spec.outputHeight)
        assertEquals(crop.crop.widthFraction / 1.5, spec.crop.widthFraction, 1e-6)
        assertEquals(1 / 1.5, spec.crop.heightFraction, 1e-6)
    }

    @Test fun `zoom survives a recipe round trip`() {
        val step = Step.Reframe(AspectRatio.PORTRAIT_9_16, mode = ReframeMode.SMART_ZOOM, zoom = 1.45f)
        val json = kotlinx.serialization.json.Json.encodeToString(Step.serializer(), step)
        assertTrue("smart_zoom" in json, json)
        assertEquals(step, kotlinx.serialization.json.Json.decodeFromString(Step.serializer(), json))
    }

    @Test fun `FIT keeps the whole landscape picture with bars top and bottom`() {
        val spec = resolve(landscape1080, *vertical(ReframeMode.FIT))
        assertTrue(spec.crop.isFull, "nothing is cut off")
        assertEquals(1080 to 1920, spec.outputWidth to spec.outputHeight)
        val pad = assertNotNull(spec.padding)
        assertEquals(ReframeMode.FIT, pad.mode)
        assertEquals(1080 to 608, pad.contentWidth to pad.contentHeight) // 16:9 picture, full width
        assertTrue(spec.transformsFrame)
    }

    @Test fun `FIT_BLUR has the same geometry as FIT`() {
        val fit = resolve(landscape1080, *vertical(ReframeMode.FIT))
        val blur = resolve(landscape1080, *vertical(ReframeMode.FIT_BLUR))
        assertEquals(ReframeMode.FIT_BLUR, blur.padding?.mode)
        assertEquals(fit.copy(padding = fit.padding?.copy(mode = ReframeMode.FIT_BLUR)), blur)
    }

    @Test fun `4K landscape fitted into 9x16 is capped to 1080x1920`() {
        val spec = resolve(landscape4k, *vertical(ReframeMode.FIT_BLUR))
        assertEquals(1080 to 1920, spec.outputWidth to spec.outputHeight)
        assertEquals(1080 to 608, spec.padding!!.contentWidth to spec.padding!!.contentHeight)
    }

    @Test fun `portrait into YouTube fits with bars left and right`() {
        val spec = resolve(portrait1080, *ExportPreset.YOUTUBE.steps(ReframeMode.FIT).toTypedArray())
        assertEquals(1920 to 1080, spec.outputWidth to spec.outputHeight)
        assertEquals(608 to 1080, spec.padding!!.contentWidth to spec.padding!!.contentHeight)
    }

    @Test fun `FIT never upscales the picture`() {
        // No resolution cap: canvas grows around the 1280x720 picture instead of scaling it up.
        val spec = resolve(SourceInfo(1280, 720, 10_000), Step.Reframe(AspectRatio.PORTRAIT_9_16, mode = ReframeMode.FIT))
        assertEquals(1280 to 720, spec.padding!!.contentWidth to spec.padding!!.contentHeight)
        assertEquals(1280, spec.outputWidth)
        assertEquals(0, spec.outputHeight % 2)
        assertTrue(RenderSpecResolver.sameAspect(spec.outputWidth.toDouble() / spec.outputHeight, 9.0 / 16))
    }

    @Test fun `matching aspect means no bars in any mode`() {
        for (mode in ReframeMode.entries - ReframeMode.SMART_ZOOM) { // smart zoom crops on purpose
            val spec = resolve(portrait1080, *vertical(mode))
            assertNull(spec.padding, "$mode")
            assertTrue(spec.crop.isFull, "$mode")
            assertEquals(1080 to 1920, spec.outputWidth to spec.outputHeight)
        }
    }

    @Test fun `crop before fit is applied to the picture inside the bars`() {
        // left half of 1920x1080 = 960x1080 (8:9), fitted into 16:9 -> bars left and right
        val spec = resolve(landscape1080, Step.Crop(0f, 0f, 0.5f, 1f), Step.Reframe(AspectRatio.LANDSCAPE_16_9, mode = ReframeMode.FIT))
        assertEquals(1920 to 1080, spec.outputWidth to spec.outputHeight)
        assertEquals(960 to 1080, spec.padding!!.contentWidth to spec.padding!!.contentHeight)
        assertEquals(0.5, spec.crop.right, 1e-9)
    }

    @Test fun `framing after a fit is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            resolve(landscape1080, Step.Reframe(AspectRatio.PORTRAIT_9_16, mode = ReframeMode.FIT), Step.Crop(0f, 0f, 1f, 0.5f))
        }
    }

    @Test fun `fit with a size cap uses the same canvas at lower resolution`() {
        val spec = resolve(landscape1080, Step.Reframe(AspectRatio.PORTRAIT_9_16, mode = ReframeMode.FIT_BLUR), *ExportPreset.WHATSAPP.steps().toTypedArray())
        assertEquals(720 to 1280, spec.outputWidth to spec.outputHeight)
        assertEquals(720 to 405, spec.padding!!.contentWidth to spec.padding!!.contentHeight)
    }

    @Test fun `needsReframe only when the aspect differs`() {
        assertTrue(ExportPreset.VERTICAL_SHORT.needsReframe(1920, 1080))
        assertFalse(ExportPreset.VERTICAL_SHORT.needsReframe(1080, 1920))
        assertFalse(ExportPreset.VERTICAL_SHORT.needsReframe(720, 1281)) // within 1%
        assertFalse(ExportPreset.WHATSAPP.needsReframe(1920, 1080))     // keeps aspect
    }

    @Test fun `mode is saved in recipes and old recipes default to crop`() {
        val recipe = Recipe("Shorts, blurred", ExportPreset.VERTICAL_SHORT.steps(ReframeMode.FIT_BLUR))
        val json = recipe.toJson()
        assertTrue("\"mode\":\"fit_blur\"" in json, json)
        assertEquals(recipe, Recipe.fromJson(json))

        val old = """{"name":"old","steps":[{"type":"reframe","aspect":"PORTRAIT_9_16","trackSubject":false}]}"""
        assertEquals(ReframeMode.CROP, (Recipe.fromJson(old).steps.single() as Step.Reframe).mode)
    }

    // ---- low-quality warning for size caps ----

    @Test fun `no quality hint when the budget is comfortable`() {
        assertNull(RenderSpecResolver.sizeQualityHint(16_000_000, 60_000))
    }

    @Test fun `long clip under 16 MB warns with 480p and a good-quality length`() {
        val hint = assertNotNull(RenderSpecResolver.sizeQualityHint(16_000_000, 221_834))
        assertEquals(480, hint.expectedResolution)
        val expectedMs = 16_000_000 * 8 * RenderSpecResolver.SIZE_HEADROOM / (RenderSpecResolver.GOOD_VIDEO_BITRATE + RenderSpecResolver.AUDIO_BITRATE) * 1000
        assertEquals(expectedMs.toLong(), hint.maxDurationForGoodQualityMs) // ~104 s
    }

    @Test fun `clip that cannot fit at all has no expected resolution`() {
        assertNull(RenderSpecResolver.sizeQualityHint(16_000_000, 20 * 60_000)!!.expectedResolution)
    }
}

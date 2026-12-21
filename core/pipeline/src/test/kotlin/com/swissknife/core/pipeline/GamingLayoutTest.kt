package com.swissknife.core.pipeline

import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GamingLayoutTest {
    private val video = MediaRef("content://media/1", "video/mp4")
    private val landscape = SourceInfo(1920, 1080, 60_000)

    private fun resolve(layout: GamingLayout, src: SourceInfo = landscape): RenderSpec {
        val steps = listOf(Step.Reframe(AspectRatio.PORTRAIT_9_16, mode = ReframeMode.GAMING, layout = layout)) +
            ExportPreset.VERTICAL_SHORT.steps().drop(1) // Compress + Convert of the preset
        return RenderSpecResolver.resolve(Planner.plan(Job(video, steps)).single(), src)
    }

    /** Pixel aspect of a source region and of its slot in the output must match: nothing is stretched. */
    private fun assertNotStretched(spec: RenderSpec, src: SourceInfo = landscape) {
        for (s in assertNotNull(spec.stack)) {
            val srcAspect = s.source.widthFraction * src.width / (s.source.heightFraction * src.height)
            val dstAspect = s.target.widthFraction * spec.outputWidth / (s.target.heightFraction * spec.outputHeight)
            assertTrue(abs(srcAspect / dstAspect - 1) < 0.01, "slot $s stretched: $srcAspect vs $dstAspect")
            assertTrue(s.source.left >= -1e-6 && s.source.top >= -1e-6 && s.source.right <= 1 + 1e-6 && s.source.bottom <= 1 + 1e-6)
        }
    }

    @Test fun `split regions stack into 9x16 for every ratio`() {
        val minimap = LayoutBox(0.02f, 0.03f, 0.22f, 0.3f)
        val main = LayoutBox(0.2f, 0.1f, 0.8f, 0.9f)
        for (ratio in StackRatio.entries) {
            val spec = resolve(GamingLayout(fill = GameplayFill.SPLIT, ratio = ratio, secondary = minimap, gameplay = main))
            assertEquals(1080 to 1920, spec.outputWidth to spec.outputHeight, "$ratio")
            val (top, bottom) = spec.stack!!
            assertEquals(ratio.topShare.toDouble(), top.target.heightFraction, 1e-6, "$ratio top slot")
            assertEquals(1.0, top.target.heightFraction + bottom.target.heightFraction, 1e-6)
            assertEquals(top.target.bottom, bottom.target.top, 1e-9)
            // Each box keeps its centre, trimmed to the slot's shape.
            assertEquals(minimap.cx.toDouble(), (top.source.left + top.source.right) / 2, 1e-4)
            assertEquals(main.cy.toDouble(), (bottom.source.top + bottom.source.bottom) / 2, 1e-4)
            assertNotStretched(spec)
            assertEquals(CropRect.FULL, spec.crop)
        }
    }

    @Test fun `facecam on top at 1 to 2 and 1 to 3, gameplay centred below`() {
        val cam = LayoutBox(0.75f, 0.65f, 0.98f, 0.97f)
        for ((ratio, topPx) in listOf(StackRatio.ONE_TO_TWO to 640, StackRatio.ONE_TO_THREE to 480)) {
            val spec = resolve(GamingLayout(facecam = cam, ratio = ratio))
            val (top, bottom) = spec.stack!!
            assertEquals(topPx.toDouble(), top.target.heightFraction * spec.outputHeight, 1.0)
            // Gameplay defaults to a centre crop of the slot's shape.
            assertEquals(0.5, (bottom.source.left + bottom.source.right) / 2, 1e-6)
            assertEquals(1.0, bottom.source.heightFraction, 1e-6)
            assertNotStretched(spec)
        }
    }

    @Test fun `gameplay box under a facecam can be moved`() {
        val spec = resolve(GamingLayout(facecam = LayoutBox(0f, 0f, 0.3f, 0.3f), gameplay = LayoutBox(0.0f, 0f, 0.6f, 1f)))
        val bottom = spec.stack!![1]
        assertEquals(0.3, (bottom.source.left + bottom.source.right) / 2, 1e-4) // follows the box, not the centre
        assertNotStretched(spec)
    }

    @Test fun `no facecam - centre crop and fit + blur use the plain effects`() {
        val crop = resolve(GamingLayout())
        assertNull(crop.stack)
        assertNull(crop.padding)
        assertEquals(608 to 1080, crop.outputWidth to crop.outputHeight)
        val blur = resolve(GamingLayout(fill = GameplayFill.FIT_BLUR))
        assertNull(blur.stack)
        assertEquals(ReframeMode.FIT_BLUR, blur.padding?.mode)
    }

    @Test fun `a vertical clip is left alone`() {
        val spec = resolve(GamingLayout(facecam = LayoutBox(0f, 0f, 0.3f, 0.2f)), SourceInfo(1080, 1920, 10_000))
        assertNull(spec.stack)
        assertTrue(spec.crop.isFull)
    }

    @Test fun `boxes are kept inside the picture and keep their shape when resized`() {
        val aspect = 1080.0 / 640 // facecam slot at 1:2
        val box = GamingGeometry.fitToAspect(LayoutBox(0.7f, 0.7f, 0.95f, 0.95f), 1920.0, 1080.0, aspect)
        val moved = GamingGeometry.moveInside(box, 0.5f, 0.5f)
        assertEquals(1f, moved.right, 1e-6f); assertEquals(1f, moved.bottom, 1e-6f)
        val grown = GamingGeometry.resizeFromCorner(moved, GamingGeometry.Corner.TOP_LEFT, -0.3f, -0.1f, 1920.0, 1080.0, aspect)
        assertEquals(aspect, grown.width * 1920.0 / (grown.height * 1080.0), 1e-3)
        assertEquals(1f, grown.right, 1e-6f) // opposite corner fixed
        assertTrue(grown.left >= 0f && grown.top >= 0f)
        val huge = GamingGeometry.resizeFromCorner(moved, GamingGeometry.Corner.TOP_LEFT, -5f, -5f, 1920.0, 1080.0, aspect)
        assertTrue(huge.left >= -1e-6f && huge.top >= -1e-6f)
    }

    @Test fun `a trim result saves its gaming layout into the recipe steps`() {
        val layout = GamingLayout(facecam = LayoutBox(0f, 0f, 0.3f, 0.3f))
        val steps = Recipes.fromTrim(0, 60_000, 60_000, ExportPreset.VERTICAL_SHORT, ReframeMode.GAMING, layout = layout)
        val reframe = steps.filterIsInstance<Step.Reframe>().single()
        assertEquals(ReframeMode.GAMING, reframe.mode)
        assertEquals(layout, reframe.layout)
        // Other modes don't carry a stale layout.
        val crop = Recipes.fromTrim(0, 60_000, 60_000, ExportPreset.VERTICAL_SHORT, ReframeMode.CROP, layout = layout)
        assertNull(crop.filterIsInstance<Step.Reframe>().single().layout)
    }

    @Test fun `switching ratios back and forth doesn't shrink the boxes`() {
        val (srcW, srcH) = 1920.0 to 1080.0
        val start = GamingGeometry.reshape(LayoutBox(0.05f, 0.05f, 0.3f, 0.35f), srcW, srcH, GamingGeometry.slotAspects(StackRatio.ONE_TO_TWO, AspectRatio.PORTRAIT_9_16).first)
        var box = start
        repeat(10) {
            for (r in listOf(StackRatio.ONE_TO_THREE, StackRatio.EVEN, StackRatio.ONE_TO_TWO)) {
                box = GamingGeometry.reshape(box, srcW, srcH, GamingGeometry.slotAspects(r, AspectRatio.PORTRAIT_9_16).first)
                val aspect = GamingGeometry.slotAspects(r, AspectRatio.PORTRAIT_9_16).first
                assertEquals(aspect, box.width * srcW / (box.height * srcH), 1e-3, "shape follows the slot")
                assertTrue(box.left >= -1e-6f && box.top >= -1e-6f && box.right <= 1 + 1e-6f && box.bottom <= 1 + 1e-6f)
            }
        }
        // Back at 1:2 after 30 switches: same box (within float rounding).
        assertEquals(start.width, box.width, 1e-4f)
        assertEquals(start.height, box.height, 1e-4f)
        assertEquals(start.cx, box.cx, 1e-4f)
        // The full-width main view at 1:1 (wide slot) still fits the picture after reshaping.
        val main = GamingGeometry.reshape(LayoutBox(0f, 0f, 1f, 1f), srcW, srcH, GamingGeometry.slotAspects(StackRatio.EVEN, AspectRatio.PORTRAIT_9_16).second)
        assertTrue(main.right <= 1 + 1e-6f && main.bottom <= 1 + 1e-6f)
    }

    @Test fun `layout survives a recipe round trip`() {
        val step = Step.Reframe(
            AspectRatio.PORTRAIT_9_16, mode = ReframeMode.GAMING,
            layout = GamingLayout(facecam = LayoutBox(0.7f, 0.6f, 0.95f, 0.95f), ratio = StackRatio.ONE_TO_THREE, gameplay = LayoutBox(0.1f, 0f, 0.7f, 1f)),
        )
        val json = Json.encodeToString(Step.serializer(), step)
        assertTrue("\"gaming\"" in json && "\"1:3\"" in json, json)
        assertEquals(step, Json.decodeFromString(Step.serializer(), json))
    }
}

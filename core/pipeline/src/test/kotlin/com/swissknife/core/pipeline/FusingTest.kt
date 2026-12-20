package com.swissknife.core.pipeline

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Consecutive Media3 steps must collapse into ONE pass and ONE set of encode settings. */
class FusingTest {
    private val video = MediaRef("content://media/1", "video/mp4")
    private val landscape1080 = SourceInfo(1920, 1080, durationMs = 120_000)
    private val landscape4k = SourceInfo(3840, 2160, durationMs = 120_000)

    private fun singlePass(vararg steps: Step): Pass {
        val passes = Planner.plan(Job(video, steps.toList()))
        assertEquals(1, passes.size, "expected one fused pass, got $passes")
        return passes.single().also { assertEquals(EngineKind.MEDIA3, it.engine) }
    }

    // ---- Planner: how many passes ----

    @Test fun `trim plus every preset is a single encode`() {
        for (preset in ExportPreset.entries) {
            val pass = singlePass(Step.Trim(0, 30_000), *preset.steps().toTypedArray())
            assertFalse(pass.streamCopy, "$preset re-encodes")
        }
    }

    @Test fun `trim crop reframe compress convert in any order fuse`() {
        val steps = listOf(
            Step.Compress(maxResolution = 720),
            Step.Crop(0.1f, 0.1f, 0.9f, 0.9f),
            Step.Trim(1_000, 9_000),
            Step.Reframe(AspectRatio.SQUARE_1_1),
            Step.Convert(Container.MP4, videoMime = ExportPreset.H264),
        )
        assertEquals(5, singlePass(*steps.toTypedArray()).steps.size)
        assertEquals(5, singlePass(*steps.reversed().toTypedArray()).steps.size)
    }

    @Test fun `a non-Media3 step splits the chain into separate passes`() {
        val job = Job(video, listOf(Step.Trim(0, 10_000), Step.Reframe(AspectRatio.PORTRAIT_9_16), Step.Caption(), Step.Compress(maxResolution = 720)))
        assertEquals(listOf(2, 1, 1), Planner.plan(job).map { it.steps.size })
    }

    @Test fun `containers Media3 cannot write go to FFmpeg, MP4 stays fused`() {
        assertEquals(1, Planner.plan(Job(video, listOf(Step.Trim(0, 5_000), Step.Convert(Container.MP4)))).size)
        val webm = Planner.plan(Job(video, listOf(Step.Trim(0, 5_000), Step.Convert(Container.WEBM))))
        assertEquals(listOf(EngineKind.MEDIA3, EngineKind.FFMPEG), webm.map { it.engine })
    }

    @Test fun `preset codec change rules out stream copy, plain trim keeps it`() {
        assertTrue(singlePass(Step.Trim(0, 5_000), Step.Convert(Container.MP4)).streamCopy)
        assertFalse(singlePass(Step.Trim(0, 5_000), Step.Convert(Container.MP4, videoMime = ExportPreset.H264)).streamCopy)
    }

    // ---- Resolver: one set of encode settings ----

    @Test fun `untouched pass leaves the frame alone`() {
        val spec = RenderSpecResolver.resolve(singlePass(Step.Trim(0, 5_000)), landscape1080)
        assertFalse(spec.transformsFrame)
        assertEquals(1920 to 1080, spec.outputWidth to spec.outputHeight)
    }

    @Test fun `vertical preset on 4K landscape gives exactly 1080x1920`() {
        val spec = RenderSpecResolver.resolve(singlePass(*ExportPreset.VERTICAL_SHORT.steps().toTypedArray()), landscape4k)
        assertEquals(1080 to 1920, spec.outputWidth to spec.outputHeight)
        assertClose(0.5, (spec.crop.left + spec.crop.right) / 2) // centred
        assertClose(9.0 / 16 * 9 / 16, spec.crop.widthFraction)  // 1215 of 3840 px
        assertEquals(8_000_000, spec.videoBitrate)
        assertEquals(ExportPreset.H264, spec.videoMime)
    }

    @Test fun `vertical preset never upscales a small source`() {
        val spec = RenderSpecResolver.resolve(singlePass(*ExportPreset.VERTICAL_SHORT.steps().toTypedArray()), landscape1080)
        assertEquals(1080, spec.outputHeight) // short side of the crop is 607 px wide, height stays 1080
        assertEquals(0, spec.outputWidth % 2)
        assertClose(9.0 / 16, spec.outputWidth.toDouble() / spec.outputHeight, tolerance = 0.01)
    }

    @Test fun `youtube preset on 16x9 source does not crop`() {
        val spec = RenderSpecResolver.resolve(singlePass(*ExportPreset.YOUTUBE.steps().toTypedArray()), landscape4k)
        assertTrue(spec.crop.isFull)
        assertEquals(1920 to 1080, spec.outputWidth to spec.outputHeight)
    }

    @Test fun `crop then reframe compose into one window`() {
        // left half of 1920x1080 = 960x1080, then square centre crop = 960x960
        val spec = RenderSpecResolver.resolve(singlePass(Step.Crop(0f, 0f, 0.5f, 1f), Step.Reframe(AspectRatio.SQUARE_1_1)), landscape1080)
        assertClose(0.0, spec.crop.left)
        assertClose(0.5, spec.crop.right)
        assertClose((1080 - 960) / 2.0 / 1080, spec.crop.top)
        assertEquals(960 to 960, spec.outputWidth to spec.outputHeight)
    }

    @Test fun `successive compress steps keep the strictest limits`() {
        val spec = RenderSpecResolver.resolve(
            singlePass(Step.Compress(videoBitrate = 5_000_000, maxResolution = 1080), Step.Compress(videoBitrate = 8_000_000, maxResolution = 720)),
            landscape1080,
        )
        assertEquals(5_000_000, spec.videoBitrate)
        assertEquals(1280 to 720, spec.outputWidth to spec.outputHeight)
    }

    @Test fun `whatsapp budget comes from trimmed duration`() {
        val spec = RenderSpecResolver.resolve(singlePass(Step.Trim(0, 60_000), *ExportPreset.WHATSAPP.steps().toTypedArray()), landscape1080)
        val expected = (16_000_000 * 8 * RenderSpecResolver.SIZE_HEADROOM / 60 - RenderSpecResolver.AUDIO_BITRATE).toInt()
        assertEquals(expected, spec.videoBitrate)
        assertEquals(16_000_000, spec.targetSizeBytes)
        assertEquals(60_000, spec.durationMs)
        assertEquals(1280 to 720, spec.outputWidth to spec.outputHeight)
    }

    @Test fun `tight size budget lowers resolution`() {
        // 16 MB over 3 minutes is ~0.53 Mbps video -> capped to 480p
        val spec = RenderSpecResolver.resolve(singlePass(Step.Trim(0, 180_000), *ExportPreset.WHATSAPP.steps().toTypedArray()), landscape4k.copy(durationMs = 600_000))
        assertEquals(480, spec.outputHeight)
    }

    @Test fun `impossible size budget fails with a readable message`() {
        val e = assertFailsWith<TargetSizeUnreachableException> {
            RenderSpecResolver.resolve(singlePass(*ExportPreset.WHATSAPP.steps().toTypedArray()), landscape1080.copy(durationMs = 20 * 60_000))
        }
        assertTrue(e.maxDurationMs in 1..e.durationMs, e.message)
        assertTrue("Trim it to" in e.message!!, e.message)
    }

    @Test fun `trim is clamped to the source duration`() {
        val spec = RenderSpecResolver.resolve(singlePass(Step.Trim(100_000, 500_000)), landscape1080)
        assertEquals(Step.Trim(100_000, 120_000), spec.clip)
        assertEquals(20_000, spec.durationMs)
    }

    @Test fun `no trim means whole file`() {
        assertNull(RenderSpecResolver.resolve(singlePass(Step.Compress(maxResolution = 720)), landscape1080).clip)
    }

    @Test fun `presets survive a recipe round trip`() {
        val recipe = Recipe("Shorts from clip", listOf(Step.Trim(0, 30_000)) + ExportPreset.VERTICAL_SHORT.steps())
        assertEquals(recipe, Recipe.fromJson(recipe.toJson()))
    }

    // ---- Size caps: audio, frame rate and measured correction ----

    @Test fun `size cap re-encodes audio at a known bitrate and caps frame rate`() {
        val spec = RenderSpecResolver.resolve(singlePass(Step.Trim(0, 60_000), *ExportPreset.WHATSAPP.steps().toTypedArray()), landscape1080)
        assertTrue(spec.reencodeAudio, "a copied audio track has an unknown bitrate")
        assertEquals(RenderSpecResolver.AUDIO_BITRATE, spec.audioBitrate)
        assertEquals(30, spec.maxFrameRate)
    }

    @Test fun `size cap on a silent video does not force audio`() {
        val spec = RenderSpecResolver.resolve(singlePass(*ExportPreset.WHATSAPP.steps().toTypedArray()), landscape1080.copy(durationMs = 30_000, hasAudio = false))
        assertFalse(spec.reencodeAudio)
    }

    @Test fun `presets without size cap copy audio and cap at 60 fps`() {
        val spec = RenderSpecResolver.resolve(singlePass(*ExportPreset.VERTICAL_SHORT.steps().toTypedArray()), landscape1080)
        assertFalse(spec.reencodeAudio)
        assertNull(spec.audioBitrate)
        assertEquals(60, spec.maxFrameRate)
    }

    @Test fun `any size cap forces 30 fps even if a step allowed more`() {
        val spec = RenderSpecResolver.resolve(singlePass(Step.Compress(maxFrameRate = 60, targetSizeBytes = 50_000_000)), landscape1080)
        assertEquals(30, spec.maxFrameRate)
    }

    @Test fun `strictest frame rate wins`() {
        val spec = RenderSpecResolver.resolve(singlePass(Step.Compress(maxFrameRate = 60), Step.Compress(maxFrameRate = 24)), landscape1080)
        assertEquals(24, spec.maxFrameRate)
    }

    @Test fun `correction scales video by measured overshoot and keeps audio fixed`() {
        // The failing phone case: 221.8 s screen recording, 16 MB cap, 403 kbps requested.
        val durationMs = 221_834L
        val seconds = durationMs / 1000.0
        val requested = 402_847
        val videoBytes = (requested * 1.5 * seconds / 8).toLong()   // encoder overshot 1.5x
        val audioBytes = (128_000 * seconds / 8).toLong()           // re-encoded audio, as budgeted
        val next = RenderSpecResolver.correctedVideoBitrate(16_000_000, durationMs, requested, videoBytes, audioBytes)!!
        val expected = (16_000_000 * 8 * RenderSpecResolver.SIZE_HEADROOM / seconds - 128_000) / 1.5
        assertClose(expected, next.toDouble(), tolerance = 2.0)
        // predicted file with the same overshoot fits the cap
        assertTrue((next * 1.5 + 128_000) * seconds / 8 <= 16_000_000)
    }

    @Test fun `correction gives up when copied high-bitrate audio leaves no room`() {
        val durationMs = 221_834L
        val seconds = durationMs / 1000.0
        val requested = 402_847
        val next = RenderSpecResolver.correctedVideoBitrate(
            16_000_000, durationMs, requested,
            measuredVideoBytes = (requested * 2.0 * seconds / 8).toLong(),
            measuredAudioBytes = (320_000 * seconds / 8).toLong(),
        )
        assertNull(next)
    }

    @Test fun `correction always lowers the request`() {
        // Overshoot came only from audio; video was on target. Still must go down.
        val next = RenderSpecResolver.correctedVideoBitrate(16_000_000, 60_000, 1_000_000, 1_000_000L * 60 / 8, 400_000L * 60 / 8)!!
        assertTrue(next < 1_000_000)
    }

    private fun assertClose(expected: Double, actual: Double, tolerance: Double = 1e-6) =
        assertTrue(abs(expected - actual) <= tolerance, "expected $expected but was $actual")
}

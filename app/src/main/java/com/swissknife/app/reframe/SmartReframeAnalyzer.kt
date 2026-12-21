package com.swissknife.app.reframe

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.swissknife.core.pipeline.DetectionFilter
import com.swissknife.core.pipeline.FrameDetections
import com.swissknife.core.pipeline.RgbFrame
import com.swissknife.core.pipeline.ShotCutDetector
import com.swissknife.core.pipeline.SubjectConfidence
import com.swissknife.core.pipeline.SubjectKind
import com.swissknife.core.pipeline.SubjectTrack
import com.swissknife.engine.media.FrameSampler
import com.swissknife.engine.media.MediaProbe
import com.swissknife.engine.vision.LiteRtSubjectDetector
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The smart-crop analysis pass: decodes the clip range once, finds shot cuts on every frame and
 * faces (else people) about [SAMPLES_PER_SECOND] times a second, plus on the first frame after each
 * cut. Results are cached per (uri, range), so the preview's analysis is reused by the export.
 */
@Singleton
class SmartReframeAnalyzer @Inject constructor(@ApplicationContext private val context: Context) {
    private data class Key(val uri: String, val startMs: Long, val endMs: Long)

    private val lock = Mutex()
    private val cache = object : LinkedHashMap<Key, SubjectTrack>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, SubjectTrack>?) = size > MAX_CACHED
    }

    fun cached(uri: String, startMs: Long, endMs: Long): SubjectTrack? = synchronized(cache) { cache[Key(uri, startMs, endMs)] }

    /** [endMs] null = to the end of the video. */
    suspend fun analyze(uri: String, startMs: Long, endMs: Long?, onProgress: (Float) -> Unit = {}): SubjectTrack = lock.withLock {
        val end = endMs ?: MediaProbe.probe(context, uri).durationMs
        val key = Key(uri, startMs, end)
        synchronized(cache) { cache[key] }?.let { return it }

        val started = SystemClock.elapsedRealtime()
        val startUs = startMs * 1000
        val endUs = end * 1000
        val cuts = ShotCutDetector()
        val samples = ArrayList<FrameDetections>()
        val detector = LiteRtSubjectDetector(context)
        val stats = try {
            var nextSampleUs = startUs
            FrameSampler(context).run(uri, startUs, endUs, SAMPLE_SHORT_SIDE, object : FrameSampler.Visitor {
                override fun onFrame(timeUs: Long, thumb: FloatArray): Boolean {
                    val before = cuts.cuts.size
                    cuts.add(timeUs, thumb)
                    val cut = cuts.cuts.size > before
                    if (!cut && timeUs < nextSampleUs) return false
                    nextSampleUs = timeUs + SAMPLE_INTERVAL_US
                    return true
                }

                override fun onSample(timeUs: Long, frame: RgbFrame) {
                    samples += FrameDetections(timeUs, detector.detect(frame))
                }

                override fun onProgress(fraction: Float) = onProgress(fraction)
            })
        } finally {
            detector.close()
        }
        val raw = SubjectTrack(startUs, endUs, samples, cuts.cuts.toList())
        val track = DetectionFilter.dropFlickers(raw)
        val dropped = raw.samples.sumOf { it.detections.size } - track.samples.sumOf { it.detections.size }
        synchronized(cache) { cache[key] = track }

        val ms = SystemClock.elapsedRealtime() - started
        val seconds = (end - startMs) / 1000.0
        val faces = track.samples.count { s -> s.detections.any { it.kind == SubjectKind.FACE } }
        val people = track.samples.count { s -> s.detections.isNotEmpty() && s.detections.none { it.kind == SubjectKind.FACE } }
        Log.i(
            TAG,
            "smart analysis: %.1f s for %.1f s of %dx%d video (rot %d) = %.1f s per minute; %d frames, %d samples (%d with faces, %d people only, %d empty), %d cuts, %d flickering detections dropped; decode %.1f s, to RGB %.1f s, faces %.1f s, people %.1f s (%d runs)".format(
                ms / 1000.0, seconds, stats.width, stats.height, stats.rotation, ms / 1000.0 / seconds * 60,
                stats.frames, stats.samples, faces, people, samples.size - faces - people, cuts.cuts.size, dropped,
                stats.decodeMs / 1000.0, stats.convertMs / 1000.0, detector.faceMs / 1000.0, detector.personMs / 1000.0, detector.personRuns,
            )
        )
        Log.i(TAG, "smart analysis: ${SubjectConfidence.describe(SubjectConfidence.coverage(track))} Steady share %.0f%% (needs %.0f%%)".format(
            SubjectConfidence.coverage(track).share * 100, SubjectConfidence.MIN_STEADY_SHARE * 100))
        track
    }

    private companion object {
        const val TAG = "SwissKnife/Reframe"
        const val SAMPLES_PER_SECOND = 5
        const val SAMPLE_INTERVAL_US = 1_000_000L / SAMPLES_PER_SECOND
        const val SAMPLE_SHORT_SIDE = 256
        const val MAX_CACHED = 4
    }
}

package com.swissknife.engine.speech

/** On-device transcription for auto-captions (roadmap 4). */
interface SpeechEngine {
    data class Segment(val startMs: Long, val endMs: Long, val text: String)

    suspend fun transcribe(inputUri: String, language: String? = null, onProgress: (Float) -> Unit = {}): List<Segment>
}

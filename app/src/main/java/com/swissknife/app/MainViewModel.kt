package com.swissknife.app

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Tool
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * What the app is working on: the media, the open tool, and an edit-session id.
 *
 * Lives in a ViewModel backed by [SavedStateHandle] so it survives rotation (and process death).
 * [Session.id] changes only when the user brings in media (share, pick); screens use it to tell
 * "opened again, start fresh" apart from "same screen, recreated by a rotation".
 */
@HiltViewModel
class MainViewModel @Inject constructor(private val saved: SavedStateHandle) : ViewModel() {

    data class Session(val media: MediaRef?, val tool: Tool?, val id: Int)

    private val _session = MutableStateFlow(restore())
    val session: StateFlow<Session> = _session

    /** New media from the share sheet or the picker: a new edit session, starting on the tool picker. */
    fun open(media: MediaRef) = set(Session(media, tool = null, id = _session.value.id + 1))

    /** One tap on the picker. Same session, so the tool keeps any edit already in progress. */
    fun chooseTool(tool: Tool) = set(_session.value.copy(tool = tool))

    /** Back from a tool to "What do you want to do?" for the same media. */
    fun backToPicker() = set(_session.value.copy(tool = null))

    /** Leave the tool and forget the media (back to home). */
    fun close() = set(Session(null, null, _session.value.id + 1))

    private fun set(s: Session) {
        _session.value = s
        saved[K_URI] = s.media?.uri
        saved[K_MIME] = s.media?.mimeType
        saved[K_TOOL] = s.tool?.name
        saved[K_ID] = s.id
    }

    private fun restore(): Session {
        val uri = saved.get<String>(K_URI)
        return Session(
            media = uri?.let { MediaRef(it, saved.get<String>(K_MIME)) },
            tool = saved.get<String>(K_TOOL)?.let { name -> Tool.entries.firstOrNull { it.name == name } },
            id = saved.get<Int>(K_ID) ?: 0,
        )
    }

    private companion object {
        const val K_URI = "media_uri"
        const val K_MIME = "media_mime"
        const val K_TOOL = "tool"
        const val K_ID = "session_id"
    }
}

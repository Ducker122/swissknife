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

    /**
     * @param recipeId a recipe running on [media] (one tap on the picker), instead of a [tool]
     * @param run counts recipe taps, so tapping a recipe again runs it again
     */
    data class Session(val media: MediaRef?, val tool: Tool?, val id: Int, val recipeId: String? = null, val run: Int = 0)

    private val _session = MutableStateFlow(restore())
    val session: StateFlow<Session> = _session

    /** New media from the share sheet or the picker: a new edit session, starting on the tool picker. */
    fun open(media: MediaRef) = set(Session(media, tool = null, id = _session.value.id + 1))

    /** One tap on the picker. Same session, so the tool keeps any edit already in progress. */
    fun chooseTool(tool: Tool) = set(_session.value.copy(tool = tool, recipeId = null))

    /** One tap on a recipe in the picker: run it on this media. Each tap is a new run. */
    fun runRecipe(id: String) = _session.value.let { set(it.copy(tool = null, recipeId = id, run = it.run + 1)) }

    /** Back from a tool or recipe run to "What do you want to do?" for the same media. */
    fun backToPicker() = set(_session.value.copy(tool = null, recipeId = null))

    /** Leave the tool and forget the media (back to home). */
    fun close() = set(Session(null, null, _session.value.id + 1, run = _session.value.run))

    private fun set(s: Session) {
        _session.value = s
        saved[K_URI] = s.media?.uri
        saved[K_MIME] = s.media?.mimeType
        saved[K_TOOL] = s.tool?.name
        saved[K_ID] = s.id
        saved[K_RECIPE] = s.recipeId
        saved[K_RUN] = s.run
    }

    private fun restore(): Session {
        val uri = saved.get<String>(K_URI)
        return Session(
            media = uri?.let { MediaRef(it, saved.get<String>(K_MIME)) },
            tool = saved.get<String>(K_TOOL)?.let { name -> Tool.entries.firstOrNull { it.name == name } },
            id = saved.get<Int>(K_ID) ?: 0,
            recipeId = saved.get<String>(K_RECIPE),
            run = saved.get<Int>(K_RUN) ?: 0,
        )
    }

    private companion object {
        const val K_URI = "media_uri"
        const val K_MIME = "media_mime"
        const val K_TOOL = "tool"
        const val K_ID = "session_id"
        const val K_RECIPE = "recipe_id"
        const val K_RUN = "recipe_run"
    }
}

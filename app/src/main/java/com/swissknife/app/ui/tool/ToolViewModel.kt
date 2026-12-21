package com.swissknife.app.ui.tool

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.swissknife.core.pipeline.MediaRef

/**
 * What a tool screen was opened with.
 *
 * [session] changes every time media comes in (share, pick), and [run] every time a recipe is tapped;
 * a screen recreated by rotation (or by coming back from Settings) gets the same values again.
 */
data class ToolArgs(
    val input: MediaRef,
    val session: Int,
    val recipeId: String? = null,
    val run: Int = 0,
)

/**
 * Base for every tool's ViewModel: "a fresh edit per share, the same edit across rotation".
 *
 * [open] is called on every composition of the tool's screen (via [toolViewModel]); [onOpen] runs only
 * when the arguments really changed, so a rotation keeps the edit in progress and a new share starts
 * over, even for the same file. New tools get this by extending the class and using [toolViewModel].
 */
abstract class ToolViewModel : ViewModel() {

    /** What the tool is currently showing, or null before the first [open]. */
    protected var args: ToolArgs? = null
        private set

    fun open(next: ToolArgs) {
        val previous = args
        if (next == previous) return
        args = next
        if (previous?.input == next.input && keepCurrentOnReopen()) return
        onOpen(next)
    }

    /** Start a fresh edit of [args]: reset state and load the input. */
    protected abstract fun onOpen(args: ToolArgs)

    /**
     * Return true to keep showing the current work when the same file is opened again, e.g. while an
     * export of it is still running. Default: always start fresh.
     */
    protected open fun keepCurrentOnReopen(): Boolean = false

    /** Run [onOpen] again for the current arguments (a "Try again" after a failed load). */
    protected fun reopen() { args?.let(::onOpen) }
}

/**
 * The ViewModel for a tool screen, opened with [args]. One instance per tool and file, kept across
 * rotation; a new session or recipe run resets it through [ToolViewModel.onOpen].
 */
@Composable
inline fun <reified VM : ToolViewModel> toolViewModel(args: ToolArgs): VM {
    val vm: VM = hiltViewModel(key = VM::class.java.name + ":" + args.input.uri)
    LaunchedEffect(args) { vm.open(args) }
    return vm
}

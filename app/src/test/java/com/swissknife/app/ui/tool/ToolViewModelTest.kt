package com.swissknife.app.ui.tool

import com.swissknife.core.pipeline.MediaRef
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolViewModelTest {
    private class CountingTool(private val keep: () -> Boolean = { false }) : ToolViewModel() {
        val opened = mutableListOf<ToolArgs>()
        override fun onOpen(args: ToolArgs) { opened += args }
        override fun keepCurrentOnReopen() = keep()
        fun tryAgain() = reopen()
    }

    private val photo = MediaRef("content://media/external/images/1", "image/jpeg")
    private val other = MediaRef("content://media/external/images/2", "image/jpeg")

    @Test fun `rotation re-opens with the same args and keeps the edit`() {
        val tool = CountingTool()
        tool.open(ToolArgs(photo, session = 1))
        tool.open(ToolArgs(photo, session = 1))
        tool.open(ToolArgs(photo, session = 1))
        assertEquals(1, tool.opened.size)
    }

    @Test fun `sharing the same file again starts fresh`() {
        val tool = CountingTool()
        tool.open(ToolArgs(photo, session = 1))
        tool.open(ToolArgs(photo, session = 2))
        assertEquals(listOf(1, 2), tool.opened.map { it.session })
    }

    @Test fun `a new recipe run or a different recipe starts fresh`() {
        val tool = CountingTool()
        tool.open(ToolArgs(photo, 1, recipeId = "a", run = 1))
        tool.open(ToolArgs(photo, 1, recipeId = "a", run = 1)) // rotation
        tool.open(ToolArgs(photo, 1, recipeId = "a", run = 2)) // tapped again
        tool.open(ToolArgs(photo, 1, recipeId = "b", run = 2))
        assertEquals(3, tool.opened.size)
    }

    @Test fun `busy tool keeps its work when the same file comes in again, but not for another file`() {
        var busy = true
        val tool = CountingTool { busy }
        tool.open(ToolArgs(photo, session = 1))
        tool.open(ToolArgs(photo, session = 2))
        assertEquals(1, tool.opened.size)
        tool.open(ToolArgs(other, session = 3))
        assertEquals(2, tool.opened.size)
        busy = false
        tool.open(ToolArgs(other, session = 4))
        assertEquals(3, tool.opened.size)
    }

    @Test fun `try again re-runs the current args`() {
        val tool = CountingTool()
        tool.tryAgain() // nothing opened yet: no-op
        tool.open(ToolArgs(photo, session = 5))
        tool.tryAgain()
        assertEquals(listOf(5, 5), tool.opened.map { it.session })
    }
}

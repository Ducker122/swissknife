package com.swissknife.app

import androidx.lifecycle.SavedStateHandle
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainViewModelTest {
    private val video = MediaRef("content://media/external/video/1", "video/mp4")

    @Test fun `recreated activity restores media, tool and the same session`() {
        val saved = SavedStateHandle()
        val before = MainViewModel(saved).apply { open(video) }.session.value

        val after = MainViewModel(saved).session.value // what a recreated screen sees

        assertEquals(video, after.media)
        assertEquals(Tool.TRIM, after.tool)
        assertEquals("same session: rotation must not start a fresh edit", before.id, after.id)
    }

    @Test fun `opening the same clip again is a new session`() {
        val vm = MainViewModel(SavedStateHandle())
        vm.open(video)
        val first = vm.session.value.id
        vm.close()
        vm.open(video)
        assertNotEquals(first, vm.session.value.id)
    }

    @Test fun `choosing a tool keeps the session`() {
        val vm = MainViewModel(SavedStateHandle())
        vm.open(MediaRef("content://media/external/images/1", "image/png"))
        val id = vm.session.value.id
        assertNull(vm.session.value.tool) // no auto-jump for images
        vm.chooseTool(Tool.CROP)
        assertEquals(id, vm.session.value.id)
        assertEquals(Tool.CROP, MainViewModel(SavedStateHandle(mapOf("tool" to "CROP"))).session.value.tool)
    }

    @Test fun `close survives recreation too`() {
        val saved = SavedStateHandle()
        MainViewModel(saved).apply { open(video); close() }
        assertNull(MainViewModel(saved).session.value.media)
    }
}

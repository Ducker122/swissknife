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
        val before = MainViewModel(saved).apply { open(video); chooseTool(Tool.TRIM) }.session.value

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

    @Test fun `any shared or picked file starts on the tool picker`() {
        val vm = MainViewModel(SavedStateHandle())
        for (ref in listOf(video, MediaRef("content://media/external/images/1", "image/jpeg"))) {
            vm.open(ref)
            assertNull("${ref.mimeType} must land on the picker, not jump into a tool", vm.session.value.tool)
        }
    }

    @Test fun `back from a tool returns to the picker in the same session`() {
        val vm = MainViewModel(SavedStateHandle())
        vm.open(video)
        vm.chooseTool(Tool.TRIM)
        val id = vm.session.value.id
        vm.backToPicker()
        assertEquals(video, vm.session.value.media)
        assertNull(vm.session.value.tool)
        assertEquals("re-entering Trim keeps the edit", id, vm.session.value.id)
    }

    @Test fun `close survives recreation too`() {
        val saved = SavedStateHandle()
        MainViewModel(saved).apply { open(video); close() }
        assertNull(MainViewModel(saved).session.value.media)
    }

    @Test fun `each recipe tap is a new run, and rotation keeps the run`() {
        val saved = SavedStateHandle()
        val vm = MainViewModel(saved)
        vm.open(video)
        vm.runRecipe("r1")
        val first = vm.session.value
        assertEquals("r1", first.recipeId)
        assertEquals(first, MainViewModel(saved).session.value) // rotation: same run, same recipe
        vm.backToPicker()
        assertNull(vm.session.value.recipeId)
        vm.runRecipe("r1")
        assertNotEquals(first.run, vm.session.value.run)
        assertEquals(first.id, vm.session.value.id)
    }

    @Test fun `choosing a tool leaves the recipe`() {
        val vm = MainViewModel(SavedStateHandle())
        vm.open(video)
        vm.runRecipe("r1")
        vm.chooseTool(Tool.TRIM)
        assertNull(vm.session.value.recipeId)
    }
}

package com.swissknife.core.pipeline

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RecipeStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file() = File(tmp.root, "recipes/recipes.json")

    private val whatsapp = Recipe("WhatsApp clip", listOf(Step.Trim(2_000, 20_000)) + ExportPreset.WHATSAPP.steps())
    private val shorts = Recipe("Shorts, blurred", ExportPreset.VERTICAL_SHORT.steps(ReframeMode.FIT_BLUR))
    private val cutout = Recipe("Blue cutout", listOf(Step.RemoveBg(hd = true, background = CutoutBackground.COLOUR, colour = 0xFF1E88E5.toInt(), engineId = "mlkit")))

    @Test fun `saved recipes load back identically in a new store, in order`() {
        RecipeStore(file()).apply {
            add(whatsapp, limit = null); add(shorts, limit = null); add(cutout, limit = null)
        }
        val reloaded = RecipeStore(file()).recipes.value
        assertEquals(listOf(whatsapp, shorts, cutout), reloaded)
        assertEquals(ReframeMode.FIT_BLUR, reloaded[1].steps.filterIsInstance<Step.Reframe>().single().mode)
    }

    @Test fun `rename, edited and reordered steps persist`() {
        val store = RecipeStore(file())
        store.add(whatsapp, null)
        val edited = whatsapp.copy(name = "WA 15 s", steps = listOf(whatsapp.steps[1], Step.Trim(0, 15_000)) + whatsapp.steps.drop(2))
        assertTrue(store.update(edited))
        assertEquals(edited, RecipeStore(file()).get(whatsapp.id))
    }

    @Test fun `delete removes only that recipe`() {
        val store = RecipeStore(file())
        store.add(whatsapp, null); store.add(cutout, null)
        store.delete(whatsapp.id)
        assertEquals(listOf(cutout), RecipeStore(file()).recipes.value)
        assertNull(store.get(whatsapp.id))
        assertEquals(false, store.update(whatsapp), "updating a deleted recipe must not bring it back")
    }

    @Test fun `free limit stops the fourth recipe, pro has none`() {
        val store = RecipeStore(file())
        repeat(3) { assertIs<AddResult.Saved>(store.add(Recipe("r$it", listOf(Step.RemoveBg())), RecipeLimits.limitFor(isPro = false))) }
        assertEquals(AddResult.LimitReached(3), store.add(Recipe("r4", listOf(Step.RemoveBg())), RecipeLimits.limitFor(isPro = false)))
        assertEquals(3, store.recipes.value.size)
        assertIs<AddResult.Saved>(store.add(Recipe("r4", listOf(Step.RemoveBg())), RecipeLimits.limitFor(isPro = true)))
        assertEquals(4, RecipeStore(file()).recipes.value.size)
    }

    @Test fun `an unreadable recipe is skipped and the original file kept`() {
        val f = file().apply { parentFile.mkdirs() }
        val good = whatsapp.toJson()
        f.writeText("""{"version":1,"recipes":[$good,{"name":"future","steps":[{"type":"teleport"}],"id":"x"}]}""")
        assertEquals(listOf(whatsapp), RecipeStore(f).recipes.value)
        assertTrue(File(f.path + ".bad").readText().contains("teleport"))
    }

    @Test fun `a corrupt file starts empty instead of crashing`() {
        val f = file().apply { parentFile.mkdirs(); writeText("{not json") }
        val store = RecipeStore(f)
        assertTrue(store.recipes.value.isEmpty())
        store.add(cutout, null)
        assertEquals(listOf(cutout), RecipeStore(f).recipes.value)
    }

    @Test fun `recipes saved before cutout settings existed still load`() {
        val old = Recipe.fromJson("""{"name":"Old","steps":[{"type":"remove_bg","hd":true}],"id":"o","schemaVersion":1}""")
        assertEquals(Step.RemoveBg(hd = true), old.steps.single())
        assertEquals(CutoutBackground.TRANSPARENT, (old.steps.single() as Step.RemoveBg).background)
    }
}

package com.swissknife.core.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RecipeTest {
    @Test fun `recipe round trips through json`() {
        val recipe = Recipe("Shorts", listOf(Step.Trim(0, 60_000), Step.Reframe(AspectRatio.PORTRAIT_9_16), Step.Caption("en")))
        val json = recipe.toJson()
        assertTrue("\"type\":\"reframe\"" in json, json)
        assertEquals(recipe, Recipe.fromJson(json))
    }

    @Test fun `direct downloader only takes media file links`() {
        val d = DirectFileDownloader()
        assertTrue(d.canHandle("https://example.com/a/clip.MP4"))
        assertEquals(false, d.canHandle("https://example.com/watch?v=abc"))
    }
}

package com.swissknife.app.recipes

import android.content.Context
import com.swissknife.app.cutout.Entitlements
import com.swissknife.core.pipeline.AddResult
import com.swissknife.core.pipeline.MediaRef
import com.swissknife.core.pipeline.Recipe
import com.swissknife.core.pipeline.RecipeLimits
import com.swissknife.core.pipeline.RecipeStore
import com.swissknife.core.pipeline.Step
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The user's saved recipes (app-private JSON file) plus the free-tier limit. */
@Singleton
class RecipeRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val entitlements: Entitlements,
) {
    private val store = RecipeStore(File(context.filesDir, "recipes/recipes.json"))

    val recipes: StateFlow<List<Recipe>> = store.recipes

    /** The free-tier limit, or null with Pro. */
    val limit: Int? get() = RecipeLimits.limitFor(entitlements.isPro)

    fun get(id: String): Recipe? = store.get(id)

    fun forInput(recipes: List<Recipe>, input: MediaRef): List<Recipe> = recipes.filter { it.appliesTo(input) }

    suspend fun add(name: String, steps: List<Step>): AddResult = withContext(Dispatchers.IO) {
        store.add(Recipe(name.trim(), steps), limit)
    }

    suspend fun update(recipe: Recipe): Boolean = withContext(Dispatchers.IO) { store.update(recipe) }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) { store.delete(id) }
}

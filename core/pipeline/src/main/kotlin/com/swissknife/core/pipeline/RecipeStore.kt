package com.swissknife.core.pipeline

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** How many recipes a free user can keep; Pro has no limit. */
object RecipeLimits {
    const val FREE = 3

    fun limitFor(isPro: Boolean): Int? = if (isPro) null else FREE
}

sealed interface AddResult {
    data class Saved(val recipe: Recipe) : AddResult
    data class LimitReached(val limit: Int) : AddResult
}

/**
 * Saved recipes, kept as one small JSON file (`{"version":1,"recipes":[...]}`) in the order the user
 * sees them. Writes go to a temp file that is moved into place, so a crash never leaves half a file.
 * A recipe that can't be read (e.g. written by a newer version) is skipped, and the original file is
 * kept beside it as `<name>.bad` before anything overwrites it.
 */
class RecipeStore(private val file: File) {

    private val _recipes = MutableStateFlow(load())
    val recipes: StateFlow<List<Recipe>> = _recipes.asStateFlow()

    fun get(id: String): Recipe? = _recipes.value.firstOrNull { it.id == id }

    /** Adds [recipe] at the end, unless that would go past [limit] (null = no limit). */
    @Synchronized
    fun add(recipe: Recipe, limit: Int?): AddResult {
        val current = _recipes.value
        if (limit != null && current.size >= limit) return AddResult.LimitReached(limit)
        write(current + recipe)
        return AddResult.Saved(recipe)
    }

    /** Replaces the recipe with the same id (rename, edited steps). Returns false if it was deleted meanwhile. */
    @Synchronized
    fun update(recipe: Recipe): Boolean {
        val current = _recipes.value
        val i = current.indexOfFirst { it.id == recipe.id }
        if (i < 0) return false
        write(current.toMutableList().also { it[i] = recipe })
        return true
    }

    @Synchronized
    fun delete(id: String) {
        val current = _recipes.value
        if (current.any { it.id == id }) write(current.filterNot { it.id == id })
    }

    private fun load(): List<Recipe> {
        if (!file.exists()) return emptyList()
        val items = runCatching { Recipe.json.parseToJsonElement(file.readText()).jsonObject["recipes"]!!.jsonArray }
            .getOrElse { keepBadCopy(); return emptyList() }
        val recipes = items.mapNotNull { runCatching { Recipe.json.decodeFromJsonElement(Recipe.serializer(), it) }.getOrNull() }
        if (recipes.size != items.size) keepBadCopy()
        return recipes
    }

    private fun keepBadCopy() {
        runCatching { file.copyTo(File(file.path + ".bad"), overwrite = true) }
    }

    private fun write(recipes: List<Recipe>) {
        val doc: JsonObject = buildJsonObject {
            put("version", FILE_VERSION)
            put("recipes", JsonArray(recipes.map { Recipe.json.encodeToJsonElement(Recipe.serializer(), it) }))
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Recipe.json.encodeToString(JsonObject.serializer(), doc))
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        _recipes.value = recipes
    }

    private companion object {
        const val FILE_VERSION = 1
    }
}

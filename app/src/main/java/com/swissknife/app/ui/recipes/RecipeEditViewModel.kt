package com.swissknife.app.ui.recipes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.swissknife.app.cutout.CutoutEngines
import com.swissknife.app.cutout.Entitlements
import com.swissknife.app.recipes.RecipeRepository
import com.swissknife.core.pipeline.Recipe
import com.swissknife.core.pipeline.Step
import com.swissknife.app.ui.cutout.EngineOption
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The recipe list: rename/reorder/edit happen in [RecipeEditViewModel]; delete happens here too. */
@HiltViewModel
class RecipeListViewModel @Inject constructor(private val repo: RecipeRepository) : ViewModel() {
    val recipes: StateFlow<List<Recipe>> = repo.recipes
    val limit: Int? get() = repo.limit

    fun delete(id: String) { viewModelScope.launch { repo.delete(id) } }
}

data class RecipeDraft(
    val original: Recipe? = null,
    val name: String = "",
    val steps: List<Step> = emptyList(),
    val saved: Boolean = false,
    val missing: Boolean = false,
) {
    val recipe: Recipe? get() = original?.copy(name = name.trim(), steps = steps)
    val dirty: Boolean get() = original != null && recipe != original
    val problem: String? get() = recipe?.problem()
}

/**
 * Edits one recipe as a draft (survives rotation); nothing is written until [save].
 * The recipe id comes from the screen through [load].
 */
@HiltViewModel
class RecipeEditViewModel @Inject constructor(
    private val repo: RecipeRepository,
    engines: CutoutEngines,
    entitlements: Entitlements,
) : ViewModel() {

    private val _draft = MutableStateFlow(RecipeDraft())
    val draft: StateFlow<RecipeDraft> = _draft.asStateFlow()

    val engines: List<EngineOption> = engines.all.map { EngineOption(it.id, it.label, it.note) }
    val hdAvailable = entitlements.isPro

    fun load(id: String) {
        if (_draft.value.original?.id == id) return
        val recipe = repo.get(id)
        _draft.value = if (recipe == null) RecipeDraft(missing = true) else RecipeDraft(recipe, recipe.name, recipe.steps)
    }

    fun rename(name: String) = _draft.update { it.copy(name = name, saved = false) }

    fun move(index: Int, by: Int) = _draft.update { d ->
        val to = index + by
        if (index !in d.steps.indices || to !in d.steps.indices) return@update d
        d.copy(steps = d.steps.toMutableList().apply { add(to, removeAt(index)) }, saved = false)
    }

    fun deleteStep(index: Int) = _draft.update { d ->
        if (index !in d.steps.indices) d else d.copy(steps = d.steps.filterIndexed { i, _ -> i != index }, saved = false)
    }

    fun replaceStep(index: Int, step: Step) = _draft.update { d ->
        if (index !in d.steps.indices) d else d.copy(steps = d.steps.toMutableList().also { it[index] = step }, saved = false)
    }

    fun discard() = _draft.update { d -> d.original?.let { RecipeDraft(it, it.name, it.steps) } ?: d }

    fun save(onSaved: () -> Unit = {}) {
        val d = _draft.value
        val recipe = d.recipe ?: return
        if (recipe.problem() != null) return
        viewModelScope.launch {
            if (repo.update(recipe)) {
                _draft.value = RecipeDraft(recipe, recipe.name, recipe.steps, saved = true)
                onSaved()
            } else {
                _draft.update { it.copy(missing = true) }
            }
        }
    }

    fun delete(onDeleted: () -> Unit) {
        val id = _draft.value.original?.id ?: return
        viewModelScope.launch { repo.delete(id); onDeleted() }
    }
}

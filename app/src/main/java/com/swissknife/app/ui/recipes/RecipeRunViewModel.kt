package com.swissknife.app.ui.recipes

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.swissknife.app.cutout.CutoutModelManager
import com.swissknife.app.cutout.CutoutProcessor
import com.swissknife.app.cutout.ModelMissingException
import com.swissknife.app.cutout.ModelState
import com.swissknife.app.recipes.RecipeRepository
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.tool.ToolViewModel
import com.swissknife.core.pipeline.MediaKind
import com.swissknife.core.pipeline.Recipe
import com.swissknife.core.pipeline.RecipeNotApplicableException
import com.swissknife.core.pipeline.RecipeOutput
import com.swissknife.core.pipeline.RecipeRunner
import com.swissknife.core.pipeline.Step
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RecipeRunUi(
    val phase: Phase = Phase.RUNNING,
    val recipe: Recipe? = null,
    val progress: Float = 0f,
    val model: ModelState? = null,
    val output: RecipeOutput? = null,
    val error: String? = null,
) {
    enum class Phase { NEEDS_MODEL, RUNNING, DONE, ERROR }
}

/** Runs one saved recipe on the shared file: one tap on the tool picker. */
@HiltViewModel
class RecipeRunViewModel @Inject constructor(
    private val repo: RecipeRepository,
    private val runner: RecipeRunner,
    private val models: CutoutModelManager,
    private val cutout: CutoutProcessor,
) : ToolViewModel() {

    private val _ui = MutableStateFlow(RecipeRunUi())
    val ui: StateFlow<RecipeRunUi> = _ui.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            models.state.collect { state ->
                _ui.update { it.copy(model = state) }
                if (state is ModelState.Installed && _ui.value.phase == RecipeRunUi.Phase.NEEDS_MODEL) start()
            }
        }
    }

    override fun keepCurrentOnReopen() = _ui.value.phase == RecipeRunUi.Phase.RUNNING && job?.isActive == true

    override fun onOpen(args: ToolArgs) {
        job?.cancel()
        val recipe = args.recipeId?.let(repo::get)
        _ui.value = RecipeRunUi(recipe = recipe, model = models.state.value)
        if (recipe == null) {
            _ui.update { it.copy(phase = RecipeRunUi.Phase.ERROR, error = "This recipe was deleted.") }
            return
        }
        start()
    }

    private fun start() {
        val args = args ?: return
        val recipe = _ui.value.recipe ?: return
        if (recipe.kind == MediaKind.IMAGE) {
            val step = recipe.steps.filterIsInstance<Step.RemoveBg>().last()
            if (!cutout.ready(step.engineId)) {
                _ui.update { it.copy(phase = RecipeRunUi.Phase.NEEDS_MODEL) }
                return
            }
        }
        _ui.update { it.copy(phase = RecipeRunUi.Phase.RUNNING, progress = 0f, error = null) }
        job = viewModelScope.launch {
            try {
                val out = runner.run(recipe, args.input) { p -> _ui.update { it.copy(progress = p) } }
                _ui.update { it.copy(phase = RecipeRunUi.Phase.DONE, output = out, progress = 1f) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelMissingException) {
                _ui.update { it.copy(phase = RecipeRunUi.Phase.NEEDS_MODEL) }
            } catch (t: Throwable) {
                if (t !is RecipeNotApplicableException) Log.e("SwissKnife/Recipe", "recipe failed", t)
                val msg = when (t) {
                    is OutOfMemoryError -> "This file is too large for the available memory."
                    else -> t.message ?: t.javaClass.simpleName
                }
                _ui.update { it.copy(phase = RecipeRunUi.Phase.ERROR, error = msg) }
            }
        }
    }

    fun retry() = start()

    fun downloadModel() = models.download()

    fun cancelDownload() = models.cancel()
}

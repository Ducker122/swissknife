package com.swissknife.app.ui.recipes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.swissknife.app.recipes.RecipeRepository
import com.swissknife.core.pipeline.AddResult
import com.swissknife.core.pipeline.Step
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class RecipeSaveViewModel @Inject constructor(private val repo: RecipeRepository) : ViewModel() {
    sealed interface Status {
        data object Idle : Status
        data class Saved(val name: String) : Status
        data class LimitReached(val limit: Int) : Status
        data class Failed(val message: String) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status

    fun save(name: String, steps: List<Step>) {
        viewModelScope.launch {
            _status.value = runCatching { repo.add(name, steps) }.fold(
                onSuccess = { r ->
                    when (r) {
                        is AddResult.Saved -> Status.Saved(r.recipe.name)
                        is AddResult.LimitReached -> Status.LimitReached(r.limit)
                    }
                },
                onFailure = { Status.Failed(it.message ?: it.javaClass.simpleName) },
            )
        }
    }

    fun dismiss() { if (_status.value is Status.LimitReached || _status.value is Status.Failed) _status.value = Status.Idle }
}

/**
 * "Save as recipe" for a tool's result screen. [resultKey] identifies the result (e.g. the saved file),
 * so each result gets its own "Saved" state.
 */
@Composable
fun SaveRecipeButton(
    resultKey: String,
    defaultName: String,
    steps: List<Step>,
    forWhat: String,
    onManageRecipes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val vm: RecipeSaveViewModel = hiltViewModel(key = "save-recipe:$resultKey")
    val status by vm.status.collectAsStateWithLifecycle()
    var naming by rememberSaveable(resultKey) { mutableStateOf(false) }
    var name by rememberSaveable(resultKey) { mutableStateOf(defaultName) }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (val s = status) {
            is RecipeSaveViewModel.Status.Saved -> Text(
                "Saved recipe “${s.name}”. It'll be offered next time you share $forWhat.",
                style = MaterialTheme.typography.bodyMedium,
            )
            else -> {
                OutlinedButton(onClick = { naming = true }, enabled = steps.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                    Text("Save as recipe")
                }
                if (steps.isEmpty()) {
                    Text("Trim the clip or pick an export preset to save it as a recipe.", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    if (naming) {
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Save as recipe") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Run these steps on another file with one tap from the share screen.")
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = { naming = false; vm.save(name, steps) }, enabled = name.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } },
        )
    }

    when (val s = status) {
        is RecipeSaveViewModel.Status.LimitReached -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("You have ${s.limit} recipes") },
            text = {
                Text(
                    "The free version keeps up to ${s.limit} recipes. Delete one you don't use any more to make room, " +
                        "or get Pro for as many as you like.",
                )
            },
            confirmButton = { TextButton(onClick = { vm.dismiss(); onManageRecipes() }) { Text("Manage recipes") } },
            dismissButton = { TextButton(onClick = vm::dismiss) { Text("Not now") } },
        )
        is RecipeSaveViewModel.Status.Failed -> AlertDialog(
            onDismissRequest = vm::dismiss,
            title = { Text("Couldn't save the recipe") },
            text = { Text(s.message) },
            confirmButton = { TextButton(onClick = vm::dismiss) { Text("OK") } },
        )
        else -> Unit
    }
}

package com.swissknife.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.swissknife.app.recipes.RecipeRepository
import com.swissknife.app.ui.cutout.CutoutScreen
import com.swissknife.app.ui.recipes.RecipeEditorScreen
import com.swissknife.app.ui.recipes.RecipeListScreen
import com.swissknife.app.ui.recipes.RecipeRunScreen
import com.swissknife.app.ui.tool.ToolArgs
import com.swissknife.app.ui.settings.SettingsScreen
import com.swissknife.app.ui.home.HomeScreen
import com.swissknife.app.ui.picker.ToolPickerScreen
import com.swissknife.app.ui.theme.SwissKnifeTheme
import com.swissknife.app.ui.trim.TrimScreen
import com.swissknife.core.pipeline.Tool
import com.swissknife.core.pipeline.ToolRouter
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var router: ToolRouter
    @Inject lateinit var recipes: RecipeRepository

    /** Survives rotation; plain activity fields would be reset when the activity is recreated. */
    private val main: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only a fresh launch carries a new share; after rotation the intent is the old one.
        if (savedInstanceState == null) handle(intent)

        setContent {
            SwissKnifeTheme {
                val session by main.session.collectAsStateWithLifecycle()
                val saved by recipes.recipes.collectAsStateWithLifecycle()
                // Overlays on top of whatever is open; rememberSaveable keeps them across rotation.
                var settingsOpen by rememberSaveable { mutableStateOf(false) }
                var recipesOpen by rememberSaveable { mutableStateOf(false) }
                var editingRecipe by rememberSaveable { mutableStateOf<String?>(null) }
                val openSettings = { settingsOpen = true }
                val openRecipes = { recipesOpen = true }
                val media = session.media
                val args = media?.let { ToolArgs(it, session.id, session.recipeId, session.run) }
                when {
                    settingsOpen -> SettingsScreen(onBack = { settingsOpen = false })
                    editingRecipe != null -> RecipeEditorScreen(recipeId = editingRecipe!!, onBack = { editingRecipe = null })
                    recipesOpen -> RecipeListScreen(onBack = { recipesOpen = false }, onEdit = { editingRecipe = it })
                    args == null -> HomeScreen(onPicked = main::open, onOpenSettings = openSettings, onOpenRecipes = openRecipes)
                    session.recipeId != null -> RecipeRunScreen(args, onBack = main::backToPicker, onDone = main::close)
                    session.tool == Tool.TRIM -> TrimScreen(
                        args, onBack = main::backToPicker, onDone = main::close, onManageRecipes = openRecipes,
                    )
                    session.tool == Tool.REMOVE_BG -> CutoutScreen(
                        args, onBack = main::backToPicker, onDone = main::close, onOpenSettings = openSettings, onManageRecipes = openRecipes,
                    )
                    else -> ToolPickerScreen(
                        media = args.input,
                        tools = router.suggest(args.input),
                        recipes = recipes.forInput(saved, args.input),
                        onTool = main::chooseTool,
                        onRecipe = { main.runRecipe(it.id) },
                        onManageRecipes = openRecipes,
                        onBack = main::close,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        ShareIntake.parse(intent, contentResolver).firstOrNull()?.let(main::open)
    }
}

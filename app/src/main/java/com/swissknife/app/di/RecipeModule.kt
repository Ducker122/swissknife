package com.swissknife.app.di

import com.swissknife.app.recipes.AppRecipeBackend
import com.swissknife.core.pipeline.RecipeRunner
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object RecipeModule {
    @Provides @Singleton
    fun recipeRunner(backend: AppRecipeBackend) = RecipeRunner(backend)
}

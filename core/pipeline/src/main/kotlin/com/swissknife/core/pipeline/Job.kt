package com.swissknife.core.pipeline

import java.util.UUID

/** Input media + ordered steps to apply to it. */
data class Job(
    val input: MediaRef,
    val steps: List<Step>,
    val id: String = UUID.randomUUID().toString(),
) {
    init { require(steps.isNotEmpty()) { "A job needs at least one step" } }

    companion object {
        fun fromRecipe(input: MediaRef, recipe: Recipe) = Job(input, recipe.steps)
    }
}

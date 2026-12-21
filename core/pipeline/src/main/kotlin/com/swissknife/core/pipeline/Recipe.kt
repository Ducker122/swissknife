package com.swissknife.core.pipeline

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/** A saved, shareable chain of steps. Stored as JSON (Room column) and exportable as text. */
@Serializable
data class Recipe(
    val name: String,
    val steps: List<Step>,
    val id: String = UUID.randomUUID().toString(),
    val schemaVersion: Int = SCHEMA_VERSION,
) {
    fun toJson(): String = json.encodeToString(serializer(), this)

    /**
     * The kind of file this recipe runs on: IMAGE for background removal, VIDEO for trim/export steps,
     * UNKNOWN if it is empty or mixes the two (which nothing can run).
     */
    val kind: MediaKind
        get() = when {
            steps.isEmpty() -> MediaKind.UNKNOWN
            steps.all { it is Step.RemoveBg } -> MediaKind.IMAGE
            steps.none { it is Step.RemoveBg } -> MediaKind.VIDEO
            else -> MediaKind.UNKNOWN
        }

    /** True if one tap can run this recipe on [input] (offered on the tool picker). */
    fun appliesTo(input: MediaRef): Boolean = kind != MediaKind.UNKNOWN && input.kind == kind

    /** Why this recipe can't be saved or run as it stands, or null if it is fine. */
    fun problem(): String? = when {
        name.isBlank() -> "Give the recipe a name."
        steps.isEmpty() -> "A recipe needs at least one step."
        kind == MediaKind.UNKNOWN -> "A recipe can't mix photo and video steps."
        else -> null
    }

    companion object {
        const val SCHEMA_VERSION = 1

        val json = Json {
            classDiscriminator = "type"
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        fun fromJson(text: String): Recipe = json.decodeFromString(serializer(), text)
    }
}

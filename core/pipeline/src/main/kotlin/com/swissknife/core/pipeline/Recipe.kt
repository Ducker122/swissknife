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

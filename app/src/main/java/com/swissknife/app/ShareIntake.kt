package com.swissknife.app

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import com.swissknife.core.pipeline.MediaRef

/** Turns an incoming share/launch intent into [MediaRef]s. */
object ShareIntake {

    fun parse(intent: Intent?, resolver: ContentResolver): List<MediaRef> {
        intent ?: return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                when {
                    stream != null -> listOf(stream.toRef(resolver, intent.type))
                    intent.type == "text/plain" -> extractUrl(intent.getStringExtra(Intent.EXTRA_TEXT))
                        ?.let { listOf(MediaRef(it, "text/plain")) }.orEmpty()
                    else -> emptyList()
                }
            }
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    .orEmpty().map { it.toRef(resolver, null) }
            else -> emptyList()
        }
    }

    fun Uri.toRef(resolver: ContentResolver, fallbackMime: String?) =
        MediaRef(toString(), resolver.getType(this) ?: fallbackMime)

    private val URL = Regex("""https?://\S+""")
    private fun extractUrl(text: String?) = text?.let { URL.find(it)?.value }
}

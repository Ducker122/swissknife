package com.swissknife.core.pipeline

enum class Tool { TRIM, CROP, COMPRESS, CONVERT, EXTRACT_AUDIO, REFRAME, CAPTION, REMOVE_BG, DOWNLOAD }

/** Suggests tools for whatever was shared into the app. */
class ToolRouter(private val downloader: Downloader) {

    fun suggest(input: MediaRef): List<Tool> = when (input.kind) {
        MediaKind.VIDEO -> listOf(Tool.TRIM, Tool.CROP, Tool.REFRAME, Tool.COMPRESS, Tool.CONVERT, Tool.CAPTION, Tool.EXTRACT_AUDIO)
        MediaKind.AUDIO -> listOf(Tool.TRIM, Tool.CONVERT, Tool.CAPTION)
        MediaKind.IMAGE -> listOf(Tool.REMOVE_BG, Tool.CROP, Tool.CONVERT, Tool.COMPRESS)
        MediaKind.LINK -> if (downloader.canHandle(input.uri)) listOf(Tool.DOWNLOAD) else emptyList()
        MediaKind.UNKNOWN -> emptyList()
    }
}

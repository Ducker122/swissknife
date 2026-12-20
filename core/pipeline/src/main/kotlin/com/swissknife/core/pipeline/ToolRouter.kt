package com.swissknife.core.pipeline

enum class Tool { TRIM, CROP, COMPRESS, CONVERT, RESIZE, EXTRACT_AUDIO, REFRAME, CAPTION, REMOVE_BG, DOWNLOAD }

/**
 * Decides which tools the "What do you want to do?" screen offers for a shared or picked item.
 * Order matters: the first tool is the most likely choice and is shown first.
 */
class ToolRouter(private val downloader: Downloader) {

    fun suggest(input: MediaRef): List<Tool> = when (input.kind) {
        // Trim & export covers trim, presets, reframe and size caps in one screen.
        MediaKind.VIDEO -> listOf(Tool.TRIM)
        MediaKind.IMAGE -> listOf(Tool.REMOVE_BG, Tool.RESIZE, Tool.CONVERT)
        MediaKind.LINK -> if (downloader.canHandle(input.uri)) listOf(Tool.DOWNLOAD) else emptyList()
        // Audio tools (trim, convert, captions) come later.
        MediaKind.AUDIO, MediaKind.UNKNOWN -> emptyList()
    }
}

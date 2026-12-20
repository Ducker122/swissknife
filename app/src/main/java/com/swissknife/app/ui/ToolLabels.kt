package com.swissknife.app.ui

import com.swissknife.core.pipeline.Tool

/** Tools wired up end to end in this build. Others are listed but disabled ("Coming soon"). */
val IMPLEMENTED_TOOLS = setOf(Tool.TRIM, Tool.REMOVE_BG)

val Tool.label: String
    get() = when (this) {
        Tool.TRIM -> "Trim & export"
        Tool.REMOVE_BG -> "Remove background"
        Tool.RESIZE -> "Resize"
        Tool.CONVERT -> "Convert"
        Tool.DOWNLOAD -> "Download"
        else -> name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

val Tool.description: String
    get() = when (this) {
        Tool.TRIM -> "Cut a section, reframe and export for TikTok, YouTube, X or WhatsApp"
        Tool.REMOVE_BG -> "Cut out the subject: transparent, colour or blurred background, with touch-up"
        Tool.RESIZE -> "Change the pixel size"
        Tool.CONVERT -> "Save as PNG, JPEG or WebP"
        Tool.DOWNLOAD -> "Save the file from this link"
        else -> ""
    }

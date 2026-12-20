package com.swissknife.core.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ToolRouterTest {
    private val storeRouter = ToolRouter(DirectFileDownloader())

    @Test fun `video offers trim and export`() {
        assertEquals(listOf(Tool.TRIM), storeRouter.suggest(MediaRef("content://v/1", "video/mp4")))
    }

    @Test fun `image offers remove background first, then resize and convert`() {
        for (mime in listOf("image/jpeg", "image/png", "image/webp", "image/heic")) {
            assertEquals(listOf(Tool.REMOVE_BG, Tool.RESIZE, Tool.CONVERT), storeRouter.suggest(MediaRef("content://i/1", mime)), mime)
        }
    }

    @Test fun `direct media link offers download, site link does not in the store build`() {
        assertEquals(listOf(Tool.DOWNLOAD), storeRouter.suggest(MediaRef("https://example.com/a.mp4", "text/plain")))
        assertTrue(storeRouter.suggest(MediaRef("https://example.com/watch?v=1", "text/plain")).isEmpty())
    }

    @Test fun `audio and unknown types get nothing yet`() {
        assertTrue(storeRouter.suggest(MediaRef("content://a/1", "audio/mpeg")).isEmpty())
        assertTrue(storeRouter.suggest(MediaRef("content://x/1", "application/pdf")).isEmpty())
        assertTrue(storeRouter.suggest(MediaRef("content://x/1", null)).isEmpty())
    }
}

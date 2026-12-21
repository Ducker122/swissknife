package com.swissknife.app.ui.trim

import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.swissknife.core.pipeline.SmartReframe
import kotlin.math.roundToInt

/**
 * Plays the selected range, looped, through a window of the output's shape that moves along the
 * planned camera path, so the result can be checked before exporting. The export applies the same
 * path in the Media3 effects chain; here the video view is just shifted under a clipping window
 * (follows the player clock, so it can be a frame off at a cut). Tap to pause / play.
 */
@OptIn(UnstableApi::class)
@Composable
fun SmartCropPreview(uri: String, startMs: Long, endMs: Long, preview: SmartPreview, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val player = remember(uri, startMs, endMs) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(
                MediaItem.Builder().setUri(uri).setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build()
                ).build()
            )
            repeatMode = Player.REPEAT_MODE_ALL
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }

    var timeMs by remember(player) { mutableLongStateOf(startMs) }
    LaunchedEffect(player) {
        while (true) withFrameNanos { timeMs = startMs + player.currentPosition }
    }

    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .heightIn(max = 380.dp)
                .aspectRatio(preview.outputWidth / preview.outputHeight.toFloat(), matchHeightConstraintsFirst = true)
                .clipToBounds()
                .background(Color.Black)
                .clickable { player.playWhenReady = !player.playWhenReady },
        ) {
            AndroidView(
                factory = { ctx -> TextureView(ctx).also { player.setVideoTextureView(it) } },
                modifier = Modifier.layout { measurable, constraints ->
                    // The whole frame, scaled so the crop window fills this box, shifted to the window's position.
                    val boxW = constraints.maxWidth
                    val boxH = constraints.maxHeight
                    val win0 = SmartReframe.window(preview.path, preview.bounds, startMs * 1000)
                    val fullW = (boxW / win0.widthFraction).roundToInt()
                    val fullH = (boxH / win0.heightFraction).roundToInt()
                    val placeable = measurable.measure(Constraints.fixed(fullW, fullH))
                    layout(boxW, boxH) {
                        val win = SmartReframe.window(preview.path, preview.bounds, timeMs * 1000)
                        placeable.place((-win.left * fullW).roundToInt(), (-win.top * fullH).roundToInt())
                    }
                },
            )
        }
    }
}

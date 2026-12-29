package dev.mailflow.m3

import android.graphics.drawable.Animatable
import android.widget.ImageView
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.roundToInt

@Composable
internal fun MailPictureView(picture: MailPicture, name: String, modifier: Modifier, playing: Boolean = true) {
    picture.bitmap?.let { bitmap ->
        Image(bitmap.asImageBitmap(), name, modifier)
        return
    }
    val drawable = checkNotNull(picture.animation)
    val animation = drawable as Animatable
    AndroidView(
        factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER } },
        modifier = modifier,
        onReset = null,
        onRelease = { it.setImageDrawable(null) },
        update = {
            it.contentDescription = name
            if (it.drawable !== drawable) it.setImageDrawable(drawable)
        }
    )
    LifecycleResumeEffect(animation, playing) {
        if (playing) animation.start() else animation.stop()
        onPauseOrDispose { animation.stop() }
    }
}

private val zoomSteps = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f, 3f, 4f, 5f)
internal fun zoomStep(scale: Float, increase: Boolean): Float =
    if (increase) zoomSteps.firstOrNull { it > scale + .001f } ?: zoomSteps.last()
    else zoomSteps.lastOrNull { it < scale - .001f } ?: zoomSteps.first()

@Composable
internal fun ZoomableImage(picture: MailPicture, name: String) = key(picture) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var playing by remember { mutableStateOf(true) }
    var area by remember { mutableStateOf(IntSize.Zero) }

    // Clamp panning to the scaled, fitted picture. White space above a landscape image
    // does not make the image draggable out of the viewport on the vertical axis.
    fun transform(next: Float, pan: Offset = Offset.Zero, focus: Offset = Offset.Zero) {
        val updated = next.coerceIn(zoomSteps.first(), zoomSteps.last())
        val shifted = focus + (offset - focus) * (updated / scale) + pan
        val fit = minOf(area.width.toFloat() / picture.width, area.height.toFloat() / picture.height)
        val dx = ((fit * picture.width * updated - area.width) / 2f).coerceAtLeast(0f)
        val dy = ((fit * picture.height * updated - area.height) / 2f).coerceAtLeast(0f)
        scale = updated
        offset = Offset(shifted.x.coerceIn(-dx, dx), shifted.y.coerceIn(-dy, dy))
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged {
            area = it
            transform(scale)
        }.pointerInput(picture) {
            detectTransformGestures { centroid, pan, zoom, _ ->
                transform(scale * zoom, pan, centroid - Offset(size.width / 2f, size.height / 2f))
            }
        }.pointerInput(picture) {
            detectTapGestures(onDoubleTap = { tap ->
                transform(if (scale > 1f) 1f else 2f, focus = tap - Offset(size.width / 2f, size.height / 2f))
            })
        }) {
            MailPictureView(picture, name, Modifier.fillMaxSize().graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            }, playing)
        }
        Surface(Modifier.padding(vertical = 8.dp), shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                BarIcon(Icons.Outlined.Remove, tr("축소"), scale > zoomSteps.first()) { transform(zoomStep(scale, false)) }
                TextButton({ transform(1f) }) { Text("${(scale * 100).roundToInt()}%") }
                BarIcon(Icons.Outlined.Add, tr("확대"), scale < zoomSteps.last()) { transform(zoomStep(scale, true)) }
                if (picture.animation != null) {
                    BarIcon(if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        if (playing) tr("애니메이션 일시 정지") else tr("애니메이션 재생")) { playing = !playing }
                }
            }
        }
    }
}

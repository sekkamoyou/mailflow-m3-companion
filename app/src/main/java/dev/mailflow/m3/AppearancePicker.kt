package dev.mailflow.m3

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class HsvColor(val hue: Float, val saturation: Float, val value: Float) {
    fun toHex(): String {
        val (r, g, b) = hsvToRgb(hue, saturation, value)
        return rgbToHex(r, g, b)
    }

    companion object {
        fun fromHex(hex: String): HsvColor? {
            val rgb = parseHex(hex) ?: return null
            return rgbToHsv(rgb.first, rgb.second, rgb.third)
        }
    }
}

internal fun normalizeHexColor(raw: String): String? {
    val value = raw.trim()
    return if (Regex("#[0-9a-fA-F]{6}").matches(value)) value.lowercase(Locale.ROOT) else null
}

private fun parseHex(hex: String): Triple<Int, Int, Int>? {
    val value = normalizeHexColor(hex) ?: return null
    val number = value.substring(1).toInt(16)
    return Triple((number shr 16) and 0xFF, (number shr 8) and 0xFF, number and 0xFF)
}

internal fun rgbToHex(red: Int, green: Int, blue: Int): String =
    String.format(Locale.ROOT, "#%02x%02x%02x", red.coerceIn(0, 255), green.coerceIn(0, 255), blue.coerceIn(0, 255))

internal fun rgbToHsv(red: Int, green: Int, blue: Int): HsvColor {
    val r = red.coerceIn(0, 255) / 255f
    val g = green.coerceIn(0, 255) / 255f
    val b = blue.coerceIn(0, 255) / 255f
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val hue = when {
        delta == 0f -> 0f
        max == r -> 60f * (((g - b) / delta) % 6f)
        max == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val saturation = if (max == 0f) 0f else delta / max
    return HsvColor(hue, saturation, max)
}

internal fun hsvToRgb(hue: Float, saturation: Float, value: Float): Triple<Int, Int, Int> {
    val h = ((hue % 360f) + 360f) % 360f
    val s = saturation.coerceIn(0f, 1f)
    val v = value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (r1, g1, b1) = when ((h / 60f).toInt().coerceIn(0, 5)) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Triple(
        ((r1 + m) * 255f).roundToInt().coerceIn(0, 255),
        ((g1 + m) * 255f).roundToInt().coerceIn(0, 255),
        ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
    )
}

internal fun appearanceInitialHex(palette: String): String =
    normalizeHexColor(palette)
        ?: accents[palette]?.light?.let { String.format(Locale.ROOT, "#%06x", it and 0xFFFFFFL) }
        ?: "#6750a4"

private fun composeColor(hex: String): Color {
    val rgb = parseHex(hex) ?: return Color(0xff6750a4)
    return Color(0xff000000L or ((rgb.first shl 16) or (rgb.second shl 8) or rgb.third).toLong())
}

internal fun appearanceColorValue(hex: String): Color = composeColor(hex)

internal fun appearanceDialogInitialHex(profile: Appearance): String =
    normalizeHexColor(profile.palette)
        ?: normalizeHexColor(profile.customColor)
        ?: appearanceInitialHex(profile.palette)

private fun hueColor(hue: Float): Color {
    val (r, g, b) = hsvToRgb(hue, 1f, 1f)
    return Color(0xff000000L or ((r shl 16) or (g shl 8) or b).toLong())
}

@Composable
internal fun HexColorPicker(color: String, onColorChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var hsv by remember { mutableStateOf(HsvColor.fromHex(color) ?: HsvColor(0f, 0f, 0.4f)) }
    val latestChange by rememberUpdatedState(onColorChange)
    LaunchedEffect(color) {
        val incoming = HsvColor.fromHex(color)
        if (incoming != null && incoming.toHex() != hsv.toHex()) hsv = incoming
    }
    fun update(next: HsvColor) {
        hsv = next
        latestChange(next.toHex())
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(16.dp)).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    fun pick(position: Offset) {
                        val width = size.width.coerceAtLeast(1).toFloat()
                        val height = size.height.coerceAtLeast(1).toFloat()
                        val saturation = (position.x / width).coerceIn(0f, 1f)
                        val value = (1f - position.y / height).coerceIn(0f, 1f)
                        update(hsv.copy(saturation = saturation, value = value))
                    }
                    pick(down.position)
                    drag(down.id) { change ->
                        pick(change.position)
                        change.consume()
                    }
                }
            }
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(color = hueColor(hsv.hue))
                drawRect(brush = Brush.horizontalGradient(listOf(Color.White, Color.Transparent)))
                drawRect(brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
                val center = Offset(hsv.saturation * size.width, (1f - hsv.value) * size.height)
                drawCircle(Color.White, radius = 10.dp.toPx(), center = center, style = Stroke(4.dp.toPx()))
                drawCircle(Color.Black.copy(alpha = 0.55f), radius = 12.dp.toPx(), center = center, style = Stroke(1.dp.toPx()))
            }
        }
        Box(
            Modifier.fillMaxWidth().height(48.dp).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    fun pick(position: Offset) {
                        val width = size.width.coerceAtLeast(1).toFloat()
                        val hue = (position.x / width).coerceIn(0f, 1f) * 360f
                        update(hsv.copy(hue = hue))
                    }
                    pick(down.position)
                    drag(down.id) { change ->
                        pick(change.position)
                        change.consume()
                    }
                }
            }
        ) {
            Canvas(Modifier.fillMaxSize().padding(vertical = 13.dp).clip(RoundedCornerShape(50))) {
                drawRect(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color(0xffff0000), Color(0xffffff00), Color(0xff00ff00),
                            Color(0xff00ffff), Color(0xff0000ff), Color(0xffff00ff), Color(0xffff0000)
                        )
                    )
                )
                val x = (hsv.hue / 360f).coerceIn(0f, 1f) * size.width
                val center = Offset(x.coerceIn(0f, size.width), size.height / 2f)
                drawCircle(Color.White, radius = 9.dp.toPx(), center = center, style = Stroke(3.dp.toPx()))
                drawCircle(Color.Black.copy(alpha = 0.5f), radius = 9.dp.toPx(), center = center, style = Stroke(1.dp.toPx()))
            }
        }
    }
}

@Composable
internal fun AppearanceColorDialog(profile: Appearance, close: () -> Unit, save: (String?, String) -> Unit) {
    val initialHex = remember(profile.palette, profile.customColor) { appearanceDialogInitialHex(profile) }
    var color by remember(initialHex) { mutableStateOf(initialHex) }
    var input by remember(initialHex) { mutableStateOf(initialHex) }
    var name by remember(profile.name) { mutableStateOf(profile.name) }
    val normalized = normalizeHexColor(input)
    val nameValid = validAppearanceDisplayName(name)
    AlertDialog(
        onDismissRequest = close,
        title = { Text(tr("맞춤 화면")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(
                        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(composeColor(color))
                    )
                    OutlinedTextField(
                        value = input,
                        onValueChange = { raw ->
                            val next = raw.take(7)
                            input = next
                            normalizeHexColor(next)?.let { color = it }
                        },
                        modifier = Modifier.weight(1f),
                        label = { Text(tr("HEX")) },
                        singleLine = true,
                        isError = input.isNotEmpty() && normalized == null
                    )
                }
                if (input.isNotEmpty() && normalized == null) {
                    Text(
                        tr("#RRGGBB 형식의 6자리 HEX 색상값을 입력하세요."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text(tr("기본 색상"), style = MaterialTheme.typography.labelLarge)
                HexColorPicker(color, { next ->
                    color = next
                    input = next
                })
                Text(
                    tr("가독성을 위해 실제 적용 색상은 기본색과 다를 수 있습니다."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { raw ->
                        if (raw.codePointCount(0, raw.length) <= 60) name = raw
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(tr("앱 이름")) },
                    singleLine = true,
                    isError = !nameValid
                )
                if (!nameValid) {
                    Text(
                        tr("제어 문자 없이 60자 이내의 이름을 입력하세요."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        dismissButton = { TextButton(close) { Text(tr("취소")) } },
        confirmButton = {
            TextButton({
                save(normalized?.takeIf { it != initialHex }, name.trim())
            }, enabled = normalized != null && nameValid) { Text(tr("적용")) }
        }
    )
}

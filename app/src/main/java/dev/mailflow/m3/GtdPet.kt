package dev.mailflow.m3

import android.animation.ValueAnimator
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.PI
import kotlin.math.sin

private class LimitedBuffer(private val limit: Int) : OutputStream() {
    private val stream = ByteArrayOutputStream()
    override fun write(b: Int) = write(byteArrayOf(b.toByte()))
    override fun write(bytes: ByteArray, off: Int, len: Int) {
        require(len <= limit - stream.size()) { tr("파일이 너무 큽니다. JSON은 256KB, 이미지는 5MB까지 지원합니다.") }
        stream.write(bytes, off, len)
    }
    fun bytes() = stream.toByteArray()
}

private data class Pet(val bitmap: ImageBitmap, val columns: Int, val rows: Int,
                       val rest: Int, val start: Int, val count: Int, val name: String)

private suspend fun readPet(api: MailApi, slug: String): Pet = withContext(Dispatchers.IO) {
    require(slug.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")))
    val meta = api.request("GET", "/gtd/pet/$slug/meta") as JSONObject
    val data = meta.getJSONObject("descriptor")
    val buffer = LimitedBuffer(5 * 1024 * 1024)
    api.download("/gtd/pet/$slug/sheet", buffer)
    val bytes = buffer.bytes()
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    val cols = data.getInt("cols")
    val rows = data.getInt("rows")
    require(cols in 1..options.outWidth && rows in 1..options.outHeight && options.outWidth <= 8192 && options.outHeight <= 8192)
    options.inJustDecodeBounds = false
    while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048)
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)).asImageBitmap()
    require(cols <= image.width && rows <= image.height)
    val frames = cols * rows
    val hover = data.optJSONObject("hover")
    val start = (hover?.optInt("start") ?: 0).coerceIn(0, frames - 1)
    val count = gtdPetHoverCount(cols, start, hover?.optInt("count") ?: 1, frames)
    Pet(image, cols, rows, data.optInt("staticFrame").coerceIn(0, frames - 1),
        start, count, meta.str("displayName"))
}

// Web computeSpriteLayout animates only across the rest of the hover frame's row; an
// explicit animation sequence or malformed descriptor cannot roll into the next row.
internal fun gtdPetHoverCount(cols: Int, start: Int, count: Int, frames: Int = Int.MAX_VALUE): Int {
    val c = cols.coerceAtLeast(1)
    val total = frames.coerceAtLeast(1)
    val first = start.coerceIn(0, total - 1)
    val rowRemain = c - (first % c)
    return count.coerceIn(1, maxOf(1, minOf(rowRemain, total - first, 64)))
}

@Composable
private fun GtdDogPet(modifier: Modifier = Modifier, size: Dp = 88.dp) {
    val animators = ValueAnimator.areAnimatorsEnabled()
    val interaction = remember { MutableInteractionSource() }
    var hovered by remember { mutableStateOf(false) }
    LaunchedEffect(interaction) {
        interaction.interactions.collect { event ->
            when (event) {
                is HoverInteraction.Enter -> hovered = true
                is HoverInteraction.Exit -> hovered = false
            }
        }
    }
    var tapped by remember { mutableStateOf(false) }
    LaunchedEffect(tapped) {
        if (tapped) {
            delay(900)
            tapped = false
        }
    }
    val active = hovered || tapped
    val transition = rememberInfiniteTransition(label = "gtd-dog")
    val bobPhase by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (active) 280 else 1600, easing = LinearEasing), RepeatMode.Reverse),
        label = "dog-bob"
    )
    val tailPhase by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (active) 100 else 600, easing = LinearEasing), RepeatMode.Reverse),
        label = "dog-tail"
    )
    val earPhase by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(if (active) 150 else 600, easing = LinearEasing), RepeatMode.Reverse),
        label = "dog-ear"
    )
    val bobOffset = if (!animators) 0f else if (active) (-16f * sin(bobPhase * PI).toFloat()) else -3f * bobPhase
    val tailAngle = if (!animators) 0f else if (active) -12f + 28f * tailPhase else -9f + 25f * tailPhase
    val earAngle = if (animators && active) -13f * earPhase else 0f
    val tongue = animators && active
    val description = tr("받은편지함 반려동물")

    Canvas(
        modifier.size(size)
            .semantics { contentDescription = description }
            .hoverable(interaction)
            .clickable { tapped = true }
    ) {
        val unit = this.size.minDimension / 120f
        scale(unit, unit, pivot = Offset.Zero) {
            translate(0f, bobOffset) {
                rotate(tailAngle, pivot = Offset(36f, 82f)) {
                    val tail = Path().apply {
                        moveTo(38f, 84f)
                        quadraticTo(20f, 78f, 24f, 60f)
                        quadraticTo(26f, 51f, 34f, 50f)
                        quadraticTo(29f, 60f, 35f, 67f)
                        quadraticTo(41f, 73f, 43f, 80f)
                        close()
                    }
                    drawPath(tail, Color(0xFFC98F4F))
                }
                val body = Path().apply {
                    moveTo(34f, 96f)
                    quadraticTo(32f, 64f, 54f, 56f)
                    lineTo(76f, 56f)
                    quadraticTo(94f, 62f, 92f, 86f)
                    quadraticTo(91f, 98f, 80f, 100f)
                    lineTo(46f, 100f)
                    quadraticTo(36f, 100f, 34f, 96f)
                    close()
                }
                drawPath(body, Color(0xFFE8B87D))
                val belly = Path().apply {
                    moveTo(54f, 100f)
                    quadraticTo(52f, 84f, 60f, 76f)
                    quadraticTo(68f, 84f, 66f, 100f)
                    close()
                }
                drawPath(belly, Color(0xFFF7E7CD))
                drawRoundRect(Color(0xFFE8B87D), topLeft = Offset(46f, 86f), size = Size(10f, 16f),
                    cornerRadius = CornerRadius(5f, 5f))
                drawRoundRect(Color(0xFFE8B87D), topLeft = Offset(64f, 86f), size = Size(10f, 16f),
                    cornerRadius = CornerRadius(5f, 5f))
                drawCircle(Color(0xFFE8B87D), radius = 24f, center = Offset(74f, 42f))
                rotate(earAngle, pivot = Offset(60f, 26f)) {
                    val ear = Path().apply {
                        moveTo(58f, 24f)
                        quadraticTo(52f, 6f, 64f, 8f)
                        quadraticTo(72f, 10f, 70f, 25f)
                        quadraticTo(64f, 21f, 58f, 24f)
                        close()
                    }
                    drawPath(ear, Color(0xFFC98F4F))
                }
                val rightEar = Path().apply {
                    moveTo(89f, 23f)
                    quadraticTo(99f, 6f, 105f, 15f)
                    quadraticTo(109f, 22f, 97f, 31f)
                    quadraticTo(94f, 25f, 89f, 23f)
                    close()
                }
                drawPath(rightEar, Color(0xFFC98F4F))
                drawOval(Color(0xFFF7E7CD), topLeft = Offset(68f, 42f), size = Size(26f, 20f))
                drawCircle(Color(0xFF3A3A42), radius = 4f, center = Offset(83f, 46f))
                val eyeLeft = Path().apply {
                    moveTo(61f, 41f); quadraticTo(65f, 36f, 69f, 41f)
                }
                val eyeRight = Path().apply {
                    moveTo(88f, 37f); quadraticTo(92f, 32f, 96f, 37f)
                }
                drawPath(eyeLeft, Color(0xFF3A3A42), style = Stroke(2.4f, cap = StrokeCap.Round))
                drawPath(eyeRight, Color(0xFF3A3A42), style = Stroke(2.4f, cap = StrokeCap.Round))
                val mouth = Path().apply {
                    moveTo(79f, 55f); quadraticTo(82f, 60f, 87f, 58f)
                }
                drawPath(mouth, Color(0xFF3A3A42), style = Stroke(2f, cap = StrokeCap.Round))
                if (tongue) {
                    val tonguePath = Path().apply {
                        moveTo(83f, 59f)
                        quadraticTo(86f, 67f, 80f, 68f)
                        quadraticTo(75f, 69f, 76f, 62f)
                        close()
                    }
                    drawPath(tonguePath, Color(0xFFF08A9B))
                }
                drawCircle(Color(0x59F87171), radius = 4f, center = Offset(57f, 49f))
                val collar = Path().apply {
                    moveTo(56f, 65f); lineTo(92f, 65f); quadraticTo(96f, 69f, 92f, 73f)
                    lineTo(56f, 73f); quadraticTo(52f, 69f, 56f, 65f); close()
                }
                drawPath(collar, Color(0xFF2FBD85))
                drawCircle(Color(0xFFF5D547), radius = 3.4f, center = Offset(74f, 76f))
            }
        }
    }
}

@Composable
private fun GtdSpritePet(sprite: Pet, size: Dp, modifier: Modifier = Modifier) {
    val animators = ValueAnimator.areAnimatorsEnabled()
    val interaction = remember(sprite) { MutableInteractionSource() }
    var hovered by remember(sprite) { mutableStateOf(false) }
    LaunchedEffect(interaction) {
        interaction.interactions.collect { event ->
            when (event) {
                is HoverInteraction.Enter -> hovered = true
                is HoverInteraction.Exit -> hovered = false
            }
        }
    }
    var tapLoop by remember(sprite) { mutableStateOf(false) }
    var frame by remember(sprite) { mutableIntStateOf(sprite.rest) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(sprite, hovered, tapLoop, animators) {
        if (!animators) {
            frame = sprite.rest
            return@LaunchedEffect
        }
        if (hovered || tapLoop) {
            while (isActive) {
                for (i in 0 until sprite.count) {
                    frame = sprite.start + i
                    delay(110)
                }
            }
        } else {
            frame = sprite.rest
        }
    }
    val frameSize = IntSize(sprite.bitmap.width / sprite.columns, sprite.bitmap.height / sprite.rows)
    val aspect = (frameSize.width.toFloat() / frameSize.height.coerceAtLeast(1)).coerceIn(0.5f, 2f)
    val width = if (aspect >= 1f) size else size * aspect
    val height = if (aspect >= 1f) size / aspect else size
    Canvas(
        modifier.size(width, height)
            .semantics { contentDescription = sprite.name }
            .hoverable(interaction)
            .clickable {
                if (!animators || hovered || tapLoop) return@clickable
                tapLoop = true
                scope.launch {
                    delay(110L * sprite.count)
                    tapLoop = false
                }
            }
    ) {
        val offset = IntOffset((frame % sprite.columns) * frameSize.width, (frame / sprite.columns) * frameSize.height)
        drawImage(sprite.bitmap, srcOffset = offset, srcSize = frameSize,
            dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()))
    }
}

@Composable
internal fun GtdPet(mail: Mailbox, modifier: Modifier = Modifier, size: Dp = 88.dp) {
    val slug = mail.prefs.str("gtdPetSlug")
    var pet by remember(slug) { mutableStateOf<Pet?>(null) }
    var loading by remember(slug) { mutableStateOf(slug.isNotBlank()) }
    LaunchedEffect(slug) {
        if (slug.isBlank()) {
            pet = null
            loading = false
            return@LaunchedEffect
        }
        loading = true
        pet = null
        try {
            pet = readPet(mail.api, slug)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            pet = null // Default dog when offline or an old import is missing.
        } finally {
            loading = false
        }
    }
    val sprite = pet
    when {
        slug.isNotBlank() && loading -> Box(modifier.size(size))
        sprite != null -> GtdSpritePet(sprite, size, modifier)
        else -> GtdDogPet(modifier, size)
    }
}

@Composable
internal fun GtdPetSettings(mail: Mailbox) {
    val task = rememberToolTask()
    val resolver = LocalContext.current.contentResolver
    var jsonFile by remember { mutableStateOf<Uri?>(null) }
    var image by remember { mutableStateOf<Uri?>(null) }
    val metadata = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { jsonFile = it }
    val sheet = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { image = it }
    val slug = mail.prefs.str("gtdPetSlug")
    val enabled = !task.busy && !mail.updatingPrefs
    var version by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("") }
    var importedName by remember { mutableStateOf("") }

    Text(tr("받은편지함 제로 애완동물"), style = MaterialTheme.typography.titleMedium)
    ToolInfo(tr("받은편지함 0의 기본 개를 자신만의 애완동물로 교체하세요."))
    Text(tr("직접 가져오기"), style = MaterialTheme.typography.titleSmall)
    ToolInfo(tr("pet.json 및 해당 스프라이트시트(PNG, WebP 또는 GIF)를 업로드하세요."))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ metadata.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
            enabled = enabled) { Text(if (jsonFile == null) tr("pet.json 선택") else tr("JSON 변경")) }
        OutlinedButton({ sheet.launch(arrayOf("image/png", "image/webp", "image/gif")) },
            enabled = enabled) { Text(if (image == null) tr("이미지 선택") else tr("이미지 변경")) }
    }
    ToolProgress(task)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button({
            task.run {
                val payload = withContext(Dispatchers.IO) {
                    fun bytes(uri: Uri?, limit: Int): ByteArray {
                        require(uri != null && uri.scheme == "content") { tr("지원하지 않는 파일 위치입니다.") }
                        val out = LimitedBuffer(limit)
                        requireNotNull(resolver.openInputStream(uri)).use { it.copyTo(out) }
                        return out.bytes()
                    }
                    json("petJson" to bytes(jsonFile, 256 * 1024).decodeToString(),
                        "sheet" to Base64.encodeToString(bytes(image, 5 * 1024 * 1024), Base64.NO_WRAP))
                }
                val result = mail.api.request("POST", "/gtd/pet/import", payload) as JSONObject
                val newSlug = result.getString("slug")
                val displayName = result.str("displayName").ifBlank { newSlug }
                mail.savePrefs(json("gtdPetSlug" to newSlug))
                importedName = displayName
                message = tr("가져온 {1} — 미리보기에 마우스를 올려 움직임을 확인하세요.", displayName)
                version++
                jsonFile = null
                image = null
            }
        }, enabled = enabled && jsonFile != null && image != null) {
            Text(if (task.busy) tr("가져오는 중…") else tr("가져오기"))
        }
        if (slug.isNotEmpty()) {
            TextButton({
                mail.savePrefs(json("gtdPetSlug" to ""))
                importedName = ""
                message = ""
                version++
            }, enabled = enabled) { Text(tr("기본값 복원")) }
        }
    }
    if (message.isNotBlank()) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            Modifier.size(88.dp),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHighest
        ) {
            Box(contentAlignment = Alignment.Center) {
                key(version) { GtdPet(mail, Modifier, 72.dp) }
            }
        }
        Column(Modifier.padding(start = 14.dp)) {
            Text(
                if (slug.isNotEmpty()) tr("현재 애완동물: {1}", slug) else tr("기본 개를 사용합니다."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (importedName.isNotBlank()) {
                Text(importedName, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ToolInfo(tr("마우스를 움직이면 움직입니다."))
        }
    }
}

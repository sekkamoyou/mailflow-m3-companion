package dev.mailflow.m3

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlin.math.roundToInt

internal data class EditorImage(val src: String, val width: Int? = null)

// Mirrors ComposeModal.prepareEditorImage: a GIF within the limit keeps its exact bytes so
// animation survives, and one wider than maxWidth only gets a width attribute. Everything else
// is redrawn at most maxWidth wide, PNG as PNG and every other type as JPEG at 0.85.
internal data class ImagePlan(val preserveGif: Boolean, val width: Int, val height: Int, val mime: String)

internal const val EDITOR_GIF_BYTES = 3 * 1024 * 1024
internal const val TEMPLATE_GIF_BYTES = 512 * 1024

internal fun planEditorImage(
    mime: String, width: Int, height: Int, bytes: Int,
    maxWidth: Int = 800, maxGifBytes: Int = EDITOR_GIF_BYTES
): ImagePlan {
    val clean = mime.lowercase()
    if (clean == "image/gif" && bytes <= maxGifBytes) return ImagePlan(true, width, height, "image/gif")
    val scale = if (width > maxWidth) maxWidth.toDouble() / width else 1.0
    return ImagePlan(
        preserveGif = false,
        width = maxOf(1, (width * scale).roundToInt()),
        height = maxOf(1, (height * scale).roundToInt()),
        mime = if (clean == "image/png") "image/png" else "image/jpeg"
    )
}

internal fun prepareEditorImage(
    resolver: ContentResolver, uri: Uri,
    maxWidth: Int = 800,
    maxBytes: Long = 5L * 1024 * 1024,
    maxGifBytes: Int = EDITOR_GIF_BYTES
): EditorImage {
    require(uri.scheme == "content") { tr("지원하지 않는 이미지 형식입니다.") }
    val declared = resolver.getType(uri)
    require(declared == null || declared.startsWith("image/")) { tr("지원하지 않는 이미지 형식입니다.") }
    val data = ByteArrayOutputStream()
    checkNotNull(resolver.openInputStream(uri)) { tr("유효한 이미지가 아닙니다.") }.use { input ->
        val buffer = ByteArray(8192)
        while (true) {
            val size = input.read(buffer)
            if (size < 0) break
            val message = if (maxBytes == 5L * 1024 * 1024) tr("본문 이미지는 5MB까지 삽입할 수 있습니다.")
            else tr("이미지는 {1}MB까지 삽입할 수 있습니다.", maxBytes / (1024 * 1024))
            require(data.size() + size <= maxBytes) { message }
            data.write(buffer, 0, size)
        }
    }
    val bytes = data.toByteArray()
    require(bytes.isNotEmpty()) { tr("유효한 이미지가 아닙니다.") }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val mime = bounds.outMimeType.orEmpty().lowercase()
    val sourceWidth = bounds.outWidth
    val sourceHeight = bounds.outHeight
    require(mime in setOf("image/png", "image/jpeg", "image/webp", "image/gif") &&
        sourceWidth in 1..32768 && sourceHeight in 1..32768) { tr("유효한 이미지가 아닙니다.") }
    val plan = planEditorImage(mime, sourceWidth, sourceHeight, bytes.size, maxWidth, maxGifBytes)
    if (plan.preserveGif) {
        val src = "data:image/gif;base64,${Base64.getEncoder().encodeToString(bytes)}"
        return EditorImage(src, width = maxWidth.takeIf { sourceWidth > maxWidth })
    }
    var sample = 1
    while (sourceWidth / (sample * 2) >= plan.width && sourceHeight / (sample * 2) >= plan.height) sample *= 2
    val decoded = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
        BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })) { tr("유효한 이미지가 아닙니다.") }
    val scaled = if (decoded.width == plan.width && decoded.height == plan.height) decoded
    else decoded.scale(plan.width, plan.height, true)
    val output = ByteArrayOutputStream()
    try {
        val format = if (plan.mime == "image/png") Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
        check(scaled.compress(format, 85, output)) { tr("이미지를 처리하지 못했습니다.") }
    } finally {
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
    }
    val encoded = Base64.getEncoder().encodeToString(output.toByteArray())
    return EditorImage("data:${plan.mime};base64,$encoded", width = null)
}

internal fun clipboardImageUri(resolver: ContentResolver, clip: android.content.ClipData?): Uri? {
    val item = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0) ?: return null
    val uri = item.uri ?: return null
    val type = resolver.getType(uri)
    val description = clip.description
    val hasImageType = (0 until description.mimeTypeCount).any {
        description.getMimeType(it).startsWith("image/")
    }
    return uri.takeIf { (type?.startsWith("image/") == true) || (type == null && hasImageType) }
}

internal fun clipboardHasTableHtml(html: String?): Boolean =
    html != null && Regex("""<table[\s>]""", RegexOption.IGNORE_CASE).containsMatchIn(html)

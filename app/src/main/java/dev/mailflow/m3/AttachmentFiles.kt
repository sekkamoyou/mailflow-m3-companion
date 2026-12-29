package dev.mailflow.m3

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.nio.ByteBuffer
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal const val MB = 1024 * 1024
internal enum class AttachmentKind(val maxBytes: Int) { IMAGE(30 * MB), PDF(30 * MB), TEXT(MB) }

// Same high-risk extensions as frontend-material/src/utils/attachmentExtensions.js. A MIME
// supplied by a sender never overrides a dangerous final extension or enables a preview.
private val executables = setOf("exe", "scr", "com", "pif", "bat", "cmd", "ps1", "psm1", "vbs", "vbe", "js", "jse",
    "wsf", "wsh", "msi", "msp", "mst", "jar", "hta", "cpl", "reg", "lnk", "iso", "img", "vhd", "vhdx", "dll",
    "apk", "application", "appx", "sh", "run", "dmg", "pkg", "deb", "rpm", "chm", "inf", "scf", "url", "ade",
    "adp", "gadget", "ws", "msc", "xll", "py", "pyw", "pyz", "pyzw", "pyc", "pyo", "pl", "ksh", "csh", "jnlp",
    "app", "appref-ms", "msu", "diagcab", "sct", "wsc", "settingcontent-ms", "search-ms", "library-ms", "website", "rdp")
private val activeFiles = setOf("docm", "xlsm", "xlsb", "pptm", "xlam", "dotm", "xltm", "potm", "ppam", "sldm", "html",
    "htm", "shtml", "xhtml", "svg", "mht", "mhtml", "one", "pub", "rtf")
private val archives = setOf("zip", "rar", "7z", "gz", "tgz", "tar", "bz2", "xz", "z", "cab", "arj", "ace", "lz", "lzh")
// Ordinary file types a dangerous extension can hide behind ("invoice.pdf.exe"). Dotted dates or
// version numbers are not decoys, so they do not produce a false double-extension warning.
private val decoyExtensions = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt", "ods", "odp",
    "jpg", "jpeg", "png", "gif", "mp3", "mp4", "mov", "avi", "wav")
private val rtfSources = setOf("doc", "docx", "odt")
private val hiddenChars = Regex("""[\p{Cc}\p{Cf}]""")

internal enum class AttachmentRiskLevel { OK, NOTICE, WARN, BLOCK }
internal data class AttachmentRisk(val level: AttachmentRiskLevel, val ext: String, val doubleExt: String?)

private fun riskName(raw: String): String {
    val clean = raw.replace(hiddenChars, "").substringAfterLast('/').substringAfterLast('\\').trim()
    var end = clean.length
    while (end > 0 && (clean[end - 1] == '.' || clean[end - 1].isWhitespace() || clean[end - 1] == '\u180E')) end--
    return clean.substring(0, end).lowercase()
}

internal fun classifyAttachmentRisk(filename: String, mimeType: String = ""): AttachmentRisk {
    val name = riskName(filename)
    val parts = name.split('.')
    val ext = if (parts.size > 1) parts.last() else ""
    val prevExt = if (parts.size > 2) parts[parts.size - 2] else ""
    val disguised = (ext in executables || ext in activeFiles) && prevExt in decoyExtensions &&
        !(ext == "rtf" && prevExt in rtfSources)
    val doubleExt = if (disguised) "$prevExt.$ext" else null
    val mime = mimeType.lowercase()
    val level = when {
        ext in executables || Regex("x-msdownload|x-msdos-program|x-sh\\b|x-shellscript|java-archive|x-iso9660|portable-executable|android\\.package").containsMatchIn(mime) ->
            AttachmentRiskLevel.BLOCK
        ext in activeFiles || Regex("macroenabled|text/html|image/svg").containsMatchIn(mime) ->
            AttachmentRiskLevel.WARN
        ext in archives || Regex("zip|x-rar|x-7z|x-tar|gzip|x-bzip").containsMatchIn(mime) ->
            AttachmentRiskLevel.NOTICE
        else -> AttachmentRiskLevel.OK
    }
    return AttachmentRisk(level, ext, if (level == AttachmentRiskLevel.BLOCK || level == AttachmentRiskLevel.WARN) doubleExt else null)
}

internal fun attachmentWarning(name: String, type: String): String {
    val risk = classifyAttachmentRisk(name, type)
    val base = when (risk.level) {
        AttachmentRiskLevel.BLOCK ->
            tr("실행 파일 또는 설치 파일입니다. 저장한 뒤 실행하면 기기에 피해를 줄 수 있습니다.")
        AttachmentRiskLevel.WARN ->
            tr("이 파일에는 매크로나 외부 링크가 포함될 수 있습니다. 출처가 확실한지 확인하세요.")
        AttachmentRiskLevel.NOTICE ->
            tr("압축 파일의 내용은 검사되지 않았습니다. 압축을 풀기 전에 출처를 확인하세요.")
        AttachmentRiskLevel.OK -> ""
    }
    val double = risk.doubleExt?.let { tr("숨겨진 확장자: .{1} — 실제 파일 형식은 마지막 확장자입니다", it) }
    return listOfNotNull(base.takeIf { it.isNotBlank() }, double).joinToString("\n")
}

internal fun attachmentRiskSummary(risk: AttachmentRisk): String = when {
    risk.level == AttachmentRiskLevel.OK -> ""
    risk.doubleExt != null -> tr("숨겨진 확장자: .{1}", risk.doubleExt)
    risk.level == AttachmentRiskLevel.BLOCK -> tr("위험한 파일 형식")
    risk.level == AttachmentRiskLevel.WARN -> tr("주의가 필요한 파일 형식")
    else -> tr("압축 파일 — 내부를 검사할 수 없습니다")
}

internal fun attachmentPreviewKind(name: String, type: String, size: Long): AttachmentKind? {
    val risk = classifyAttachmentRisk(name, type)
    if (risk.level != AttachmentRiskLevel.OK) return null
    val kind = when (risk.ext) {
        "gif", "jpg", "jpeg", "jpe", "jfif", "png", "webp", "bmp", "avif" -> AttachmentKind.IMAGE
        "pdf" -> AttachmentKind.PDF
        "txt", "csv", "log", "md", "json", "xml", "ics", "vcf", "tsv" -> AttachmentKind.TEXT
        "" -> when (type.substringBefore(';').trim().lowercase()) {
            "image/png", "image/jpeg", "image/pjpeg", "image/gif", "image/webp", "image/bmp", "image/avif" -> AttachmentKind.IMAGE
            "application/pdf" -> AttachmentKind.PDF
            "text/plain" -> AttachmentKind.TEXT
            else -> return null
        }
        else -> return null
    }
    return kind.takeIf { size in 0L..it.maxBytes.toLong() }
}

internal fun containsPdfHeader(bytes: ByteArray): Boolean {
    val magic = byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D) // %PDF-
    if (bytes.size < magic.size) return false
    val last = minOf(bytes.size - magic.size, 1024)
    for (i in 0..last) {
        if (magic.indices.all { bytes[i + it] == magic[it] }) return true
    }
    return false
}

// The bytes decide what a preview may render; the file name only decides whether a preview is
// offered. Mirrors frontend-material/src/utils/attachmentPreview.js without trusting a MIME.
internal fun sniffAttachmentPreview(bytes: ByteArray): AttachmentKind? {
    fun at(offset: Int, vararg signature: Int) =
        offset >= 0 && offset + signature.size <= bytes.size &&
            signature.indices.all { (bytes[offset + it].toInt() and 0xff) == signature[it] }
    if (containsPdfHeader(bytes)) return AttachmentKind.PDF
    if (at(0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)) return AttachmentKind.IMAGE
    if (at(0, 0xff, 0xd8, 0xff)) return AttachmentKind.IMAGE
    if (at(0, 0x47, 0x49, 0x46, 0x38) && (at(4, 0x37, 0x61) || at(4, 0x39, 0x61))) return AttachmentKind.IMAGE
    if (at(0, 0x52, 0x49, 0x46, 0x46) && at(8, 0x57, 0x45, 0x42, 0x50)) return AttachmentKind.IMAGE
    if (at(0, 0x42, 0x4d)) return AttachmentKind.IMAGE
    if (at(4, 0x66, 0x74, 0x79, 0x70) && (at(8, 0x61, 0x76, 0x69, 0x66) || at(8, 0x61, 0x76, 0x69, 0x73))) {
        return AttachmentKind.IMAGE
    }
    return null
}

internal class LimitedAttachmentStream(private val sink: OutputStream, private val limit: Int) : OutputStream() {
    private var remaining = limit
    override fun write(b: Int) {
        require(remaining > 0) { tr("미리보기 용량을 초과했습니다.") }
        sink.write(b)
        remaining--
    }
    override fun write(b: ByteArray, off: Int, len: Int) {
        require(len in 0..remaining) { tr("미리보기 용량을 초과했습니다.") }
        sink.write(b, off, len)
        remaining -= len
    }
}

internal suspend fun attachmentBytes(api: MailApi, path: String, limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    api.download(path, LimitedAttachmentStream(output, limit))
    return output.toByteArray()
}

private fun rasterSample(width: Int, height: Int, edge: Int): Int {
    require(width in 1..32768 && height in 1..32768 && width.toLong() * height <= 100_000_000L) {
        tr("표시할 수 없는 이미지입니다.")
    }
    var sample = 1
    while (maxOf(width, height) / sample > edge) sample *= 2
    return sample
}

internal fun decodedRaster(bytes: ByteArray, edge: Int): Bitmap {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    val options = BitmapFactory.Options().apply {
        inSampleSize = rasterSample(info.outWidth, info.outHeight, edge)
    }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: error(tr("이미지를 읽을 수 없습니다."))
}

internal class MailPicture private constructor(val bitmap: Bitmap?, val animation: Drawable?) {
    constructor(bitmap: Bitmap) : this(bitmap, null)
    val width get() = bitmap?.width ?: checkNotNull(animation).intrinsicWidth
    val height get() = bitmap?.height ?: checkNotNull(animation).intrinsicHeight
    companion object {
        fun decode(bytes: ByteArray, edge: Int): MailPicture {
            require(sniffAttachmentPreview(bytes) == AttachmentKind.IMAGE) { tr("이미지를 읽을 수 없습니다.") }
            if (Build.VERSION.SDK_INT < 28) {
                LegacyGifDrawable.decode(bytes)?.let { return MailPicture(null, it) }
                return MailPicture(decodedRaster(bytes, edge))
            }
            if (Build.VERSION.SDK_INT >= 28) {
                // Buffer-only decoding. No resolver or file name from the sender is used.
                val decoded = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                    val limit = if (info.isAnimated) minOf(edge, 1280) else edge
                    decoder.setTargetSampleSize(rasterSample(info.size.width, info.size.height, limit))
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                if (decoded is Animatable) return MailPicture(null, decoded)
                if (decoded is BitmapDrawable) return MailPicture(decoded.bitmap)
            }
            return MailPicture(decodedRaster(bytes, edge))
        }
    }
}

private val imageLoads = Semaphore(3)

internal suspend fun readerPicture(api: MailApi, image: ReaderImage): MailPicture = imageLoads.withPermit {
    withContext(Dispatchers.IO) {
        val bytes = if (image.source.startsWith("data:", true)) {
            Base64.getDecoder().decode(image.source.substringAfter(','))
        } else attachmentBytes(api, image.source, 10 * MB)
        MailPicture.decode(bytes, 1080)
    }
}

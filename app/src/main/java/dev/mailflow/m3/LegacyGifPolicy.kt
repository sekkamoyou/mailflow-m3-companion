package dev.mailflow.m3

// Bounds for the API 26/27 software GIF fallback. The attachment byte checks and 30 MiB
// download cap remain in AttachmentFiles; this module rejects oversized or pathological GIF
// streams before Movie allocates native state.
internal const val LEGACY_GIF_MAX_DIMENSION = 4096
internal const val LEGACY_GIF_MAX_PIXELS = 8_000_000L
internal const val LEGACY_GIF_MAX_FRAMES = 240
internal const val LEGACY_GIF_MAX_DECODED_BYTES = 48L * 1024 * 1024
internal const val LEGACY_GIF_MIN_FRAME_MS = 20
internal const val LEGACY_GIF_MAX_FRAME_MS = 100
internal const val LEGACY_GIF_DEFAULT_FRAME_MS = 40

internal data class LegacyGifInfo(
    val width: Int,
    val height: Int,
    val frames: Int,
    val durationMs: Int,
    val encodedBytes: Int
) {
    val frameMs: Int get() {
        if (frames <= 0 || durationMs <= 0) return LEGACY_GIF_DEFAULT_FRAME_MS
        return (durationMs / frames).coerceIn(LEGACY_GIF_MIN_FRAME_MS, LEGACY_GIF_MAX_FRAME_MS)
    }
}

internal fun legacyGifMemoryOk(width: Int, height: Int, encodedBytes: Int): Boolean {
    if (width !in 1..LEGACY_GIF_MAX_DIMENSION || height !in 1..LEGACY_GIF_MAX_DIMENSION) return false
    if (encodedBytes < 0) return false
    val pixels = width.toLong() * height.toLong()
    if (pixels > LEGACY_GIF_MAX_PIXELS) return false
    return pixels * 4L + encodedBytes.toLong() <= LEGACY_GIF_MAX_DECODED_BYTES
}

private fun u16le(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

private fun skipGifSubBlocks(bytes: ByteArray, start: Int): Int? {
    var pos = start
    while (true) {
        if (pos >= bytes.size) return null
        val length = bytes[pos].toInt() and 0xff
        pos++
        if (length == 0) return pos
        if (pos + length > bytes.size) return null
        pos += length
    }
}

internal fun legacyGifInfo(bytes: ByteArray): LegacyGifInfo? {
    if (bytes.size < 13) return null
    if (bytes[0] != 'G'.code.toByte() || bytes[1] != 'I'.code.toByte() || bytes[2] != 'F'.code.toByte() ||
        bytes[3] != '8'.code.toByte() || (bytes[4] != '7'.code.toByte() && bytes[4] != '9'.code.toByte()) ||
        bytes[5] != 'a'.code.toByte()) return null
    val width = u16le(bytes, 6)
    val height = u16le(bytes, 8)
    if (!legacyGifMemoryOk(width, height, bytes.size)) return null
    val packed = bytes[10].toInt() and 0xff
    var pos = 13
    if (packed and 0x80 != 0) {
        val tableBytes = 3 * (1 shl ((packed and 0x07) + 1))
        if (pos + tableBytes > bytes.size) return null
        pos += tableBytes
    }
    var frames = 0
    var totalDelayMs = 0
    var maxFramePixels = width.toLong() * height.toLong()
    var sawTrailer = false
    while (pos < bytes.size) {
        when (val marker = bytes[pos].toInt() and 0xff) {
            0x3b -> {
                sawTrailer = true
                break
            }
            0x21 -> {
                if (pos + 2 > bytes.size) return null
                val label = bytes[pos + 1].toInt() and 0xff
                pos += 2
                if (label == 0xf9) {
                    if (pos >= bytes.size) return null
                    val blockSize = bytes[pos].toInt() and 0xff
                    if (blockSize >= 4 && pos + 1 + 4 <= bytes.size) {
                        totalDelayMs += u16le(bytes, pos + 2) * 10
                    }
                }
                pos = skipGifSubBlocks(bytes, pos) ?: return null
            }
            0x2c -> {
                if (pos + 10 > bytes.size) return null
                val frameWidth = u16le(bytes, pos + 5)
                val frameHeight = u16le(bytes, pos + 7)
                if (frameWidth !in 1..LEGACY_GIF_MAX_DIMENSION || frameHeight !in 1..LEGACY_GIF_MAX_DIMENSION) return null
                val framePixels = frameWidth.toLong() * frameHeight.toLong()
                if (framePixels > LEGACY_GIF_MAX_PIXELS) return null
                if (framePixels > maxFramePixels) maxFramePixels = framePixels
                frames++
                if (frames > LEGACY_GIF_MAX_FRAMES) return null
                val framePacked = bytes[pos + 9].toInt() and 0xff
                pos += 10
                if (framePacked and 0x80 != 0) {
                    val tableBytes = 3 * (1 shl ((framePacked and 0x07) + 1))
                    if (pos + tableBytes > bytes.size) return null
                    pos += tableBytes
                }
                if (pos >= bytes.size) return null
                pos++ // LZW minimum code size
                pos = skipGifSubBlocks(bytes, pos) ?: return null
            }
            else -> return null
        }
    }
    if (!sawTrailer || frames == 0) return null
    if (maxFramePixels * 4L + bytes.size > LEGACY_GIF_MAX_DECODED_BYTES) return null
    return LegacyGifInfo(width, height, frames, totalDelayMs, bytes.size)
}

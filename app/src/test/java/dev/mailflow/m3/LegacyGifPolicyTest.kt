package dev.mailflow.m3

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream

class LegacyGifPolicyTest {
    private fun header(width: Int = 1, height: Int = 1) = ByteArrayOutputStream().apply {
        write("GIF89a".toByteArray())
        write(width and 0xff); write((width shr 8) and 0xff)
        write(height and 0xff); write((height shr 8) and 0xff)
        write(0) // no global color table
        write(0); write(0)
    }

    private fun gifFrame(out: ByteArrayOutputStream, delayCs: Int = 20) {
        out.write(byteArrayOf(0x21, 0xf9.toByte(), 4, 0, (delayCs and 0xff).toByte(), ((delayCs shr 8) and 0xff).toByte(), 0, 0))
        out.write(byteArrayOf(0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0))
        out.write(byteArrayOf(2, 2, 0x44, 1, 0))
    }

    private fun twoFrameGif(delayCs: Int = 20): ByteArray {
        val out = header()
        gifFrame(out, delayCs)
        gifFrame(out, delayCs)
        out.write(0x3b)
        return out.toByteArray()
    }

    @Test fun parsesBoundedAnimatedGifMetadata() {
        val info = requireNotNull(legacyGifInfo(twoFrameGif(20)))
        assertEquals(1, info.width)
        assertEquals(1, info.height)
        assertEquals(2, info.frames)
        assertEquals(400, info.durationMs)
        assertEquals(100, info.frameMs)
        assertTrue(legacyGifMemoryOk(1, 1, 100))
        val noDelay = requireNotNull(legacyGifInfo(twoFrameGif(0)))
        assertEquals(LEGACY_GIF_DEFAULT_FRAME_MS, noDelay.frameMs)
    }

    @Test fun rejectsNonGifTruncatedAndOversizedLogicalDimensions() {
        assertNull(legacyGifInfo(byteArrayOf()))
        assertNull(legacyGifInfo("not a gif".toByteArray()))
        val valid = twoFrameGif()
        assertNull(legacyGifInfo(valid.copyOf(valid.size - 2)))
        assertNull(legacyGifInfo(header(width = LEGACY_GIF_MAX_DIMENSION + 1).apply { write(0x3b) }.toByteArray()))
        assertNull(legacyGifInfo(header(width = 4096, height = 3000).apply { write(0x3b) }.toByteArray()))
        assertFalse(legacyGifMemoryOk(4000, 2000, 20 * 1024 * 1024))
        assertFalse(legacyGifMemoryOk(4096, 4096, 0))
        assertTrue(legacyGifMemoryOk(1080, 1080, 2 * 1024 * 1024))
    }

    @Test fun rejectsTooManyFramesBeforeDecoding() {
        val out = header()
        repeat(LEGACY_GIF_MAX_FRAMES) { gifFrame(out) }
        out.write(0x3b)
        assertNotNull(legacyGifInfo(out.toByteArray()))
        val overflow = header()
        repeat(LEGACY_GIF_MAX_FRAMES + 1) { gifFrame(overflow) }
        overflow.write(0x3b)
        assertNull(legacyGifInfo(overflow.toByteArray()))
    }

    @Test fun rejectsOversizedFrameDescriptorAndMalformedBlocks() {
        val out = header()
        out.write(byteArrayOf(0x2c, 0, 0, 0, 0))
        out.write(byteArrayOf(1, 0, 1, 0, 0))
        out.write(byteArrayOf(2, 0, 0x3b))
        val badFrame = header().apply {
            write(byteArrayOf(0x2c, 0, 0, 0, 0, 0x00, 0x20, 0x00, 0x20, 0)) // 8192 x 8192
            write(0x3b)
        }.toByteArray()
        assertNull(legacyGifInfo(badFrame))
        val badBlock = header().apply { write(byteArrayOf(0x99.toByte())) }.toByteArray()
        assertNull(legacyGifInfo(badBlock))
        assertNotNull(legacyGifInfo(out.toByteArray()))
    }
}

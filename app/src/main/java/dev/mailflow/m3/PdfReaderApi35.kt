package dev.mailflow.m3

import android.graphics.pdf.LoadParams
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.annotation.RequiresApi

// Kept in its own class so the isolated renderer process on API 26-34 never verifies or loads
// Android 15-only PDF classes when it starts up and parses an untrusted document.
@RequiresApi(35)
internal object PdfReaderApi35 {
    @RequiresApi(35)
    fun openWithPassword(input: ParcelFileDescriptor, password: String): PdfRenderer {
        return PdfRenderer(input, LoadParams.Builder().setPassword(password).build())
    }

    @RequiresApi(35)
    fun extractText(page: PdfRenderer.Page): List<PdfTextBlock> {
        return runCatching {
            val blocks = ArrayList<PdfTextBlock>()
            var total = 0
            for (content in page.textContents) {
                if (blocks.size >= PDF_MAX_TEXT_BLOCKS || total >= PDF_MAX_TEXT) break
                val text = content.text.orEmpty().take(PDF_MAX_TEXT - total)
                if (text.isEmpty()) continue
                val bounds = content.bounds.orEmpty().take(PDF_MAX_BLOCK_BOUNDS).mapNotNull { rect ->
                    if (rect.width() > 0f && rect.height() > 0f) {
                        val block = PdfTextRect(rect.left, rect.top, rect.right, rect.bottom)
                        block.takeIf { it.valid }
                    } else null
                }
                blocks.add(PdfTextBlock(text, bounds))
                total += text.length
            }
            blocks
        }.getOrDefault(emptyList())
    }
}

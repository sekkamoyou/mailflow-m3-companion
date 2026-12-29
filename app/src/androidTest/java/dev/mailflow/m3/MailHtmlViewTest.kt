package dev.mailflow.m3

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

// Observe the actual Chromium surface, without enabling JavaScript or adding a bridge.
internal class MailFrameProbe(private val advance: () -> Unit) {
    lateinit var root: View
    private val instrument get() = InstrumentationRegistry.getInstrumentation()
    private fun frame(): WebView? = (root.rootView as ViewGroup).descendants
        .filterIsInstance<WebView>().firstOrNull { it.isShown && it.height > 0 }

    fun waitForContent() {
        val end = SystemClock.elapsedRealtime() + 12000
        var ready = false
        while (!ready && SystemClock.elapsedRealtime() < end) {
            advance()
            instrument.runOnMainSync {
                val browser = frame()
                ready = browser != null && browser.progress == 100 && browser.contentHeight > 0
            }
            if (!ready) SystemClock.sleep(80)
        }
        assertTrue("HTML surface never became ready", ready)
    }

    fun assertInDocument(text: String) {
        waitForContent()
        val latch = CountDownLatch(1)
        var count = -1
        instrument.runOnMainSync {
            val view = requireNotNull(frame())
            view.setFindListener { _, total, done ->
                if (done) { count = total; latch.countDown() }
            }
            view.findAllAsync(text)
        }
        assertTrue(latch.await(6, TimeUnit.SECONDS))
        assertTrue("Missing rendered text: $text", count > 0)
        instrument.runOnMainSync { frame()?.apply { setFindListener(null); clearMatches() } }
    }

    fun assertPixels(label: String, test: (Bitmap, Rect) -> Boolean) {
        waitForContent()
        val end = SystemClock.elapsedRealtime() + 6000
        val r = Rect()
        do {
            instrument.runOnMainSync { frame()?.getGlobalVisibleRect(r) }
            val bitmap = instrument.uiAutomation.takeScreenshot()
            try {
                if (r.intersect(0,0,bitmap.width,bitmap.height) && test(bitmap, r)) return
            } finally { bitmap.recycle() }
            SystemClock.sleep(120)
        } while (SystemClock.elapsedRealtime() < end)
        fail("Paint verification failed: $label, $r")
    }

    fun tapColor(color: Int) {
        var target = Rect()
        assertPixels("link") { bm, r ->
            target = bm.colorBounds(r, color, r.width() / 2)
            !target.isEmpty
        }
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action,
                target.exactCenterX(), target.exactCenterY(), 0)
            try { instrument.sendPointerSync(event) } finally { event.recycle() }
        }
    }

    fun assertIsolated() {
        waitForContent()
        instrument.runOnMainSync {
            val settings = requireNotNull(frame()).settings
            assertFalse(settings.javaScriptEnabled)
            assertFalse(settings.allowContentAccess)
            assertFalse(settings.allowFileAccess)
            assertFalse(settings.domStorageEnabled)
            assertTrue(settings.blockNetworkLoads)
        }
    }
}

internal fun Bitmap.colorBounds(r: Rect, expected: Int, minWidth: Int = 1): Rect {
    val bounds = Rect()
    for (y in r.top until r.bottom step 2) {
        var first = r.right
        var last = r.left
        var samples = 0
        for (x in r.left until r.right step 2) {
            val actual = getPixel(x, y)
            if (abs(Color.red(actual) - Color.red(expected)) < 8 &&
                abs(Color.green(actual) - Color.green(expected)) < 8 &&
                abs(Color.blue(actual) - Color.blue(expected)) < 8) {
                samples++
                first = minOf(first, x)
                last = x
            }
        }
        // Ignore isolated antialiased letters matching the background of a table row.
        if (samples * 2 >= minWidth) bounds.union(first, y, last + 1, y + 1)
    }
    return bounds
}

class MailHtmlViewTest {
    @get:Rule val ui = createComposeRule()
    private val frame = MailFrameProbe { ui.waitForIdle() }
    private val requests = CopyOnWriteArrayList<String>()
    private val api = object : MailApi {
        override val demo = false
        override suspend fun request(method: String, path: String, body: JSONObject?, idempotencyKey: String?): Any =
            error("Unexpected API request")
        override suspend fun download(path: String, output: OutputStream) { requests.add(path) }
    }
    private val id = "381c9ffd-e37b-4ceb-91a0-8451e04b6eee"
    private val message = json("id" to id, "subject" to "Receipt")
    private val width = mutableStateOf(338)

    private fun render(html: String) {
        val body = json("html" to html)
        ui.setContent {
            frame.root = LocalView.current
            MaterialTheme {
                Box(Modifier.width(width.value.dp).height(780.dp)) {
                    MessageContent(api, message, body, {})
                }
            }
        }
    }

    @Test fun responsiveNestedReceiptKeepsLogoHeaderAmountAndBottomLink() {
        val receipt = InstrumentationRegistry.getInstrumentation().context.assets
            .open("receipt.html").bufferedReader().use { it.readText() }
        render(receipt)
        frame.assertIsolated()
        for (dp in listOf(338, 720, 320)) {
            ui.runOnIdle { width.value = dp }
            ui.waitForIdle()
            frame.assertPixels("receipt at $dp dp") { bm, area ->
                val head = bm.colorBounds(area, 0x163447, area.width() / 2)
                val logo = bm.colorBounds(area, 0xfab230)
                val total = bm.colorBounds(area, 0xe3f4ee, area.width() / 2)
                val link = bm.colorBounds(area, 0x155f97)
                head.width() > area.width() * .7 && head.contains(logo) && !logo.isEmpty &&
                    total.width() > area.width() * .7 && total.top > head.bottom &&
                    !link.isEmpty && link.top > total.bottom
            }
        }
        frame.assertInDocument("21,000")
        assertTrue(requests.isEmpty())
    }

    @Test fun tappingALinkAsksBeforeLeavingTheReader() {
        render("""<a href="https://example.invalid/confirm" style="display:block;height:60px;background:#187c55">Open</a>""")
        frame.tapColor(0x187c55)
        ui.waitUntil(5000) { ui.onNodeWithText("https://example.invalid/confirm").isDisplayed() }
        ui.onNodeWithText(tr("외부 링크를 열까요?")).assertIsDisplayed()
        assertTrue(requests.isEmpty())
    }

    @Test fun scrollingOverTheDocumentReachesTheLastRow() {
        render("""<div style="height:1100px;background:#eeeff2">Top</div>
            <table width="100%"><tr><td style="background:#238ddb;height:48px">Final row</td></tr></table>""")
        frame.waitForContent()
        val list = ui.onNode(hasScrollToIndexAction())
        repeat(4) {
            list.performTouchInput { swipeUp() }
            ui.waitForIdle()
        }
        frame.assertPixels("end of message") { bitmap, area ->
            bitmap.colorBounds(area, 0x238ddb).width() > area.width() / 2
        }
    }

    @Test fun noScriptNetworkStorageOrFileAccessEvenWhenContentIsHostile() {
        render("""<script>document.body.remove()</script><p>Safe content</p>
            <style>p { background-image:url(https://remote.invalid/bg.jpg) }</style>
            <img src="https://remote.invalid/visible.png"><img src="file:///secret.png">
            <img src="/api/mail/messages/$id/image?u=https%3A%2F%2Fremote.invalid%2Flogo.png">
            <iframe src="https://remote.invalid/"></iframe>""")
        frame.assertIsolated()
        frame.assertInDocument("Safe content")
        assertTrue(requests.isEmpty())
    }
}

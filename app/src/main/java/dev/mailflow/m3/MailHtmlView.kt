package dev.mailflow.m3

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicLong

internal const val MAIL_DOCUMENT_ORIGIN = "https://mail.invalid/"
private const val MAX_RESOURCE_BYTES = 10 * 1024 * 1024
private const val MAX_DOCUMENT_BYTES = 48L * 1024 * 1024
private val webImageLoads = Semaphore(3)

// A mail document has no real network origin. Only an exact image path issued by
// this mailbox for this message is ever translated into an authenticated API call.
internal fun mailResourcePath(url: String, messageId: String, allowProxy: Boolean): String? {
    if (!allowProxy || !url.startsWith(MAIL_DOCUMENT_ORIGIN + "api/")) return null
    return readerImageSource(url.substring(MAIL_DOCUMENT_ORIGIN.length - 1), messageId, true)
}

internal class MailImageRequests(
    private val api: MailApi, private val messageId: String, private val allowProxy: Boolean
) {
    private val lifetime = Job()
    private val downloaded = AtomicLong()
    fun close() = lifetime.cancel()

    // WebView calls this on a worker thread. Returning null would delegate the
    // request to Chromium. Even failures and non-image resource types fail closed.
    fun intercept(url: String): WebResourceResponse {
        val path = mailResourcePath(url, messageId, allowProxy) ?: return blocked()
        if (!lifetime.isActive) return blocked()
        return try {
            val bytes = runBlocking(lifetime) {
                withTimeout(20000L) {
                    webImageLoads.withPermit {
                        val remaining = MAX_DOCUMENT_BYTES - downloaded.get()
                        check(remaining > 0)
                        val data = attachmentBytes(api, path, minOf(remaining, MAX_RESOURCE_BYTES.toLong()).toInt())
                        check(downloaded.addAndGet(data.size.toLong()) <= MAX_DOCUMENT_BYTES)
                        data
                    }
                }
            }
            if (!lifetime.isActive || sniffAttachmentPreview(bytes) != AttachmentKind.IMAGE) return blocked()
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            if (info.outWidth <= 0 || info.outHeight <= 0 || info.outWidth.toLong() * info.outHeight > 40_000_000) return blocked()
            WebResourceResponse(info.outMimeType ?: return blocked(), null, 200, "OK",
                mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                ByteArrayInputStream(bytes))
        } catch (_: Exception) {
            blocked()
        }
    }

    companion object {
        fun blocked() = WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
            mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(byteArrayOf()))
    }
}

// Only the active document holds a WebView. Search terms and results are not persisted.
internal class MailDocumentFind(val query: String) {
    var count by mutableIntStateOf(-1)
        private set
    var position by mutableIntStateOf(0)
        private set
    private var view: WebView? = null

    fun bind(target: WebView) {
        view = target
        target.setFindListener { index, total, done ->
            if (view === target && done) {
                position = index
                count = total
            }
        }
        target.findAllAsync(query)
    }

    fun move(forward: Boolean) {
        if (count > 1) view?.findNext(forward)
    }

    fun release(target: WebView) {
        if (view !== target) return
        view = null
        target.setFindListener(null)
        target.clearMatches()
    }
}

private class MailBodyView(context: Context) : WebView(context) {
    // WRAP_CONTENT lets the enclosing LazyColumn scroll the entire message with
    // its sender and attachments. Chromium can reflow after images decode.
    private var lastHeight = 0
    private var touchY = 0f
    var gone = false
    private var fitAttempts = 0
    private var fitting = false
    private var touched = false

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw) {
            fitAttempts = 0
            touched = false
        }
    }

    // Use Chromium's measured document extent. Locked table widths can win even
    // against max-width. Never run sender code or fight a zoom chosen by the user.
    private fun fitOverflow() {
        if (fitting || touched || width <= 0 || fitAttempts >= 3) return
        val tolerance = 2 * resources.displayMetrics.density
        if (computeHorizontalScrollRange() <= width + tolerance) return
        fitting = true
        postOnAnimation {
            fitting = false
            if (gone || !isAttachedToWindow || touched) return@postOnAnimation
            val extent = computeHorizontalScrollRange()
            if (width > 0 && extent > width + tolerance) {
                fitAttempts++
                zoomBy((width.toFloat() / extent).coerceIn(MIN_MAIL_SCALE, 1f))
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (gone) return
        super.onDraw(canvas)
        fitOverflow()
        val target = computeVerticalScrollRange()
        if (target > 0 && target != lastHeight) {
            lastHeight = target
            post { if (!gone && isAttachedToWindow) requestLayout() }
        }
    }

    // Coordinate scrolling with the parent. WebView handles clicks and accessibility.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (gone) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touchY = event.y
            MotionEvent.ACTION_POINTER_DOWN -> {
                touched = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                val direction = if (event.y < touchY) 1 else -1
                touchY = event.y
                if (event.pointerCount > 1 || canScrollVertically(direction)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(event)
    }
}

private class MailHtmlHost(context: Context) : FrameLayout(context) {
    private var images: MailImageRequests? = null
    private var browser: MailBodyView? = null

    private var ready = false
    private var find: MailDocumentFind? = null

    fun search(next: MailDocumentFind?) {
        if (find === next) return
        browser?.let { find?.release(it) }
        find = next
        if (ready) browser?.let { next?.bind(it) }
    }

    fun release() {
        ready = false
        search(null)
        images?.close()
        images = null
        browser?.let {
            it.gone = true
            removeView(it)
            it.destroy()
        }
        browser = null
    }

    fun show(
        document: String, api: MailApi, id: String, allowProxy: Boolean,
        onLink: (String) -> Unit, onFailure: () -> Unit
    ) {
        val resources = MailImageRequests(api, id, allowProxy)
        images = resources
        val view = MailBodyView(context)
        browser = view
        view.apply {
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            settings.apply {
                javaScriptEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
                allowFileAccess = false
                allowContentAccess = false
                domStorageEnabled = false
                blockNetworkLoads = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setGeolocationEnabled(false)
                setSupportMultipleWindows(false)
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
                textZoom = (context.resources.configuration.fontScale * 100).toInt().coerceIn(80, 220)
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            setDownloadListener { _, _, _, _, _ -> }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    if (browser === view && !ready) {
                        ready = true
                        find?.bind(view)
                    }
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    // Chromium also asks the client about the local loadDataWithBaseURL
                    // document. Delegate only that local document and inline raster data.
                    val url = request.url.toString()
                    if (request.method != "GET") return MailImageRequests.blocked()
                    if (request.isForMainFrame) {
                        if (url == MAIL_DOCUMENT_ORIGIN || url.startsWith("data:text/html")) return null
                        return MailImageRequests.blocked()
                    }
                    if (request.url.scheme == "data" && readerImageSource(url, id, false) != null) return null
                    return resources.intercept(url)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame && browser === view) onFailure()
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame && request.hasGesture() && browser === view) {
                        readerLink(request.url.toString())?.takeUnless { it.startsWith(MAIL_DOCUMENT_ORIGIN) }?.let(onLink)
                    }
                    return true
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (browser === view) {
                        release()
                        onFailure()
                    }
                    return true
                }
            }
        }
        addView(view, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        view.loadDataWithBaseURL(MAIL_DOCUMENT_ORIGIN, document, "text/html", "UTF-8", null)
    }
}

@Composable
internal fun MailHtmlView(
    document: String, api: MailApi, id: String, allowProxy: Boolean,
    onLink: (String) -> Unit, onFailure: () -> Unit, find: MailDocumentFind? = null
) {
    val link by rememberUpdatedState(onLink)
    val failure by rememberUpdatedState(onFailure)
    // Never reuse a WebView or outstanding resource callbacks across a policy,
    // account, message, theme or translation change.
    key(api, id, allowProxy, document) {
        AndroidView(
            modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp, max = 12000.dp),
            factory = { context ->
                MailHtmlHost(context).apply {
                    try {
                        show(document, api, id, allowProxy, { link(it) }, { failure() })
                    } catch (_: RuntimeException) {
                        release()
                        post { failure() }
                    }
                }
            },
            update = { it.search(find) },
            onRelease = { it.release() }
        )
    }
}

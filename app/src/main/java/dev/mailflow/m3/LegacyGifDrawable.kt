package dev.mailflow.m3

import android.graphics.Canvas
import androidx.core.graphics.withTranslation
import android.graphics.ColorFilter
import android.graphics.Movie
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.SystemClock

// API 26/27 fallback for animated GIFs. ImageDecoder animation starts at API 28; below that a
// bounded Movie-backed Drawable keeps the same pause/resume/zoom lifecycle. The GIF bytes still
// come only from already sniffed attachment images, and LegacyGifPolicy caps dimensions, frame
// count and estimated software memory before Movie.decodeByteArray runs.
internal class LegacyGifDrawable private constructor(
    private val movie: Movie,
    private val info: LegacyGifInfo
) : Drawable(), Animatable, Runnable {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val durationMs = (if (info.durationMs > 0) info.durationMs.toLong()
        else info.frames.toLong() * info.frameMs).coerceAtLeast(1L)
    private var running = false
    private var startedAt = 0L
    private var pausedAtMs = 0L
    private var scheduled = false

    override fun getIntrinsicWidth(): Int = info.width
    override fun getIntrinsicHeight(): Int = info.height

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty || info.width <= 0 || info.height <= 0) return
        val now = SystemClock.uptimeMillis()
        val time: Int
        if (running && isVisible) {
            if (startedAt == 0L) startedAt = now - pausedAtMs
            val elapsed = (now - startedAt).coerceAtLeast(0L)
            val current = (elapsed % durationMs).toInt()
            pausedAtMs = current.toLong()
            time = current
            scheduleNext(now)
        } else {
            time = pausedAtMs.coerceIn(0L, (durationMs - 1L).coerceAtLeast(0L)).toInt()
        }
        movie.setTime(time)
        canvas.withTranslation(bounds.left.toFloat(), bounds.top.toFloat()) {
            scale(bounds.width().toFloat() / info.width, bounds.height().toFloat() / info.height)
            movie.draw(this, 0f, 0f, paint)
        }
    }

    private fun scheduleNext(now: Long) {
        if (scheduled || !running || !isVisible || callback == null) return
        scheduled = true
        scheduleSelf(this, now + info.frameMs)
    }

    override fun run() {
        scheduled = false
        if (!running || !isVisible) return
        invalidateSelf()
    }

    private fun pauseClock() {
        if (running && isVisible && startedAt != 0L) {
            val elapsed = (SystemClock.uptimeMillis() - startedAt).coerceAtLeast(0L)
            pausedAtMs = elapsed % durationMs
        }
        startedAt = 0L
    }

    override fun start() {
        if (running) return
        running = true
        startedAt = if (isVisible) SystemClock.uptimeMillis() - pausedAtMs else 0L
        if (isVisible) invalidateSelf()
    }

    override fun stop() {
        pauseClock()
        running = false
        if (scheduled) {
            scheduled = false
            unscheduleSelf(this)
        }
        invalidateSelf()
    }

    override fun isRunning(): Boolean = running

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) {
            pauseClock()
            if (scheduled) {
                scheduled = false
                unscheduleSelf(this)
            }
        } else if (running) {
            if (restart) pausedAtMs = 0L
            startedAt = SystemClock.uptimeMillis() - pausedAtMs
            invalidateSelf()
        }
        return changed
    }

    override fun onBoundsChange(bounds: Rect) {
        invalidateSelf()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        fun decode(bytes: ByteArray): LegacyGifDrawable? {
            if (Build.VERSION.SDK_INT !in 26..27) return null
            val info = legacyGifInfo(bytes) ?: return null
            if (info.frames <= 1) return null
            val movie = runCatching { Movie.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
            val width = movie.width()
            val height = movie.height()
            if (width <= 0 || height <= 0 || width > LEGACY_GIF_MAX_DIMENSION || height > LEGACY_GIF_MAX_DIMENSION) return null
            if (!legacyGifMemoryOk(width, height, bytes.size)) return null
            return LegacyGifDrawable(movie, info)
        }
    }
}

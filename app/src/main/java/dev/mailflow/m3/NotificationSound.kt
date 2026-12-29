package dev.mailflow.m3

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.core.content.edit
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

internal const val MAX_CUSTOM_SOUND_BYTES = 2 * 1024 * 1024
private const val SOUND_SAMPLE_RATE = 44_100
private const val CUSTOM_SOUND_PREFS = "mailflow-notification-sound"

internal data class SoundOption(val id: String, val label: String, val description: String)

// Wire IDs remain unchanged for stored preferences and server sync. Visible names and
// descriptions are neutral Korean UI-effect labels (translated later with the shared
// pass): no brand names, instrument names, or musical-form names.
internal val builtInSoundOptions get() = listOf(
    SoundOption("tritone", tr("이중 저음 맥박"), tr("짧은 저음 맥박이 두 번 울리는 알림 신호")),
    SoundOption("marimba", tr("부드러운 두드림 세 번"), tr("부드러운 두드림이 세 번 이어지는 알림 신호")),
    SoundOption("xylophone", tr("밝은 딸깍 세 번"), tr("밝고 짧은 딸깍 소리가 세 번 나는 알림 신호")),
    SoundOption("belltower", tr("긴 저음 울림"), tr("낮은 울림이 길게 여운을 남기는 알림 신호")),
    SoundOption("vibraphone", tr("부드러운 긴 숨결"), tr("부드러운 바람 소리가 길게 퍼지는 알림 신호")),
    SoundOption("fanfare", tr("가벼운 톡 네 번"), tr("가벼운 톡 소리가 네 번 들리는 알림 신호")),
    SoundOption("windchimes", tr("높은 반짝임"), tr("높은 반짝임이 흩어져 들리는 알림 신호")),
    SoundOption("bamboo", tr("짧은 두드림 두 번"), tr("짧은 두드림이 두 번 들리는 알림 신호")),
    SoundOption("orchestra", tr("낮게 퍼지는 울림"), tr("낮고 넓은 울림이 천천히 퍼지는 알림 신호")),
    SoundOption("slack", tr("부드러운 짧은 팝"), tr("짧고 부드러운 팝 소리 한 번")),
    SoundOption("tweet", tr("짧은 바람 소리 세 번"), tr("짧은 바람 소리가 세 번 올라가는 알림 신호"))
)

internal val notificationSoundIds get() = listOf("none") + builtInSoundOptions.map { it.id } + "custom"

internal fun notificationSoundLabel(id: String): String = when (id) {
    "none" -> tr("없음")
    "custom" -> tr("사용자 지정")
    else -> builtInSoundOptions.firstOrNull { it.id == id }?.label ?: tr("알 수 없는 소리")
}

internal fun notificationSoundDescription(id: String): String = when (id) {
    "none" -> tr("소리 알림 없음")
    "custom" -> tr("직접 업로드한 오디오 파일")
    else -> builtInSoundOptions.firstOrNull { it.id == id }?.description.orEmpty()
}

// Missing preference uses the web default wire id (tritone); an unknown stored id falls
// back to the same id rather than playing an unexpected sound.
internal fun notificationSoundId(raw: String?): String {
    val value = raw?.trim().orEmpty()
    return when {
        value.isEmpty() -> "tritone"
        value in notificationSoundIds -> value
        else -> "tritone"
    }
}

private enum class Fx { PULSE, CLICK, KNOCK, SWELL, SWISH, SPARKLE, POP }

private data class FxEvent(
    val startMs: Int,
    val durationMs: Int,
    val effect: Fx,
    val gain: Double,
    val rising: Boolean = false
)

// Each built-in is an original, short UI texture made from filtered noise, clicks,
// soft pulses, or a single non-melodic glide. There are no note sequences, chords,
// recognisable tunes, recordings, or third-party audio assets.
private fun soundProgram(id: String): List<FxEvent>? = when (id) {
    "tritone" -> listOf(
        FxEvent(0, 90, Fx.PULSE, 0.45),
        FxEvent(145, 90, Fx.PULSE, 0.40)
    )
    "marimba" -> listOf(
        FxEvent(0, 70, Fx.KNOCK, 0.50),
        FxEvent(105, 70, Fx.KNOCK, 0.44),
        FxEvent(210, 70, Fx.KNOCK, 0.40)
    )
    "xylophone" -> listOf(
        FxEvent(0, 28, Fx.CLICK, 0.45),
        FxEvent(85, 28, Fx.CLICK, 0.40),
        FxEvent(170, 28, Fx.CLICK, 0.46)
    )
    "belltower" -> listOf(
        FxEvent(0, 480, Fx.SWELL, 0.38),
        FxEvent(0, 420, Fx.PULSE, 0.24)
    )
    "vibraphone" -> listOf(FxEvent(0, 360, Fx.SWISH, 0.40))
    "fanfare" -> listOf(
        FxEvent(0, 35, Fx.CLICK, 0.38),
        FxEvent(90, 35, Fx.CLICK, 0.34),
        FxEvent(180, 35, Fx.CLICK, 0.38),
        FxEvent(270, 35, Fx.CLICK, 0.34)
    )
    "windchimes" -> listOf(
        FxEvent(0, 30, Fx.SPARKLE, 0.38),
        FxEvent(65, 25, Fx.SPARKLE, 0.30),
        FxEvent(135, 35, Fx.SPARKLE, 0.36),
        FxEvent(205, 25, Fx.SPARKLE, 0.28),
        FxEvent(275, 30, Fx.SPARKLE, 0.34),
        FxEvent(335, 25, Fx.SPARKLE, 0.26)
    )
    "bamboo" -> listOf(
        FxEvent(0, 65, Fx.KNOCK, 0.52),
        FxEvent(200, 65, Fx.KNOCK, 0.48)
    )
    "orchestra" -> listOf(
        FxEvent(0, 460, Fx.SWELL, 0.40),
        FxEvent(0, 420, Fx.PULSE, 0.22)
    )
    "slack" -> listOf(FxEvent(0, 80, Fx.POP, 0.48))
    "tweet" -> listOf(
        FxEvent(0, 70, Fx.SWISH, 0.30, rising = true),
        FxEvent(115, 70, Fx.SWISH, 0.32, rising = true),
        FxEvent(230, 75, Fx.SWISH, 0.35, rising = true)
    )
    else -> null
}

private fun stableSeed(id: String, index: Int): Int {
    var hash = 0x1234abcd
    for (ch in id) hash = hash * 31 + ch.code
    return hash xor (index * 0x9e3779b9.toInt())
}

// Pure 16-bit mono PCM generator at 44.1 kHz. Every effect is under 500 ms, deterministic,
// and built from simple DSP primitives rather than musical notes.
internal fun synthesizeNotificationSound(id: String, sampleRate: Int = SOUND_SAMPLE_RATE): ShortArray? {
    val program = soundProgram(id) ?: return null
    if (program.isEmpty() || sampleRate <= 0) return null
    val totalMs = program.maxOf { it.startMs + it.durationMs }
    if (totalMs <= 0) return null
    val length = (totalMs.toLong() * sampleRate / 1000L).toInt()
    if (length <= 0) return null
    val mix = FloatArray(length)
    program.forEachIndexed { index, event ->
        if (event.durationMs <= 0 || event.gain <= 0.0) return@forEachIndexed
        val start = (event.startMs.toLong() * sampleRate / 1000L).toInt().coerceIn(0, length)
        val durationSamples = (event.durationMs.toLong() * sampleRate / 1000L).toInt()
            .coerceAtMost(length - start)
        if (durationSamples <= 0) return@forEachIndexed
        val durationSec = durationSamples.toDouble() / sampleRate
        var rng = stableSeed(id, index)
        var low = 0.0
        var slower = 0.0
        var phase = 0.0
        for (i in 0 until durationSamples) {
            rng = rng * 1664525 + 1013904223
            val noise = ((rng ushr 8).toDouble() / 0x7fffff) - 1.0
            val elapsed = i.toDouble() / sampleRate
            val progress = (elapsed / durationSec).coerceIn(0.0, 1.0)
            val sample = when (event.effect) {
                Fx.PULSE -> {
                    phase += 2.0 * PI * 112.0 / sampleRate
                    low += 0.08 * (noise - low)
                    val env = min(1.0, elapsed / 0.012) * exp(-4.6 * progress)
                    (sin(phase) * 0.82 + low * 0.5) * env
                }
                Fx.CLICK -> {
                    low += 0.35 * (noise - low)
                    val bright = noise - low
                    val env = min(1.0, elapsed / 0.0015) * exp(-7.0 * progress)
                    bright * env
                }
                Fx.KNOCK -> {
                    phase += 2.0 * PI * 145.0 / sampleRate
                    low += 0.12 * (noise - low)
                    val env = min(1.0, elapsed / 0.002) * exp(-5.2 * progress)
                    (low * 1.2 + sin(phase) * 0.55) * env
                }
                Fx.SWELL -> {
                    phase += 2.0 * PI * 72.0 / sampleRate
                    low += (0.025 + 0.02 * progress) * (noise - low)
                    val env = sin(PI * progress).pow(1.1)
                    (low * 1.4 + sin(phase) * 0.35) * env
                }
                Fx.SWISH -> {
                    val cutoff = if (event.rising) 0.04 + 0.22 * progress else 0.15 - 0.07 * progress
                    low += cutoff * (noise - low)
                    slower += (cutoff * 0.25) * (noise - slower)
                    val env = sin(PI * progress).pow(1.4)
                    (low - slower) * 1.6 * env
                }
                Fx.SPARKLE -> {
                    low += 0.4 * (noise - low)
                    val bright = noise - low
                    val env = min(1.0, elapsed / 0.001) * exp(-8.0 * progress)
                    bright * env
                }
                Fx.POP -> {
                    val hz = 220.0 - 110.0 * progress
                    phase += 2.0 * PI * hz / sampleRate
                    low += 0.18 * (noise - low)
                    val env = min(1.0, elapsed / 0.003) * exp(-5.5 * progress)
                    (sin(phase) * 0.7 + low * 0.6) * env
                }
            }
            mix[start + i] += (sample * event.gain).toFloat()
        }
    }
    val peak = mix.maxOfOrNull { kotlin.math.abs(it) } ?: 0f
    if (peak <= 0f) return null
    val scale = if (peak > 0.85f) 0.85f / peak else 1f
    return ShortArray(length) { index ->
        (mix[index] * scale * Short.MAX_VALUE.toFloat()).toInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    }
}

internal fun notificationSoundMillis(id: String): Int =
    soundProgram(id)?.maxOfOrNull { it.startMs + it.durationMs } ?: 0

internal fun withinCustomSoundLimit(size: Long): Boolean =
    size in 1..MAX_CUSTOM_SOUND_BYTES.toLong()

internal fun customSoundDisplayName(raw: String?): String =
    raw.orEmpty().trim()
        .map { if (it.isISOControl()) ' ' else it }
        .joinToString("").trim().take(120).ifBlank { "audio" }

internal fun customSoundExtension(displayName: String?): String {
    val name = displayName.orEmpty()
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.length - 1) return ""
    val extension = name.substring(dot + 1).lowercase()
    return if (extension.matches(Regex("[a-z0-9]{1,6}"))) ".$extension" else ""
}

// Zips the allowed extension with a caller-supplied unique token and never trusts the
// original filename as a path. Collisions are therefore impossible for a fresh token.
internal fun customSoundFileName(displayName: String?, token: String = UUID.randomUUID().toString()): String {
    val safeToken = token.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(64)
        .ifBlank { UUID.randomUUID().toString() }
    return "custom_$safeToken${customSoundExtension(displayName)}"
}

// Writes, validates and commits a new custom sound without touching an existing file
// before validation and preference commit both succeed. A failed import removes only
// its own temp/new file, leaving the previous selection intact.
internal fun installCustomSound(
    directory: File,
    fileName: String,
    bytes: ByteArray,
    validate: (File) -> Unit,
    commit: (File) -> Boolean
): File {
    require(withinCustomSoundLimit(bytes.size.toLong())) { tr("파일은 2MB 미만이어야 합니다.") }
    require(fileName.isNotBlank() && '/' !in fileName && '\\' !in fileName && !fileName.startsWith(".")) {
        tr("오디오 파일 이름이 올바르지 않습니다.")
    }
    if (!directory.isDirectory && !directory.mkdirs()) error(tr("오디오 파일을 저장하지 못했습니다."))
    val base = directory.canonicalFile
    val target = File(base, fileName)
    require(target.parentFile?.canonicalFile == base) { tr("오디오 파일 이름이 올바르지 않습니다.") }
    if (target.exists()) error(tr("같은 이름의 오디오 파일이 이미 있습니다."))
    val temp = File.createTempFile("custom-import-", ".tmp", base)
    try {
        temp.writeBytes(bytes)
        validate(temp)
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath())
        }
        val committed = try {
            commit(target)
        } catch (error: Exception) {
            target.delete()
            throw error
        }
        if (!committed) {
            target.delete()
            error(tr("알림음 설정을 저장하지 못했습니다."))
        }
        return target
    } finally {
        if (temp.exists()) temp.delete()
    }
}

// Local custom-sound storage. Uploads stay on this device (like the web's localStorage
// data URL); they are never sent to the server. The server preference only stores the
// selected id, which mirrors the web preference.
internal data class CustomSound(val name: String, val file: File)

internal object NotificationSoundStore {
    private fun prefs(context: Context) = context.getSharedPreferences(CUSTOM_SOUND_PREFS, Context.MODE_PRIVATE)
    private fun dir(context: Context) = File(context.filesDir, "notification-sound").apply { mkdirs() }

    fun custom(context: Context): CustomSound? {
        val p = prefs(context)
        val storedName = p.getString("name", null)?.takeIf { it.isNotBlank() } ?: return null
        val storedFile = p.getString("file", null)?.takeIf { it.isNotBlank() } ?: return null
        if ('/' in storedFile || '\\' in storedFile || storedFile.startsWith(".")) return null
        val base = dir(context).canonicalFile
        val file = runCatching { File(base, storedFile).canonicalFile }.getOrNull() ?: return null
        if (file.parentFile != base) return null
        return if (file.isFile && withinCustomSoundLimit(file.length())) CustomSound(storedName, file) else null
    }

    fun name(context: Context): String = custom(context)?.name.orEmpty()

    @Synchronized
    fun import(context: Context, uri: Uri): Result<CustomSound> = runCatching {
        val resolver = context.contentResolver
        var rawName: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) rawName = cursor.getString(index)
                }
            }
        }
        val displayName = customSoundDisplayName(rawName)
        val stream = resolver.openInputStream(uri) ?: error(tr("오디오 파일을 열지 못했습니다."))
        val bytes = stream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (output.size().toLong() + read > MAX_CUSTOM_SOUND_BYTES.toLong()) {
                    error(tr("파일은 2MB 미만이어야 합니다."))
                }
                output.write(buffer, 0, read)
            }
            output.toByteArray()
        }
        if (!withinCustomSoundLimit(bytes.size.toLong())) {
            error(if (bytes.isEmpty()) tr("빈 오디오 파일은 사용할 수 없습니다.") else tr("파일은 2MB 미만이어야 합니다."))
        }
        val directory = dir(context)
        val fileName = customSoundFileName(displayName, UUID.randomUUID().toString())
        val p = prefs(context)
        val previousName = p.getString("name", null)
        val previousFile = p.getString("file", null)
        val file = installCustomSound(
            directory = directory,
            fileName = fileName,
            bytes = bytes,
            validate = { candidate -> validatePlayable(candidate) },
            commit = { candidate ->
                val editor = p.edit()
                    .putString("name", displayName)
                    .putString("file", candidate.name)
                if (editor.commit()) {
                    true
                } else {
                    // SharedPreferencesImpl updates its in-memory map before the disk write.
                    // Restore the previous values when the synchronous commit fails.
                    p.edit(commit = true) {
                        if (previousName != null) putString("name", previousName) else remove("name")
                        if (previousFile != null) putString("file", previousFile) else remove("file")
                    }
                    false
                }
            }
        )
        // Only after the new file is committed do old files become garbage. Cleanup runs
        // inside the synchronized import and removes only the replaced selection/temp
        // files, never a file another import has just installed.
        val base = directory.canonicalFile
        directory.listFiles()?.forEach { other ->
            if (other.name == file.name) return@forEach
            val isPrevious = previousFile != null && other.name == previousFile
            val isTemp = other.name.endsWith(".tmp")
            if (!isPrevious && !isTemp) return@forEach
            val candidate = runCatching { other.canonicalFile }.getOrNull() ?: return@forEach
            if (candidate.parentFile == base && candidate.name != file.name) runCatching { candidate.delete() }
        }
        CustomSound(displayName, file)
    }

    // Reject corrupt, empty or oversized files before replacing the current selection.
    private fun validatePlayable(file: File) {
        if (!file.isFile || !withinCustomSoundLimit(file.length())) {
            throw IllegalArgumentException(tr("재생할 수 없는 오디오 파일입니다."))
        }
        val player = MediaPlayer()
        try {
            player.setDataSource(file.absolutePath)
            player.prepare()
            if (player.duration <= 0) throw IllegalStateException("empty duration")
        } catch (error: Exception) {
            throw IllegalArgumentException(tr("재생할 수 없는 오디오 파일입니다."), error)
        } finally {
            runCatching { player.release() }
        }
    }
}

// Foreground snackbar sound only. Background OS notifications keep using the Android
// notification channel, whose sound/vibration is controlled by the system settings.
internal object NotificationSoundPlayer {
    private val handler = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null
    private var media: MediaPlayer? = null
    private var release: Runnable? = null
    private val synthesized = mutableMapOf<String, ShortArray>()

    @Synchronized
    fun stop() {
        release?.let(handler::removeCallbacks)
        release = null
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
        runCatching { media?.stop() }
        runCatching { media?.release() }
        media = null
    }

    fun play(context: Context, soundId: String) {
        val id = notificationSoundId(soundId)
        if (id == "none") return
        stop()
        try {
            if (id == "custom") {
                val file = NotificationSoundStore.custom(context)?.file ?: return
                val player = MediaPlayer()
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                player.setOnCompletionListener { finished ->
                    synchronized(NotificationSoundPlayer) {
                        if (media === finished) { media = null; runCatching { finished.release() } }
                    }
                }
                player.setOnErrorListener { failed, _, _ ->
                    synchronized(NotificationSoundPlayer) {
                        if (media === failed) { media = null; runCatching { failed.release() } }
                    }
                    true
                }
                synchronized(NotificationSoundPlayer) { media = player }
                player.setDataSource(file.absolutePath)
                player.prepare()
                if (player.duration <= 0) throw IllegalStateException("Invalid audio duration")
                player.start()
                return
            }
            val samples = synchronized(NotificationSoundPlayer) {
                synthesized.getOrPut(id) { synthesizeNotificationSound(id) ?: ShortArray(0) }
            }
            if (samples.isEmpty()) return
            val audio = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SOUND_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            audio.write(samples, 0, samples.size)
            synchronized(NotificationSoundPlayer) { track = audio }
            audio.play()
            val duration = notificationSoundMillis(id).coerceAtLeast(50) + 150L
            val cleanup = Runnable {
                synchronized(NotificationSoundPlayer) {
                    if (track === audio) {
                        runCatching { audio.stop() }
                        runCatching { audio.release() }
                        track = null
                    }
                }
            }
            release = cleanup
            handler.postDelayed(cleanup, duration)
        } catch (_: Exception) {
            stop()
        }
    }
}

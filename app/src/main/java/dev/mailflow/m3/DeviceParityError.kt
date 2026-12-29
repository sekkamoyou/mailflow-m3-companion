package dev.mailflow.m3

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Process
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import java.util.IdentityHashMap
import kotlin.system.exitProcess

private const val DEVICE_ERROR_PREFS = "device-error"
private const val DEVICE_ERROR_KEY = "report"
private const val ERROR_FORMAT_LINE = "Format: 2"
internal const val DEVICE_ERROR_EXTRA = "dev.mailflow.m3.SHOW_ERROR"
private const val MAX_ERROR_REPORT = 12_000
private const val MAX_CAUSES = 5
private const val MAX_FRAMES_PER_CAUSE = 48
private const val MAX_TOTAL_FRAMES = 128

private val classNamePattern = Regex("""^(?:[A-Za-z_$][A-Za-z0-9_$]*\.)*[A-Za-z_$][A-Za-z0-9_$]*$""")
private val methodPattern = Regex("""^(?:<init>|<clinit>|[A-Za-z_$][A-Za-z0-9_$]*)$""")
private val filePattern = Regex("""^[A-Za-z0-9_$.-]+\.(?:kt|java)$""")
private val versionPattern = Regex("""^[A-Za-z0-9._+-]{1,40}$""")

// Legacy helper kept for scrubbing arbitrary diagnostic text previews. Crash reports are
// built only from the allowlisted pieces below and never include throwable messages.
private val errorSecrets = Regex(
    listOf(
        """[\w.+-]+@[\w-]+\.[\w.-]+""",
        """\b\d{1,3}(?:\.\d{1,3}){3}\b""",
        """\beyJ[\w-]+\.[\w-]+\.[\w-]+""",
        """\b[a-f0-9]{32,}\b""",
        """\b(?:bearer|basic)\s+[A-Za-z0-9._~+/=-]{4,}""",
        """\b(?:ghp|gho|ghu|ghs|ghr)_[A-Za-z0-9]{8,}""",
        """\bsk-[A-Za-z0-9_-]{8,}""",
        """\bxox[baprs]-[A-Za-z0-9-]{8,}""",
        """\bmfat_[A-Za-z0-9_-]{8,}""",
        """\b(?:password|passwd|token|secret|authorization|cookie|session|code|key)\s*[:=]\s*(?:(?:bearer|basic)\s+)?[^\s,;]+""",
        """\b(?:proxy-authorization)\s*:\s*(?:(?:bearer|basic)\s+)?[^\s,;]+""",
        """https?://[^\s)\]>"']+"""
    ).joinToString("|"),
    RegexOption.IGNORE_CASE
)

internal fun sanitizeDeviceError(raw: String): String =
    errorSecrets.replace(raw, "[redacted]").take(MAX_ERROR_REPORT)

private fun safeClassName(name: String?): String {
    val value = name.orEmpty()
    return if (value.length in 1..200 && classNamePattern.matches(value)) value else "java.lang.Throwable"
}

private fun safeVersion(value: String): String =
    value.takeIf { versionPattern.matches(it) } ?: "unknown"

private fun safeFrame(frame: StackTraceElement): String? {
    val type = safeClassNameOrNull(frame.className) ?: return null
    val method = frame.methodName?.takeIf { it.length <= 128 && methodPattern.matches(it) } ?: return null
    val file = frame.fileName?.takeIf { filePattern.matches(it) }
    val line = frame.lineNumber
    val location = when {
        file != null && line > 0 -> "$file:$line"
        file != null -> file
        else -> "Unknown Source"
    }
    return "  at $type.$method($location)"
}

private fun safeClassNameOrNull(name: String?): String? {
    val value = name.orEmpty()
    return value.takeIf { it.length in 1..200 && classNamePattern.matches(it) }
}

// Only allowlisted throwable class names, file/line frame information (bounded cause chain),
// app version and Android SDK are recorded. Exception messages, thread names and arbitrary
// stackTraceToString text may contain mail content or secrets and are deliberately omitted.
internal fun deviceErrorReport(error: Throwable, threadName: String, version: String, sdk: Int): String {
    val lines = mutableListOf<String>()
    lines += "MailFlow error: ${safeClassName(error.javaClass.name)}"
    lines += "App: MailFlow M3 ${safeVersion(version)} (Android SDK ${sdk.coerceAtLeast(0)})"
    lines += ERROR_FORMAT_LINE
    val seen = IdentityHashMap<Throwable, Boolean>()
    var current: Throwable? = error
    var depth = 0
    var frames = 0
    while (current != null && depth < MAX_CAUSES && seen.put(current, true) == null) {
        if (depth > 0) lines += "Caused by: ${safeClassName(current.javaClass.name)}"
        var added = 0
        for (frame in current.stackTrace) {
            if (added >= MAX_FRAMES_PER_CAUSE || frames >= MAX_TOTAL_FRAMES) break
            val safe = safeFrame(frame) ?: continue
            lines += safe
            added++
            frames++
        }
        current = current.cause
        depth++
    }
    if (current != null) lines += "Caused by: ... (truncated)"
    return lines.joinToString("\n").take(MAX_ERROR_REPORT)
}

internal fun storeDeviceError(context: Context, report: String) {
    context.applicationContext.getSharedPreferences(DEVICE_ERROR_PREFS, Context.MODE_PRIVATE)
        .edit(commit = true) { putString(DEVICE_ERROR_KEY, report.take(MAX_ERROR_REPORT)) }
}

internal fun storedDeviceError(context: Context): String? {
    val prefs = context.applicationContext.getSharedPreferences(DEVICE_ERROR_PREFS, Context.MODE_PRIVATE)
    val report = prefs.getString(DEVICE_ERROR_KEY, null) ?: return null
    val lines = report.lines()
    val valid = lines.size >= 3 &&
        lines[0].startsWith("MailFlow error: ") &&
        classNamePattern.matches(lines[0].removePrefix("MailFlow error: ")) &&
        lines[1].startsWith("App: MailFlow M3 ") &&
        lines[2] == ERROR_FORMAT_LINE &&
        report.length <= MAX_ERROR_REPORT
    if (!valid) {
        prefs.edit(commit = true) { remove(DEVICE_ERROR_KEY) }
        return null
    }
    return report
}

internal fun clearDeviceError(context: Context) {
    context.applicationContext.getSharedPreferences(DEVICE_ERROR_PREFS, Context.MODE_PRIVATE)
        .edit(commit = true) { remove(DEVICE_ERROR_KEY) }
}

private val errorHandlerLock = Any()
private var errorHandlerInstalled = false

internal fun installDeviceErrorHandler(context: Context) {
    val app = context.applicationContext
    synchronized(errorHandlerLock) {
        if (errorHandlerInstalled) return
        errorHandlerInstalled = true
    }
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    fun fallback(thread: Thread, error: Throwable) {
        if (previous != null) previous.uncaughtException(thread, error)
        else {
            error.printStackTrace()
            Process.killProcess(Process.myPid())
            exitProcess(1)
        }
    }
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        // If the recovery screen itself fails, do not loop through it forever.
        if (storedDeviceError(app) != null) {
            fallback(thread, error)
        } else {
            val storedAndLaunched = runCatching {
                val report = deviceErrorReport(error, thread.name, BuildConfig.VERSION_NAME, android.os.Build.VERSION.SDK_INT)
                storeDeviceError(app, report)
                val intent = Intent(app, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(DEVICE_ERROR_EXTRA, true)
                }
                app.startActivity(intent)
            }.isSuccess
            if (storedAndLaunched) {
                Process.killProcess(Process.myPid())
                exitProcess(10)
            }
            fallback(thread, error)
        }
    }
}

@Composable
internal fun DeviceErrorScreen(report: String, onRestart: () -> Unit) {
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    val summary = report.lineSequence().firstOrNull()?.removePrefix("MailFlow error: ").orEmpty()
        .ifBlank { tr("알 수 없는 오류") }
    val dark = isSystemInDarkTheme()
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(
                Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        tr("MailFlow에 오류가 발생해 중단되었습니다"),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        tr("앱을 다시 시작하세요. 문제가 계속되면 아래 오류 상세를 복사해 개발자에게 전달하세요."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest
                    ) {
                        SelectionContainer {
                            Text(
                                summary,
                                Modifier.padding(12.dp),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onRestart,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(tr("앱 다시 시작")) }
                        OutlinedButton(
                            onClick = {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                if (clipboard != null) {
                                    try {
                                        clipboard.setPrimaryClip(
                                            ClipData.newPlainText(tr("MailFlow 오류 상세"), report)
                                        )
                                        copied = true
                                    } catch (_: RuntimeException) {
                                        copied = false
                                    }
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(if (copied) tr("복사됨") else tr("오류 상세 복사")) }
                    }
                    Text(
                        tr("복사한 내용에는 이메일 주소와 토큰 같은 민감한 정보가 제거된 오류 유형과 위치 정보만 포함됩니다."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

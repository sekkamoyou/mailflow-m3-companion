package dev.mailflow.m3

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.Inet6Address
import java.net.InetAddress

// A public-looking name may resolve to a LAN address only on the user's Wi-Fi.
// Keep the original HTTPS origin for OkHttp, TLS verification and cookie scoping.
internal suspend fun needsLocalServerPermission(
    origin: String,
    sdk: Int,
    granted: Boolean,
    lookup: (String) -> List<InetAddress> = Dns.SYSTEM::lookup
): Boolean {
    if (sdk < 37 || granted) return false
    val host = origin.toHttpUrl().host
    // Android gates mDNS resolution itself. Do not look up a .local name first.
    if (host.trimEnd('.').endsWith(".local")) return true
    return withContext(Dispatchers.IO) {
        lookup(host).any { ip ->
            ip.isSiteLocalAddress || ip.isLinkLocalAddress ||
                (ip is Inet6Address && (ip.address[0].toInt() and 0xfe) == 0xfc)
        }
    }
}

private fun localServerPermissionMessage() =
    tr("로컬 서버에 연결하려면 앱 권한에서 ‘근처 기기’를 허용한 뒤 다시 시도하세요.")

// Main-thread state owned by MailViewModel. Overlapping policy and sign-in requests
// share a single system dialog, even when a fold or rotation recreates the activity.
internal class LocalServerAccess {
    var launchPending by mutableStateOf(false)
        private set
    var denied by mutableStateOf(false)
        private set
    private var result: CompletableDeferred<Boolean>? = null
    private var waiters = 0

    fun clearDenial() { denied = false }

    suspend fun ensure(context: Context, origin: String) {
        if (Build.VERSION.SDK_INT < 37) return
        fun granted() = context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED
        if (!needsLocalServerPermission(origin, Build.VERSION.SDK_INT, granted()) || granted()) return
        check(awaitPermission()) { localServerPermissionMessage() }
    }

    internal suspend fun awaitPermission(): Boolean {
        val answer = result ?: CompletableDeferred<Boolean>().also {
            result = it
            launchPending = true
        }
        waiters++
        try {
            return answer.await().also { denied = !it }
        } finally {
            // If the address changed before the UI launched, drop the obsolete prompt.
            // An already launched dialog must keep its result slot until it returns.
            if (--waiters == 0 && launchPending && result === answer) {
                launchPending = false
                result = null
            }
        }
    }

    fun launched() { launchPending = false }

    fun complete(granted: Boolean) {
        val answer = result
        result = null
        launchPending = false
        answer?.complete(granted)
    }
}

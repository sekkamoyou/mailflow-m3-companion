package dev.mailflow.m3

import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.app.job.JobWorkItem
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

internal const val PUSH_INFO_ID = 210

class MailPushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) =
        PushTransport.endpoint(applicationContext, instance, endpoint)

    override fun onRegistrationFailed(reason: FailedReason, instance: String) =
        PushTransport.failed(applicationContext, instance, disconnected = false,
            retryable = reason == FailedReason.INTERNAL_ERROR || reason == FailedReason.NETWORK)

    override fun onTempUnavailable(instance: String) =
        PushTransport.failed(applicationContext, instance, disconnected = true)

    override fun onUnregistered(instance: String) =
        PushTransport.failed(applicationContext, instance, disconnected = true)

    override fun onMessage(message: PushMessage, instance: String) {
        val context = applicationContext
        val slot = PushTransport.slot(context, instance) ?: return
        if (!PushTransport.active(context, slot)) return
        when (val payload = parsePushPayload(message.content, message.decrypted) ?: return) {
            is PushPayload.Test -> if (PushTransport.receivedTest(context, slot, payload.nonce)) {
                postPushInfo(context, slot)
            }
            is PushPayload.Read -> PushDelivery.read(context, slot, payload.ids)
            else -> MailPushJob.enqueue(context, instance, message.content)
        }
    }
}

// Use the same slot check as mail actions. Only an ID validated by the app can navigate.
internal fun postPushInfo(context: Context, slot: String, scheduledId: String? = null) {
    if (!PushTransport.active(context, slot)) return
    ensureNotificationChannels(context)
    val target = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    if (scheduledId != null) {
        if (!isScheduledId(scheduledId)) return
        target.setAction(OPEN_ALERT).addCategory("scheduled.$scheduledId")
            .putExtra("session", slot).putExtra("id", scheduledId).putExtra("scheduled", true)
    }
    val pending = PendingIntent.getActivity(context, 0, target,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val text = if (scheduledId == null) tr("테스트 알림을 받았습니다.") else tr("예약 메일의 발송 상태를 확인하세요.")
    val notification = NotificationCompat.Builder(context, ACTION_CHANNEL)
        .setSmallIcon(R.drawable.notification_mail)
        .setContentTitle("MailFlow M3").setContentText(text)
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setContentIntent(pending).setAutoCancel(true).build()
    try {
        context.notifications.notify(scheduledId ?: "push-test", PUSH_INFO_ID, notification)
    } catch (_: SecurityException) { /* Permission was revoked between check and post. */ }
}

// A cold process may be reclaimed once the connector returns. Queue network work with
// Android. Jobs are not persisted, and each item is checked against the current registration.
class MailPushJob : JobService() {
    companion object {
        private const val JOB = 6141
        private const val FALLBACK = 6142
        private val immediate = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        internal fun enqueue(context: Context, instance: String, bytes: ByteArray) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val intent = Intent().putExtra("instance", instance).putExtra("content", bytes)
            fun queue(expedited: Boolean): Boolean = runCatching {
                val builder = JobInfo.Builder(if (expedited) JOB else FALLBACK,
                    ComponentName(context, MailPushJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                if (Build.VERSION.SDK_INT >= 31 && expedited) builder.setExpedited(true)
                else builder.setOverrideDeadline(0)
                scheduler.enqueue(builder.build(), JobWorkItem(intent)) == JobScheduler.RESULT_SUCCESS
            }.getOrDefault(false)
            if (Build.VERSION.SDK_INT >= 31 && queue(true)) return
            if (!queue(false)) immediate.launch { process(context, intent) }
        }

        private suspend fun process(app: Context, intent: Intent): Boolean {
            val instance = intent.getStringExtra("instance") ?: return true
            val slot = PushTransport.slot(app, instance) ?: return true
            if (!PushTransport.active(app, slot)) return true
            val bytes = intent.getByteArrayExtra("content") ?: return true
            // Only the non-exported connector service enqueues authenticated messages.
            val payload = parsePushPayload(bytes, true) ?: return true
            val api = PushTransport.client(app, slot) ?: return true
            fun current() = PushTransport.active(app, slot) && PushTransport.slot(app, instance) == slot
            return try {
                when (payload) {
                    is PushPayload.NewMail -> {
                        val rows = resolvePushRows(api, payload) ?: return true
                        if (current() && rows.isNotEmpty()) {
                            PushDelivery.show(app, api, slot, rows, rows.size, payload.unreadCount, payload.incomplete)
                        } else if (current()) PushDelivery.reconcile(app, slot)
                    }
                    is PushPayload.Scheduled -> {
                        val user = (api.request("GET", "/auth/me") as JSONObject).getJSONObject("user")
                        if (current() && !user.optBoolean("locked") &&
                            user.id == app.alerts.getString("owner", null)?.substringAfter('\n')) {
                            postPushInfo(app, slot, payload.id)
                        }
                    }
                    else -> Unit
                }
                true
            } catch (e: CancellationException) { throw e }
            catch (e: ApiError) { e.status < 500 && e.status != 429 }
            catch (_: Exception) { false }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val queues = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        queues[params.jobId] = scope.launch {
            try {
                while (isActive) {
                    val item = params.dequeueWork() ?: break
                    val done = withTimeoutOrNull(25000) { process(applicationContext, item.intent) } == true
                    if (!done && item.deliveryCount < 3) {
                        jobFinished(params, true)
                        break
                    }
                    params.completeWork(item)
                }
            } finally {
                if (queues[params.jobId] === coroutineContext[Job]) queues.remove(params.jobId)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        queues.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

internal suspend fun resolvePushRows(api: MailApi, payload: PushPayload.NewMail): List<IncomingMail>? {
    if (payload.legacyFolders == null && payload.rows.isEmpty()) {
        val response = api.request("POST", "/auth/push/android-details",
            json("ids" to JSONArray(payload.ids))) as? JSONObject ?: return null
        return pushDetailRows(payload.ids, response)
    }
    // Servers predating session-scoped subscriptions send the browser format.
    // Confirm unread state on the authenticated server before displaying a delayed preview.
    val candidates = payload.rows.ifEmpty {
        payload.legacyFolders.orEmpty().map { (id, folder) -> IncomingMail(id, folder, "", "", null) }
    }
    if (candidates.isEmpty()) return emptyList()
    val request = JSONArray(candidates.map { json("id" to it.id, "folder" to it.folder) })
    val response = api.request("POST", "/mail/messages/still-new", json("messages" to request)) as? JSONObject ?: return null
    val valid = stillNewOutcome(payload.ids.toSet(), response) ?: return null
    return candidates.filter { it.id in valid.stillNew }
}

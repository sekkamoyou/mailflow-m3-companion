package dev.mailflow.m3

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal class GtdIndex {
    private var job: Job? = null
    var labels by mutableStateOf(emptyMap<String, List<String>>())
        private set
    var info by mutableStateOf(emptyMap<String, GtdMetadata>())
        private set

    fun clear() {
        job?.cancel()
        labels = emptyMap()
        info = emptyMap()
    }

    fun reload(mail: Mailbox) {
        if (!mail.pluginActive("gtd") ||
            !gtdRowMetadataVisible(mail.query.folder, mail.query.search)) return clear()
        job?.cancel()
        // gtdBatches deduplicates ids per account, so inline thread children and their
        // parent rows never produce duplicate ids in the same metadata request.
        val batches = gtdBatches(mail.accounts, mail.messages + mail.inlineMessages)
        if (batches.isEmpty()) return clear()
        val visible = batches.flatMap { it.ids }.toSet()
        val previousLabels = labels
        val previousInfo = info
        labels = labels.filterKeys { it in visible }
        info = info.filterKeys { it in visible }
        job = mail.scope.launch {
            val next = mutableMapOf<String, List<String>>()
            val nextInfo = mutableMapOf<String, GtdMetadata>()
            for (batch in batches) {
                try {
                    val data = mail.api.request("POST", "/gtd/metadata", batch.payload()) as JSONObject
                    ensureActive()
                    for (id in batch.ids) {
                        val meta = gtdMetadataFor(data, id)
                        val states = meta?.states ?: gtdMetadataStates(data, id)
                        if (states.isNotEmpty()) {
                            next[id] = states
                            if (meta != null) nextInfo[id] = meta
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: ApiError) {
                    if (e.status == 401 || e.status == 423) return@launch
                    for (id in batch.ids) {
                        previousLabels[id]?.let { next[id] = it }
                        previousInfo[id]?.let { nextInfo[id] = it }
                    }
                } catch (_: Exception) {
                    // Keep the last known chips for this batch instead of blanking them.
                    for (id in batch.ids) {
                        previousLabels[id]?.let { next[id] = it }
                        previousInfo[id]?.let { nextInfo[id] = it }
                    }
                }
            }
            ensureActive()
            labels = next
            info = nextInfo
        }
    }
}

internal fun gtdIndicatorText(indicator: GtdIndicator, ageLabels: Boolean): String =
    if (ageLabels) indicator.label else (gtdNames[indicator.state] ?: indicator.state)

@Composable
internal fun gtdIndicatorColors(state: String, stale: Boolean): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    if (stale) return scheme.onErrorContainer to scheme.errorContainer
    // MailFlow M3 tokens.css uses fixed task colors in both palette modes.
    val dark = scheme.surface.luminance() < .35f
    return when (state) {
        "todo" -> if (dark) Color(0xffa0caff) to Color(0xff004a77) else Color(0xff00639b) to Color(0xffd0e6ff)
        "watch" -> if (dark) Color(0xffe5c45c) to Color(0xff574500) else Color(0xff735c00) to Color(0xffffe17f)
        "delegated" -> scheme.secondary to scheme.secondaryContainer
        "reference" -> scheme.primary to scheme.primaryContainer
        "someday" -> scheme.onSurfaceVariant to scheme.surfaceContainerHighest
        else -> scheme.primary to scheme.primaryContainer
    }
}

@Composable
internal fun GtdIndicatorsRow(meta: GtdMetadata, modifier: Modifier = Modifier, ageLabels: Boolean = true) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    val indicators = gtdIndicators(meta, now)
    if (indicators.isEmpty()) return
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        indicators.forEach { indicator ->
            val (fg, bg) = gtdIndicatorColors(indicator.state, indicator.stale)
            Surface(shape = MaterialTheme.shapes.small, color = bg) {
                Text(
                    gtdIndicatorText(indicator, ageLabels),
                    Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        .semantics { contentDescription = indicator.description },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = fg
                )
            }
        }
    }
}

@Composable
fun GtdLabels(mail: Mailbox, row: JSONObject) {
    val states = mail.gtdIndex.labels[row.id] ?: return
    if (!mail.pluginActive("gtd") || !gtdRowMetadataVisible(mail.query.folder, mail.query.search)) return
    if (mail.accounts.none { it.id == row.str("account_id") && it.gtdActive }) return
    val meta = mail.gtdIndex.info[row.id] ?: GtdMetadata(states, emptyMap(), row.str("date"))
    GtdIndicatorsRow(meta, Modifier.padding(top = 4.dp))
}

/** Header/sender-card badges for an opened message or conversation card (GT-033). */
@Composable
internal fun GtdMessageHeader(mail: Mailbox, row: JSONObject, modifier: Modifier = Modifier) {
    val accountId = row.str("account_id")
    val account = mail.accounts.firstOrNull { it.id == accountId }
    val active = mail.pluginActive("gtd") && account != null && account.gtdActive
    var meta by remember(row.id, active) { mutableStateOf(if (active) mail.gtdIndex.info[row.id] else null) }
    LaunchedEffect(row.id, active, mail.gtdRevision, GtdOpenTracker.revision) {
        if (!active) {
            meta = null
            return@LaunchedEffect
        }
        mail.gtdIndex.info[row.id]?.let {
            meta = it
            return@LaunchedEffect
        }
        val states = mail.gtdIndex.labels[row.id]
        if (states != null) {
            meta = GtdMetadata(states, emptyMap(), row.str("date"))
            return@LaunchedEffect
        }
        try {
            val data = mail.api.request("POST", "/gtd/metadata",
                json("accountId" to accountId, "messageIds" to JSONArray().put(row.id))) as JSONObject
            meta = gtdMetadataFor(data, row.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            meta = null
        }
    }
    meta?.let { GtdIndicatorsRow(it, modifier, ageLabels = false) }
}

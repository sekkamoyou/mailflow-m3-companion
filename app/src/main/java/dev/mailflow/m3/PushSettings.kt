package dev.mailflow.m3

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

internal fun m3PushHasExternalProvider(providers: Map<String, String>, embeddedPackage: String): Boolean =
    providers.keys.any { it.isNotBlank() && it != embeddedPackage }

internal fun m3PushProviderChoiceVisible(
    mode: PushMode,
    providers: Map<String, String>,
    embeddedPackage: String
): Boolean = mode != PushMode.DIRECT && m3PushHasExternalProvider(providers, embeddedPackage)

internal fun m3PushShowsDirectConnection(state: PushState): Boolean =
    state == PushState.FALLBACK || state == PushState.DIRECT

internal fun m3PushShowRetry(state: PushState, error: String): Boolean =
    state == PushState.ERROR || state == PushState.FALLBACK ||
        (state == PushState.READY && error.isNotBlank())

internal fun m3PushModeLabel(mode: PushMode): String = when (mode) {
    PushMode.AUTO -> tr("자동 (권장)")
    PushMode.PUSH -> tr("푸시만 사용")
    PushMode.DIRECT -> tr("직접 WebSocket 연결")
}

internal fun m3PushModeDescription(mode: PushMode): String = when (mode) {
    PushMode.AUTO -> tr("가능하면 푸시를 사용합니다. Google Play 서비스가 있으면 Web Push로 받고, 설치된 UnifiedPush 배포자를 선택할 수 있습니다. 푸시를 사용할 수 없거나 등록에 실패하면 직접 WebSocket 연결로 전환합니다.")
    PushMode.PUSH -> tr("푸시로만 메일을 받습니다. Google Play 서비스가 있으면 Web Push를 사용하고, 설치된 UnifiedPush 배포자를 선택할 수 있습니다. 푸시를 사용할 수 없으면 알림을 받지 못합니다.")
    PushMode.DIRECT -> tr("MailFlow 서버에 직접 WebSocket으로 연결합니다. 앱이 닫혀 있어도 연결을 유지하도록 상태 알림이 표시되며 배터리 사용량이 늘 수 있습니다.")
}

internal fun m3PushStatusText(state: PushState, error: String): String = when (state) {
    PushState.OFF -> tr("푸시 알림을 준비하는 중…")
    PushState.REGISTERING -> tr("푸시 서비스에 등록하는 중…")
    PushState.READY -> tr("푸시 알림을 수신할 준비가 됐습니다.")
    PushState.FALLBACK -> tr("푸시를 사용할 수 없어 직접 연결로 전환했습니다.")
    PushState.DIRECT -> tr("직접 WebSocket 연결을 사용 중입니다.")
    PushState.ERROR -> error.ifBlank { tr("푸시 알림을 설정하지 못했습니다.") }
}

internal fun m3NotificationStatusText(
    demo: Boolean,
    permitted: Boolean,
    enabled: Boolean,
    connection: String,
    state: PushState,
    pushError: String
): String = when {
    demo || !permitted || !enabled -> m3NoticeLiveStatus(demo, permitted, enabled, connection)
    m3PushShowsDirectConnection(state) -> connection.ifBlank { tr("메일 서버에 연결하는 중") }
    else -> m3PushStatusText(state, pushError)
}

internal fun m3PushDetailError(state: PushState, error: String, status: String): String =
    if (state == PushState.DIRECT) "" else error.takeIf { it.isNotBlank() && it != status }.orEmpty()

internal fun m3PushTestIsError(status: String): Boolean =
    status == tr("테스트 알림을 받지 못했습니다.") ||
        status == tr("테스트 알림은 최신 컴패니언 서버에서 지원됩니다.")

internal fun m3PushTestIsSuccess(status: String): Boolean =
    status == tr("테스트 알림을 받았습니다.")

@Composable
internal fun PushSettingsSection(mail: Mailbox) {
    val context = LocalContext.current
    val state = PushTransport.state
    val error = PushTransport.error
    val testStatus = PushTransport.testStatus
    val testing = PushTransport.testing
    val providerName = PushTransport.provider
    val legacy = PushTransport.legacy
    var mode by remember(context) { mutableStateOf(PushTransport.mode(context)) }
    var selected by remember(context) { mutableStateOf(PushTransport.selected(context)) }
    var providers by remember(context) { mutableStateOf(PushTransport.providers(context)) }
    LifecycleResumeEffect(mail) {
        mode = PushTransport.mode(context)
        selected = PushTransport.selected(context)
        providers = PushTransport.providers(context)
        onPauseOrDispose { }
    }
    val status = m3PushStatusText(state, error)
    val detailError = m3PushDetailError(state, error, status)
    val providerChoice = m3PushProviderChoiceVisible(mode, providers, context.packageName) ||
        (mode != PushMode.DIRECT && selected.isNotEmpty())

    Column(Modifier.fillMaxWidth()) {
        Text(
            tr("알림 전달 방식"),
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            PushMode.entries.forEach { option ->
                val checked = option == mode
                ListItem(
                    modifier = Modifier.fillMaxWidth().selectable(
                        selected = checked,
                        onClick = {
                            if (!checked) {
                                mode = option
                                PushTransport.setMode(context, mail, option)
                            }
                        },
                        role = Role.RadioButton
                    ),
                    leadingContent = { RadioButton(checked, null) },
                    content = { Text(m3PushModeLabel(option)) },
                    supportingContent = { Text(m3PushModeDescription(option)) }
                )
            }
        }
        Text(
            tr("푸시 구독 정보가 MailFlow 서버에 저장되고, 새 메일 알림은 선택한 푸시 서비스(Google Play 서비스의 Web Push 또는 설치된 UnifiedPush 배포자)를 통해 전달됩니다. 알림 표시에는 Android 알림 권한이 필요합니다."),
            Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            tr("자동 모드는 푸시를 사용할 수 없거나 등록에 실패하면 직접 WebSocket 연결로 전환합니다. 직접 연결은 앱이 닫혀 있어도 상태 알림을 표시하며 배터리를 더 사용할 수 있습니다."),
            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (providerChoice) {
            Text(
                tr("푸시 서비스 제공자"),
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                val options = listOf("" to tr("자동 선택")) + providers.toList()
                options.forEach { (id, label) ->
                    val checked = selected == id
                    ListItem(
                        modifier = Modifier.fillMaxWidth().selectable(
                            selected = checked,
                            onClick = {
                                if (!checked) {
                                    PushTransport.select(context, mail, id)
                                    selected = PushTransport.selected(context)
                                }
                            },
                            role = Role.RadioButton
                        ),
                        leadingContent = { RadioButton(checked, null) },
                        content = { Text(label) }
                    )
                }
            }
        }
        if (m3PushShowsDirectConnection(state)) {
            Text(
                status,
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (state == PushState.OFF) return@Column
        if (providerName.isNotBlank() && state in setOf(PushState.REGISTERING, PushState.READY)) {
            Text(
                tr("푸시 서비스: {1}", providerName),
                Modifier.padding(horizontal = 20.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (detailError.isNotBlank()) {
            Text(
                detailError,
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (legacy) {
            Text(
                tr("이 서버는 기존 웹 푸시 형식을 사용합니다."),
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (m3PushShowRetry(state, error)) {
                OutlinedButton(
                    onClick = { PushTransport.retry(context, mail) },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(tr("다시 시도"))
                }
            }
            OutlinedButton(
                onClick = { PushTransport.test(context, mail) },
                modifier = Modifier.heightIn(min = 48.dp),
                enabled = !testing && state == PushState.READY && !legacy
            ) {
                Text(tr("테스트 알림 보내기"))
            }
        }
        if (testStatus.isNotBlank()) {
            Text(
                testStatus,
                Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    m3PushTestIsError(testStatus) -> MaterialTheme.colorScheme.error
                    m3PushTestIsSuccess(testStatus) -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

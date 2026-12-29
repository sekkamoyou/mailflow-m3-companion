package dev.mailflow.m3

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import java.util.UUID

// Pure mirror of AdminPanel.jsx:save: keep only complete, trimmed, bounded custom actions and
// let an explicitly emptied list stay empty instead of reseeding defaults.
internal fun normalizeAssistantActionDrafts(items: List<AssistantAction>): List<AssistantAction> =
    items.mapNotNull { action ->
        val label = action.label.trim().take(AI_ACTION_LABEL_MAX)
        val prompt = action.prompt.trim().take(AI_ACTION_PROMPT_MAX)
        if (label.isEmpty() || prompt.isEmpty()) null else AssistantAction(action.id, label, prompt)
    }.take(AI_ACTIONS_MAX)

internal fun newAssistantActionDraft(): AssistantAction =
    AssistantAction(UUID.randomUUID().toString(), "", "")

internal fun saveAssistantActions(mail: Mailbox, items: List<AssistantAction>) {
    val clean = normalizeAssistantActionDrafts(items)
    mail.savePrefs(json("aiActions" to JSONArray(clean.map { it.jsonValue() })))
}

@Composable
internal fun M3AssistantActionsTab(mail: Mailbox) {
    M3AssistantActionsEditor(
        initial = assistantActions(mail.prefs),
        enabled = !mail.updatingPrefs,
        onSave = { saveAssistantActions(mail, it) }
    )
}

// Inline editor from the M3 web AI actions tab: edits save on focus loss, delete removes the
// action immediately, and Add appends a blank draft that is only persisted once it is complete.
@Composable
internal fun M3AssistantActionsEditor(
    initial: List<AssistantAction>,
    enabled: Boolean = true,
    onSave: (List<AssistantAction>) -> Unit,
    modifier: Modifier = Modifier
) {
    var drafts by remember { mutableStateOf(initial) }
    var dirty by remember { mutableStateOf(false) }

    fun update(id: String, change: (AssistantAction) -> AssistantAction) {
        drafts = drafts.map { if (it.id == id) change(it) else it }
        dirty = true
    }

    fun commit() {
        val clean = normalizeAssistantActionDrafts(drafts)
        onSave(clean)
        dirty = false
        drafts = drafts.map { action ->
            if (action.label.isBlank() || action.prompt.isBlank()) action
            else action.copy(
                label = action.label.trim().take(AI_ACTION_LABEL_MAX),
                prompt = action.prompt.trim().take(AI_ACTION_PROMPT_MAX)
            )
        }.take(AI_ACTIONS_MAX)
    }

    // Leaving the tab while a field still has focus must save the same way a blur does.
    val latestEnabled by rememberUpdatedState(enabled)
    DisposableEffect(Unit) {
        onDispose {
            if (dirty && latestEnabled) onSave(normalizeAssistantActionDrafts(drafts))
        }
    }

    LazyColumn(
        modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        item {
            ToolInfo(tr("메일 도구에서 실행할 작업입니다. 맞춤 작업은 인용문을 포함한 본문을 읽을 수 있습니다."))
        }
        items(drafts, key = { it.id }) { action ->
            Surface(
                Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BlurCommitField(
                            value = action.label,
                            onValueChange = { value -> update(action.id) { it.copy(label = value.take(AI_ACTION_LABEL_MAX)) } },
                            label = tr("작업 이름"),
                            enabled = enabled,
                            singleLine = true,
                            onBlur = ::commit,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                val next = drafts.filterNot { it.id == action.id }
                                drafts = next
                                dirty = false
                                onSave(normalizeAssistantActionDrafts(next))
                            },
                            enabled = enabled,
                            modifier = Modifier.heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp)
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, null)
                            Spacer(Modifier.width(4.dp))
                            Text(tr("삭제"))
                        }
                    }
                    BlurCommitField(
                        value = action.prompt,
                        onValueChange = { value -> update(action.id) { it.copy(prompt = value.take(AI_ACTION_PROMPT_MAX)) } },
                        label = tr("AI 지시문"),
                        enabled = enabled,
                        singleLine = false,
                        minLines = 3,
                        onBlur = ::commit,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        item {
            Column(Modifier.fillMaxWidth()) {
                FilledTonalButton(
                    onClick = { if (drafts.size < AI_ACTIONS_MAX) drafts = drafts + newAssistantActionDraft() },
                    enabled = enabled && drafts.size < AI_ACTIONS_MAX,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Outlined.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text(tr("작업 추가"))
                }
                Text(
                    tr("{1} / {2} 작업", drafts.size, AI_ACTIONS_MAX),
                    Modifier.padding(start = 4.dp, top = 4.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BlurCommitField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    singleLine: Boolean,
    onBlur: () -> Unit,
    modifier: Modifier = Modifier,
    minLines: Int = 1
) {
    var focused by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.onFocusChanged { state ->
            if (focused && !state.isFocused) onBlur()
            focused = state.isFocused
        },
        enabled = enabled,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = minLines
    )
}

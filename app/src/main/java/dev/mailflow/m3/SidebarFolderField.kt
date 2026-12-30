package dev.mailflow.m3

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

// MailScreen handles bare keys before the focused child. Use the same guard as MailSearch
// while editing inline, otherwise typing e.g. "e" can archive a message.
@Composable
internal fun Modifier.sidebarTyping(mail: Mailbox): Modifier {
    val focused = remember(mail) { booleanArrayOf(false) }
    DisposableEffect(mail) {
        onDispose { if (focused[0]) mail.searchFieldFocused = false }
    }
    return onFocusChanged {
        if (focused[0] != it.isFocused) {
            focused[0] = it.isFocused
            mail.searchFieldFocused = it.isFocused
        }
    }
}

@Composable
internal fun SidebarFolderField(
    mail: Mailbox,
    label: String, value: String, onValueChange: (String) -> Unit,
    busy: Boolean, error: String, confirmEnabled: Boolean,
    onCancel: () -> Unit, onConfirm: () -> Unit
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    BackHandler { if (!busy) onCancel() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        OutlinedTextField(
            value, onValueChange,
            modifier = Modifier.fillMaxWidth().focusRequester(focus).sidebarTyping(mail).onPreviewKeyEvent {
                if (it.key == Key.Escape && it.type == KeyEventType.KeyDown && !busy) {
                    onCancel()
                    true
                } else false
            },
            label = { Text(label) },
            enabled = !busy, singleLine = true, isError = error.isNotBlank(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { if (confirmEnabled) onConfirm() })
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onCancel, enabled = !busy) { Text(tr("취소")) }
            TextButton(onClick = onConfirm, enabled = confirmEnabled) { Text(tr("확인")) }
        }
    }
}

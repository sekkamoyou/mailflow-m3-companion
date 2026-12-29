@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DirectoryBar(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) {
    BackHandler(onBack = back)
    TopAppBar(
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, tr("뒤로")) }
        },
        actions = actions
    )
}

// Both account and contact editors keep changes local until explicitly saved.
@Composable
internal fun DirectoryEditor(
    title: String,
    dirty: Boolean,
    close: () -> Unit,
    onChanged: () -> Unit,
    save: (suspend () -> Unit)?,
    delete: (suspend () -> Unit)? = null,
    deleteLabel: String = tr("연락처 삭제"),
    deleteDetail: String = tr("이 연락처가 서버 주소록에서 삭제됩니다."),
    saveLabel: String = tr("저장"),
    saveEnabled: Boolean = true,
    allowUnchangedSave: Boolean = false,
    content: @Composable ColumnScope.(Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    fun commit(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try {
                action()
                onChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                busy = false
            }
        }
    }

    Scaffold(topBar = {
        DirectoryBar(title, back = { if (!busy) { if (dirty) discard = true else close() } }) {
            if (delete != null) {
                IconButton(onClick = { deleting = true }, enabled = !busy) {
                    Icon(Icons.Outlined.Delete, deleteLabel)
                }
            }
            if (save != null) TextButton({ commit(save) }, enabled = (dirty || allowUnchangedSave) && !busy && saveEnabled) { Text(saveLabel) }
        }
    }) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (error.isNotEmpty()) Text(error, Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) { content(!busy && save != null) }
        }
    }
    if (discard || deleting) {
        val dismiss = { deleting = false; discard = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (deleting) deleteLabel else tr("변경 사항을 버릴까요?")) },
            text = { Text(if (deleting) deleteDetail else tr("저장하지 않은 내용은 사라집니다.")) },
            confirmButton = {
                TextButton(onClick = {
                    if (deleting && delete != null) commit(delete) else close()
                    dismiss()
                }) { Text(if (deleting) tr("삭제") else tr("버리기"), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(tr("취소")) } }
        )
    }
}

@Composable
internal fun DirectoryField(
    label: String, value: String, enabled: Boolean,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit
) {
    if (keyboard == KeyboardType.Password || keyboard == KeyboardType.NumberPassword) {
        // A memory-only state avoids persisting secrets to the saved-instance bundle.
        val state = remember { TextFieldState(value) }
        var visible by remember { mutableStateOf(false) }
        val latestValue by rememberUpdatedState(value)
        val update by rememberUpdatedState(onChange)
        LaunchedEffect(state) {
            snapshotFlow { state.text.toString() }.collect { text -> if (text != latestValue) update(text) }
        }
        LaunchedEffect(value) {
            if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
        }
        OutlinedSecureTextField(
            state = state, enabled = enabled, modifier = modifier.fillMaxWidth(), label = { Text(label) },
            textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            trailingIcon = {
                val toggleLabel = if (visible) tr("비밀번호 숨기기") else tr("비밀번호 보기")
                IconButton(
                    { visible = !visible }, enabled = enabled,
                    modifier = Modifier.semantics { contentDescription = toggleLabel }
                ) {
                    Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null)
                }
            },
            inputTransformation = if (keyboard == KeyboardType.NumberPassword) InputTransformation {
                if (length > 6 || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false)
        )
        return
    }
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier.fillMaxWidth(), label = { Text(label) },
        singleLine = true, readOnly = !enabled,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false)
    )
}

@Composable
internal fun DirectorySection(label: String, modifier: Modifier = Modifier) {
    Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 8.dp))
}

@Composable
internal fun DirectoryAction(label: String, icon: ImageVector, enabled: Boolean = true,
                             description: String = "", onClick: () -> Unit) {
    ListItem(
        content = { Text(label) },
        supportingContent = if (description.isBlank()) null else { { Text(description) } },
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        enabled = enabled, onClick = onClick
    )
}

@Composable
internal fun DirectorySwitch(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
        Switch(checked, null, enabled = enabled)
    }
}

@Composable
internal fun DirectoryChoice(label: String, current: String, choices: Map<String, String>,
                             enabled: Boolean = true, select: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedCard(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text((choices[current] ?: current).ifBlank { tr("선택") }, style = MaterialTheme.typography.bodyLarge)
                }
                Icon(Icons.Outlined.ArrowDropDown, null)
            }
        }
        DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            choices.forEach { (key, title) ->
                DropdownMenuItem(text = { Text(title) },
                    leadingIcon = { RadioButton(current == key, null) },
                    onClick = { expanded = false; select(key) })
            }
        }
    }
}

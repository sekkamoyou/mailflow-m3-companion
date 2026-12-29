@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.mailflow.m3

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType

// A secret input with its own reveal button, matching PasswordInput on the web.
@Composable
internal fun AuthSecretField(
    label: String, value: String, enabled: Boolean,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Password,
    onChange: (String) -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    val state = remember { TextFieldState(value) }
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
            IconButton(onClick = { visible = !visible }, enabled = enabled) {
                Icon(if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    if (visible) tr("입력 내용 숨기기") else tr("입력 내용 표시"))
            }
        },
        inputTransformation = if (keyboard == KeyboardType.NumberPassword) InputTransformation {
            if (length > 6 || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
        } else null,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false)
    )
}

@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class
)

package dev.mailflow.m3

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

// Mirrors material/auth.css and LoginPage.jsx sizing: below 600px the page starts at the top
// with 16px side padding and 24px card padding; from 600px it is centered in a 440px column
// with 24px page padding and 32px card padding.
internal data class AuthLayoutSpec(
    val compact: Boolean,
    val outerHorizontalDp: Int,
    val outerVerticalDp: Int,
    val cardPaddingDp: Int,
    val topAligned: Boolean
)

internal const val AUTH_COMPACT_BREAKPOINT_DP = 600
internal const val AUTH_CARD_MAX_WIDTH_DP = 440
internal const val AUTH_BRAND_GAP_DP = 48
internal const val AUTH_CARD_CORNER_DP = 28
internal const val AUTH_FIELD_CORNER_DP = 4
internal const val AUTH_PRIMARY_HEIGHT_DP = 56
internal const val AUTH_SECONDARY_HEIGHT_DP = 40
internal const val AUTH_PROVIDER_CORNER_DP = 8

internal fun authLayoutSpec(widthDp: Float): AuthLayoutSpec =
    if (widthDp < AUTH_COMPACT_BREAKPOINT_DP)
        AuthLayoutSpec(compact = true, outerHorizontalDp = 16, outerVerticalDp = 24, cardPaddingDp = 24, topAligned = true)
    else
        AuthLayoutSpec(compact = false, outerHorizontalDp = 24, outerVerticalDp = 24, cardPaddingDp = 32, topAligned = false)

@Composable
internal fun M3AuthBrand(name: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        MailFlowMark(Modifier.size(44.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            name,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Medium
            ),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
internal fun M3AuthCard(compact: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(AUTH_CARD_CORNER_DP.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier.padding(if (compact) 24.dp else 32.dp),
            verticalArrangement = Arrangement.Top,
            content = content
        )
    }
}

@Composable
internal fun M3AuthHeading(title: String, icon: ImageVector? = null) {
    val titleStyle = MaterialTheme.typography.bodyLarge.copy(
        fontSize = 16.sp, lineHeight = 32.sp, fontWeight = FontWeight.Medium
    )
    if (icon == null) {
        Text(title, style = titleStyle, color = MaterialTheme.colorScheme.onSurface)
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                Modifier.size(36.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
                }
            }
            Text(title, style = titleStyle, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
internal fun M3AuthDescription(text: String, modifier: Modifier = Modifier, center: Boolean = false) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = if (center) TextAlign.Center else TextAlign.Start
    )
}

@Composable
internal fun M3AuthError(text: String, modifier: Modifier = Modifier) {
    Surface(
        Modifier.fillMaxWidth().then(modifier),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer
        )
    }
}

@Composable
internal fun M3AuthNotice(text: String, modifier: Modifier = Modifier) {
    Surface(
        Modifier.fillMaxWidth().then(modifier),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
internal fun M3AuthDivider(label: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f))
        Text(
            label,
            Modifier.padding(horizontal = 10.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider(Modifier.weight(1f))
    }
}

@Composable
private fun AuthInlineButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    icon: ImageVector? = null
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
        OutlinedButton(
            onClick,
            Modifier.fillMaxWidth().heightIn(min = AUTH_SECONDARY_HEIGHT_DP.dp),
            enabled = enabled,
            shape = RoundedCornerShape(AUTH_PROVIDER_CORNER_DP.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface
            ),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
        ) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
internal fun M3AuthProviderButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    AuthInlineButton(label, enabled, onClick, Icons.AutoMirrored.Outlined.Login)
}

@Composable
internal fun M3AuthBrowserButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    AuthInlineButton(label, enabled, onClick, Icons.AutoMirrored.Outlined.Login)
}

@Composable
internal fun M3AuthPrimaryButton(
    label: String,
    loading: Boolean,
    loadingLabel: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = ButtonDefaults.buttonColors(
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    )
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides AUTH_PRIMARY_HEIGHT_DP.dp) {
        Button(
            onClick,
            modifier.padding(vertical = 4.dp).fillMaxWidth().heightIn(min = AUTH_PRIMARY_HEIGHT_DP.dp).testTag("m3-auth-primary"),
            enabled = enabled,
            shape = RoundedCornerShape(AUTH_CARD_CORNER_DP.dp),
            colors = colors,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 0.dp)
        ) {
            Text(
                if (loading) loadingLabel else label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }
}

@Composable
internal fun M3AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    placeholder: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    imeAction: ImeAction = ImeAction.Done,
    onAction: () -> Unit = {},
    trailingIcon: (@Composable () -> Unit)? = null
) {
    Column(Modifier.fillMaxWidth()) {
        AuthFieldLabel(label)
        OutlinedTextField(
            value, onValueChange, modifier.fillMaxWidth(),
            enabled = enabled,
            placeholder = if (placeholder != null) {
                { Text(placeholder, style = MaterialTheme.typography.bodyLarge) }
            } else null,
            trailingIcon = trailingIcon,
            isError = isError,
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.5.sp),
            keyboardOptions = keyboardOptions,
            keyboardActions = KeyboardActions(onDone = { if (imeAction == ImeAction.Done) onAction() }),
            shape = RoundedCornerShape(4.dp),
            colors = authInputColors()
        )
    }
}

@Composable
internal fun AuthFieldLabel(label: String) {
    Text(
        label,
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        lineHeight = 20.sp
    )
}

@Composable
internal fun authInputColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
    focusedTextColor = MaterialTheme.colorScheme.onSurface,
    unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
    errorTextColor = MaterialTheme.colorScheme.onSurface,
    disabledTextColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    disabledContainerColor = MaterialTheme.colorScheme.surface,
    errorContainerColor = MaterialTheme.colorScheme.surface,
    cursorColor = MaterialTheme.colorScheme.primary,
    errorCursorColor = MaterialTheme.colorScheme.error,
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.outline,
    disabledBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
    errorBorderColor = MaterialTheme.colorScheme.error,
    focusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unfocusedPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant,
    disabledPlaceholderColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
)

@Composable
internal fun M3AuthPasswordField(
    state: TextFieldState,
    label: String,
    enabled: Boolean,
    visible: Boolean,
    toggle: () -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    lockedPin: Boolean = false,
    imeAction: ImeAction = ImeAction.Done,
    onAction: () -> Unit = {}
) {
    Column(modifier.fillMaxWidth()) {
        AuthFieldLabel(label)
        OutlinedSecureTextField(
            state, Modifier.fillMaxWidth(), enabled = enabled,
            textStyle = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.5.sp),
            textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            trailingIcon = {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                    IconButton(toggle, enabled = enabled, modifier = Modifier.size(40.dp)) {
                        Icon(
                            if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            if (visible) tr("입력 내용 숨기기") else tr("입력 내용 표시"),
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            inputTransformation = if (lockedPin) InputTransformation {
                if (length > AUTH_PIN_MAX_LENGTH || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
            } else null,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                keyboardType = if (lockedPin) KeyboardType.NumberPassword else KeyboardType.Password,
                imeAction = imeAction
            ),
            onKeyboardAction = { if (imeAction == ImeAction.Done) onAction() else it() },
            isError = isError,
            shape = RoundedCornerShape(AUTH_FIELD_CORNER_DP.dp),
            colors = authInputColors(),
            contentPadding = PaddingValues(start = 16.dp, end = 52.dp, top = 12.dp, bottom = 12.dp)
        )
    }
}

@Composable
internal fun M3AuthSecretField(
    label: String,
    value: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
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
    Column(modifier.fillMaxWidth()) {
        AuthFieldLabel(label)
        OutlinedSecureTextField(
            state = state, enabled = enabled, modifier = Modifier.fillMaxWidth(),
            textStyle = MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.5.sp),
            textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
            trailingIcon = {
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                    IconButton(onClick = { visible = !visible }, enabled = enabled, modifier = Modifier.size(40.dp)) {
                        Icon(
                            if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            if (visible) tr("입력 내용 숨기기") else tr("입력 내용 표시"),
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            inputTransformation = if (keyboard == KeyboardType.NumberPassword) InputTransformation {
                if (length > 6 || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
            isError = isError,
            shape = RoundedCornerShape(AUTH_FIELD_CORNER_DP.dp),
            colors = authInputColors(),
            contentPadding = PaddingValues(start = 16.dp, end = 52.dp, top = 12.dp, bottom = 12.dp)
        )
    }
}

@Composable
internal fun M3AuthServerField(
    value: String,
    enabled: Boolean,
    loading: Boolean,
    onChange: (String) -> Unit,
    onCheck: () -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false
) {
    M3AuthTextField(
        value = value,
        onValueChange = onChange,
        label = tr("서버 주소"),
        modifier = modifier,
        enabled = enabled,
        isError = isError,
        placeholder = "https://mail.example.com",
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
        trailingIcon = {
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
                IconButton(onCheck, enabled = enabled && value.isNotBlank(), modifier = Modifier.size(40.dp)) {
                    Icon(
                        Icons.Outlined.Sync, tr("서버 로그인 설정 확인"), Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    )
}

@Composable
internal fun M3AuthCodeField(
    value: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = tr("인증 코드")
) {
    OutlinedTextField(
        value, { onChange(authCodeInput(it)) }, modifier.fillMaxWidth().semantics { contentDescription = label },
        enabled = enabled, singleLine = true,
        placeholder = { Text("000000", style = MaterialTheme.typography.titleLarge) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        textStyle = MaterialTheme.typography.titleLarge.copy(
            textAlign = TextAlign.Center, letterSpacing = 0.3.em, fontWeight = FontWeight.Medium
        ),
        shape = RoundedCornerShape(AUTH_FIELD_CORNER_DP.dp),
        colors = authInputColors()
    )
}

@Composable
internal fun M3AuthFooterToggle(
    prompt: String,
    action: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.Center
    ) {
        Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Text(
                prompt.trim(),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
            TextButton(
                onClick,
                Modifier.heightIn(min = 40.dp),
                enabled = enabled,
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                Text(action, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

@Composable
internal fun M3AuthTextButton(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
        TextButton(
            onClick,
            modifier.heightIn(min = 40.dp),
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun M3AuthBackLink(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
        TextButton(
            onClick,
            modifier.heightIn(min = 40.dp),
            enabled = enabled,
            contentPadding = PaddingValues(horizontal = 12.dp)
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

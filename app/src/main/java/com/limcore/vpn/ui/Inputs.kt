package com.limcore.vpn.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.MonoFamily

/**
 * The app's text field: a filled, rounded box without the Material outline; a label above,
 * a thin accent border while focused, red when [isError].
 */
@Composable
fun LimTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    singleLine: Boolean = true,
    mono: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    isError: Boolean = false,
    supportingText: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    minHeight: Dp = 52.dp,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val border by animateColorAsState(
        when {
            isError -> colors.error
            focused -> colors.primary.copy(alpha = 0.6f)
            else -> colors.surfaceContainerHighest
        },
        label = "border",
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (label != null) {
            Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            enabled = enabled,
            interactionSource = interaction,
            textStyle = TextStyle(
                fontSize = if (mono) 14.sp else 16.sp,
                lineHeight = if (mono) 20.sp else 22.sp,
                fontFamily = if (mono) MonoFamily else null,
                color = if (enabled) colors.onSurface else colors.onSurfaceVariant,
            ),
            visualTransformation = if (keyboardType == KeyboardType.Password) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            cursorBrush = SolidColor(colors.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = keyboardType == KeyboardType.Text && !mono,
                keyboardType = keyboardType,
            ),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { field ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = minHeight)
                        .background(colors.surfaceContainerHigh, RoundedCornerShape(16.dp))
                        .border(1.dp, border, RoundedCornerShape(16.dp))
                        .padding(start = if (leading != null) 8.dp else 16.dp, end = if (trailing != null) 4.dp else 16.dp),
                    verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                ) {
                    leading?.invoke()
                    Box(
                        Modifier
                            .weight(1f)
                            .padding(vertical = 14.dp),
                    ) {
                        if (value.text.isEmpty() && placeholder != null) {
                            Text(
                                placeholder,
                                fontSize = if (mono) 14.sp else 16.sp,
                                fontFamily = if (mono) MonoFamily else null,
                                color = colors.onSurfaceVariant,
                                overflow = TextOverflow.Ellipsis,
                                maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                            )
                        }
                        field()
                    }
                    trailing?.invoke()
                }
            },
        )
        if (supportingText != null) {
            Text(
                supportingText,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = if (isError) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

/** [LimTextField] for plain strings. */
@Composable
fun LimTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    singleLine: Boolean = true,
    mono: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    isError: Boolean = false,
    supportingText: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    minHeight: Dp = 52.dp,
    enabled: Boolean = true,
) {
    // Keeps the cursor where the user put it while the text comes from outside.
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = field.copy(text = value, selection = TextRange(value.length))
    LimTextField(
        value = field,
        onValueChange = {
            field = it
            if (it.text != value) onValueChange(it.text)
        },
        modifier = modifier,
        label = label,
        placeholder = placeholder,
        singleLine = singleLine,
        mono = mono,
        keyboardType = keyboardType,
        isError = isError,
        supportingText = supportingText,
        leading = leading,
        trailing = trailing,
        minHeight = minHeight,
        enabled = enabled,
    )
}

/** A clear (×) button for a field's trailing slot. */
@Composable
fun ClearButton(onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Icon(LucideIcons.X, stringResource(R.string.clear), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A rounded card with a title, one [LimTextField] focused with the keyboard up, optional
 * [extra] actions under it, and Cancel / a filled confirm button.
 */
@Composable
fun InputDialog(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    confirmLabel: String,
    cancelLabel: String,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    confirmEnabled: Boolean = true,
    multiline: Boolean = false,
    mono: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    extra: (@Composable RowScope.() -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (field.text != value) field = field.copy(text = value, selection = TextRange(value.length))
    LaunchedEffect(Unit) { focus.requestFocus() }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 16.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.padding(top = 16.dp))
                LimTextField(
                    value = field,
                    onValueChange = {
                        field = it
                        if (it.text != value) onValueChange(it.text)
                    },
                    placeholder = placeholder,
                    singleLine = !multiline,
                    mono = mono,
                    keyboardType = keyboardType,
                    isError = isError,
                    supportingText = supportingText,
                    trailing = if (!multiline && value.isNotEmpty()) ({ ClearButton { onValueChange("") } }) else null,
                    minHeight = if (multiline) 140.dp else 52.dp,
                    modifier = Modifier
                        .focusRequester(focus)
                        .then(if (multiline) Modifier.heightIn(max = 360.dp) else Modifier),
                )
                if (extra != null) {
                    Row(Modifier.padding(top = 4.dp), content = extra)
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    TextButton(onClick = onDismiss) { Text(cancelLabel) }
                    Button(onClick = onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
                }
            }
        }
    }
}

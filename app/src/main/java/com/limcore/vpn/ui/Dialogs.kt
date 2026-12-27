package com.limcore.vpn.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.limcore.vpn.R

/** A dialog with one text field; [multiline] for pasting links or JSON. */
@Composable
fun TextInputDialog(
    title: Int,
    label: Int,
    multiline: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: String = "",
    confirmLabel: Int = R.string.add,
    validation: ((String) -> Int?)? = null,
    allowEmpty: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    trimForValidation: Boolean = true,
) {
    var text by if (keyboardType == KeyboardType.Password) {
        remember { mutableStateOf(initial) }
    } else {
        rememberSaveable { mutableStateOf(initial) }
    }
    val error = validation?.invoke(if (trimForValidation) text.trim() else text)
    InputDialog(
        title = stringResource(title),
        value = text,
        onValueChange = { text = it },
        onConfirm = { onConfirm(text) },
        onDismiss = onDismiss,
        confirmLabel = stringResource(confirmLabel),
        cancelLabel = stringResource(R.string.cancel),
        placeholder = stringResource(label),
        keyboardType = keyboardType,
        confirmEnabled = (allowEmpty || text.isNotBlank()) && error == null,
        isError = error != null && text.isNotBlank(),
        supportingText = error?.takeIf { text.isNotBlank() }?.let { stringResource(it) },
        multiline = multiline,
        mono = multiline,
    )
}

@Composable
fun ClockDialog(minutes: Int, onSettings: () -> Unit, onNever: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.clock_title)) },
        text = { Text(stringResource(R.string.clock_text, minutes)) },
        confirmButton = { TextButton(onClick = onSettings) { Text(stringResource(R.string.clock_settings)) } },
        dismissButton = {
            Row {
                TextButton(onClick = onNever) { Text(stringResource(R.string.clock_never)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.clock_close)) }
            }
        },
    )
}

@Composable
fun ConfirmDialog(
    title: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    text: String? = null,
    confirmLabel: Int = R.string.delete,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = text?.let { { Text(it) } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(confirmLabel)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

package com.limcore.vpn.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The last run crashed and error reports are set to "Ask": send this one, always, or not. */
@Composable
fun CrashReportDialog(onSend: () -> Unit, onAlways: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text(stringResource(R.string.crash_ask_title)) },
        text = { Text(stringResource(R.string.crash_ask_text)) },
        confirmButton = { TextButton(onClick = onSend) { Text(stringResource(R.string.crash_ask_send)) } },
        dismissButton = {
            Row {
                TextButton(onClick = onDecline) { Text(stringResource(R.string.crash_ask_no)) }
                TextButton(onClick = onAlways) { Text(stringResource(R.string.crash_ask_always)) }
            }
        },
    )
}

/**
 * Sends the logs to the developer: the user adds a note, [send] (blocking, run on IO) returns
 * the code for support, shown with a copy button.
 */
@Composable
fun SendLogsDialog(send: (note: String) -> String, onCopy: (String) -> Unit, onDismiss: () -> Unit) {
    var note by rememberSaveable { mutableStateOf("") }
    var sending by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf<String?>(null) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val done = code
    when {
        done != null -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.logs_sent_title)) },
            text = {
                Column {
                    Text(done, fontFamily = MonoFamily, fontSize = 28.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.logs_sent_text))
                }
            },
            confirmButton = { TextButton(onClick = { onCopy(done) }) { Text(stringResource(R.string.copy)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_close)) } },
        )
        sending -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.logs_send_title)) },
            text = { LinearProgressIndicator() },
            confirmButton = {},
        )
        else -> InputDialog(
            title = stringResource(R.string.logs_send_title),
            value = note,
            onValueChange = { note = it },
            onConfirm = {
                sending = true
                error = null
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { send(note) } }
                        .onSuccess { code = it }
                        .onFailure { error = it.message ?: it.toString() }
                    sending = false
                }
            },
            onDismiss = onDismiss,
            confirmLabel = stringResource(R.string.logs_send_confirm),
            cancelLabel = stringResource(R.string.cancel),
            placeholder = stringResource(R.string.logs_send_note),
            supportingText = error?.let { stringResource(R.string.logs_send_failed, it) } ?: stringResource(R.string.logs_send_text),
            isError = error != null,
            multiline = true,
        )
    }
}

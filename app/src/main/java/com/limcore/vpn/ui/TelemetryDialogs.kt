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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.MonoFamily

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

@Composable
fun SendLogsDialog(state: HomeViewModel.Report, onCopy: (String) -> Unit, onDismiss: () -> Unit) {
    val done = state.code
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
        state.error == null -> AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.logs_send_title)) },
            text = { LinearProgressIndicator() },
            confirmButton = {},
        )
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.logs_send_title)) },
            text = { Text(stringResource(R.string.logs_send_failed, state.error)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_close)) } },
        )
    }
}

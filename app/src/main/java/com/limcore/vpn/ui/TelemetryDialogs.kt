package com.limcore.vpn.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.limcore.vpn.telemetry.ReportProblem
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
            text = {
                Column {
                    if (state.total == 0) {
                        Text(stringResource(R.string.logs_preparing))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        Text(stringResource(R.string.logs_progress, state.sent, state.total))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { state.sent.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
        else -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.logs_send_failed)) },
            text = {
                val explanation = when (state.error) {
                    ReportProblem.DISABLED -> stringResource(R.string.logs_disabled)
                    ReportProblem.OFFLINE -> stringResource(R.string.logs_offline)
                    ReportProblem.RATE_LIMIT -> stringResource(R.string.logs_rate_limit)
                    ReportProblem.BAD_RESPONSE -> stringResource(R.string.logs_bad_response)
                    ReportProblem.TOO_LARGE -> stringResource(R.string.logs_too_large)
                    ReportProblem.INCOMPLETE -> stringResource(R.string.logs_incomplete)
                    ReportProblem.SERVER -> stringResource(R.string.logs_server_error, state.status ?: 0)
                }
                Text(explanation)
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.crash_close)) } },
        )
    }
}

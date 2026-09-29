package com.limcore.vpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.limcore.vpn.R
import com.limcore.vpn.data.UpdateApk
import com.limcore.vpn.data.UpdateManifest
import com.limcore.vpn.data.UpdateState

/**
 * A new version: its notes and size, then the download progress. The system asks to
 * confirm the install itself.
 */
@Composable
fun UpdateDialog(
    state: UpdateState,
    onUpdate: (UpdateManifest, UpdateApk) -> Unit,
    onLater: () -> Unit,
    onSkip: (UpdateManifest) -> Unit,
) {
    val (manifest, apk) = when (state) {
        is UpdateState.Available -> state.manifest to state.apk
        is UpdateState.Downloading -> state.manifest to state.apk
        is UpdateState.Installing -> state.manifest to state.apk
        is UpdateState.Failed -> (state.manifest ?: return) to (state.apk ?: return)
        else -> return
    }
    val busy = state is UpdateState.Downloading || state is UpdateState.Installing
    val language = LocalConfiguration.current.locales[0].language
    AlertDialog(
        onDismissRequest = { if (!busy) onLater() },
        properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy),
        title = { Text(stringResource(R.string.update_title, manifest.versionName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val notes = manifest.notesFor(language)
                if (notes.isNotBlank()) {
                    Text(
                        notes,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
                when (state) {
                    is UpdateState.Downloading -> {
                        LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                        Text(
                            stringResource(R.string.update_downloading, (state.progress * 100).toInt()),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    is UpdateState.Installing -> {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(stringResource(R.string.update_installing), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    is UpdateState.Failed -> Text(
                        stringResource(R.string.update_failed, state.message),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                    else -> if (apk.size > 0) {
                        Text(
                            stringResource(R.string.update_size, formatBytes(apk.size)),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (!busy) {
                TextButton(onClick = { onUpdate(manifest, apk) }) { Text(stringResource(R.string.update_install)) }
            }
        },
        dismissButton = {
            if (!busy) {
                Row {
                    TextButton(onClick = { onSkip(manifest) }) { Text(stringResource(R.string.update_skip)) }
                    TextButton(onClick = onLater) { Text(stringResource(R.string.update_later)) }
                }
            }
        },
    )
}

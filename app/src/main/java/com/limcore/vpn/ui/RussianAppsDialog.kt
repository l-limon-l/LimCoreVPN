package com.limcore.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSuggestion
import com.limcore.vpn.data.RussianApps
import com.limcore.vpn.ui.theme.MonoFamily
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Asks before sending anything and shows exactly which apps go to the form. [forced] (on
 * start) can't be dismissed by tapping outside: the user picks Send or No, thanks.
 */
@Composable
fun RussianAppsDialog(
    apps: List<AppSuggestion>,
    russianApps: RussianApps,
    scope: CoroutineScope,
    onMessage: (String) -> Unit,
    forced: Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { if (!forced) onClose() },
        properties = DialogProperties(dismissOnBackPress = !forced, dismissOnClickOutside = !forced),
        title = { Text(stringResource(R.string.suggest_russian_apps_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(pluralStringResource(R.plurals.suggest_russian_apps_text, apps.size, apps.size))
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(apps, key = { it.packageName }) { app ->
                        Column {
                            Text(app.label, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                app.packageName,
                                fontFamily = MonoFamily,
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onClose()
                scope.launch {
                    val sent = russianApps.send(apps)
                    onMessage(context.getString(if (sent > 0) R.string.russian_apps_sent else R.string.russian_apps_send_failed))
                }
            }) { Text(stringResource(R.string.send)) }
        },
        dismissButton = {
            TextButton(onClick = {
                russianApps.markSuggested(apps)
                onClose()
            }) { Text(stringResource(R.string.no_thanks)) }
        },
    )
}

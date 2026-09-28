package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AutoConnectType
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.SubscriptionFetcher
import com.limcore.vpn.data.SubscriptionUpdater
import com.limcore.vpn.ui.TextInputDialog
import kotlin.math.roundToInt

/** Happ's Settings → Subscriptions: rules for every subscription that doesn't set its own. */
@Composable
fun SubscriptionSettingsScreen(settings: AppSettings, onBack: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val autoUpdate by settings.subscriptionAutoUpdate.state.collectAsStateWithLifecycle()
    val interval by settings.subscriptionIntervalHours.state.collectAsStateWithLifecycle()
    val notifications by settings.subscriptionUpdateNotifications.state.collectAsStateWithLifecycle()
    val onStart by settings.subscriptionUpdateOnStart.state.collectAsStateWithLifecycle()
    val pingOnOpen by settings.pingOnOpen.state.collectAsStateWithLifecycle()
    val connectOnOpen by settings.connectOnOpen.state.collectAsStateWithLifecycle()
    val connectTo by settings.connectTo.state.collectAsStateWithLifecycle()
    val rejectDuplicates by settings.rejectDuplicates.state.collectAsStateWithLifecycle()
    val collapse by settings.subscriptionsCollapse.state.collectAsStateWithLifecycle()
    val sendHwid by settings.subscriptionSendHwid.state.collectAsStateWithLifecycle()
    val timeout by settings.subscriptionTimeoutSeconds.state.collectAsStateWithLifecycle()
    val sort by settings.subscriptionSort.state.collectAsStateWithLifecycle()
    var editInterval by remember { mutableStateOf(false) }
    val copied = stringResource(R.string.copied)
    val invalid = stringResource(R.string.invalid_value)

    SettingsPage(stringResource(R.string.subscriptions), onBack) {
        SectionTitle(stringResource(R.string.sub_groups))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sub_auto_update), autoUpdate) {
                settings.subscriptionAutoUpdate.set(it)
                SubscriptionUpdater.schedule(context)
            }
            ValueRow(
                stringResource(R.string.sub_interval),
                if (interval == 0) stringResource(R.string.sub_interval_provider) else interval.toString(),
            ) { editInterval = true }
            SwitchRow(stringResource(R.string.sub_update_notifications), notifications) {
                settings.subscriptionUpdateNotifications.set(it)
            }
        }
        HintText(stringResource(R.string.sub_interval_hint_happ))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sub_update_on_open), onStart) { settings.subscriptionUpdateOnStart.set(it) }
            SwitchRow(stringResource(R.string.sub_ping_on_open), pingOnOpen) { settings.pingOnOpen.set(it) }
            SwitchRow(stringResource(R.string.connect_on_open), connectOnOpen) { settings.connectOnOpen.set(it) }
            ChoiceRow(
                title = stringResource(R.string.connect_to),
                options = AutoConnectType.entries,
                selected = connectTo,
                label = { connectToLabel(it) },
                onSelect = { settings.connectTo.set(it) },
            )
            SwitchRow(stringResource(R.string.reject_duplicates), rejectDuplicates) { settings.rejectDuplicates.set(it) }
            SwitchRow(stringResource(R.string.subscriptions_collapse), collapse) { settings.subscriptionsCollapse.set(it) }
        }
        HintText(stringResource(R.string.sub_on_open_hint))

        SectionTitle(stringResource(R.string.sub_sending_data))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sub_send_hwid), sendHwid) { settings.subscriptionSendHwid.set(it) }
        }
        HintText(stringResource(R.string.sub_send_hwid_hint))

        SectionTitle(stringResource(R.string.sub_timeout))
        SettingsGroup {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            ) {
                Slider(
                    value = timeout.toFloat(),
                    onValueChange = { settings.subscriptionTimeoutSeconds.set(it.roundToInt()) },
                    valueRange = 5f..15f,
                    steps = 9,
                )
                Row {
                    Text(stringResource(R.string.seconds_long, 5), fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text(stringResource(R.string.seconds_long, timeout), fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.seconds_long, 15), fontSize = 14.sp, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
        }

        SectionTitle("User-agent")
        SettingsGroup {
            Text(
                SubscriptionFetcher.USER_AGENT,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .clickable {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("User-Agent", SubscriptionFetcher.USER_AGENT))
                        onMessage(copied)
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            )
        }

        SectionTitle(stringResource(R.string.sub_sort_title))
        SettingsGroup {
            ServerSort.entries.forEach { option ->
                RadioRow(
                    stringResource(
                        when (option) {
                            ServerSort.NONE -> R.string.sort_none_happ
                            ServerSort.PING -> R.string.sort_ping_happ
                            ServerSort.NAME -> R.string.sort_name_happ
                        },
                    ),
                    option == sort,
                ) { settings.subscriptionSort.set(option) }
            }
        }
    }

    if (editInterval) {
        TextInputDialog(
            title = R.string.sub_interval,
            label = R.string.sub_interval_range,
            multiline = false,
            initial = if (interval == 0) "" else interval.toString(),
            confirmLabel = R.string.save,
            onDismiss = { editInterval = false },
            onConfirm = { input ->
                editInterval = false
                val value = input.trim()
                when {
                    value.isEmpty() -> settings.subscriptionIntervalHours.set(0)
                    value.toIntOrNull() in 1..730 -> settings.subscriptionIntervalHours.set(value.toInt())
                    else -> onMessage(invalid)
                }
            },
        )
    }
}

@Composable
fun connectToLabel(type: AutoConnectType) = stringResource(
    when (type) {
        AutoConnectType.LAST_USED -> R.string.connect_last_used
        AutoConnectType.LOWEST_DELAY -> R.string.connect_lowest_delay
        AutoConnectType.RANDOM -> R.string.connect_random
    },
)

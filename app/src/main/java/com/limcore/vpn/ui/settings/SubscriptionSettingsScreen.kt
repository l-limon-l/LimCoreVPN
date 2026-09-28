package com.limcore.vpn.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.SubscriptionUpdater

@Composable
fun SubscriptionSettingsScreen(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val autoUpdate by settings.subscriptionAutoUpdate.state.collectAsStateWithLifecycle()
    val interval by settings.subscriptionIntervalHours.state.collectAsStateWithLifecycle()
    val onStart by settings.subscriptionUpdateOnStart.state.collectAsStateWithLifecycle()

    SettingsPage(stringResource(R.string.subscriptions), onBack) {
        SectionTitle(stringResource(R.string.sub_updates))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sub_auto_update), autoUpdate, stringResource(R.string.sub_auto_update_hint)) {
                settings.subscriptionAutoUpdate.set(it)
                SubscriptionUpdater.schedule(context)
            }
            if (autoUpdate) {
                ChoiceRow(
                    title = stringResource(R.string.sub_interval),
                    options = listOf(0, 1, 3, 6, 12, 24),
                    selected = interval,
                    label = {
                        if (it == 0) stringResource(R.string.sub_interval_provider) else stringResource(R.string.hours_short, it)
                    },
                    onSelect = { settings.subscriptionIntervalHours.set(it) },
                )
            }
            SwitchRow(stringResource(R.string.sub_update_on_start), onStart, stringResource(R.string.sub_update_on_start_hint)) {
                settings.subscriptionUpdateOnStart.set(it)
            }
        }
        HintText(stringResource(R.string.sub_interval_hint, SubscriptionUpdater.DEFAULT_INTERVAL_HOURS))
    }
}

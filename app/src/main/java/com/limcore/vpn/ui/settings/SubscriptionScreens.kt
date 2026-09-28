package com.limcore.vpn.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.limcore.vpn.R
import com.limcore.vpn.data.RoutingState
import com.limcore.vpn.data.ServerSort
import com.limcore.vpn.data.Subscription

/** Settings of one subscription, opened from its ⋮ sheet. */
@Composable
fun SubscriptionPropertiesScreen(
    subscription: Subscription,
    globalSendHwid: Boolean,
    onBack: () -> Unit,
    onChange: ((Subscription) -> Subscription) -> Unit,
) {
    SettingsPage(stringResource(R.string.sub_settings), onBack) {
        SectionTitle(stringResource(R.string.sub_update_section))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sub_auto_update_single), subscription.autoUpdate) { on ->
                onChange { it.copy(autoUpdate = on) }
            }
            ExpandableRows(subscription.autoUpdate) {
                ChoiceRow(
                    title = stringResource(R.string.sub_interval_single),
                    options = listOf(0, 1, 2, 3, 6, 12, 24, 48, 72, 168),
                    selected = subscription.autoUpdateHours,
                    label = {
                        if (it == 0) stringResource(R.string.sub_interval_default) else stringResource(R.string.hours_short, it)
                    },
                    onSelect = { hours -> onChange { it.copy(autoUpdateHours = hours) } },
                )
            }
        }
        HintText(stringResource(R.string.sub_interval_single_hint))

        SectionTitle(stringResource(R.string.sub_general))
        SettingsGroup {
            SwitchRow(stringResource(R.string.sub_update_on_open), subscription.updateOnOpen) { on ->
                onChange { it.copy(updateOnOpen = on) }
            }
            SwitchRow(stringResource(R.string.sub_ping_on_open), subscription.pingOnOpen) { on ->
                onChange { it.copy(pingOnOpen = on) }
            }
            ChoiceRow(
                title = stringResource(R.string.sub_sort),
                options = listOf<ServerSort?>(null) + ServerSort.entries,
                selected = subscription.sort,
                label = { sort ->
                    when (sort) {
                        null -> stringResource(R.string.as_in_settings)
                        ServerSort.NONE -> stringResource(R.string.sort_none)
                        ServerSort.PING -> stringResource(R.string.sort_ping)
                        ServerSort.NAME -> stringResource(R.string.sort_name)
                    }
                },
                onSelect = { sort -> onChange { it.copy(sort = sort) } },
            )
            ChoiceRow(
                title = stringResource(R.string.sub_timeout),
                options = listOf(null, 5, 10, 15),
                selected = subscription.requestTimeoutSeconds,
                label = { seconds ->
                    if (seconds == null) stringResource(R.string.as_in_settings) else stringResource(R.string.seconds_short, seconds)
                },
                onSelect = { seconds -> onChange { it.copy(requestTimeoutSeconds = seconds) } },
            )
        }

        SectionTitle(stringResource(R.string.sub_sending_data))
        SettingsGroup {
            SwitchRow(
                stringResource(R.string.sub_send_hwid),
                subscription.hwidRequired || (subscription.sendHwid ?: globalSendHwid),
                stringResource(if (subscription.hwidRequired) R.string.set_by_provider else R.string.sub_send_hwid_hint),
            ) { on ->
                if (!subscription.hwidRequired) onChange { it.copy(sendHwid = on) }
            }
        }
    }
}

/** Which routing profile applies to the servers of one subscription. */
@Composable
fun SubscriptionRoutingScreen(
    subscription: Subscription,
    routing: RoutingState,
    onBack: () -> Unit,
    onChange: ((Subscription) -> Subscription) -> Unit,
) {
    SettingsPage(stringResource(R.string.routing), onBack) {
        SectionTitle(subscription.title)
        SettingsGroup {
            SwitchRow(
                stringResource(R.string.sub_routing_enable),
                subscription.routingEnabled,
                stringResource(R.string.sub_routing_enable_hint),
            ) { on -> onChange { it.copy(routingEnabled = on) } }
        }
        ExpandableBlock(subscription.routingEnabled) {
            SectionTitle(stringResource(R.string.sub_routing_choose))
            SettingsGroup {
                RadioRow(
                    title = stringResource(R.string.sub_routing_global),
                    selected = subscription.routingProfileId == null,
                    subtitle = stringResource(
                        R.string.sub_routing_global_hint,
                        routing.active?.name ?: stringResource(R.string.routing_none),
                    ),
                ) { onChange { it.copy(routingProfileId = null) } }
                routing.all.forEach { profile ->
                    RadioRow(profile.name, subscription.routingProfileId == profile.id) {
                        onChange { it.copy(routingProfileId = profile.id) }
                    }
                }
            }
            HintText(stringResource(R.string.sub_routing_hint))
        }
    }
}

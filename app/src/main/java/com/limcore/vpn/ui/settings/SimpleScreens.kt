package com.limcore.vpn.ui.settings

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.BuildConfig
import com.limcore.vpn.R
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.DeviceIdentity
import com.limcore.vpn.data.FontSize
import com.limcore.vpn.data.MemeFaceColor
import com.limcore.vpn.data.PingColorChoice
import com.limcore.vpn.data.PingMode
import com.limcore.vpn.data.PingResultChoice
import com.limcore.vpn.data.PingType
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionLinks
import com.limcore.vpn.data.SwipeAction
import com.limcore.vpn.data.UpdateChannel
import com.limcore.vpn.data.UpdateState
import com.limcore.vpn.data.transferActive
import com.limcore.vpn.meme.MemeColors
import com.limcore.vpn.meme.MemeRole
import com.limcore.vpn.ui.ConnectedMeme
import com.limcore.vpn.ui.InputDialog
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.OrbMorph
import com.limcore.vpn.ui.TextInputDialog
import com.limcore.vpn.ui.morph.MorphIcon
import com.limcore.vpn.ui.swipeActionLabel
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.ui.theme.appBackground
import kotlin.math.roundToInt

@Composable
fun LanguageScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit) {
    val language by settings.language.state.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.language), onBack) {
        SectionTitle(stringResource(R.string.select_language))
        SettingsGroup {
            AppLanguage.entries.forEach { option ->
                RadioRow(title = languageLabel(option), selected = option == language) {
                    if (option != language) {
                        settings.language.set(option)
                        onChanged()
                    }
                }
            }
        }
    }
}

@Composable
fun InterfaceSettingsScreen(settings: AppSettings, onBack: () -> Unit) {
    val speed by settings.speedInNotification.state.collectAsStateWithLifecycle()
    val reduceEffects by settings.reduceHomeEffects.state.collectAsStateWithLifecycle()
    val speedOnHome by settings.speedOnHome.state.collectAsStateWithLifecycle()
    val updateMessages by settings.subscriptionUpdateMessages.state.collectAsStateWithLifecycle()
    val fontSize by settings.fontSize.state.collectAsStateWithLifecycle()
    val liveUpdates by settings.liveUpdates.state.collectAsStateWithLifecycle()
    val swipeRight by settings.swipeRight.state.collectAsStateWithLifecycle()
    val swipeLeft by settings.swipeLeft.state.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.interface_settings), onBack) {
        SectionTitle(stringResource(R.string.home_screen))
        SettingsGroup {
            SwitchRow(stringResource(R.string.reduce_home_effects), reduceEffects, stringResource(R.string.reduce_home_effects_hint)) {
                settings.reduceHomeEffects.set(it)
            }
            SwitchRow(stringResource(R.string.speed_on_home), speedOnHome, stringResource(R.string.speed_on_home_hint)) {
                settings.speedOnHome.set(it)
            }
            SwitchRow(stringResource(R.string.sub_update_messages), updateMessages, stringResource(R.string.sub_update_messages_hint)) {
                settings.subscriptionUpdateMessages.set(it)
            }
            ChoiceRow(
                title = stringResource(R.string.font_size),
                options = FontSize.entries,
                selected = fontSize,
                label = {
                    stringResource(
                        when (it) {
                            FontSize.SMALL -> R.string.font_small
                            FontSize.NORMAL -> R.string.font_normal
                            FontSize.LARGE -> R.string.font_large
                        },
                    )
                },
                onSelect = { settings.fontSize.set(it) },
            )
        }

        SectionTitle(stringResource(R.string.system_notifications))
        SettingsGroup {
            SwitchRow(stringResource(R.string.speed_in_notification), speed, stringResource(R.string.speed_in_notification_hint)) {
                settings.speedInNotification.set(it)
            }
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA) {
                SwitchRow(stringResource(R.string.live_updates), liveUpdates, stringResource(R.string.live_updates_hint)) {
                    settings.liveUpdates.set(it)
                }
            }
        }

        SectionTitle(stringResource(R.string.gestures))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.swipe_right),
                options = SwipeAction.entries,
                selected = swipeRight,
                label = { stringResource(swipeActionLabel(it)) },
                onSelect = { settings.swipeRight.set(it) },
            )
            ChoiceRow(
                title = stringResource(R.string.swipe_left),
                options = SwipeAction.entries,
                selected = swipeLeft,
                label = { stringResource(swipeActionLabel(it)) },
                onSelect = { settings.swipeLeft.set(it) },
            )
        }
        HintText(stringResource(R.string.gestures_hint))
    }
}

@Composable
fun PingSettingsScreen(settings: AppSettings, onBack: () -> Unit) {
    val type by settings.pingType.state.collectAsStateWithLifecycle()
    val mode by settings.pingMode.state.collectAsStateWithLifecycle()
    val result by settings.pingResultChoice.state.collectAsStateWithLifecycle()
    val color by settings.pingColorChoice.state.collectAsStateWithLifecycle()
    val url by settings.pingUrl.state.collectAsStateWithLifecycle()
    val timeout by settings.pingTimeoutSeconds.state.collectAsStateWithLifecycle()
    var editUrl by remember { mutableStateOf(false) }
    SettingsPage(stringResource(R.string.ping), onBack) {
        SectionTitle(stringResource(R.string.ping_type))
        SettingsGroup {
            PingType.entries.forEach { option ->
                RadioRow(pingTypeLabel(option), option == type) { settings.pingType.set(option) }
            }
        }
        val throughProxy = type == PingType.PROXY_GET || type == PingType.PROXY_HEAD
        ExpandableBlock(throughProxy) {
            Spacer(Modifier.height(12.dp))
            SettingsGroup {
                ChoiceRow(
                    title = stringResource(R.string.ping_mode),
                    options = PingMode.entries,
                    selected = mode,
                    label = { pingModeLabel(it) },
                    onSelect = { settings.pingMode.set(it) },
                )
            }
            HintText(stringResource(R.string.ping_mode_hint))
            SectionTitle(stringResource(R.string.ping_url))
            SettingsGroup {
                NavigationRow(url.substringAfter("://"), singleLineTitle = true, onClick = { editUrl = true })
            }
            HintText(stringResource(R.string.ping_url_hint))
        }

        SectionTitle(stringResource(R.string.ping_timeout))
        SettingsGroup {
            SecondsSliderRow(timeout, 5..15) { settings.pingTimeoutSeconds.set(it) }
        }

        SectionTitle(stringResource(R.string.section_interface))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.ping_result),
                options = PingResultChoice.entries,
                selected = result,
                label = {
                    stringResource(
                        when (it) {
                            PingResultChoice.PROVIDER -> R.string.ping_result_provider
                            PingResultChoice.TIME -> R.string.ping_result_time
                            PingResultChoice.ICON -> R.string.ping_result_icon
                        },
                    )
                },
                onSelect = { settings.pingResultChoice.set(it) },
            )
        }
        HintText(stringResource(R.string.ping_result_hint))
        Spacer(Modifier.height(12.dp))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.ping_color),
                options = PingColorChoice.entries,
                selected = color,
                label = {
                    stringResource(
                        when (it) {
                            PingColorChoice.PROVIDER -> R.string.ping_result_provider
                            PingColorChoice.LATENCY -> R.string.ping_color_latency
                            PingColorChoice.AVAILABILITY -> R.string.ping_color_availability
                        },
                    )
                },
                onSelect = { settings.pingColorChoice.set(it) },
            )
        }
        HintText(stringResource(R.string.ping_color_hint))
    }
    if (editUrl) {
        TextInputDialog(
            title = R.string.ping_url,
            label = R.string.ping_url,
            multiline = false,
            initial = url,
            confirmLabel = R.string.save,
            onDismiss = { editUrl = false },
            onConfirm = {
                editUrl = false
                settings.pingUrl.set(it.trim())
            },
            validation = { if (SubscriptionLinks.validAddress(it)) null else R.string.ping_url_error },
            keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
        )
    }
}

@Composable
fun pingTypeLabel(type: PingType) = when (type) {
    PingType.PROXY_GET -> stringResource(R.string.ping_proxy_get)
    PingType.PROXY_HEAD -> stringResource(R.string.ping_proxy_head)
    PingType.TCP -> "TCP"
    PingType.ICMP -> "ICMP"
}

@Composable
fun pingModeLabel(mode: PingMode) = when (mode) {
    PingMode.SINGLE -> stringResource(R.string.ping_single)
    PingMode.DOUBLE -> stringResource(R.string.ping_double)
    PingMode.KEEP_ALIVE -> stringResource(R.string.ping_keep_alive)
}

@Composable
fun RadioRow(
    title: String,
    selected: Boolean,
    subtitle: String? = null,
    /** A colour chip at the end of the row. */
    trailingColor: Color? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.RadioButton(selected = selected, onClick = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp)
            if (subtitle != null) {
                Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (trailingColor != null) {
            Spacer(Modifier.width(12.dp))
            Box(Modifier.size(28.dp).clip(CircleShape).background(trailingColor))
        }
    }
}

/** Settings → Meme settings: the "hmm" face in delay tests and on the Quick Settings tile. */
@Composable
fun MemeSettingsScreen(settings: AppSettings, onBack: () -> Unit, onTileChanged: () -> Unit) {
    val pingFace by settings.memePingFace.state.collectAsStateWithLifecycle()
    val tileFace by settings.memeTileFace.state.collectAsStateWithLifecycle()
    val connectedFace by settings.memeConnectedFace.state.collectAsStateWithLifecycle()
    val faceColor by settings.memeFaceColor.state.collectAsStateWithLifecycle()
    val customColors by settings.memeColors.state.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf<MemeRole?>(null) }
    SettingsPage(stringResource(R.string.meme_settings), onBack) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OrbMorph(active = true, icon = null, size = 96.dp, dots = 120, dotScale = 1.6f, face = true)
            ConnectedMeme(Modifier.size(84.dp), contentDescription = stringResource(R.string.meme_connected_face))
        }
        SettingsGroup {
            SwitchRow(stringResource(R.string.meme_ping_face), pingFace) { settings.memePingFace.set(it) }
        }
        HintText(stringResource(R.string.meme_ping_face_hint))
        Spacer(Modifier.height(16.dp))
        SettingsGroup {
            SwitchRow(stringResource(R.string.meme_tile_face), tileFace) {
                settings.memeTileFace.set(it)
                onTileChanged()
            }
        }
        HintText(stringResource(R.string.meme_tile_face_hint))
        Spacer(Modifier.height(16.dp))
        SettingsGroup {
            SwitchRow(stringResource(R.string.meme_connected_face), connectedFace) {
                settings.memeConnectedFace.set(it)
            }
        }
        HintText(stringResource(R.string.meme_connected_face_hint))
        Spacer(Modifier.height(16.dp))
        SettingsGroup {
            RadioRow(stringResource(R.string.meme_color_original), faceColor == MemeFaceColor.ORIGINAL) {
                settings.memeFaceColor.set(MemeFaceColor.ORIGINAL)
            }
            RadioRow(stringResource(R.string.meme_color_theme), faceColor == MemeFaceColor.THEME) {
                settings.memeFaceColor.set(MemeFaceColor.THEME)
            }
            RadioRow(stringResource(R.string.meme_color_custom), faceColor == MemeFaceColor.CUSTOM) {
                settings.memeFaceColor.set(MemeFaceColor.CUSTOM)
            }
        }
        HintText(stringResource(R.string.meme_color_hint))
        if (faceColor == MemeFaceColor.CUSTOM) {
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                MemeRole.entries.forEach { role ->
                    MemeColorRow(stringResource(memeRoleLabel(role)), Color(customColors[role])) { picking = role }
                }
                NavigationRow(stringResource(R.string.meme_color_reset)) { settings.memeColors.set(MemeColors.ORIGINAL) }
            }
        }
    }
    picking?.let { role ->
        ColorPickerDialog(
            title = stringResource(memeRoleLabel(role)),
            initial = Color(customColors[role]),
            onPick = {
                settings.memeColors.set(customColors.with(role, it.copy(alpha = 1f).toArgb()))
                picking = null
            },
            onReset = if (customColors[role] != MemeColors.ORIGINAL[role]) {
                {
                    settings.memeColors.set(customColors.with(role, MemeColors.ORIGINAL[role]))
                    picking = null
                }
            } else {
                null
            },
            onDismiss = { picking = null },
            default = Color(MemeColors.ORIGINAL[role]),
            showAlpha = false,
        )
    }
}

private fun memeRoleLabel(role: MemeRole) = when (role) {
    MemeRole.FACE -> R.string.meme_part_face
    MemeRole.DETAILS -> R.string.meme_part_details
    MemeRole.HAND -> R.string.meme_part_hand
    MemeRole.GLASSES -> R.string.meme_part_glasses
    MemeRole.GLOVE -> R.string.meme_part_glove
}

/** A part of the meme emoji and its colour; opens the colour picker. */
@Composable
private fun MemeColorRow(title: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Box(Modifier.size(28.dp).clip(CircleShape).background(color))
    }
}

/** Explanatory text under a settings group. */
@Composable
fun HintText(text: String) {
    Text(
        text,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 10.dp, bottom = 6.dp),
    )
}

@Composable
fun UrlSchemesScreen(onBack: () -> Unit) {
    SettingsPage(stringResource(R.string.url_schemes), onBack) {
        InfoCard(stringResource(R.string.url_schemes_hint))
        Spacer(Modifier.height(8.dp))
        SettingsGroup {
            listOf(
                "limcore://add/<url>" to R.string.scheme_add,
                "awg:// · amneziawg:// · vpn://" to R.string.scheme_awg,
                "wg:// · wireguard://" to R.string.scheme_wireguard,
                "limcore://connect" to R.string.scheme_connect,
                "limcore://disconnect" to R.string.scheme_disconnect,
                "limcore://toggle" to R.string.scheme_toggle,
                "limcore://toggle_without_ui" to R.string.scheme_without_ui,
                "limcore://routing/add/<base64>" to R.string.scheme_routing_add,
                "limcore://routing/onadd/<base64>" to R.string.scheme_routing_onadd,
                "limcore://routing/off" to R.string.routing_off,
                "limcore://scan" to R.string.scheme_scan,
            ).forEach { (scheme, description) ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SelectionContainer {
                        Text(scheme, fontFamily = MonoFamily, fontSize = 14.sp, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(stringResource(description), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

class AppInfo(val xrayVersion: String, val device: DeviceIdentity)

/** One piece of device data the user can replace (advanced settings). */
private enum class DeviceField { OS, OS_VERSION, MODEL, HWID }

private fun DeviceIdentity.valueOf(field: DeviceField) = when (field) {
    DeviceField.OS -> os
    DeviceField.OS_VERSION -> osVersion
    DeviceField.MODEL -> model
    DeviceField.HWID -> hwid
}

/** Taps on the Xray version that open the advanced settings, like Android's build number. */
private const val ADVANCED_TAPS = 7

/** What the APK carries from others (About → Third-Party Licenses); keep in step with windows/qml/screens/AboutScreen.qml. */
private val THIRD_PARTY = listOf(
    "LimCore — GPL-3.0 (github.com/l-limon-l/LimCoreVPN)",
    "Xray-core — Mozilla Public License 2.0 (github.com/XTLS/Xray-core)",
    "AmneziaWG / wireguard-go — MIT (github.com/shtorm-7/wireguard-go)",
    "sing, sing-shadowsocks — GPL-3.0 (github.com/SagerNet/sing)",
    "hev-socks5-tunnel — MIT (github.com/heiher/hev-socks5-tunnel)",
    "Kotlin, Jetpack Compose, AndroidX — Apache 2.0",
    "kotlinx.serialization, kotlinx.coroutines — Apache 2.0",
    "ZXing — Apache 2.0 (github.com/zxing/zxing)",
    "flag-icons — MIT (github.com/lipis/flag-icons)",
    "Lucide icons — ISC (lucide.dev)",
    "Loyalsoldier v2ray-rules-dat — GPL-3.0 (geo data)",
)

@Composable
fun AboutScreen(
    info: AppInfo,
    settings: AppSettings,
    updateState: UpdateState,
    onCheckUpdates: () -> Unit,
    onChannelChange: (UpdateChannel) -> Unit,
    onBack: () -> Unit,
) {
    val uri = LocalUriHandler.current
    val advanced by settings.advancedSettings.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    fun openContact(url: String) {
        runCatching { uri.openUri(url) }.onFailure {
            Toast.makeText(context, R.string.about_no_link_app, Toast.LENGTH_LONG).show()
        }
    }
    val custom = DeviceIdentity(
        settings.deviceHwid.state.collectAsStateWithLifecycle().value,
        settings.deviceOs.state.collectAsStateWithLifecycle().value,
        settings.deviceOsVersion.state.collectAsStateWithLifecycle().value,
        settings.deviceModel.state.collectAsStateWithLifecycle().value,
    )
    var taps by remember { mutableIntStateOf(0) }
    var showLicenses by remember { mutableStateOf(false) }
    val channel by settings.updateChannel.state.collectAsStateWithLifecycle()

    SettingsPage(stringResource(R.string.about), onBack) {
        SectionTitle(stringResource(R.string.app_version_section))
        SettingsGroup {
            NavigationRow(
                title = stringResource(if (updateState.transferActive) R.string.update_progress else R.string.update_check),
                value = when (updateState) {
                    UpdateState.Checking -> stringResource(R.string.update_checking)
                    is UpdateState.Downloading -> if (updateState.apk.size > 0) {
                        stringResource(R.string.update_downloading, (updateState.progress * 100).toInt())
                    } else stringResource(R.string.update_wait)
                    is UpdateState.Installing -> stringResource(R.string.update_installing)
                    else -> BuildConfig.VERSION_NAME
                },
                monoValue = !updateState.transferActive && updateState != UpdateState.Checking,
                onClick = onCheckUpdates,
            )
            NavigationRow(stringResource(R.string.xray_version), info.xrayVersion, monoValue = true, quiet = true) {
                // Nothing shows for the first taps, so nobody stumbles on it.
                if (advanced) {
                    Toast.makeText(context, R.string.advanced_already, Toast.LENGTH_SHORT).show()
                    return@NavigationRow
                }
                taps++
                val left = ADVANCED_TAPS - taps
                when {
                    left <= 0 -> {
                        settings.advancedSettings.set(true)
                        taps = 0
                        Toast.makeText(context, R.string.advanced_enabled, Toast.LENGTH_SHORT).show()
                    }
                    left <= 3 -> Toast.makeText(context, context.getString(R.string.advanced_taps_left, left), Toast.LENGTH_SHORT).show()
                }
            }
            if (updateState.transferActive) {
                NavigationRow(
                    stringResource(R.string.update_channel),
                    stringResource(if (channel == UpdateChannel.BETA) R.string.update_channel_beta else R.string.update_channel_stable),
                    subtitle = stringResource(R.string.update_channel_busy),
                    onClick = onCheckUpdates,
                )
            } else ChoiceRow(
                title = stringResource(R.string.update_channel),
                options = UpdateChannel.entries,
                selected = channel,
                label = { stringResource(if (it == UpdateChannel.BETA) R.string.update_channel_beta else R.string.update_channel_stable) },
                onSelect = onChannelChange,
            )
        }
        HintText(stringResource(R.string.update_channel_hint))
        SectionTitle(stringResource(R.string.about_contacts))
        SettingsGroup {
            NavigationRow(stringResource(R.string.about_developer), "@l_limon_l") {
                openContact("https://t.me/l_limon_l")
            }
            NavigationRow(stringResource(R.string.about_channel), "@LimCoreVPN") {
                openContact("https://t.me/LimCoreVPN")
            }
            NavigationRow(stringResource(R.string.about_email), "support@limcore.cc") {
                openContact("mailto:support@limcore.cc")
            }
            NavigationRow(stringResource(R.string.about_site), "limcore.cc") {
                openContact("https://limcore.cc")
            }
            NavigationRow(stringResource(R.string.about_source), "GitHub") {
                openContact("https://github.com/l-limon-l/LimCoreVPN")
            }
            NavigationRow("Third-Party Licenses", stringResource(R.string.about_licenses_show)) { showLicenses = true }
        }
        HintText(stringResource(R.string.about_contact_hint))
        if (showLicenses) {
            AlertDialog(
                onDismissRequest = { showLicenses = false },
                title = { Text("Third-Party Licenses") },
                text = {
                    Column(
                        Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        (THIRD_PARTY + stringResource(R.string.about_licenses_go)).forEach { Text("• $it") }
                    }
                },
                confirmButton = { TextButton(onClick = { showLicenses = false }) { Text(stringResource(R.string.done)) } },
            )
        }
        if (advanced) {
            SectionTitle(stringResource(R.string.advanced_settings))
            SettingsGroup {
                SwitchRow(stringResource(R.string.advanced_settings), true) { settings.advancedSettings.set(false) }
            }
            HintText(stringResource(R.string.advanced_hint))
            Spacer(Modifier.height(12.dp))
            DeviceFields(info.device, custom) { field, value ->
                when (field) {
                    DeviceField.OS -> settings.deviceOs
                    DeviceField.OS_VERSION -> settings.deviceOsVersion
                    DeviceField.MODEL -> settings.deviceModel
                    DeviceField.HWID -> settings.deviceHwid
                }.set(value)
            }
            HintText(stringResource(R.string.device_hint))
        }
    }
}

/**
 * A subscription's own device data (advanced settings, its ⋮ menu → «Устройство»). [base] is what
 * goes without them: the real device with the app-wide values put in.
 */
@Composable
fun SubscriptionDeviceScreen(subscription: Subscription, base: DeviceIdentity, onBack: () -> Unit, onChange: ((Subscription) -> Subscription) -> Unit) {
    SettingsPage(stringResource(R.string.subscription_device), onBack) {
        SectionTitle(subscription.title)
        DeviceFields(base, subscription.customDevice) { field, value ->
            onChange {
                when (field) {
                    DeviceField.OS -> it.copy(deviceOs = value)
                    DeviceField.OS_VERSION -> it.copy(deviceOsVersion = value)
                    DeviceField.MODEL -> it.copy(deviceModel = value)
                    DeviceField.HWID -> it.copy(deviceHwid = value)
                }
            }
        }
        HintText(stringResource(R.string.subscription_device_hint))
    }
}

/** The four values with their dialogs; an empty one shows (and sends) [base]'s. */
@Composable
private fun DeviceFields(base: DeviceIdentity, custom: DeviceIdentity, onSet: (DeviceField, String) -> Unit) {
    var editing by remember { mutableStateOf<DeviceField?>(null) }
    SettingsGroup {
        DeviceField.entries.forEach { field ->
            val own = custom.valueOf(field)
            NavigationRow(
                title = deviceFieldTitle(field),
                value = own.ifEmpty { base.valueOf(field) },
                subtitle = if (own.isNotEmpty()) stringResource(R.string.device_changed, base.valueOf(field)) else null,
                monoValue = true,
            ) { editing = field }
        }
    }
    editing?.let { field ->
        DeviceFieldDialog(
            title = deviceFieldTitle(field),
            real = base.valueOf(field),
            current = custom.valueOf(field),
            random = if (field == DeviceField.HWID) DeviceIdentity::randomHwid else null,
            onDismiss = { editing = null },
            onSave = { value ->
                onSet(field, value)
                editing = null
            },
        )
    }
}

@Composable
private fun deviceFieldTitle(field: DeviceField) = when (field) {
    DeviceField.OS -> stringResource(R.string.device_os)
    DeviceField.OS_VERSION -> stringResource(R.string.android_version)
    DeviceField.MODEL -> stringResource(R.string.device_model)
    DeviceField.HWID -> "HWID"
}

/** Edits one value; empty (or "Real value") sends the real one again. */
@Composable
private fun DeviceFieldDialog(
    title: String,
    real: String,
    current: String,
    random: (() -> String)?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(current) }
    val invalidAt = DeviceIdentity.invalidPosition(text)
    val valid = invalidAt == 0
    InputDialog(
        title = title,
        value = text,
        onValueChange = { text = it },
        onConfirm = { if (valid) onSave(DeviceIdentity.normalizeValue(text)) },
        onDismiss = onDismiss,
        confirmLabel = stringResource(R.string.save),
        cancelLabel = stringResource(R.string.cancel),
        placeholder = real,
        supportingText = when {
            valid -> stringResource(R.string.device_real, real)
            text[invalidAt - 1] in '\u0400'..'\u04ff' -> stringResource(R.string.device_cyrillic, text[invalidAt - 1].toString(), invalidAt)
            else -> stringResource(R.string.device_invalid, invalidAt)
        },
        isError = !valid,
        confirmEnabled = valid,
        mono = true,
        keyboardType = KeyboardType.Ascii,
        extra = {
            TextButton(onClick = { text = "" }) { Text(stringResource(R.string.device_reset)) }
            if (random != null) {
                TextButton(onClick = { text = random() }) { Text(stringResource(R.string.device_random)) }
            }
        },
    )
}

@Composable
fun ActionIcon(icon: ImageVector, description: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, stringResource(description), Modifier.size(22.dp)) }
}

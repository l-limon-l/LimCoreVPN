package com.limcore.vpn.ui.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.applyPreset
import com.limcore.vpn.currentSsid
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.ConnectionPreset
import com.limcore.vpn.data.NetworkAction
import com.limcore.vpn.data.NetworkChoice
import com.limcore.vpn.data.NetworkRules
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.TextInputDialog

@Composable
fun PresetsScreen(onBack: () -> Unit, message: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val settings = app.settings
    val presets by settings.presets.state.collectAsStateWithLifecycle()
    val data by app.repository.data.collectAsStateWithLifecycle()
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var removingPreset by rememberSaveable { mutableStateOf<String?>(null) }
    var removingWifi by rememberSaveable { mutableStateOf<String?>(null) }
    val invalid = stringResource(R.string.invalid_value)
    val missing = stringResource(R.string.preset_missing)
    val rules by settings.networkRules.state.collectAsStateWithLifecycle()
    var addingWifi by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.ACCESS_FINE_LOCATION] == true) addingWifi = true
        else message(context.getString(R.string.preset_permissions))
    }
    fun replace(old: String?, preset: ConnectionPreset?) {
        if (preset != null && presets.any { it.name != old && it.name == preset.name }) {
            message(context.getString(R.string.preset_duplicate))
            return
        }
        val updated = when {
            preset == null -> presets.filterNot { it.name == old }
            old.isNullOrEmpty() -> presets + preset
            else -> presets.map { if (it.name == old) preset else it }
        }
        if (updated != presets) settings.presets.set(updated)
        if (!old.isNullOrEmpty() && old != preset?.name) settings.networkRules.set(rules.renamed(old, preset?.name))
        expanded = preset?.name
    }

    SettingsPage(stringResource(R.string.preset_title), onBack) {
        SettingsGroup {
            NavigationRow(stringResource(R.string.preset_new)) { editing = "" }
            NavigationRow(stringResource(R.string.preset_import)) {
                runCatching {
                    ConnectionPreset.parse(clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty())
                }.onSuccess { replace(null, it) }.onFailure { message(invalid) }
            }
        }
        HintText(stringResource(R.string.preset_hint))
        presets.forEach { preset ->
            val server = data.profiles.firstOrNull { it.id == preset.server }
            SettingsGroup {
                NavigationRow(preset.name, subtitle = server?.name ?: missing) {
                    expanded = if (expanded == preset.name) null else preset.name
                }
                if (expanded == preset.name) {
                    NavigationRow(stringResource(R.string.preset_apply)) {
                        message(if (app.applyPreset(preset)) context.getString(R.string.preset_done) else missing)
                    }
                    NavigationRow(stringResource(R.string.rename)) { editing = preset.name }
                    NavigationRow(stringResource(R.string.preset_export)) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("LimCore", preset.export()))
                        message(context.getString(R.string.copied))
                    }
                    NavigationRow(stringResource(R.string.delete), danger = true) { removingPreset = preset.name }
                }
            }
        }
        SectionTitle(stringResource(R.string.preset_rules))
        val options = listOf(NetworkChoice(), NetworkChoice(NetworkAction.CONNECT), NetworkChoice(NetworkAction.DISCONNECT)) +
            presets.map { NetworkChoice(NetworkAction.APPLY, it.name) }
        val networks = listOf(NetworkRules.WIFI, NetworkRules.MOBILE, NetworkRules.OTHER) +
            rules.choices.keys.filter { it.startsWith(NetworkRules.SSID) }
        SettingsGroup {
            for (key in networks) {
                val title = when (key) {
                    NetworkRules.WIFI -> "Wi-Fi"
                    NetworkRules.MOBILE -> stringResource(R.string.preset_mobile)
                    NetworkRules.OTHER -> stringResource(R.string.preset_other)
                    else -> key.removePrefix(NetworkRules.SSID)
                }
                ChoiceRow(title, options, rules.choices[key] ?: NetworkChoice(), { choice ->
                    when (choice.action) {
                        NetworkAction.KEEP -> stringResource(R.string.preset_keep)
                        NetworkAction.CONNECT -> stringResource(R.string.connect)
                        NetworkAction.DISCONNECT -> stringResource(R.string.disconnect)
                        NetworkAction.APPLY -> choice.profile
                    }
                }) { settings.networkRules.set(NetworkRules(rules.choices + (key to it))) }
                if (key.startsWith(NetworkRules.SSID)) {
                    NavigationRow(stringResource(R.string.delete) + " · " + title, danger = true) {
                        removingWifi = key
                    }
                }
            }
            NavigationRow(stringResource(R.string.preset_ssid), subtitle = stringResource(R.string.preset_location)) {
                permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
        HintText(stringResource(R.string.preset_info))
    }
    removingPreset?.let { name ->
        val inUse = rules.choices.values.any { it.action == NetworkAction.APPLY && it.profile == name }
        ConfirmDialog(
            title = stringResource(R.string.preset_remove, name),
            text = if (inUse) stringResource(R.string.preset_remove_rules) else null,
            onConfirm = {
                replace(name, null)
                removingPreset = null
            },
            onDismiss = { removingPreset = null },
        )
    }
    removingWifi?.let { key ->
        ConfirmDialog(
            title = stringResource(R.string.preset_wifi_remove, key.removePrefix(NetworkRules.SSID)),
            onConfirm = {
                settings.networkRules.set(NetworkRules(rules.choices - key))
                removingWifi = null
            },
            onDismiss = { removingWifi = null },
        )
    }
    if (addingWifi) TextInputDialog(R.string.preset_ssid, R.string.preset_wifi_name, multiline = false,
        initial = rememberSaveable { app.currentSsid().orEmpty() }, onDismiss = { addingWifi = false },
        trimForValidation = false,
        validation = { ssid ->
            when {
                ssid.toByteArray().size > 32 -> R.string.preset_ssid_length
                NetworkRules.SSID + ssid in rules.choices -> R.string.preset_wifi_duplicate
                else -> null
            }
        },
        onConfirm = { ssid ->
            val key = NetworkRules.SSID + ssid
            settings.networkRules.set(NetworkRules(rules.choices + (key to NetworkChoice())))
            addingWifi = false
        })
    editing?.let { old ->
        TextInputDialog(if (old.isEmpty()) R.string.preset_new else R.string.rename, R.string.preset_name,
            multiline = false, initial = old, confirmLabel = R.string.save, onDismiss = { editing = null },
            validation = { name ->
                when {
                    name.length > ConnectionPreset.MAX_NAME_LENGTH -> R.string.preset_name_length
                    presets.any { it.name != old && it.name == name } -> R.string.preset_duplicate
                    else -> null
                }
            },
            onConfirm = { input ->
                val server = app.repository.selectedProfile
                if (old.isEmpty() && server == null) message(missing)
                else runCatching {
                    if (old.isEmpty() && server != null) {
                        val owner = app.routing.store.value.owner(ConnectionOptions.ownerOf(server))
                        ConnectionPreset.capture(input, server.id, owner, settings)
                    } else presets.first { it.name == old }.copy(name = input.trim())
                }.onSuccess { replace(old, it) }.onFailure { message(invalid) }
                editing = null
            })
    }
}

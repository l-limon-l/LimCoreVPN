package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.RoutingProfile
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.theme.MonoFamily

@Composable
fun RoutingScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val state by settings.routing.state.collectAsStateWithLifecycle()
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<RoutingProfile?>(null) }

    fun save(profile: RoutingProfile) {
        val profiles = if (state.profiles.any { it.id == profile.id }) {
            state.profiles.map { if (it.id == profile.id) profile else it }
        } else {
            state.profiles + profile
        }
        settings.routing.set(state.copy(profiles = profiles))
        if (state.activeId == profile.id) onChanged()
    }

    val editing = state.profiles.firstOrNull { it.id == editingId }
    if (creating || editing != null) {
        BackHandler {
            creating = false
            editingId = null
        }
        RoutingEditScreen(
            initial = editing ?: RoutingProfile(name = ""),
            onBack = {
                creating = false
                editingId = null
            },
            onSave = {
                save(it)
                creating = false
                editingId = null
            },
        )
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ScreenTopBar(stringResource(R.string.routing), onBack) {
            Box {
                ActionIcon(LucideIcons.MoreVertical, R.string.more) { menuOpen = true }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.routing_add)) },
                        leadingIcon = { Icon(LucideIcons.Plus, null) },
                        onClick = {
                            menuOpen = false
                            creating = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.routing_import)) },
                        leadingIcon = { Icon(LucideIcons.Download, null) },
                        onClick = {
                            menuOpen = false
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            val profile = RoutingProfile.import(text)
                            if (profile == null) {
                                onMessage(context.getString(R.string.routing_import_failed))
                            } else {
                                settings.routing.set(state.copy(profiles = state.profiles + profile, activeId = profile.id))
                                onChanged()
                                onMessage(context.getString(R.string.routing_imported, profile.name))
                            }
                        },
                    )
                }
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            InfoCard(stringResource(R.string.routing_hint))
            SectionTitle(stringResource(R.string.routing_profile))
            SettingsGroup {
                RadioRow(stringResource(R.string.routing_none), state.activeId == null, stringResource(R.string.routing_none_hint)) {
                    settings.routing.set(state.copy(activeId = null))
                    onChanged()
                }
                state.all.forEach { profile ->
                    val preset = RoutingProfile.PRESETS.any { it.id == profile.id }
                    ProfileRow(
                        profile = profile,
                        selected = profile.id == state.activeId,
                        onSelect = {
                            settings.routing.set(state.copy(activeId = profile.id))
                            onChanged()
                        },
                        onEdit = if (preset) null else ({ editingId = profile.id }),
                        onExport = {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("routing", RoutingProfile.export(profile)))
                            onMessage(context.getString(R.string.copied))
                        },
                        onDelete = if (preset) null else ({ toDelete = profile }),
                    )
                }
            }
        }
    }

    toDelete?.let { profile ->
        ConfirmDialog(
            title = stringResource(R.string.delete_group_confirm, profile.name),
            onConfirm = {
                toDelete = null
                val wasActive = state.activeId == profile.id
                settings.routing.set(
                    state.copy(
                        profiles = state.profiles.filterNot { it.id == profile.id },
                        activeId = state.activeId.takeUnless { wasActive },
                    ),
                )
                if (wasActive) onChanged()
            },
            onDismiss = { toDelete = null },
        )
    }
}

@Composable
private fun ProfileRow(
    profile: RoutingProfile,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)?,
    onExport: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            RadioRow(profile.name, selected, summary(profile), onSelect)
        }
        Box(
            Modifier
                .background(
                    if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                ),
        ) {
            ActionIcon(LucideIcons.MoreVertical, R.string.more) { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (onEdit != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.edit)) },
                        leadingIcon = { Icon(LucideIcons.Pencil, null) },
                        onClick = {
                            menu = false
                            onEdit()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.export_to_clipboard)) },
                    leadingIcon = { Icon(LucideIcons.Copy, null) },
                    onClick = {
                        menu = false
                        onExport()
                    },
                )
                if (onDelete != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        leadingIcon = { Icon(LucideIcons.Trash, null) },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun summary(profile: RoutingProfile): String {
    val direct = profile.directDomains.size + profile.directIps.size
    val proxy = profile.proxyDomains.size + profile.proxyIps.size
    val block = profile.blockDomains.size + profile.blockIps.size
    return stringResource(R.string.routing_summary, direct, proxy, block)
}

@Composable
private fun RoutingEditScreen(initial: RoutingProfile, onBack: () -> Unit, onSave: (RoutingProfile) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var directDomains by rememberSaveable { mutableStateOf(initial.directDomains.joinToString("\n")) }
    var directIps by rememberSaveable { mutableStateOf(initial.directIps.joinToString("\n")) }
    var proxyDomains by rememberSaveable { mutableStateOf(initial.proxyDomains.joinToString("\n")) }
    var proxyIps by rememberSaveable { mutableStateOf(initial.proxyIps.joinToString("\n")) }
    var blockDomains by rememberSaveable { mutableStateOf(initial.blockDomains.joinToString("\n")) }
    var blockIps by rememberSaveable { mutableStateOf(initial.blockIps.joinToString("\n")) }
    var strategy by rememberSaveable { mutableStateOf(initial.domainStrategy) }
    fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ScreenTopBar(stringResource(if (initial.name.isEmpty()) R.string.routing_add else R.string.edit), onBack) {
            ActionIcon(LucideIcons.Check, R.string.save) {
                onSave(
                    initial.copy(
                        name = name.trim().ifEmpty { "Profile" },
                        directDomains = lines(directDomains),
                        directIps = lines(directIps),
                        proxyDomains = lines(proxyDomains),
                        proxyIps = lines(proxyIps),
                        blockDomains = lines(blockDomains),
                        blockIps = lines(blockIps),
                        domainStrategy = strategy,
                    ),
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.routing_syntax_hint),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RuleField(R.string.routing_direct_domains, directDomains) { directDomains = it }
            RuleField(R.string.routing_direct_ips, directIps) { directIps = it }
            RuleField(R.string.routing_proxy_domains, proxyDomains) { proxyDomains = it }
            RuleField(R.string.routing_proxy_ips, proxyIps) { proxyIps = it }
            RuleField(R.string.routing_block_domains, blockDomains) { blockDomains = it }
            RuleField(R.string.routing_block_ips, blockIps) { blockIps = it }
            Box(Modifier.clip(RoundedCornerShape(20.dp))) {
                ChoiceRow(
                    title = stringResource(R.string.domain_strategy),
                    options = RoutingProfile.DOMAIN_STRATEGIES,
                    selected = strategy,
                    label = { it },
                    onSelect = { strategy = it },
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun RuleField(label: Int, value: String, onChange: (String) -> Unit) {
    Column {
        Text(
            stringResource(label),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp),
        )
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = MonoFamily),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp),
        )
    }
}


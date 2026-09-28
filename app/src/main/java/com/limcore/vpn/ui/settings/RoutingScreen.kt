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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.GeoFiles
import com.limcore.vpn.data.RoutingProfile
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.theme.MonoFamily
import kotlinx.coroutines.launch

/**
 * Happ's routing page: the User-Agent for geo file downloads, a short explanation and the
 * profiles; the ⋮ menu adds a profile or imports one from the clipboard.
 */
@Composable
fun RoutingScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val state by settings.routing.state.collectAsStateWithLifecycle()
    val userAgent by settings.geoUserAgent.state.collectAsStateWithLifecycle()
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<RoutingProfile?>(null) }
    // Bumped after downloads so the "not downloaded" marks refresh.
    var geoVersion by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun downloadGeo(profile: RoutingProfile) {
        if (!profile.hasGeoFiles) return
        onMessage(context.getString(R.string.geo_downloading))
        scope.launch {
            val result = runCatching { GeoFiles.download(context, profile, settings.geoUserAgent.value) }
            geoVersion++
            onMessage(
                result.exceptionOrNull()?.let { context.getString(R.string.geo_download_failed, it.message ?: it.toString()) }
                    ?: context.getString(R.string.geo_downloaded),
            )
            if (result.isSuccess && state.activeId == profile.id) onChanged()
        }
    }

    fun save(profile: RoutingProfile, previous: RoutingProfile?) {
        val profiles = if (state.profiles.any { it.id == profile.id }) {
            state.profiles.map { if (it.id == profile.id) profile else it }
        } else {
            state.profiles + profile
        }
        settings.routing.set(state.copy(profiles = profiles))
        if (profile.geoipUrl != previous?.geoipUrl || profile.geositeUrl != previous?.geositeUrl) downloadGeo(profile)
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
            takenNames = state.all.filter { it.id != editing?.id }.map { it.name }.toSet(),
            onBack = {
                creating = false
                editingId = null
            },
            onSave = {
                save(it, editing)
                creating = false
                editingId = null
            },
            onMessage = onMessage,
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
                        leadingIcon = { Icon(LucideIcons.RoutePlus, null, tint = MaterialTheme.colorScheme.primary) },
                        onClick = {
                            menuOpen = false
                            creating = true
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.routing_import)) },
                        leadingIcon = { Icon(LucideIcons.RouteImport, null, tint = MaterialTheme.colorScheme.primary) },
                        onClick = {
                            menuOpen = false
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            val profile = RoutingProfile.import(text)
                            if (profile == null) {
                                onMessage(context.getString(R.string.routing_import_failed))
                            } else {
                                val same = state.profiles.firstOrNull { it.name == profile.name }
                                val saved = if (same != null) profile.copy(id = same.id) else profile
                                settings.routing.set(
                                    state.copy(profiles = state.profiles.filterNot { it.id == saved.id } + saved, activeId = saved.id),
                                )
                                downloadGeo(saved)
                                onChanged()
                                onMessage(context.getString(R.string.routing_imported, saved.name))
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
            SettingsGroup {
                ChoiceRow(
                    title = stringResource(R.string.user_agent),
                    options = GeoFiles.USER_AGENTS.keys.toList(),
                    selected = userAgent,
                    label = { it },
                    onSelect = { settings.geoUserAgent.set(it) },
                )
            }
            HintText(stringResource(R.string.routing_hint))
            // Like Happ: with no profiles the page is just the User-Agent and the explanation.
            if (state.profiles.isNotEmpty()) SectionTitle(stringResource(R.string.routing_profile))
            if (state.profiles.isNotEmpty()) SettingsGroup {
                RadioRow(stringResource(R.string.routing_none), state.activeId == null, stringResource(R.string.routing_none_hint)) {
                    settings.routing.set(state.copy(activeId = null))
                    onChanged()
                }
                state.all.forEach { profile ->
                    val geoMissing = remember(profile, geoVersion) { profile.hasGeoFiles && !GeoFiles.isDownloaded(app, profile) }
                    ProfileRow(
                        profile = profile,
                        selected = profile.id == state.activeId,
                        geoMissing = geoMissing,
                        onSelect = {
                            settings.routing.set(state.copy(activeId = profile.id))
                            if (geoMissing) downloadGeo(profile)
                            onChanged()
                        },
                        onEdit = { editingId = profile.id },
                        onCopy = { text ->
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("routing", text))
                            onMessage(context.getString(R.string.copied))
                        },
                        onDownloadGeo = if (profile.hasGeoFiles) ({ downloadGeo(profile) }) else null,
                        onDelete = { toDelete = profile },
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
                GeoFiles.delete(context, profile.id)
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
    geoMissing: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)?,
    onCopy: (String) -> Unit,
    onDownloadGeo: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            val summary = summary(profile) + if (geoMissing) " · " + stringResource(R.string.geo_files) + ": " +
                stringResource(R.string.geo_missing) else ""
            RadioRow(profile.name, selected, summary, onSelect)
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
                    MenuItem(LucideIcons.Pencil, R.string.edit) {
                        menu = false
                        onEdit()
                    }
                }
                MenuItem(LucideIcons.Link, R.string.export_link) {
                    menu = false
                    onCopy(RoutingProfile.exportLink(profile))
                }
                MenuItem(LucideIcons.Braces, R.string.export_json) {
                    menu = false
                    onCopy(RoutingProfile.export(profile))
                }
                if (onDownloadGeo != null) {
                    MenuItem(LucideIcons.Download, R.string.geo_download) {
                        menu = false
                        onDownloadGeo()
                    }
                }
                if (onDelete != null) {
                    MenuItem(LucideIcons.Trash, R.string.delete) {
                        menu = false
                        onDelete()
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(icon: androidx.compose.ui.graphics.vector.ImageVector, text: Int, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(stringResource(text)) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

@Composable
private fun summary(profile: RoutingProfile): String {
    val direct = profile.directDomains.size + profile.directIps.size
    val proxy = profile.proxyDomains.size + profile.proxyIps.size
    val block = profile.blockDomains.size + profile.blockIps.size
    return stringResource(R.string.routing_summary, direct, proxy, block)
}

@Composable
private fun RoutingEditScreen(
    initial: RoutingProfile,
    takenNames: Set<String>,
    onBack: () -> Unit,
    onSave: (RoutingProfile) -> Unit,
    onMessage: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(initial.name) }
    var globalProxy by rememberSaveable { mutableStateOf(initial.globalProxy) }
    var strategy by rememberSaveable { mutableStateOf(initial.domainStrategy) }
    var remoteType by rememberSaveable { mutableStateOf(initial.remoteDnsType) }
    var remoteDomain by rememberSaveable { mutableStateOf(initial.remoteDnsDomain) }
    var remoteIp by rememberSaveable { mutableStateOf(initial.remoteDnsIp) }
    var domesticType by rememberSaveable { mutableStateOf(initial.domesticDnsType) }
    var domesticDomain by rememberSaveable { mutableStateOf(initial.domesticDnsDomain) }
    var domesticIp by rememberSaveable { mutableStateOf(initial.domesticDnsIp) }
    var hosts by rememberSaveable { mutableStateOf(initial.dnsHosts.entries.joinToString("\n") { "${it.key} ${it.value}" }) }
    var geoipUrl by rememberSaveable { mutableStateOf(initial.geoipUrl) }
    var geositeUrl by rememberSaveable { mutableStateOf(initial.geositeUrl) }
    var directDomains by rememberSaveable { mutableStateOf(initial.directDomains.joinToString("\n")) }
    var directIps by rememberSaveable { mutableStateOf(initial.directIps.joinToString("\n")) }
    var proxyDomains by rememberSaveable { mutableStateOf(initial.proxyDomains.joinToString("\n")) }
    var proxyIps by rememberSaveable { mutableStateOf(initial.proxyIps.joinToString("\n")) }
    var blockDomains by rememberSaveable { mutableStateOf(initial.blockDomains.joinToString("\n")) }
    var blockIps by rememberSaveable { mutableStateOf(initial.blockIps.joinToString("\n")) }
    fun lines(text: String) = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val nameTaken = stringResource(R.string.routing_name_taken)

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ScreenTopBar(stringResource(if (initial.name.isEmpty()) R.string.routing_add else R.string.edit), onBack) {
            ActionIcon(LucideIcons.Check, R.string.save) {
                val finalName = name.trim().ifEmpty { "Profile" }
                if (finalName in takenNames) {
                    onMessage(nameTaken)
                    return@ActionIcon
                }
                onSave(
                    initial.copy(
                        name = finalName,
                        globalProxy = globalProxy,
                        domainStrategy = strategy,
                        remoteDnsType = remoteType,
                        remoteDnsDomain = remoteDomain.trim(),
                        remoteDnsIp = remoteIp.trim(),
                        domesticDnsType = domesticType,
                        domesticDnsDomain = domesticDomain.trim(),
                        domesticDnsIp = domesticIp.trim(),
                        dnsHosts = lines(hosts).mapNotNull { line ->
                            val parts = line.split(Regex("\\s+"), limit = 2)
                            if (parts.size == 2) parts[0] to parts[1] else null
                        }.toMap(),
                        geoipUrl = geoipUrl.trim(),
                        geositeUrl = geositeUrl.trim(),
                        directDomains = lines(directDomains),
                        directIps = lines(directIps),
                        proxyDomains = lines(proxyDomains),
                        proxyIps = lines(proxyIps),
                        blockDomains = lines(blockDomains),
                        blockIps = lines(blockIps),
                    ),
                )
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            SectionTitle(stringResource(R.string.routing_general))
            Field(R.string.routing_title, name) { name = it }
            Spacer(Modifier.height(8.dp))
            SettingsGroup {
                SwitchRow(stringResource(R.string.global_proxy), globalProxy, stringResource(R.string.global_proxy_hint)) {
                    globalProxy = it
                }
                ChoiceRow(
                    title = stringResource(R.string.domain_strategy),
                    options = RoutingProfile.DOMAIN_STRATEGIES,
                    selected = strategy,
                    label = { it },
                    onSelect = { strategy = it },
                )
            }

            SectionTitle(stringResource(R.string.remote_dns))
            DnsFields(remoteType, remoteDomain, remoteIp, { remoteType = it }, { remoteDomain = it }, { remoteIp = it })
            SectionTitle(stringResource(R.string.domestic_dns))
            DnsFields(domesticType, domesticDomain, domesticIp, { domesticType = it }, { domesticDomain = it }, { domesticIp = it })
            HintText(stringResource(R.string.dns_hint))
            SectionTitle(stringResource(R.string.dns_hosts))
            RuleField(stringResource(R.string.dns_hosts_hint), hosts) { hosts = it }

            SectionTitle(stringResource(R.string.geo_files))
            Field(R.string.geoip_url, geoipUrl) { geoipUrl = it }
            Spacer(Modifier.height(8.dp))
            Field(R.string.geosite_url, geositeUrl) { geositeUrl = it }
            HintText(stringResource(R.string.geo_files_hint))

            SectionTitle(stringResource(R.string.routing_rules))
            HintText(stringResource(R.string.routing_syntax_hint))
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RuleField(stringResource(R.string.routing_direct_domains), directDomains) { directDomains = it }
                RuleField(stringResource(R.string.routing_direct_ips), directIps) { directIps = it }
                RuleField(stringResource(R.string.routing_proxy_domains), proxyDomains) { proxyDomains = it }
                RuleField(stringResource(R.string.routing_proxy_ips), proxyIps) { proxyIps = it }
                RuleField(stringResource(R.string.routing_block_domains), blockDomains) { blockDomains = it }
                RuleField(stringResource(R.string.routing_block_ips), blockIps) { blockIps = it }
            }
        }
    }
}

@Composable
private fun DnsFields(
    type: String,
    domain: String,
    ip: String,
    onType: (String) -> Unit,
    onDomain: (String) -> Unit,
    onIp: (String) -> Unit,
) {
    SettingsGroup {
        SegmentedRow(stringResource(R.string.dns_type), RoutingProfile.DNS_TYPES, type, { it }, onType)
    }
    Spacer(Modifier.height(8.dp))
    Field(R.string.dns_domain, domain, onDomain)
    Spacer(Modifier.height(8.dp))
    Field(R.string.dns_ip, ip, onIp)
}

@Composable
private fun Field(label: Int, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        singleLine = true,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    )
}

@Composable
private fun RuleField(label: String, value: String, onChange: (String) -> Unit) {
    Column(Modifier.padding(horizontal = 12.dp)) {
        Text(
            label,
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

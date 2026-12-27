package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.LimCoreApp
import com.limcore.vpn.R
import com.limcore.vpn.app
import com.limcore.vpn.data.ConnectionOptions
import com.limcore.vpn.data.GeoData
import com.limcore.vpn.data.GeoFileState
import com.limcore.vpn.data.GeoFiles
import com.limcore.vpn.data.RoutingEntry
import com.limcore.vpn.data.RoutingError
import com.limcore.vpn.data.RoutingImport
import com.limcore.vpn.data.RoutingManager
import com.limcore.vpn.data.RoutingProfile
import com.limcore.vpn.data.RoutingStore
import com.limcore.vpn.ui.formatBytes
import com.limcore.vpn.ui.InputDialog
import com.limcore.vpn.ui.LimTextField
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.decodePicture
import com.limcore.vpn.ui.theme.LocalPingColors
import com.limcore.vpn.ui.theme.appBackground
import com.limcore.vpn.vpn.GeoFailure
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * Routing profiles per owner (docs/happ-spec/routing.md, the same pages as the Windows/Linux
 * app's): Settings → «Правила маршрутизации» (the library), each subscription's «Маршрутизация»
 * (the owner page), the profile editor, «Редактировать правила», the list editor and the tag
 * picker, with the owner picker, name, replace and copy dialogs. Every change is saved at once
 * and applies on the next connect.
 */

/** What the routing pages ask the user and the imports waiting for an answer; one per activity. */
class RoutingUi(private val context: Context, private val toast: (String) -> Unit) {
    private val app: LimCoreApp get() = context.app
    private val manager: RoutingManager get() = app.routing

    sealed interface Dialog {
        /** «В какую подписку добавить данный профиль?»; [create]: then the name dialog, else the pending import. */
        data class Owner(val create: Boolean) : Dialog

        data class Name(val ownerId: String) : Dialog

        data object Replace : Dialog

        data class Copy(val ownerId: String) : Dialog
    }

    var dialog by mutableStateOf<Dialog?>(null)

    /** A profile to open after an import or create: owner id and name. */
    var openRequest by mutableStateOf<Pair<String, String>?>(null)

    /** Routing pages on screen (they take [openRequest]; otherwise the activity opens them). */
    var pagesShown by mutableIntStateOf(0)

    /** Tags of a profile's geo file read for the tag picker: "<profile id>/<kind>" → sorted tags. */
    val tags = mutableStateMapOf<String, List<String>>()

    private var pending: RoutingImport? = null
    private var pendingOwner = ""
    private var pendingCopy: Triple<String, String, String>? = null

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)

    fun ownerName(ownerId: String): String =
        if (ownerId == RoutingStore.SERVER_LIST) text(R.string.rt_server_list)
        else app.repository.data.value.subscriptions.firstOrNull { it.id == ownerId }?.title ?: ownerId

    fun errorText(error: RoutingError): String = text(
        when (error) {
            RoutingError.INVALID_DATA -> R.string.rt_invalid_data
            RoutingError.INVALID_NAME -> R.string.rt_invalid_name
            RoutingError.NAME_TAKEN -> R.string.rt_name_taken
            RoutingError.INVALID_GEOIP_URL -> R.string.rt_invalid_geoip
            RoutingError.INVALID_GEOSITE_URL -> R.string.rt_invalid_geosite
        },
    )

    private val connected get() = VpnController.statusFlow.value.state != VpnState.DISCONNECTED

    /** A link, payload or JSON from the clipboard, a QR code or a deep link; [ownerId] null asks where to put it. */
    fun importText(raw: String?, ownerId: String?) {
        val payload = RoutingImport.parse(raw.orEmpty())
        if (payload.action == RoutingImport.Action.OFF) {
            // From a link the user opened: the owner of the connection's server.
            val owner = ownerId ?: app.repository.selectedProfile?.let(ConnectionOptions::ownerOf) ?: RoutingStore.SERVER_LIST
            manager.routingOff(owner, RoutingManager.Source.USER)
            toast(text(R.string.rt_routing_off_owner, ownerName(owner)))
            return
        }
        if (payload.profile == null) return toast(errorText(payload.error ?: RoutingError.INVALID_DATA))
        pending = payload
        pendingCopy = null
        if (ownerId == null) dialog = Dialog.Owner(create = false) else finishImport(ownerId, false)
    }

    fun chooseOwner(ownerId: String, create: Boolean) {
        dialog = null
        if (create) dialog = Dialog.Name(ownerId) else finishImport(ownerId, false)
    }

    private fun finishImport(ownerId: String, replace: Boolean) {
        val payload = pending ?: return
        val out = manager.import(payload, ownerId, RoutingManager.Source.USER, replace)
        if (out.needsConfirm) {
            pendingOwner = ownerId
            dialog = Dialog.Replace
            return
        }
        pending = null
        outcome(out, payload.skippedRules)
    }

    private fun outcome(out: RoutingManager.Outcome, skippedRules: Int) {
        out.error?.let { return toast(errorText(it)) }
        var message = text(if (out.added) R.string.rt_added else R.string.rt_updated)
        // v2RayTun's rules that only name ports, networks or protocols have no place in a profile.
        if (skippedRules > 0) message += text(R.string.rt_skipped, skippedRules)
        toast(message)
        openRequest = out.ownerId to out.name
    }

    fun confirmReplace(replace: Boolean) {
        dialog = null
        val copy = pendingCopy
        if (!replace) {
            pending = null
            pendingCopy = null
        } else if (pending != null) {
            finishImport(pendingOwner, true)
        } else if (copy != null) {
            pendingCopy = null
            outcome(manager.copy(copy.first, copy.second, copy.third, true), 0)
        }
    }

    /** The name dialog's «Создать»: the error to show, or null once the profile is there. */
    fun create(ownerId: String, name: String): String? {
        manager.create(ownerId, name)?.let { return errorText(it) }
        dialog = null
        toast(text(R.string.rt_added))
        openRequest = ownerId to name.trim()
        return null
    }

    fun copy(fromOwner: String, fromName: String, toOwner: String) {
        dialog = null
        val out = manager.copy(fromOwner, fromName, toOwner, false)
        if (out.needsConfirm) {
            pending = null
            pendingCopy = Triple(fromOwner, fromName, toOwner)
            dialog = Dialog.Replace
            return
        }
        outcome(out, 0)
    }

    fun select(ownerId: String, name: String) {
        if (manager.store.value.owner(ownerId)?.selected == name) return
        manager.select(ownerId, name)
        if (connected) toast(text(R.string.rt_applies_restart))
    }

    fun setEnabled(ownerId: String, enabled: Boolean) {
        if (manager.isJsonOwner(ownerId)) return toast(text(R.string.rt_json_switch))
        if (!manager.setEnabled(ownerId, enabled)) return toast(text(R.string.rt_no_profiles))
        if (connected) toast(text(R.string.rt_applies_restart))
    }

    fun exportSelected(ownerId: String) {
        val entry = manager.store.value.owner(ownerId)?.selectedEntry ?: return toast(text(R.string.rt_export_none))
        copyText(RoutingProfile.exportLink(entry.profile))
    }

    fun copyText(value: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("LimCore routing", value))
        toast(text(R.string.rt_copied))
    }

    fun clipboard(): String? = context.getSystemService(ClipboardManager::class.java)
        .primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()

    fun message(value: String) = toast(value)

    /** Reads a profile's geo file for the tag picker; false (with a toast) if it can't be read. */
    suspend fun readTags(profileId: String, kind: String): Boolean {
        val file = File(manager.geoDir(profileId), if (kind == GEOIP_KIND) GeoFiles.GEOIP else GeoFiles.GEOSITE)
        val result = withContext(Dispatchers.IO) { runCatching { GeoData.readFile(file).distinct().sortedBy { it.lowercase() } } }
        result.onSuccess { tags["$profileId/$kind"] = it }
            .onFailure { toast(text(R.string.rt_tags_failed, file.name, it.message ?: it.toString())) }
        return result.isSuccess
    }

    companion object {
        const val GEOIP_KIND = "geoip"
        const val GEOSITE_KIND = "geosite"
    }
}

/** A routing page: "lib", "owner", "profile", "rules", "list", "tags" and its arguments. */
private data class RoutingPage(val kind: String, val owner: String = "", val name: String = "", val outbound: String = "", val tag: String = "") {
    fun encode() = listOf(kind, owner, name, outbound, tag).joinToString(SEP)

    companion object {
        const val SEP = "\u0001"

        fun decode(text: String) = text.split(SEP).let { RoutingPage(it[0], it.getOrElse(1) { "" }, it.getOrElse(2) { "" }, it.getOrElse(3) { "" }, it.getOrElse(4) { "" }) }
    }
}

/**
 * The routing pages from Settings ([ownerId] null: the library) or from a server group's
 * «Маршрутизация» (the owner page of a subscription or of the server list).
 */
@Composable
fun RoutingScreen(ui: RoutingUi, ownerId: String?, onBack: () -> Unit) {
    val start = if (ownerId == null) RoutingPage("lib") else RoutingPage("owner", ownerId)
    var stack by rememberSaveable { mutableStateOf(listOf(start.encode())) }
    fun push(page: RoutingPage) {
        stack = stack + page.encode()
    }
    fun pop() {
        if (stack.size <= 1) onBack() else stack = stack.dropLast(1)
    }
    DisposableEffect(Unit) {
        ui.pagesShown++
        onDispose { ui.pagesShown-- }
    }
    LaunchedEffect(ui.openRequest) {
        val (owner, name) = ui.openRequest ?: return@LaunchedEffect
        ui.openRequest = null
        push(RoutingPage("profile", owner, name))
    }
    BackHandler(enabled = stack.size > 1) { pop() }
    AnimatedContent(
        targetState = stack,
        transitionSpec = {
            val forward = targetState.size > initialState.size
            (slideInHorizontally(tween(260)) { if (forward) it / 4 else -it / 4 } + fadeIn(tween(260))) togetherWith
                (slideOutHorizontally(tween(260)) { if (forward) -it / 8 else it / 8 } + fadeOut(tween(180)))
        },
        label = "routing",
    ) { shown ->
        val page = RoutingPage.decode(shown.last())
        when (page.kind) {
            "lib" -> LibraryPage(ui, ::pop, ::push)
            "owner" -> OwnerPage(ui, page.owner, ::pop, ::push)
            "profile" -> ProfileEditorPage(ui, page.owner, page.name, ::pop, ::push)
            "rules" -> RulesPage(ui, page.owner, page.name, ::pop, ::push)
            "list" -> ListEditorPage(ui, page.owner, page.name, page.outbound, ::pop, ::push)
            "tags" -> TagPickerPage(ui, page.owner, page.name, page.outbound, page.tag, ::pop)
        }
    }
}

/** A page with the top bar (and its ⋮ menu) over scrolling content. */
@Composable
private fun RoutingPageFrame(
    title: String,
    onBack: () -> Unit,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .appBackground(),
    ) {
        ScreenTopBar(title, onBack) {
            if (menu != null) {
                var open by remember { mutableStateOf(false) }
                Box {
                    ActionIcon(LucideIcons.MoreVertical, R.string.more) { open = true }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }) { menu { open = false } }
                }
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) { content() }
    }
}

@Composable
private fun MenuEntry(icon: ImageVector?, text: String, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = icon?.let { { Icon(it, null, Modifier.size(20.dp)) } },
        enabled = enabled,
        onClick = onClick,
    )
}

// ---- 2.1 The library ----

@Composable
private fun LibraryPage(ui: RoutingUi, onBack: () -> Unit, push: (RoutingPage) -> Unit) {
    val context = LocalContext.current
    val app = context.app
    val manager = app.routing
    val store by manager.store.collectAsStateWithLifecycle()
    val downloads by manager.downloads.collectAsStateWithLifecycle()
    val data by app.repository.data.collectAsStateWithLifecycle()
    val userAgent by app.settings.geoUserAgent.state.collectAsStateWithLifecycle()
    val uri = LocalUriHandler.current
    val qrFailed = stringResource(R.string.rt_qr_failed)
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked ->
        if (picked == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { decodePicture(context, picked) }.getOrNull() }
            if (text == null) ui.message(qrFailed) else ui.importText(text, null)
        }
    }
    RoutingPageFrame(
        title = stringResource(R.string.rt_title),
        onBack = onBack,
        menu = { close ->
            MenuEntry(LucideIcons.RoutePlus, stringResource(R.string.rt_add_profile)) {
                close()
                ui.dialog = RoutingUi.Dialog.Owner(create = true)
            }
            MenuEntry(LucideIcons.RouteImport, stringResource(R.string.rt_import_clipboard)) {
                close()
                ui.importText(ui.clipboard(), null)
            }
            MenuEntry(LucideIcons.QrCode, stringResource(R.string.rt_qr)) {
                close()
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        },
    ) {
        Spacer(Modifier.padding(top = 4.dp))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.user_agent),
                options = GeoFiles.USER_AGENTS.keys.toList(),
                selected = userAgent,
                label = { userAgentLabel(it) },
                onSelect = { app.settings.geoUserAgent.set(it) },
            )
        }
        HintText(stringResource(R.string.rt_library_hint))
        Text(
            stringResource(R.string.rt_faq),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(8.dp))
                .clickable { runCatching { uri.openUri(FAQ_URL) } }
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
        // One group per owner with profiles: the server list first, then the subscriptions in their order.
        remember(store, data) { manager.ownersWithProfiles(store) }.forEach { ownerId ->
            val owner = store.owner(ownerId) ?: return@forEach
            val json = remember(data, ownerId) { manager.isJsonOwner(ownerId) }
            SectionTitle(ui.ownerName(ownerId))
            SettingsGroup {
                owner.profiles.forEach { entry ->
                    val downloading = entry.profile.id in downloads
                    ProfileRow(
                        entry = entry,
                        downloading = downloading,
                        radio = null,
                        onOpen = { push(RoutingPage("profile", ownerId, entry.profile.name)) },
                        onDelete = if (json || downloading) null else ({ manager.remove(ownerId, entry.profile.name) }),
                    )
                }
            }
        }
    }
}

@Composable
private fun userAgentLabel(key: String) = when (key) {
    "chrome-win" -> "Chrome (Windows)"
    "safari-mac" -> "Safari (macOS)"
    "safari-ios" -> "Safari (iOS)"
    "firefox" -> "Firefox"
    "chrome-android" -> "Chrome (Android)"
    "limcore" -> "LimCore"
    else -> key
}

/**
 * A profile in a list: the name, a spinner while its geo files download, a red mark when they
 * failed, a chevron; [radio] (the owner page) selects it, a long press offers «Удалить».
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProfileRow(
    entry: RoutingEntry,
    downloading: Boolean,
    radio: Boolean?,
    radioEnabled: Boolean = true,
    dimmed: Boolean = false,
    onSelect: () -> Unit = {},
    onOpen: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.surfaceContainer)
                .combinedClickable(onClick = onOpen, onLongClick = onDelete?.let { { menu = true } })
                .padding(start = if (radio != null) 8.dp else 20.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)
                .heightIn(min = 44.dp)
                .alpha(if (dimmed) 0.5f else 1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (radio != null) {
                RadioButton(selected = radio, onClick = if (radioEnabled) onSelect else null, enabled = radioEnabled)
            }
            Text(entry.profile.name, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (downloading) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            if (entry.geoError && !downloading) {
                Icon(LucideIcons.Info, stringResource(if (entry.notAvailable) R.string.rt_geo_error else R.string.rt_geo_retained), Modifier.size(20.dp), tint = colors.error)
                Spacer(Modifier.width(8.dp))
            }
            Icon(LucideIcons.ChevronRight, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            MenuEntry(LucideIcons.Trash, stringResource(R.string.delete)) {
                menu = false
                onDelete?.invoke()
            }
        }
    }
}

// ---- 2.8 A subscription's «Маршрутизация» ----

@Composable
private fun OwnerPage(ui: RoutingUi, ownerId: String, onBack: () -> Unit, push: (RoutingPage) -> Unit) {
    val app = LocalContext.current.app
    val manager = app.routing
    val store by manager.store.collectAsStateWithLifecycle()
    val downloads by manager.downloads.collectAsStateWithLifecycle()
    val data by app.repository.data.collectAsStateWithLifecycle()
    val owner = store.owner(ownerId)
    val json = remember(data, ownerId) { manager.isJsonOwner(ownerId) }
    val name = remember(data, ownerId) { ui.ownerName(ownerId) }
    RoutingPageFrame(
        title = name,
        onBack = onBack,
        menu = if (json) null else ({ close ->
            MenuEntry(LucideIcons.RouteImport, stringResource(R.string.rt_import_short)) {
                close()
                ui.importText(ui.clipboard(), ownerId)
            }
            MenuEntry(LucideIcons.RoutePlus, stringResource(R.string.rt_create_new)) {
                close()
                ui.dialog = RoutingUi.Dialog.Name(ownerId)
            }
            MenuEntry(LucideIcons.Copy, stringResource(R.string.rt_copy_from)) {
                close()
                ui.dialog = RoutingUi.Dialog.Copy(ownerId)
            }
            MenuEntry(LucideIcons.Share, stringResource(R.string.rt_export_selected)) {
                close()
                ui.exportSelected(ownerId)
            }
        }),
    ) {
        SectionTitle(stringResource(R.string.rt_general))
        SettingsGroup {
            NavigationRow(stringResource(R.string.rt_sub_name), name)
            // A JSON subscription's routing is on unless its provider turned it off; its switch is locked.
            val enabled = if (json) owner?.providerDisabled != true else owner?.enabled == true && owner.providerDisabled != true
            SwitchRow(stringResource(R.string.rt_enable), enabled) { ui.setEnabled(ownerId, it) }
            if (!json && ownerId != RoutingStore.SERVER_LIST) {
                SwitchRow(stringResource(R.string.rt_ignore), owner?.ignoreProfile == true) { manager.setIgnore(ownerId, it) }
            }
        }
        if (json || ownerId == RoutingStore.SERVER_LIST) {
            HintText(stringResource(R.string.rt_json_hint) + if (json) stringResource(R.string.rt_json_locked) else "")
        }
        if (owner != null && owner.profiles.isNotEmpty()) {
            SectionTitle(stringResource(R.string.rt_choose))
            SettingsGroup {
                owner.profiles.forEach { entry ->
                    val downloading = entry.profile.id in downloads
                    val selectable = !json && !entry.notAvailable
                    ProfileRow(
                        entry = entry,
                        downloading = downloading,
                        radio = owner.selected == entry.profile.name,
                        radioEnabled = selectable,
                        dimmed = !selectable,
                        onSelect = { ui.select(ownerId, entry.profile.name) },
                        onOpen = { push(RoutingPage("profile", ownerId, entry.profile.name)) },
                        onDelete = if (json || downloading) null else ({ manager.remove(ownerId, entry.profile.name) }),
                    )
                }
            }
        }
    }
}

// ---- 2.2 The profile editor ----

private fun fileState(context: Context, state: GeoFileState): String {
    if (state.time <= 0) return context.getString(R.string.rt_never)
    val time = SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.ROOT).format(Date(state.time * 1000))
    return context.getString(R.string.rt_file_state, time, formatBytes(state.size, context.resources.configuration.locales[0]))
}

@Composable
private fun ProfileEditorPage(ui: RoutingUi, ownerId: String, name: String, onBack: () -> Unit, push: (RoutingPage) -> Unit) {
    val context = LocalContext.current
    val manager = context.app.routing
    val store by manager.store.collectAsStateWithLifecycle()
    val downloads by manager.downloads.collectAsStateWithLifecycle()
    val data by context.app.repository.data.collectAsStateWithLifecycle()
    val entry = store.owner(ownerId)?.find(name)
    if (entry == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val profile = entry.profile
    val restricted = remember(data, ownerId) { manager.isJsonOwner(ownerId) }
    val progress = downloads[profile.id]
    // The field being edited in a dialog: its key and the text.
    var editing by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun update(change: (RoutingProfile) -> RoutingProfile) {
        manager.update(ownerId, name, change)?.let { ui.message(ui.errorText(it)) }
    }
    RoutingPageFrame(
        title = name,
        onBack = onBack,
        menu = { close ->
            MenuEntry(LucideIcons.Link, stringResource(R.string.rt_export_clipboard)) {
                close()
                ui.copyText(RoutingProfile.exportLink(profile))
            }
            MenuEntry(LucideIcons.Braces, stringResource(R.string.rt_export_json)) {
                close()
                ui.copyText(RoutingProfile.exportJson(profile))
            }
        },
    ) {
        Spacer(Modifier.padding(top = 4.dp))
        SettingsGroup { NavigationRow(stringResource(R.string.rt_name_title), name) }
        AnimatedVisibility(entry.geoError && progress == null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 12.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(LucideIcons.Info, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                Text(stringResource(if (entry.notAvailable) R.string.rt_geo_error else R.string.rt_geo_retained), fontSize = 13.sp, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        }
        val jsonGeoLocked = stringResource(R.string.rt_json_geo_locked)
        for ((kind, url, state) in listOf(
            Triple(RoutingUi.GEOIP_KIND, profile.geoipUrl, entry.geoip),
            Triple(RoutingUi.GEOSITE_KIND, profile.geositeUrl, entry.geosite),
        )) {
            Spacer(Modifier.padding(top = 12.dp))
            SettingsGroup {
                GeoCard(
                    kind = kind,
                    url = url,
                    status = if (progress != null) stringResource(R.string.rt_downloading, progress)
                    else stringResource(R.string.rt_last_updated, fileState(context, state)),
                    restricted = restricted,
                    downloading = progress != null,
                    onEditUrl = { if (restricted) ui.message(jsonGeoLocked) else editing = kind to url },
                    onRefresh = { manager.download(ownerId, name) },
                )
            }
        }
        if (!restricted) {
            SectionTitle(stringResource(R.string.rt_custom))
            SettingsGroup {
                NavigationRow(stringResource(R.string.rt_edit_rules)) { push(RoutingPage("rules", ownerId, name)) }
            }
            SectionTitle(stringResource(R.string.rt_domain_settings))
            SettingsGroup {
                SwitchRow(stringResource(R.string.rt_fake_dns), profile.fakeDns) { on -> update { it.copy(fakeDns = on) } }
                ChoiceRow(
                    title = stringResource(R.string.rt_domain_strategy),
                    options = RoutingProfile.DOMAIN_STRATEGIES,
                    selected = profile.domainStrategy,
                    label = { it },
                    onSelect = { value -> update { it.copy(domainStrategy = value) } },
                )
            }
        }
        // The remote DNS; a JSON subscription's profile names it Tunnel DNS (it feeds the VPN's DNS), read-only.
        SectionTitle(if (restricted) stringResource(R.string.rt_tunnel_dns) else stringResource(R.string.rt_remote_dns))
        DnsGroup(
            typeTitle = if (restricted) stringResource(R.string.rt_tunnel_dns_type) else stringResource(R.string.rt_remote_dns_type),
            urlTitle = if (restricted) stringResource(R.string.rt_tunnel_domain) else "URL",
            ipTitle = if (restricted) stringResource(R.string.rt_tunnel_ip) else "IP",
            type = profile.remoteDnsType,
            url = profile.remoteDnsDomain,
            ip = profile.remoteDnsIp,
            enabled = !restricted,
            onType = { value -> update { it.copy(remoteDnsType = value) } },
            onEdit = { key, value -> editing = key to value },
            urlKey = "remoteDnsDomain",
            ipKey = "remoteDnsIp",
        )
        if (!restricted) {
            SectionTitle(stringResource(R.string.rt_local_dns))
            DnsGroup(
                typeTitle = stringResource(R.string.rt_local_dns_type),
                urlTitle = "URL",
                ipTitle = "IP",
                type = profile.domesticDnsType,
                url = profile.domesticDnsDomain,
                ip = profile.domesticDnsIp,
                enabled = true,
                onType = { value -> update { it.copy(domesticDnsType = value) } },
                onEdit = { key, value -> editing = key to value },
                urlKey = "domesticDnsDomain",
                ipKey = "domesticDnsIp",
            )
            Spacer(Modifier.padding(top = 20.dp))
            SettingsGroup {
                NavigationRow(stringResource(R.string.rt_delete_config), danger = true, onClick = {
                    manager.remove(ownerId, name)
                    onBack()
                })
            }
        }
    }

    editing?.let { (key, initial) ->
        var value by remember(key) { mutableStateOf(initial) }
        InputDialog(
            title = when (key) {
                RoutingUi.GEOIP_KIND -> "geoip"
                RoutingUi.GEOSITE_KIND -> "geosite"
                "remoteDnsIp", "domesticDnsIp" -> "IP"
                else -> "URL"
            },
            value = value,
            onValueChange = { value = it },
            onConfirm = {
                val text = value.trim()
                editing = null
                update {
                    when (key) {
                        RoutingUi.GEOIP_KIND -> it.copy(geoipUrl = text)
                        RoutingUi.GEOSITE_KIND -> it.copy(geositeUrl = text)
                        "remoteDnsDomain" -> it.copy(remoteDnsDomain = text)
                        "remoteDnsIp" -> it.copy(remoteDnsIp = text)
                        "domesticDnsDomain" -> it.copy(domesticDnsDomain = text)
                        "domesticDnsIp" -> it.copy(domesticDnsIp = text)
                        else -> it
                    }
                }
            },
            onDismiss = { editing = null },
            confirmLabel = stringResource(R.string.save),
            cancelLabel = stringResource(R.string.cancel),
            keyboardType = KeyboardType.Uri,
            mono = true,
        )
    }
}

/** A geo file: its name, URL (tap to change), last download or progress, and a refresh button. */
@Composable
private fun GeoCard(
    kind: String,
    url: String,
    status: String,
    restricted: Boolean,
    downloading: Boolean,
    onEditUrl: () -> Unit,
    onRefresh: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(kind, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(
                url.ifEmpty { stringResource(R.string.rt_bundled_file) },
                fontSize = 13.sp,
                color = if (restricted) colors.onSurfaceVariant else colors.primary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(onClick = onEditUrl),
            )
            Text(status, fontSize = 12.sp, color = colors.onSurfaceVariant)
        }
        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            if (downloading) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                IconButton(onClick = onRefresh) { Icon(LucideIcons.Refresh, stringResource(R.string.rt_update), Modifier.size(22.dp)) }
            }
        }
    }
}

@Composable
private fun DnsGroup(
    typeTitle: String,
    urlTitle: String,
    ipTitle: String,
    type: String,
    url: String,
    ip: String,
    enabled: Boolean,
    onType: (String) -> Unit,
    onEdit: (key: String, value: String) -> Unit,
    urlKey: String,
    ipKey: String,
) {
    SettingsGroup {
        if (enabled) {
            ChoiceRow(typeTitle, RoutingProfile.DNS_TYPES, type, { it }, onType)
        } else {
            ValueRow(typeTitle, type, onClick = null)
        }
        // The URL collapses for DoU.
        ExpandableRows(type == RoutingProfile.DNS_DOH) {
            ValueRow(urlTitle, url, onClick = if (enabled) ({ onEdit(urlKey, url) }) else null)
        }
        ValueRow(ipTitle, ip, onClick = if (enabled) ({ onEdit(ipKey, ip) }) else null)
    }
}

// ---- 2.3 «Редактировать правила» ----

private fun orderLabel(order: String) = order.split('-').joinToString(" → ") { it.replaceFirstChar(Char::uppercase) }

@Composable
private fun outboundTitle(outbound: String) = when (outbound) {
    RoutingProfile.PROXY -> stringResource(R.string.rt_proxy)
    RoutingProfile.DIRECT -> "Direct"
    else -> "Block"
}

@Composable
private fun RulesPage(ui: RoutingUi, ownerId: String, name: String, onBack: () -> Unit, push: (RoutingPage) -> Unit) {
    val manager = LocalContext.current.app.routing
    val store by manager.store.collectAsStateWithLifecycle()
    val profile = store.owner(ownerId)?.find(name)?.profile
    if (profile == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    fun update(change: (RoutingProfile) -> RoutingProfile) {
        manager.update(ownerId, name, change)?.let { ui.message(ui.errorText(it)) }
    }
    RoutingPageFrame(stringResource(R.string.rt_edit_rules), onBack) {
        SectionTitle(stringResource(R.string.rt_proxy_settings))
        SettingsGroup {
            SwitchRow(stringResource(R.string.rt_global_proxy), profile.globalProxy) { on -> update { it.copy(globalProxy = on) } }
        }
        HintText(stringResource(R.string.rt_global_proxy_hint))
        SectionTitle(stringResource(R.string.rt_routing_order))
        SettingsGroup {
            ChoiceRow(
                title = stringResource(R.string.rt_rule_order),
                options = RoutingProfile.ROUTE_ORDERS,
                selected = profile.routeOrder,
                label = { orderLabel(it) },
                onSelect = { value -> update { it.copy(routeOrder = value) } },
            )
        }
        SectionTitle(stringResource(R.string.rt_title))
        SettingsGroup {
            RoutingProfile.OUTBOUNDS.forEach { outbound ->
                NavigationRow(outboundTitle(outbound)) { push(RoutingPage("list", ownerId, name, outbound)) }
            }
        }
    }
}

// ---- 2.4 The list editor ----

@Composable
private fun ListEditorPage(ui: RoutingUi, ownerId: String, name: String, outbound: String, onBack: () -> Unit, push: (RoutingPage) -> Unit) {
    val manager = LocalContext.current.app.routing
    val entry = manager.store.collectAsStateWithLifecycle().value.owner(ownerId)?.find(name)
    if (entry == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val profileId = entry.profile.id
    var text by remember { mutableStateOf(manager.rulesText(ownerId, name, outbound)) }
    var saved by remember { mutableStateOf(text) }
    fun save() {
        if (text == saved) return
        manager.setRulesText(ownerId, name, outbound, text)
        saved = text
    }
    // Saved a second after the last keystroke and when leaving the page.
    LaunchedEffect(text) {
        delay(1000)
        save()
    }
    DisposableEffect(Unit) { onDispose { save() } }
    var reading by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun openTags(kind: String) {
        if (reading != null) return
        save()
        reading = kind
        scope.launch {
            val ok = ui.readTags(profileId, kind)
            reading = null
            if (ok) push(RoutingPage("tags", ownerId, name, outbound, kind))
        }
    }
    val title = outboundTitle(outbound)
    var confirm by rememberSaveable { mutableStateOf<Int?>(null) }
    if (confirm != null) {
        val clear = confirm == R.string.rt_clear
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(if (clear) R.string.rt_clear_question else R.string.rt_default_question)) },
            text = { Text(stringResource(R.string.rt_replace_list, title)) },
            confirmButton = {
                TextButton(onClick = {
                    text = if (clear) "" else manager.defaultRulesText(ownerId, name, outbound) ?: text
                    confirm = null
                    save()
                }) { Text(stringResource(if (clear) R.string.rt_clear else R.string.rt_replace)) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    RoutingPageFrame(title, { save(); onBack() }) {
        Row(Modifier.padding(start = 28.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.rt_list_header, title),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f),
            )
            var menu by remember { mutableStateOf(false) }
            Box {
                ActionIcon(LucideIcons.MoreVertical, R.string.more) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MenuEntry(LucideIcons.X, stringResource(R.string.rt_clear), enabled = text.isNotEmpty()) {
                        menu = false
                        confirm = R.string.rt_clear
                    }
                    MenuEntry(LucideIcons.Plus, stringResource(R.string.rt_add_lan)) {
                        menu = false
                        text = RoutingProfile.addLocalNetworks(text)
                    }
                    // Restores this list from the profile as last imported, when there is one.
                    val default = manager.defaultRulesText(ownerId, name, outbound)
                    MenuEntry(LucideIcons.Refresh, stringResource(R.string.rt_set_default), enabled = default != null && default != text) {
                        menu = false
                        confirm = R.string.rt_set_default
                    }
                }
            }
        }
        LimTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = stringResource(R.string.rt_list_example),
            singleLine = false,
            mono = true,
            keyboardType = KeyboardType.Uri,
            minHeight = 260.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        )
        Spacer(Modifier.padding(top = 8.dp))
        SettingsGroup {
            TagsRow(stringResource(R.string.rt_tags_geosite), reading == RoutingUi.GEOSITE_KIND) { openTags(RoutingUi.GEOSITE_KIND) }
            TagsRow(stringResource(R.string.rt_tags_geoip), reading == RoutingUi.GEOIP_KIND) { openTags(RoutingUi.GEOIP_KIND) }
        }
    }
}

/** «Показывать теги в …» with an ⓘ that spins while the file is read. */
@Composable
private fun TagsRow(title: String, reading: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val angle = if (reading && android.animation.ValueAnimator.areAnimatorsEnabled()) {
        val spin = rememberInfiniteTransition(label = "tags")
        spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "angle").value
    } else 0f
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .clickable(enabled = !reading, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Icon(
            if (reading) LucideIcons.LoaderCircle else LucideIcons.Info,
            null,
            Modifier
                .size(20.dp)
                .rotate(angle),
            tint = colors.onSurfaceVariant,
        )
    }
}

// ---- 2.5 The tag picker ----

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TagPickerPage(ui: RoutingUi, ownerId: String, name: String, outbound: String, kind: String, onBack: () -> Unit) {
    val manager = LocalContext.current.app.routing
    val store by manager.store.collectAsStateWithLifecycle()
    val entry = store.owner(ownerId)?.find(name)
    if (entry == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val key = "${entry.profile.id}/$kind"
    val all = ui.tags[key]
    // After the process was restored the file is read again.
    LaunchedEffect(key) { if (all == null && !ui.readTags(entry.profile.id, kind)) onBack() }
    var query by rememberSaveable { mutableStateOf("") }
    val prefix = if (kind == RoutingUi.GEOIP_KIND) "geoip:" else "geosite:"
    val text = remember(entry.profile, outbound) {
        (entry.profile.sites(outbound) + entry.profile.ips(outbound)).joinToString("\n")
    }
    val selected = remember(text) { text.splitToSequence('\n', ',').map { it.trim().lowercase() }.toHashSet() }
    val good = LocalPingColors.current.good
    Column(
        Modifier
            .fillMaxSize()
            .appBackground(),
    ) {
        ScreenTopBar(if (kind == RoutingUi.GEOIP_KIND) "Geoip" else "Geosite", onBack)
        LimTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.rt_search),
            leading = { Icon(LucideIcons.Search, null, Modifier.padding(start = 4.dp, end = 8.dp).size(18.dp)) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
        val shown = remember(all, query) {
            val term = query.trim().let { if (it.startsWith(prefix, ignoreCase = true)) it.drop(prefix.length) else it }
            all.orEmpty().filter { it.isNotBlank() && it.contains(term, ignoreCase = true) }
        }
        if (all != null && shown.isEmpty()) {
            HintText(stringResource(R.string.rt_no_tags))
        }
        val groups = remember(shown) { shown.groupBy { it.first().uppercaseChar() } }
        LazyColumn(
            Modifier
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp),
        ) {
            groups.forEach { (letter, tags) ->
                stickyHeader(key = "h$letter") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .appBackground()
                            .padding(vertical = 4.dp),
                    ) {
                        Text(
                            letter.toString(),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
                items(tags, key = { "t$it" }) { tag ->
                    val full = prefix + tag
                    val present = full.lowercase() in selected
                    Text(
                        full,
                        fontSize = 15.sp,
                        fontWeight = if (present) FontWeight.Bold else FontWeight.Normal,
                        color = if (present) good else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .toggleable(value = present, role = Role.Checkbox) {
                                manager.setRulesText(ownerId, name, outbound, RoutingManager.toggleTag(text, full))
                            }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }
}

// ---- 2.6, 2.7, 2.9 and 5.2's dialogs ----

/** The dialogs [RoutingUi] asks for; shown above whatever page is open. */
@Composable
fun RoutingDialogs(ui: RoutingUi) {
    val app = LocalContext.current.app
    val manager = app.routing
    when (val dialog = ui.dialog) {
        is RoutingUi.Dialog.Owner -> {
            val owners = remember { manager.ownerChoices() }
            AlertDialog(
                onDismissRequest = { ui.dialog = null },
                title = { Text(stringResource(R.string.rt_owner_question)) },
                text = {
                    // At most six rows show, then it scrolls.
                    Column(
                        Modifier
                            .heightIn(max = 312.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        owners.forEach { id ->
                            Text(
                                ui.ownerName(id),
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { ui.chooseOwner(id, dialog.create) }
                                    .padding(horizontal = 12.dp, vertical = 14.dp),
                            )
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { ui.dialog = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        is RoutingUi.Dialog.Name -> {
            var name by rememberSaveable { mutableStateOf("") }
            var error by remember { mutableStateOf<String?>(null) }
            InputDialog(
                title = stringResource(R.string.rt_enter_name),
                value = name,
                onValueChange = {
                    name = it.take(RoutingProfile.MAX_NAME_LENGTH)
                    error = null
                },
                onConfirm = { error = ui.create(dialog.ownerId, name) },
                onDismiss = { ui.dialog = null },
                confirmLabel = stringResource(R.string.rt_create),
                cancelLabel = stringResource(R.string.cancel),
                placeholder = stringResource(R.string.rt_name_title),
                supportingText = error ?: "${name.length}/${RoutingProfile.MAX_NAME_LENGTH}",
                isError = error != null,
                confirmEnabled = name.isNotBlank(),
            )
        }
        RoutingUi.Dialog.Replace -> AlertDialog(
            onDismissRequest = { ui.confirmReplace(false) },
            title = { Text(stringResource(R.string.rt_profile)) },
            text = { Text(stringResource(R.string.rt_replace_question)) },
            confirmButton = { TextButton(onClick = { ui.confirmReplace(true) }) { Text(stringResource(R.string.rt_replace)) } },
            dismissButton = { TextButton(onClick = { ui.confirmReplace(false) }) { Text(stringResource(R.string.cancel)) } },
        )
        is RoutingUi.Dialog.Copy -> {
            // Every other owner's profile except damaged ones and ones whose files haven't arrived.
            val sources = remember {
                val store = manager.store.value
                manager.ownersWithProfiles(store).filter { it != dialog.ownerId }.flatMap { id ->
                    store.owner(id)!!.profiles.filter { !it.geoError && !it.notAvailable }.map { id to it.profile.name }
                }
            }
            var chosen by remember { mutableStateOf<Pair<String, String>?>(null) }
            AlertDialog(
                onDismissRequest = { ui.dialog = null },
                title = { Text(stringResource(R.string.rt_copy_from)) },
                text = {
                    if (sources.isEmpty()) {
                        Text(stringResource(R.string.rt_copy_none))
                    } else {
                        Column(
                            Modifier
                                .heightIn(max = 312.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            sources.forEach { source ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .selectable(selected = chosen == source, onClick = { chosen = source })
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = chosen == source, onClick = null)
                                    Spacer(Modifier.width(12.dp))
                                    Text("${ui.ownerName(source.first)} / ${source.second}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(enabled = chosen != null, onClick = { chosen?.let { ui.copy(it.first, it.second, dialog.ownerId) } }) {
                        Text(stringResource(R.string.rt_ok))
                    }
                },
                dismissButton = { TextButton(onClick = { ui.dialog = null }) { Text(stringResource(R.string.rt_close)) } },
            )
        }
        null -> Unit
    }
}

// ---- 3.6 Geo errors at connect ----

/**
 * «Ошибка Geo файлов»: «Обновить» downloads the profile's files again (and closes once they're
 * in), «Запустить» connects without the routing profile; closing cancels the connection.
 */
@Composable
fun GeoErrorDialog(failure: GeoFailure, onUpdate: () -> Unit, onStartWithout: () -> Unit, onDismiss: () -> Unit) {
    val manager = LocalContext.current.app.routing
    val downloads by manager.downloads.collectAsStateWithLifecycle()
    val store by manager.store.collectAsStateWithLifecycle()
    val progress = downloads[failure.profileId]
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(progress, store) {
        if (progress != null) started = true
        // Both files are in: done.
        if (started && progress == null && store.byId(failure.profileId)?.second?.geoError == false) onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rt_geo_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    failure.missingCode?.let { stringResource(R.string.rt_geo_missing_code, it) } ?: failure.message,
                    fontSize = 14.sp,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(stringResource(R.string.rt_geo_dialog_text), fontSize = 14.sp)
                if (progress != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(stringResource(R.string.rt_geo_progress, progress), fontSize = 14.sp)
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(enabled = progress == null, onClick = onUpdate) { Text(stringResource(R.string.rt_update)) }
                TextButton(onClick = onStartWithout) { Text(stringResource(R.string.rt_start)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.rt_close)) } },
    )
}

private const val FAQ_URL = "https://limcore.cc/docs/routing/"

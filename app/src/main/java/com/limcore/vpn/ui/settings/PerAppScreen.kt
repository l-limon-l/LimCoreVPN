package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.ui.LimTextField
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AppSuggestion
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.data.RussianApps
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.morph.MorphIcon
import com.limcore.vpn.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class InstalledApp(val packageName: String, val label: String, val system: Boolean)

private suspend fun loadApps(context: Context): List<InstalledApp> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    pm.getInstalledApplications(0)
        .filter { it.packageName != context.packageName }
        .map { info ->
            val system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            InstalledApp(info.packageName, info.loadLabel(pm).toString(), system)
        }
        .sortedBy { it.label.lowercase() }
}

@Composable
fun PerAppScreen(
    settings: AppSettings,
    russianApps: RussianApps,
    onBack: () -> Unit,
    onChanged: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val russianList by russianApps.remote.collectAsStateWithLifecycle()
    var suggestions by remember { mutableStateOf<List<AppSuggestion>?>(null) }
    val mode by settings.perAppMode.state.collectAsStateWithLifecycle()
    val selected by settings.perAppPackages.state.collectAsStateWithLifecycle()
    val apps by produceState<List<InstalledApp>?>(null) { value = loadApps(context) }
    var showSystem by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }

    fun setSelection(packages: Set<String>) {
        settings.perAppPackages.set(packages)
        onChanged()
    }

    /** Adds package names found in [text] (one per line, or separated by commas/spaces). */
    fun importPackages(text: String) {
        val packages = text.split('\n', ',', ' ', ';').map { it.trim() }.filter { PACKAGE_NAME.matches(it) }.toSet()
        if (packages.isEmpty()) {
            onMessage(context.getString(R.string.no_packages_found))
        } else {
            setSelection(selected + packages)
            onMessage(context.resources.getQuantityString(R.plurals.apps_imported, packages.size, packages.size))
        }
    }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
            importPackages(text.orEmpty())
        }
    }

    val visible = apps.orEmpty()
        .filter { showSystem || !it.system || it.packageName in selected }
        .filter { query.isBlank() || it.label.contains(query, true) || it.packageName.contains(query, true) }
        // Selected apps first, as in the design.
        .sortedBy { it.packageName !in selected }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ScreenTopBar(stringResource(R.string.per_app_proxy), onBack) {
            IconButton(onClick = {
                searching = !searching
                if (!searching) query = ""
            }) {
                MorphIcon(if (searching) LucideIcons.X else LucideIcons.Search, stringResource(R.string.search))
            }
            Box {
                ActionIcon(LucideIcons.MoreVertical, R.string.more) { menuOpen = true }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    val close = { menuOpen = false }
                    // Happ's order.
                    MenuAction(LucideIcons.CheckCheck, close, R.string.select_all) {
                        setSelection(selected + visible.map { it.packageName })
                    }
                    MenuAction(LucideIcons.Clipboard, close, R.string.import_from_clipboard) {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        importPackages(clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty())
                    }
                    MenuAction(LucideIcons.Copy, close, R.string.export_to_clipboard) {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("packages", selected.sorted().joinToString("\n")))
                        onMessage(context.getString(R.string.copied))
                    }
                    MenuAction(LucideIcons.Invert, close, R.string.invert_selection) {
                        val shown = visible.map { it.packageName }.toSet()
                        setSelection((selected - shown) + (shown - selected))
                    }
                    MenuAction(LucideIcons.Monitor, close, if (showSystem) R.string.hide_system_apps else R.string.show_system_apps) {
                        showSystem = !showSystem
                    }
                    MenuAction(LucideIcons.Eye, close, R.string.select_tracking_apps) {
                        setSelection(selected + apps.orEmpty().map { it.packageName }.filter { russianApps.isRussian(it, russianList) })
                    }
                    MenuAction(LucideIcons.Send, close, R.string.suggest_russian_apps) {
                        scope.launch {
                            val found = russianApps.suggestions()
                            if (found.isEmpty()) onMessage(context.getString(R.string.no_russian_app_suggestions)) else suggestions = found
                        }
                    }
                    MenuAction(LucideIcons.Grid, close, R.string.select_google_apps) {
                        setSelection(selected + apps.orEmpty().map { it.packageName }.filter(AppPresets::isGoogle))
                    }
                    MenuAction(LucideIcons.X, close, R.string.clear_selection) { setSelection(emptySet()) }
                    MenuAction(LucideIcons.FileDown, close, R.string.import_from_file) {
                        openFile.launch(arrayOf("text/*"))
                    }
                }
            }
        }

        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Segmented(PerAppMode.entries, mode, { perAppModeLabel(it) }) {
                        settings.perAppMode.set(it)
                        onChanged()
                    }
                }
                Spacer(Modifier.height(12.dp))
                InfoCard(
                    stringResource(
                        when (mode) {
                            PerAppMode.OFF -> R.string.per_app_off_hint
                            PerAppMode.ON -> R.string.per_app_on_hint
                            PerAppMode.BYPASS -> R.string.per_app_bypass_hint
                        },
                    ),
                )
                val russian = apps.orEmpty().map { it.packageName }.filter { russianApps.isRussian(it, russianList) }
                if (russian.isNotEmpty()) {
                    // In "only selected" mode they're bypassed by not being selected.
                    val pending = when (mode) {
                        PerAppMode.ON -> russian.filter { it in selected }
                        PerAppMode.OFF -> russian
                        PerAppMode.BYPASS -> russian.filter { it !in selected }
                    }
                    Spacer(Modifier.height(12.dp))
                    RussianAppsCard(russian.size, done = pending.isEmpty()) {
                        if (mode == PerAppMode.ON) {
                            setSelection(selected - russian.toSet())
                        } else {
                            settings.perAppMode.set(PerAppMode.BYPASS)
                            setSelection(selected + russian)
                        }
                        onMessage(context.resources.getQuantityString(R.plurals.russian_apps_bypassed, pending.size, pending.size))
                        // Then, once, offer to send the apps that look Russian but aren't listed.
                        scope.launch { russianApps.suggestions().takeIf { it.isNotEmpty() }?.let { suggestions = it } }
                    }
                }
                if (searching) {
                    LimTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = stringResource(R.string.search_apps),
                        leading = { Icon(LucideIcons.Search, null, Modifier.padding(horizontal = 8.dp).size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 12.dp),
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
                ) {
                    Text(
                        stringResource(R.string.apps),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        stringResource(R.string.selected_count, selected.size),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (apps == null) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            }
            items(visible, key = { it.packageName }) { app ->
                val checked = app.packageName in selected
                AppRow(app, checked) {
                    setSelection(if (checked) selected - app.packageName else selected + app.packageName)
                }
            }
        }
    }

    suggestions?.let { found ->
        SuggestionDialog(
            found,
            onSend = {
                suggestions = null
                scope.launch {
                    val sent = russianApps.send(found)
                    onMessage(context.getString(if (sent > 0) R.string.russian_apps_sent else R.string.russian_apps_send_failed))
                }
            },
            onDecline = {
                russianApps.markSuggested(found)
                suggestions = null
            },
            onDismiss = { suggestions = null },
        )
    }
}

/** Puts the Russian apps found on the device past the tunnel in one tap. */
@Composable
private fun RussianAppsCard(count: Int, done: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(enabled = !done, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            if (done) LucideIcons.CircleCheck else LucideIcons.ShieldCheck,
            null,
            Modifier.size(22.dp),
            tint = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.russian_apps_bypass), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                if (done) {
                    pluralStringResource(R.plurals.russian_apps_bypass_done, count, count)
                } else {
                    pluralStringResource(R.plurals.russian_apps_bypass_hint, count, count)
                },
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Asks before sending anything: shows exactly which apps go to the form. */
@Composable
private fun SuggestionDialog(apps: List<AppSuggestion>, onSend: () -> Unit, onDecline: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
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
        confirmButton = { TextButton(onClick = onSend) { Text(stringResource(R.string.send)) } },
        dismissButton = { TextButton(onClick = onDecline) { Text(stringResource(R.string.no_thanks)) } },
    )
}

@Composable
private fun MenuAction(icon: ImageVector, close: () -> Unit, text: Int, action: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(text)) },
        leadingIcon = { Icon(icon, null) },
        onClick = {
            close()
            action()
        },
    )
}

@Composable
private fun AppRow(app: InstalledApp, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AppIcon(app)
        Column(Modifier.weight(1f)) {
            Text(app.label, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                app.packageName,
                fontFamily = MonoFamily,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        MorphIcon(
            if (checked) LucideIcons.SquareCheck else LucideIcons.Square,
            null,
            size = 22.dp,
            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/** Loaded app icons, shared across recompositions and screen visits. */
private val iconCache = LruCache<String, ImageBitmap>(256)

@Composable
private fun AppIcon(app: InstalledApp) {
    val context = LocalContext.current
    val icon by produceState(iconCache.get(app.packageName), app.packageName) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.packageManager.getApplicationIcon(app.packageName).toBitmap(96, 96).asImageBitmap()
                }.getOrNull()?.also { iconCache.put(app.packageName, it) }
            }
        }
    }
    Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
        val bitmap = icon
        if (bitmap != null) {
            Image(bitmap, contentDescription = null, modifier = Modifier.size(40.dp))
        } else {
            // Letter avatar from the design while the icon loads (or if there is none).
            Box(
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(avatarColor(app.packageName)),
                contentAlignment = Alignment.Center,
            ) {
                Text(app.label.take(1).uppercase(), fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }
    }
}

/** Neutral avatar tones, picked by package name. */
private fun avatarColor(key: String): Color {
    val palette = listOf(0xFF5F6368, 0xFF4A4A4A, 0xFF6B6B6B, 0xFF3F4448, 0xFF575757, 0xFF474C52)
    return Color(palette[Math.floorMod(key.hashCode(), palette.size)])
}

private val PACKAGE_NAME = Regex("""[a-zA-Z][\w]*(\.[a-zA-Z][\w]*)+""")

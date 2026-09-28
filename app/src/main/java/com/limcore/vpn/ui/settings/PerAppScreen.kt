package com.limcore.vpn.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.PerAppMode
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.theme.MonoFamily
import kotlinx.coroutines.Dispatchers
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
fun PerAppScreen(settings: AppSettings, onBack: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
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
            ActionIcon(LucideIcons.Search, R.string.search) {
                searching = !searching
                if (!searching) query = ""
            }
            Box {
                ActionIcon(LucideIcons.MoreVertical, R.string.more) { menuOpen = true }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    val close = { menuOpen = false }
                    MenuAction(LucideIcons.CheckCheck, close, R.string.select_all) {
                        setSelection(selected + visible.map { it.packageName })
                    }
                    MenuAction(LucideIcons.Invert, close, R.string.invert_selection) {
                        val shown = visible.map { it.packageName }.toSet()
                        setSelection((selected - shown) + (shown - selected))
                    }
                    MenuAction(LucideIcons.X, close, R.string.clear_selection) { setSelection(emptySet()) }
                    HorizontalDivider()
                    MenuAction(LucideIcons.Monitor, close, if (showSystem) R.string.hide_system_apps else R.string.show_system_apps) {
                        showSystem = !showSystem
                    }
                    HorizontalDivider()
                    MenuAction(LucideIcons.Clipboard, close, R.string.import_from_clipboard) {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        val packages = text.split('\n', ',', ' ').map { it.trim() }
                            .filter { PACKAGE_NAME.matches(it) }.toSet()
                        if (packages.isEmpty()) {
                            onMessage(context.getString(R.string.clipboard_no_packages))
                        } else {
                            setSelection(selected + packages)
                            onMessage(context.resources.getQuantityString(R.plurals.apps_imported, packages.size, packages.size))
                        }
                    }
                    MenuAction(LucideIcons.Copy, close, R.string.export_to_clipboard) {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("packages", selected.sorted().joinToString("\n")))
                        onMessage(context.getString(R.string.copied))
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
                if (searching) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text(stringResource(R.string.search_apps)) },
                        singleLine = true,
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
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(avatarColor(app.packageName)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                app.label.take(1).uppercase(),
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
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
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}

/** Muted avatar tones from the design, picked by package name. */
private fun avatarColor(key: String): Color {
    val palette = listOf(0xFF3D5A1E, 0xFF1F4D4A, 0xFF4A4F3A, 0xFF4E4032, 0xFF354E16, 0xFF2E4A55)
    return Color(palette[Math.floorMod(key.hashCode(), palette.size)])
}

private val PACKAGE_NAME = Regex("""[a-zA-Z][\w]*(\.[a-zA-Z][\w]*)+""")

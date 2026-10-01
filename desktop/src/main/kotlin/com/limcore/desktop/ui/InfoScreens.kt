package com.limcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.AppPaths
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.AppLog
import com.limcore.desktop.core.ConnectionState
import com.limcore.desktop.core.CoreClient
import com.limcore.vpn.data.TrafficStats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date

// ---- Statistics (Happ's layout: server, proxy throughput, proxy usage, direct usage) ----

@Composable
fun StatisticsScreen(app: DesktopApp) {
    val status by app.connection.status.collectAsState()
    val traffic by app.connection.traffic.collectAsState()
    val days by app.trafficStats.days.collectAsState()
    val connected = status.state == ConnectionState.CONNECTED
    val connectedFor = rememberTicker(status.since)
    fun dash(value: String) = if (connected) value else "-"
    val summary = TrafficStats.summarize(days)

    Page(tr("Статистика", "Statistics")) {
        SectionLabel(tr("Сервер", "Server"))
        Group {
            NavRow(
                tr("Время начала", "Started"),
                if (connected) SimpleDateFormat("dd.MM.yyyy HH:mm:ss").format(Date(status.since)) else tr("Не подключён", "Not connected"),
            )
            RowDivider()
            NavRow(tr("Время подключения", "Connected for"), dash(formatDuration(connectedFor)))

        }
        SectionLabel(tr("Пропускная способность прокси", "Proxy throughput"))
        Group {
            NavRow(tr("Загрузка", "Download"), dash(formatSpeed(traffic.proxySpeed.download)))
            RowDivider()
            NavRow(tr("Выгрузка", "Upload"), dash(formatSpeed(traffic.proxySpeed.upload)))
        }
        SectionLabel(tr("Использование данных через прокси", "Data through the proxy"))
        Group {
            NavRow(tr("Загрузка", "Download"), dash(formatBytes(traffic.proxyTotal.download)))
            RowDivider()
            NavRow(tr("Выгрузка", "Upload"), dash(formatBytes(traffic.proxyTotal.upload)))
        }
        SectionLabel(tr("Прямое использование данных", "Direct data"))
        Group {
            NavRow(tr("Прямая загрузка", "Direct download"), dash(formatBytes(traffic.directTotal.download)))
            RowDivider()
            NavRow(tr("Прямая выгрузка", "Direct upload"), dash(formatBytes(traffic.directTotal.upload)))
        }
        SectionLabel(tr("Всего", "Totals"))
        Group {
            NavRow(tr("Сегодня", "Today"), formatBytes(summary.today.total))
            RowDivider()
            NavRow(tr("За месяц", "This month"), formatBytes(summary.month.total))
            RowDivider()
            NavRow(tr("За всё время", "All time"), formatBytes(summary.total.total))
        }
    }
}

// ---- About (Happ's layout: a two-column table, then the update card) ----

@Composable
fun AboutScreen(app: DesktopApp) {
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val st = app.settings
    // What subscription requests really send: this PC with the user's replacements.
    val device = app.realDevice.overriddenBy(
        com.limcore.vpn.data.DeviceIdentity(
            st.deviceHwid.state.collectAsState().value,
            st.deviceOs.state.collectAsState().value,
            st.deviceOsVersion.state.collectAsState().value,
            st.deviceModel.state.collectAsState().value,
        ),
    )
    var editDevice by remember { mutableStateOf(false) }
    val update by com.limcore.desktop.core.Updater.state.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var licenses by remember { mutableStateOf(false) }
    Page(tr("О программе", "About")) {
        Column(Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer)) {
            AboutRow(tr("Версия программы", "App version"), DesktopApp.APP_VERSION)
            AboutRow(tr("Версия Xray", "Xray version"), CoreClient.xrayVersion.ifEmpty { "-" })
            AboutRow(
                tr("Версия Tun", "Tun version"),
                "Xray TUN (Wintun 0.14.1)" + if (CoreClient.viaService) tr(", служба LimCore", ", LimCore service") else "",
            )
            AboutRow("HWID", device.hwid) { editDevice = true }
            AboutRow(tr("Об устройстве", "Device"), "${device.os} ${device.osVersion} ${device.model}") { editDevice = true }
            AboutRow("GitHub", "github.com/l-limon-l/LimCore-Desktop", link = true) { uri.openUri(com.limcore.desktop.core.Updater.PAGE) }
            AboutRow("Third-Party Licenses", tr("Показать", "Show"), link = true, last = true) { licenses = true }
        }
        Spacer(Modifier.height(16.dp))
        UpdateCard(update, check = { scope.launch { com.limcore.desktop.core.Updater.check() } }) { release ->
            scope.launch { if (com.limcore.desktop.core.Updater.install(release)) app.requestExit() }
        }
    }
    if (editDevice) DeviceDialog(app) { editDevice = false }
    if (licenses) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { licenses = false },
            title = { Text("Third-Party Licenses") },
            text = {
                Column {
                    listOf(
                        "Xray-core — Mozilla Public License 2.0 (github.com/XTLS/Xray-core)",
                        "Wintun — Prebuilt Binaries License, WireGuard LLC (wintun.net)",
                        "Compose Multiplatform, Kotlin, kotlinx — Apache License 2.0",
                        "JNA — Apache License 2.0",
                        "flag-icons — MIT (github.com/lipis/flag-icons)",
                        "Lucide icons — ISC (lucide.dev)",
                        "Loyalsoldier v2ray-rules-dat — GPL-3.0 (geo data)",
                    ).forEach { Text("• $it", fontSize = 13.sp, modifier = Modifier.padding(vertical = 3.dp)) }
                }
            },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { licenses = false }) { Text(tr("Закрыть", "Close")) } },
        )
    }
}

/** A row of the About table: the label, and the value starting at the middle as in Happ. */
@Composable
private fun AboutRow(label: String, value: String, link: Boolean = false, last: Boolean = false, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, fontSize = 14.sp, modifier = Modifier.weight(1f))
            SelectionContainer(Modifier.weight(1f)) {
                Text(
                    value,
                    fontSize = 13.sp,
                    color = if (link) colors.primary else colors.onSurface,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (!last) RowDivider()
    }
}

/** Happ's card under the table: the update status and the button that acts on it. */
@Composable
private fun UpdateCard(
    state: com.limcore.desktop.core.UpdateState,
    check: () -> Unit,
    install: (com.limcore.desktop.core.WindowsRelease) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(CardShape).background(colors.surfaceContainer).padding(vertical = 26.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val (icon, text) = when (state) {
            com.limcore.desktop.core.UpdateState.Idle -> LucideIcons.Download to tr("Проверьте, вышла ли новая версия", "Check for a new version")
            com.limcore.desktop.core.UpdateState.Checking -> LucideIcons.Refresh to tr("Проверка обновлений…", "Checking for updates…")
            com.limcore.desktop.core.UpdateState.UpToDate -> LucideIcons.CircleCheck to tr("У вас установлена последняя версия", "You have the latest version")
            is com.limcore.desktop.core.UpdateState.Available -> LucideIcons.Download to tr("Доступна версия ${state.release.version}", "Version ${state.release.version} is available")
            is com.limcore.desktop.core.UpdateState.Downloading -> LucideIcons.Download to tr("Загрузка ${(state.progress * 100).toInt()}%", "Downloading ${(state.progress * 100).toInt()}%")
            is com.limcore.desktop.core.UpdateState.Failed -> LucideIcons.Info to tr("Не удалось проверить обновления", "Couldn't check for updates")
        }
        com.limcore.desktop.ui.morph.MorphIcon(icon, null, size = 40.dp, tint = colors.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        if (state is com.limcore.desktop.core.UpdateState.Available) {
            state.release.notes.let { it["ru"] ?: it["en"] }?.takeIf { it.isNotBlank() }?.let {
                Text(it, fontSize = 13.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp, start = 24.dp, end = 24.dp))
            }
        }
        Spacer(Modifier.height(14.dp))
        when (state) {
            is com.limcore.desktop.core.UpdateState.Available ->
                PrimaryButton(tr("Обновить", "Update"), Modifier.width(210.dp)) { install(state.release) }
            is com.limcore.desktop.core.UpdateState.Downloading, com.limcore.desktop.core.UpdateState.Checking ->
                PrimaryButton(tr("Проверить обновления", "Check for updates"), Modifier.width(210.dp), enabled = false) {}
            else -> PrimaryButton(tr("Проверить обновления", "Check for updates"), Modifier.width(210.dp), onClick = check)
        }
    }
}

/**
 * What subscription panels learn about this PC (x-hwid, x-device-os, x-ver-os,
 * x-device-model), each replaceable as in the Android app; an empty field sends the real value.
 */
@Composable
private fun DeviceDialog(app: DesktopApp, onDismiss: () -> Unit) {
    val st = app.settings
    val real = app.realDevice
    val clipboard = LocalClipboardManager.current
    var hwid by remember { mutableStateOf(st.deviceHwid.value) }
    var os by remember { mutableStateOf(st.deviceOs.value) }
    var osVersion by remember { mutableStateOf(st.deviceOsVersion.value) }
    var model by remember { mutableStateOf(st.deviceModel.value) }
    val valid = listOf(hwid, os, osVersion, model).all(com.limcore.vpn.data.DeviceIdentity::isValidValue)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr("Данные устройства", "Device data")) },
        text = {
            Column(Modifier.width(460.dp)) {
                Text(
                    tr(
                        "Их видят панели подписок. Пустое поле — настоящее значение этого компьютера. Свой HWID панель посчитает другим устройством.",
                        "Subscription panels see these. An empty field sends this PC's real value; another HWID counts as another device.",
                    ),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                DeviceField("HWID", hwid, real.hwid) { hwid = it.trim() }
                Row(Modifier.padding(top = 4.dp)) {
                    TextAction(tr("Случайный", "Random")) { hwid = com.limcore.vpn.data.DeviceIdentity.randomHwid() }
                    TextAction(tr("Копировать", "Copy")) { clipboard.setText(AnnotatedString(hwid.ifBlank { real.hwid })) }
                }
                DeviceField(tr("ОС", "OS"), os, real.os) { os = it.trim() }
                DeviceField(tr("Версия ОС", "OS version"), osVersion, real.osVersion) { osVersion = it.trim() }
                DeviceField(tr("Модель", "Model"), model, real.model) { model = it.trim() }
                if (!valid) Text(tr("Только латиница, цифры и знаки", "Latin letters, digits and signs only"), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            PrimaryButton(tr("Сохранить", "Save"), enabled = valid) {
                st.deviceHwid.set(hwid)
                st.deviceOs.set(os)
                st.deviceOsVersion.set(osVersion)
                st.deviceModel.set(model)
                onDismiss()
            }
        },
        dismissButton = {
            Row {
                TextAction(tr("Сбросить", "Reset")) {
                    hwid = ""
                    os = ""
                    osVersion = ""
                    model = ""
                }
                TextAction(tr("Отмена", "Cancel"), onDismiss)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    )
}

@Composable
private fun DeviceField(label: String, value: String, real: String, onChange: (String) -> Unit) {
    Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
    InlineField(value, Modifier.fillMaxWidth(), placeholder = real, onCommit = onChange)
}

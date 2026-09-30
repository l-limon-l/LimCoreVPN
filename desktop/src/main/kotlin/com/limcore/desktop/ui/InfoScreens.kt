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
            RowDivider()
            NavRow(tr("Сервер", "Server"), status.profileName ?: "-")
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

// ---- Logs ----

private enum class LogTab { APP, CORE, ACCESS }

@Composable
fun LogsScreen(app: DesktopApp) {
    var tab by remember { mutableStateOf(LogTab.APP) }
    var menu by remember { mutableStateOf(false) }
    val appLines by AppLog.lines.collectAsState()
    var fileLines by remember { mutableStateOf(emptyList<String>()) }
    var clearTick by remember { mutableStateOf(0) }
    val clipboard = LocalClipboardManager.current

    LaunchedEffect(tab, clearTick) {
        if (tab == LogTab.APP) return@LaunchedEffect
        val file = File(CoreClient.logsDir, if (tab == LogTab.CORE) "xray-error.log" else "xray-access.log")
        while (true) {
            fileLines = withContext(Dispatchers.IO) { tail(file, 256 * 1024) }
            delay(1500)
        }
    }
    val lines = if (tab == LogTab.APP) appLines else fileLines

    Page(
        tr("Логи", "Logs"),
        scroll = false,
        actions = {
            Box {
                IconAction(LucideIcons.MoreVertical, tr("Ещё", "More")) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(tr("Копировать", "Copy")) },
                        leadingIcon = { Icon(LucideIcons.Copy, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            clipboard.setText(AnnotatedString(lines.joinToString("\n")))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(tr("Очистить логи", "Clear logs")) },
                        leadingIcon = { Icon(LucideIcons.Trash, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            AppLog.clear()
                            listOf("xray-error.log", "xray-access.log").forEach { runCatching { File(CoreClient.logsDir, it).writeText("") } }
                            clearTick++
                        },
                    )
                }
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LogTab.entries.forEach { t ->
                val label = when (t) {
                    LogTab.APP -> tr("Основной лог", "App log")
                    LogTab.CORE -> tr("Лог ядра", "Core log")
                    LogTab.ACCESS -> tr("Лог соединений", "Access log")
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (t == tab) MaterialTheme.colorScheme.surfaceContainerLowest else MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { tab = t }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, fontSize = 13.sp, fontWeight = if (t == tab) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        val listState = rememberLazyListState()
        LaunchedEffect(lines.size, tab) { if (lines.isNotEmpty()) listState.scrollToItem(lines.lastIndex) }
        SelectionContainer(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(bottom = 20.dp)
                .clip(CardShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CardShape),
        ) {
            LazyColumn(Modifier.fillMaxSize().padding(12.dp), state = listState) {
                items(lines) { line ->
                    Text(
                        line,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = MonoFamily,
                        color = if ("[ERROR]" in line || "[Error]" in line) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

/** The last [maxBytes] of [file] as lines. */
private fun tail(file: File, maxBytes: Long): List<String> {
    if (!file.exists()) return emptyList()
    return runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val start = (raf.length() - maxBytes).coerceAtLeast(0)
            raf.seek(start)
            val bytes = ByteArray((raf.length() - start).toInt())
            raf.readFully(bytes)
            val lines = bytes.toString(Charsets.UTF_8).lines().filter { it.isNotBlank() }
            if (start > 0) lines.drop(1) else lines
        }
    }.getOrDefault(emptyList())
}

// ---- About ----

@Composable
fun AboutScreen(app: DesktopApp) {
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    val device = app.realDevice
    Page(tr("О программе", "About")) {
        Group {
            NavRow(tr("Версия программы", "App version"), DesktopApp.APP_VERSION)
            RowDivider()
            NavRow(tr("Версия Xray", "Xray version"), CoreClient.xrayVersion.ifEmpty { "-" })
            RowDivider()
            NavRow(
                tr("Режим TUN", "TUN"),
                "Xray TUN (Wintun), " + if (CoreClient.viaService) tr("через службу LimCore", "via the LimCore service") else tr("без службы", "no service"),
            )
            RowDivider()
            NavRow("HWID", device.hwid, onClick = { clipboard.setText(AnnotatedString(device.hwid)) })
            RowDivider()
            NavRow(tr("Об устройстве", "Device"), "${device.os} ${device.osVersion} ${device.model}")
            RowDivider()
            NavRow("GitHub", "github.com/l-limon-l/LimCoreVPN", onClick = { uri.openUri("https://github.com/l-limon-l/LimCoreVPN") })
            RowDivider()
            NavRow(tr("Папка данных", "Data folder"), AppPaths.dataDir.absolutePath, onClick = {
                runCatching { java.awt.Desktop.getDesktop().open(AppPaths.dataDir) }
            })
        }
        Hint(tr("HWID можно скопировать щелчком. Его видят панели подписок (x-hwid).", "Click the HWID to copy it. Subscription panels see it as x-hwid."))
    }
}

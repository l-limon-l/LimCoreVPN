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

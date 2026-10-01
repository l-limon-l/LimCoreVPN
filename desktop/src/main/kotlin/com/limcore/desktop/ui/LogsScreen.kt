package com.limcore.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.core.AppLog
import com.limcore.desktop.core.CoreClient
import com.limcore.desktop.core.ServicePipe
import com.limcore.desktop.ui.settings.collect
import com.limcore.vpn.data.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/** The Logs screen's tabs, Happ's set minus what LimCore doesn't have (AntiFilter, pushes). */
enum class LogTab { APP, CORE, TUNNEL, ACCESS, SUBSCRIPTIONS, SERVICE }

@Composable
fun LogsScreen(app: DesktopApp) {
    var tab by remember { mutableStateOf(LogTab.APP) }
    var menu by remember { mutableStateOf(false) }
    val appLines by AppLog.lines.collectAsState()
    var fileLines by remember { mutableStateOf(emptyList<String>()) }
    var clearTick by remember { mutableStateOf(0) }
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(tab, clearTick) {
        val file = when (tab) {
            LogTab.CORE, LogTab.TUNNEL -> File(CoreClient.logsDir, "xray-error.log")
            LogTab.ACCESS -> File(CoreClient.logsDir, "xray-access.log")
            LogTab.SERVICE -> File(ServicePipe.logsDir, "service.log")
            else -> return@LaunchedEffect
        }
        while (true) {
            fileLines = withContext(Dispatchers.IO) { tail(file, 256 * 1024) }
            delay(1500)
        }
    }
    val lines: List<String> = when (tab) {
        LogTab.APP -> appLines.map { it.text }
        LogTab.SUBSCRIPTIONS -> appLines.filter { it.tag == AppLog.Tag.SUBSCRIPTION }.map { it.text }
        // The tunnel: the app's TUN lines followed by what Xray's tun inbound reported.
        LogTab.TUNNEL -> appLines.filter { it.tag == AppLog.Tag.TUN }.map { it.text } +
            fileLines.filter { "tun" in it.lowercase() || "wintun" in it.lowercase() }
        else -> fileLines
    }

    Page(
        tr("Логи", "Logs"),
        scroll = false,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 12.dp)) {
            Icon(LucideIcons.Info, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(tr("Нажмите Ctrl+R, чтобы создать отчёт", "Press Ctrl+R to create a report"), fontSize = 13.sp, color = colors.onSurfaceVariant)
        }
        // Happ keeps the log menu at the end of the tab strip.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LogTabs(tab) { tab = it } }
            Spacer(Modifier.width(6.dp))
            Box {
                IconAction(LucideIcons.MoreHorizontal, tr("Ещё", "More")) { menu = true }
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(tr("Создать отчёт", "Create a report")) },
                        leadingIcon = { Icon(LucideIcons.FileDown, null, Modifier.size(16.dp)) },
                        onClick = {
                            menu = false
                            app.createReport()
                        },
                    )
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
                    // How much Xray writes to the core and access logs (was in Advanced settings).
                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
                    Text(
                        tr("Уровень логов ядра", "Core log level"),
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    val level = app.settings.coreLogLevel.collect()
                    AppSettings.LOG_LEVELS.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option, fontSize = 13.sp) },
                            leadingIcon = {
                                Box(
                                    Modifier.width(3.dp).height(16.dp).clip(RoundedCornerShape(2.dp))
                                        .background(if (option == level) colors.primary else Color.Transparent),
                                )
                            },
                            onClick = {
                                menu = false
                                if (option != level) {
                                    app.settings.coreLogLevel.set(option)
                                    app.connection.reconnectIfActive()
                                }
                            },
                        )
                    }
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
                .background(colors.surfaceContainerLowest)
                .border(1.dp, colors.outlineVariant, CardShape),
        ) {
            if (lines.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(tr("Пока пусто", "Nothing yet"), fontSize = 13.sp, color = colors.onSurfaceVariant)
                }
            } else {
                LazyColumn(Modifier.fillMaxSize().padding(12.dp).smoothWheel(listState), state = listState) {
                    items(lines) { line ->
                        Text(
                            line,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            fontFamily = MonoFamily,
                            color = if (" ERROR" in line || "[Error]" in line || "failed" in line) colors.error else colors.onSurface,
                        )
                    }
                }
            }
        }
    }
}

/** Tabs in a strip; the marker under the chosen one slides over to the next choice. */
@Composable
private fun LogTabs(selected: LogTab, onSelect: (LogTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val bounds = remember { mutableStateMapOf<LogTab, Pair<Float, Float>>() }
    val (left, width) = bounds[selected] ?: (0f to 0f)
    val markerX by animateDpAsState(with(density) { left.toDp() }, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
    val markerW by animateDpAsState(with(density) { width.toDp() }, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow))
    Box(
        Modifier
            .fillMaxWidth()
            .clip(CardShape)
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), CardShape),
    ) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(4.dp)) {
            Box {
                // The chosen tab's tile and the accent line beneath it travel together.
                if (width > 0f) {
                    Box(
                        Modifier.offset(x = markerX).width(markerW).height(34.dp)
                            .clip(RoundedCornerShape(6.dp)).background(colors.surfaceContainerLowest),
                    )
                    Box(
                        Modifier.offset(x = markerX + markerW / 2 - 9.dp, y = 30.dp).width(18.dp).height(3.dp)
                            .clip(RoundedCornerShape(2.dp)).background(colors.primary),
                    )
                }
                Row {
                    LogTab.entries.forEach { t ->
                        val tint by animateColorAsState(if (t == selected) colors.onSurface else colors.onSurfaceVariant, tween(180))
                        Box(
                            Modifier
                                .height(34.dp)
                                .onGloballyPositioned { bounds[t] = it.positionInParent().x to it.size.width.toFloat() }
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onSelect(t) }
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                logTabLabel(t),
                                fontSize = 13.sp,
                                color = tint,
                                fontWeight = if (t == selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun logTabLabel(tab: LogTab) = when (tab) {
    LogTab.APP -> tr("Основной лог", "App log")
    LogTab.CORE -> tr("Лог ядра", "Core log")
    LogTab.TUNNEL -> tr("Лог туннеля", "Tunnel log")
    LogTab.ACCESS -> tr("Лог соединений", "Connections")
    LogTab.SUBSCRIPTIONS -> tr("Лог подписок", "Subscriptions log")
    LogTab.SERVICE -> tr("Лог службы", "Service log")
}

/** The last [maxBytes] of [file] as lines. */
fun tail(file: File, maxBytes: Long): List<String> {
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

package com.limcore.desktop

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.limcore.desktop.core.AppLog
import com.limcore.desktop.core.ConnectionState
import com.limcore.desktop.system.SingleInstance
import com.limcore.desktop.system.WindowsSystem
import com.limcore.desktop.ui.LimCoreTheme
import com.limcore.desktop.ui.LucideIcons
import com.limcore.desktop.ui.MainWindowContent
import com.limcore.desktop.ui.isRussian

fun main(args: Array<String>) {
    // A second launch (a limcore:// link, the Start menu) only hands over to the running app.
    if (SingleInstance.forwardToRunning(args)) return

    val app = DesktopApp(autostarted = WindowsSystem.AUTOSTART_ARG in args)
    SingleInstance.listen { forwarded ->
        forwarded.firstOrNull { "://" in it }?.let(app::handleDeepLink)
        app.showRequests.value++
    }
    WindowsSystem.registerUrlScheme()
    Runtime.getRuntime().addShutdownHook(Thread { app.shutdown() })
    app.start()
    args.firstOrNull { "://" in it }?.let(app::handleDeepLink)
    // Relaunched as administrator to connect in TUN mode.
    if ("--connect" in args) app.connection.connect()

    application(exitProcessOnExit = true) {
        var visible by remember { mutableStateOf(WindowsSystem.AUTOSTART_ARG !in args) }
        val status by app.connection.status.collectAsState()
        val theme by app.settings.theme.state.collectAsState()
        val language by app.settings.language.state.collectAsState()
        val scale by app.desktop.uiScale.state.collectAsState()
        val showRequests by app.showRequests.collectAsState()
        val exit by app.exitRequested.collectAsState()
        val russian = isRussian(language)
        val quit = {
            app.shutdown()
            exitApplication()
        }
        LaunchedEffect(showRequests) { if (showRequests > 0) visible = true }
        LaunchedEffect(exit) { if (exit) quit() }

        val connected = status.state == ConnectionState.CONNECTED
        val trayIcon: Painter = rememberVectorPainter(if (connected) LucideIcons.ShieldCheck else LucideIcons.Shield)
        Tray(
            icon = TintedPainter(trayIcon, if (connected) Color(0xFF81C784) else Color(0xFFBDBDBD)),
            tooltip = "LimCore — " + if (connected) (status.profileName ?: "") else if (russian) "не подключено" else "not connected",
            onAction = { visible = true },
            menu = {
                Item(if (russian) "Открыть" else "Open", onClick = { visible = true })
                Item(
                    if (connected) (if (russian) "Отключить" else "Disconnect") else (if (russian) "Подключить" else "Connect"),
                    onClick = { app.connection.toggle() },
                )
                Separator()
                Item(if (russian) "Выход" else "Exit", onClick = quit)
            },
        )

        val windowState = rememberWindowState(size = DpSize(1120.dp, 740.dp), position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center))
        Window(
            onCloseRequest = {
                if (app.desktop.closeToTray.value) visible = false else quit()
            },
            visible = visible,
            state = windowState,
            title = "LimCore ${DesktopApp.APP_VERSION}",
            icon = TintedPainter(rememberVectorPainter(LucideIcons.Shield), Color(0xFF9E9E9E)),
            onPreviewKeyEvent = {
                // Ctrl+R: a support report, as in Happ.
                if (it.type == KeyEventType.KeyDown && it.isCtrlPressed && it.key == Key.R) {
                    app.createReport()
                    true
                } else {
                    false
                }
            },
        ) {
            window.minimumSize = java.awt.Dimension(900, 600)
            LaunchedEffect(showRequests) {
                if (showRequests > 0) {
                    window.toFront()
                    window.requestFocus()
                }
            }
            val dark = com.limcore.desktop.ui.isDarkTheme(theme)
            LaunchedEffect(dark, visible) { WindowsSystem.setDarkTitleBar(window, dark) }
            LimCoreTheme(theme, language, scale / 100f) {
                MainWindowContent(app)
            }
        }
    }
    AppLog.i("exit", AppLog.Tag.INIT)
}

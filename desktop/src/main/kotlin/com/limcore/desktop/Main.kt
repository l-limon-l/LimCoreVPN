package com.limcore.desktop

import kotlin.math.roundToInt
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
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

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    // A second launch (a limcore:// link, the Start menu) only hands over to the running app.
    if (SingleInstance.forwardToRunning(args)) return

    val app = DesktopApp(autostarted = WindowsSystem.AUTOSTART_ARG in args)
    // The renderer is chosen before any window exists.
    app.desktop.renderApi.value.takeIf { it != "DEFAULT" }?.let { System.setProperty("skiko.renderApi", it) }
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
        var visible by remember { mutableStateOf(!(WindowsSystem.AUTOSTART_ARG in args && app.desktop.startMinimized.value)) }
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
        LimCoreTray(
            app = app,
            icon = TintedPainter(trayIcon, if (connected) Color(0xFF81C784) else Color(0xFFE6E6E6)),
            tooltip = "LimCore — " + if (connected) (status.profileName ?: "") else if (russian) "не подключено" else "not connected",
            theme = theme,
            language = language,
            onOpen = {
                visible = true
                app.showRequests.value++
            },
            onQuit = quit,
        )

        // Fit the screen: small laptop screens and large scaling can't hold 1120x740.
        val usable = remember { java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }
        val windowState = rememberWindowState(
            size = DpSize(minOf(1120, (usable.width * 0.92).toInt()).dp, minOf(740, (usable.height * 0.92).toInt()).dp),
            position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center),
        )
        Window(
            onCloseRequest = {
                if (app.desktop.closeToTray.value) visible = false else quit()
            },
            visible = visible,
            state = windowState,
            title = "LimCore ${DesktopApp.APP_VERSION}",
            icon = remember {
                androidx.compose.ui.graphics.painter.BitmapPainter(
                    DesktopApp::class.java.getResourceAsStream("/icon.png")!!.use { androidx.compose.ui.res.loadImageBitmap(it) },
                )
            },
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
            window.minimumSize = java.awt.Dimension(minOf(900, usable.width), minOf(560, usable.height))
            LaunchedEffect(showRequests) {
                if (showRequests > 0) {
                    window.toFront()
                    window.requestFocus()
                }
            }
            val dark = com.limcore.desktop.ui.isDarkTheme(theme)
            LaunchedEffect(dark, visible) { WindowsSystem.setDarkTitleBar(window, dark) }
            LimCoreTheme(theme, language, scale / 100f) {
              // The page's colour fills the drawing surface beyond the window (see OversizeSurface).
              val background = androidx.compose.material3.MaterialTheme.colorScheme.background
              LaunchedEffect(background) {
                  window.background = java.awt.Color(background.red, background.green, background.blue)
              }
              OversizeSurface(window, background) {
              // Ctrl+mouse wheel steps through the interface scales.
              androidx.compose.foundation.layout.Box(
                  androidx.compose.ui.Modifier.onPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Scroll) { event ->
                      if (!event.keyboardModifiers.isCtrlPressed) return@onPointerEvent
                      val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: return@onPointerEvent
                      val scales = com.limcore.desktop.data.DesktopSettings.UI_SCALES
                      val i = scales.indexOf(app.desktop.uiScale.value).coerceAtLeast(0)
                      val next = (if (dy < 0) i + 1 else i - 1).coerceIn(0, scales.lastIndex)
                      app.desktop.uiScale.set(scales[next])
                      event.changes.forEach { it.consume() }
                  },
              ) {
                MainWindowContent(app)
              }
              }
            }
        }
    }
    AppLog.i("exit", AppLog.Tag.INIT)
}

/**
 * Draws the window's Compose surface as large as the screen, with the interface laid out at
 * the window's real size in its top-left corner and the page colour around it. When the window
 * grows, the area it uncovers is already painted, instead of showing white (or black) until
 * the DirectX surface catches up with the new size — like Happ, which paints in step.
 */
@Composable
private fun androidx.compose.ui.window.FrameWindowScope.OversizeSurface(
    window: androidx.compose.ui.awt.ComposeWindow,
    background: Color,
    content: @Composable () -> Unit,
) {
    var client by remember { mutableStateOf(window.contentPane.size) }
    androidx.compose.runtime.DisposableEffect(window) {
        val pane = window.contentPane
        val screen = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
            .fold(java.awt.Rectangle()) { all, device -> all.union(device.defaultConfiguration.bounds) }
        val previous = pane.layout
        pane.layout = object : java.awt.LayoutManager {
            override fun addLayoutComponent(name: String?, comp: java.awt.Component?) {}
            override fun removeLayoutComponent(comp: java.awt.Component?) {}
            override fun preferredLayoutSize(parent: java.awt.Container): java.awt.Dimension = parent.size
            override fun minimumLayoutSize(parent: java.awt.Container) = java.awt.Dimension(0, 0)
            override fun layoutContainer(parent: java.awt.Container) {
                val width = maxOf(parent.width, screen.width)
                val height = maxOf(parent.height, screen.height)
                parent.components.forEach { it.setBounds(0, 0, width, height) }
            }
        }
        // The interface follows the window while it is being dragged: the size comes from the
        // window itself (the content pane is only laid out again when the drag ends).
        java.awt.Toolkit.getDefaultToolkit().setDynamicLayout(true)
        fun clientSize(): java.awt.Dimension {
            val insets = window.insets
            return java.awt.Dimension(window.width - insets.left - insets.right, window.height - insets.top - insets.bottom)
        }
        val listener = object : java.awt.event.ComponentAdapter() {
            override fun componentResized(e: java.awt.event.ComponentEvent) {
                client = clientSize()
            }
        }
        window.addComponentListener(listener)
        client = clientSize()
        pane.revalidate()
        onDispose {
            window.removeComponentListener(listener)
            pane.layout = previous
        }
    }
    androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.fillMaxSize().background(background),
    ) {
        androidx.compose.foundation.layout.Box(
            androidx.compose.ui.Modifier.layout { measurable, _ ->
                // AWT sizes are in logical units; the surface is in device pixels.
                val scale = window.graphicsConfiguration.defaultTransform
                val width = (client.width * scale.scaleX).roundToInt()
                val height = (client.height * scale.scaleY).roundToInt()
                val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(width, height))
                layout(width, height) { placeable.place(0, 0) }
            },
        ) { content() }
    }
}

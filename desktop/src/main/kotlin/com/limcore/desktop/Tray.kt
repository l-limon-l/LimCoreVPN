package com.limcore.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import com.limcore.desktop.ui.LimCoreTheme
import com.limcore.desktop.ui.TrayMenu
import com.limcore.vpn.data.AppLanguage
import com.limcore.vpn.data.ThemeMode
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent

/**
 * LimCore in the notification area: left click opens the window, right click opens
 * [TrayMenu] next to the cursor (LimCore's own popup, not the plain Windows menu).
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ApplicationScope.LimCoreTray(
    app: DesktopApp,
    icon: Painter,
    tooltip: String,
    theme: ThemeMode,
    language: AppLanguage,
    onOpen: () -> Unit,
    onQuit: () -> Unit,
) {
    var menuAt by remember { mutableStateOf<Point?>(null) }
    // LIMCORE_DEBUG_TRAY_MENU=1: open the menu at the screen's bottom-right corner on start
    // (where the tray is), to check it without clicking the taskbar.
    LaunchedEffect(Unit) {
        if (System.getenv("LIMCORE_DEBUG_TRAY_MENU") == "1") {
            val bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
            menuAt = Point(bounds.x + bounds.width - 120, bounds.y + bounds.height - 10)
        }
    }
    // The tray draws icons small; render at twice the size for sharp edges on HiDPI.
    val image = remember(icon) { icon.toAwtImage(Density(1f), LayoutDirection.Ltr, Size(32f, 32f)) }
    val trayIcon = remember {
        TrayIcon(image, tooltip).apply { isImageAutoSize = true }
    }

    DisposableEffect(Unit) {
        if (!SystemTray.isSupported()) return@DisposableEffect onDispose {}
        val listener = object : MouseAdapter() {
            override fun mouseReleased(e: MouseEvent) {
                when (e.button) {
                    MouseEvent.BUTTON1 -> onOpen()
                    MouseEvent.BUTTON3 -> menuAt = e.locationOnScreen
                }
            }
        }
        trayIcon.addMouseListener(listener)
        app.notifier = { title, text -> trayIcon.displayMessage(title, text, TrayIcon.MessageType.INFO) }
        runCatching { SystemTray.getSystemTray().add(trayIcon) }
        onDispose {
            trayIcon.removeMouseListener(listener)
            runCatching { SystemTray.getSystemTray().remove(trayIcon) }
        }
    }
    LaunchedEffect(image) { trayIcon.image = image }
    LaunchedEffect(tooltip) { trayIcon.toolTip = tooltip }

    val at = menuAt ?: return
    Window(
        onPreviewKeyEvent = { if (it.key == Key.Escape) { menuAt = null; true } else false },
        create = {
            // Painting through Swing (set for the main window, see Main.kt) makes this see-through
            // window blink on every redraw, so the popup keeps its own surface.
            val throughSwing = System.getProperty(SWING_RENDERING)
            System.setProperty(SWING_RENDERING, "false")
            val created = try { ComposeWindow() } finally { throughSwing?.let { System.setProperty(SWING_RENDERING, it) } }
            created.apply {
                // A popup: no frame, no taskbar button, above everything, see-through around the card.
                isUndecorated = true
                type = java.awt.Window.Type.UTILITY
                isAlwaysOnTop = true
                isResizable = false
                isTransparent = true
                // No grey box before the first frame: the window opens off-screen and moves to
                // the cursor once the card is measured and drawn (onSize below).
                title = "LimCore"
                setLocation(OFF_SCREEN, OFF_SCREEN)
            }
        },
        dispose = ComposeWindow::dispose,
        update = { window: ComposeWindow ->
            if (!window.isVisible) {
                // A first guess; the card reports its real size once laid out (onSize below).
                window.setSize(MENU_WIDTH, menuHeight(app) + 240)
                window.isVisible = true
                window.toFront()
                window.requestFocus()
                window.addWindowFocusListener(object : WindowAdapter() {
                    override fun windowLostFocus(e: WindowEvent) {
                        menuAt = null
                    }
                })
            }
        },
    ) {
        LimCoreTheme(theme, language, 1f) {
            val density = androidx.compose.ui.platform.LocalDensity.current.density
            var shown by remember { mutableStateOf(false) }
            TrayMenu(app, onOpen = onOpen, onQuit = onQuit, onClose = { menuAt = null }, shown = shown) { size ->
                val w = kotlin.math.ceil(size.width / density).toInt()
                val h = kotlin.math.ceil(size.height / density).toInt()
                if (w > 0 && h > 0 && (w != window.width || h != window.height)) {
                    window.setSize(w, h)
                    if (window.x != OFF_SCREEN) place(window, at)
                }
                if (w > 0 && h > 0) {
                    // Moved into view after the frame at this size has been drawn.
                    java.awt.EventQueue.invokeLater {
                        if (window.x == OFF_SCREEN) {
                            place(window, at)
                            shown = true
                        }
                    }
                }
            }
        }
    }
}

private const val MENU_WIDTH = 300
private const val OFF_SCREEN = -32000

const val SWING_RENDERING = "compose.swing.render.on.graphics"

/** The popup's height for its content (the card measures the same rows). */
private fun menuHeight(app: DesktopApp): Int {
    val data = app.repository.data.value
    val selected = data.profiles.any { it.id == data.selectedProfileId }
    val servers = if (data.profiles.isEmpty()) 0 else 26 + minOf(data.profiles.size * 34, 216)
    return 12 + 20 + 2 + 28 + (if (selected) 32 else 0) + 46 + 41 + servers + 17 + 3 * 34
}

/** Puts the popup's corner at the cursor, on the side away from the taskbar, inside the screen. */
private fun place(window: java.awt.Window, at: Point) {
    val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .map { it.defaultConfiguration }
        .firstOrNull { it.bounds.contains(at) } ?: window.graphicsConfiguration
    val insets = Toolkit.getDefaultToolkit().getScreenInsets(screen)
    val b = screen.bounds
    val left = b.x + insets.left
    val top = b.y + insets.top
    val right = b.x + b.width - insets.right
    val bottom = b.y + b.height - insets.bottom
    val w = window.width
    val h = window.height
    var x = at.x - w
    var y = at.y - h
    if (x < left) x = at.x
    if (y < top) y = at.y
    window.setLocation(x.coerceIn(left, (right - w).coerceAtLeast(left)), y.coerceIn(top, (bottom - h).coerceAtLeast(top)))
}

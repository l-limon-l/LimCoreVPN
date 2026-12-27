pragma Singleton
import QtQuick
import "Palette.js" as Palette

// The Android app's palettes and the user's colours (Palette.js, as app/.../ui/theme/Theme.kt):
// keep both in sync. Every string exists in Russian and English: Theme.tr("…", "…").
QtObject {
    id: theme

    readonly property real uiScale: Math.max(50, Math.min(300, Number(App.settings.desktop_ui_scale) || 100)) / 100

    readonly property string themeSetting: App.settings.theme
    property bool systemDark: App.systemDark()
    readonly property bool dark: themeSetting === "DARK" || (themeSetting === "SYSTEM" && systemDark)

    readonly property string languageSetting: App.settings.language
    readonly property bool ru: languageSetting === "RUSSIAN"
        || (languageSetting === "AUTO" && ["ru", "be", "uk", "kk"].indexOf(Qt.locale().name.substring(0, 2)) >= 0)
    function tr(ruText, enText) { return ru ? ruText : enText }

    // The Windows accent colour, for the palette that follows it; refreshed with systemDark.
    property string systemAccent: App.systemAccent()

    // The user's palettes (Palette.js); the dark and the light theme each have their own.
    readonly property var colors: Palette.read(App.settings.theme_colors) || Palette.defaultColors()
    readonly property var palette: dark ? colors.dark : colors.light
    readonly property var scheme: Palette.scheme(palette, dark, systemAccent)

    // Material colour roles ("on…" names would read as signal handlers in QML, so text colours are "ink").
    readonly property color primary: scheme.PRIMARY
    readonly property color inkOnPrimary: scheme.ON_PRIMARY
    readonly property color primaryContainer: scheme.PRIMARY_CONTAINER
    readonly property color inkOnPrimaryContainer: scheme.ON_PRIMARY_CONTAINER
    readonly property color secondary: scheme.SECONDARY
    readonly property color tertiary: scheme.TERTIARY
    readonly property color background: scheme.BACKGROUND
    readonly property color surface: scheme.SURFACE
    readonly property color ink: scheme.ON_SURFACE
    readonly property color surfaceVariant: scheme.SURFACE_VARIANT
    readonly property color inkMuted: scheme.ON_SURFACE_VARIANT
    readonly property color surfaceContainerLowest: scheme.SURFACE_CONTAINER_LOWEST
    readonly property color surfaceContainerLow: scheme.SURFACE_CONTAINER_LOW
    readonly property color surfaceContainer: scheme.SURFACE_CONTAINER
    readonly property color surfaceContainerHigh: scheme.SURFACE_CONTAINER_HIGH
    readonly property color surfaceContainerHighest: scheme.SURFACE_CONTAINER_HIGHEST
    readonly property color outline: scheme.OUTLINE
    readonly property color outlineVariant: scheme.OUTLINE_VARIANT
    readonly property color error: scheme.ERROR
    readonly property color inverseSurface: scheme.INVERSE_SURFACE
    readonly property color inverseInk: scheme.INVERSE_ON_SURFACE

    // Material 3 surfaces: the window, rounded panels on it and cards (tiles) inside the panels;
    // a category is a title above one card of its rows. In a palette they are the background,
    // surface and surface container roles.
    readonly property color window: background
    readonly property color panel: surface
    readonly property color tile: surfaceContainer
    readonly property color tileHover: Palette.lerp(String(tile), String(ink), dark ? 0.04 : 0.025)
    readonly property color tileSelected: primaryContainer
    // The rail and the main panels: see-through over the background gradient, so the window shows
    // one gradient behind them all instead of each panel drawing its own.
    readonly property color panelOnWindow: backgroundGradient ? alpha(panel, 0.78) : panel
    readonly property int panelRadius: 22
    readonly property int tileRadius: 16
    readonly property int panelGap: 10

    // Delay quality colours: semantic, so they stay readable in a gray theme.
    readonly property color pingGood: scheme.PING_GOOD
    readonly property color pingMedium: scheme.PING_MEDIUM
    readonly property color pingBad: scheme.PING_BAD
    // The widest delay result (PingLabel): its place is kept from the start of a test, so neither
    // the orb nor the result shifts when the number arrives or its digits change.
    readonly property real pingSlot: Math.ceil(Math.max(pingWidest.advanceWidth, pingTimeout.advanceWidth)) + 12
    readonly property TextMetrics pingWidest: TextMetrics { font.family: theme.mono; font.pixelSize: 11; text: "9999" + theme.tr(" мс", " ms") }
    readonly property TextMetrics pingTimeout: TextMetrics { font.family: theme.mono; font.pixelSize: 11; text: theme.tr("Таймаут", "Timeout") }

    // Meme settings are off while they are reworked (owner, 2026-12-03): their page is hidden and the
    // emoji are never drawn; the stored choices stay, so true brings them back as they were.
    readonly property bool memes: false
    // The meme emoji's colours (Settings → Meme settings): face, details, hand, glasses, glove.
    // In the theme's colours the face takes the accent, eyes, brows and mouth the colour drawn on it.
    readonly property var memeThemeColors: [scheme.PRIMARY, scheme.ON_PRIMARY, Palette.lerp(scheme.PRIMARY, scheme.ON_PRIMARY, 0.3),
        Palette.lerp(scheme.ON_PRIMARY, "#000000", 0.35), Palette.lerp(scheme.ON_SURFACE, scheme.PRIMARY, 0.25)]
    readonly property var memeOwnColors: Palette.memeColors(App.settings.meme_colors)
    readonly property var memeColors: App.settings.meme_face_color === "THEME" ? memeThemeColors
                                    : App.settings.meme_face_color === "CUSTOM" ? memeOwnColors : Palette.MEME_ORIGINAL

    // The palette's gradients: the accent runs from primary to tertiary (power button, section
    // titles); the background (window and panels, BackgroundFill) is tinted by the accent where it
    // starts and the tertiary colour where it ends, in its direction (CSS degrees, 180 = downward).
    // Only a two-color mix has a tertiary the user chose: one color keeps a flat accent even if the
    // switch was left on.
    readonly property bool accentGradient: palette.gradientAccent && palette.base === "TINTED" && palette.seed2.length > 0
    readonly property bool backgroundGradient: palette.gradientBackground
    readonly property int backgroundAngle: palette.backgroundAngle
    readonly property real backgroundTint: dark ? 0.16 : 0.12

    function alpha(c, a) { return Qt.rgba(c.r, c.g, c.b, c.a * a) }

    // One set of sizes for every screen, so rows, fields and buttons line up.
    readonly property int rowHeight: 48
    readonly property int controlHeight: 32
    readonly property int controlRadius: 10
    readonly property int iconButton: 32
    readonly property int iconSize: 18
    readonly property int buttonHeight: 36
    readonly property int cardRadius: 20

    // Linux has no Segoe UI: Inter comes with the app (main.cpp).
    readonly property string font: Qt.platform.os === "windows" ? "Segoe UI" : Qt.application.font.family
    readonly property string mono: Qt.platform.os === "windows" ? "Cascadia Mono, Consolas" : "JetBrains Mono, Hack, DejaVu Sans Mono, Noto Sans Mono, monospace"
    // What asking for administrator rights looks like on this system.
    readonly property string adminPrompt: Qt.platform.os === "windows"
        ? tr("Windows попросит права администратора.", "Windows asks for administrator rights.")
        : tr("Система попросит пароль пользователя.", "The system asks for your password.")

    // The app's motion: quick starts, long soft landings.
    readonly property var arrive: [0.16, 1, 0.3, 1, 1, 1]
    readonly property var leave: [0.4, 0, 1, 1, 1, 1]
    readonly property bool reduceMotion: !!App.settings.desktop_reduce_motion
    readonly property int pageIn: reduceMotion ? 0 : 280
    readonly property int pageOut: reduceMotion ? 0 : 140
}

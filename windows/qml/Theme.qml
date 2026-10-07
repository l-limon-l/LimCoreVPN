pragma Singleton
import QtQuick
import "Palette.js" as Palette

// The Android app's palettes and the user's colours (Palette.js, as app/.../ui/theme/Theme.kt):
// keep both in sync. Every string exists in Russian and English: Theme.tr("…", "…").
QtObject {
    id: theme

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
    readonly property int panelRadius: 22
    readonly property int tileRadius: 16
    readonly property int panelGap: 10

    // Delay quality colours: semantic, so they stay readable in a gray theme.
    readonly property color pingGood: scheme.PING_GOOD
    readonly property color pingMedium: scheme.PING_MEDIUM
    readonly property color pingBad: scheme.PING_BAD

    // The palette's gradients: the accent runs from primary to tertiary (power button, section
    // titles); the background is tinted by the accent at the top and the tertiary colour below.
    readonly property bool accentGradient: palette.gradientAccent
    readonly property bool backgroundGradient: palette.gradientBackground
    readonly property real backgroundTint: dark ? 0.16 : 0.12
    // Rectangle.gradient of the window and of the panels: null keeps their plain colour.
    readonly property var windowGradient: backgroundGradient ? windowFill : null
    readonly property var panelGradient: backgroundGradient ? panelFill : null
    readonly property Gradient windowFill: Gradient {
        GradientStop { position: 0; color: Palette.lerp(String(theme.window), String(theme.primary), theme.backgroundTint) }
        GradientStop { position: 0.45; color: theme.window }
        GradientStop { position: 1; color: Palette.lerp(String(theme.window), String(theme.tertiary), theme.backgroundTint) }
    }
    readonly property Gradient panelFill: Gradient {
        GradientStop { position: 0; color: Palette.lerp(String(theme.panel), String(theme.primary), theme.backgroundTint) }
        GradientStop { position: 0.45; color: theme.panel }
        GradientStop { position: 1; color: Palette.lerp(String(theme.panel), String(theme.tertiary), theme.backgroundTint) }
    }

    function alpha(c, a) { return Qt.rgba(c.r, c.g, c.b, c.a * a) }

    // One set of sizes for every screen, so rows, fields and buttons line up.
    readonly property int rowHeight: 48
    readonly property int controlHeight: 32
    readonly property int controlRadius: 10
    readonly property int iconButton: 32
    readonly property int iconSize: 18
    readonly property int buttonHeight: 36
    readonly property int cardRadius: 20

    readonly property string font: "Segoe UI"
    readonly property string mono: "Cascadia Mono, Consolas"

    // The app's motion: quick starts, long soft landings.
    readonly property var arrive: [0.16, 1, 0.3, 1, 1, 1]
    readonly property var leave: [0.4, 0, 1, 1, 1, 1]
    readonly property int pageIn: 360
    readonly property int pageOut: 140
}

pragma Singleton
import QtQuick

// The Android app's palettes, unchanged (app/.../ui/theme/Theme.kt): keep both in sync. Every
// string exists in Russian and English: Theme.tr("…", "…").
QtObject {
    id: theme

    readonly property string themeSetting: App.settings.theme
    property bool systemDark: App.systemDark()
    readonly property bool dark: themeSetting === "DARK" || (themeSetting === "SYSTEM" && systemDark)

    readonly property string languageSetting: App.settings.language
    readonly property bool ru: languageSetting === "RUSSIAN"
        || (languageSetting === "AUTO" && ["ru", "be", "uk", "kk"].indexOf(Qt.locale().name.substring(0, 2)) >= 0)
    function tr(ruText, enText) { return ru ? ruText : enText }

    // Material colour roles ("on…" names would read as signal handlers in QML, so text colours are "ink").
    readonly property color primary: dark ? "#E6E6E6" : "#1F1F1F"
    readonly property color inkOnPrimary: dark ? "#1A1A1A" : "#FFFFFF"
    readonly property color primaryContainer: dark ? "#3A3A3A" : "#DDDDDD"
    readonly property color secondary: dark ? "#BDBDBD" : "#5C5C5C"
    readonly property color background: dark ? "#121212" : "#FAFAFA"
    
    readonly property color surface: background
    readonly property color ink: dark ? "#E6E6E6" : "#1B1B1B"
    readonly property color surfaceVariant: dark ? "#2A2A2A" : "#E8E8E8"
    readonly property color inkMuted: dark ? "#B8B8B8" : "#555555"
    readonly property color surfaceContainerLowest: dark ? "#0D0D0D" : "#FFFFFF"
    readonly property color surfaceContainerLow: dark ? "#1B1B1B" : "#F3F3F3"
    readonly property color surfaceContainer: dark ? "#1F1F1F" : "#EEEEEE"
    readonly property color surfaceContainerHigh: dark ? "#2A2A2A" : "#E8E8E8"
    readonly property color surfaceContainerHighest: dark ? "#353535" : "#E2E2E2"
    readonly property color outline: dark ? "#8A8A8A" : "#7A7A7A"
    readonly property color outlineVariant: dark ? "#3F3F3F" : "#CACACA"
    readonly property color error: dark ? "#FFB4AB" : "#BA1A1A"
    readonly property color inverseSurface: dark ? "#E6E6E6" : "#303030"
    readonly property color inverseInk: dark ? "#303030" : "#F2F2F2"

    // Material 3 surfaces: the window, rounded panels on it and cards (tiles) inside the panels;
    // a category is a title above one card of its rows.
    readonly property color window: dark ? "#0A0A0A" : "#E7E7E7"
    readonly property color panel: dark ? "#161616" : "#F4F4F4"
    readonly property color tile: dark ? "#222222" : "#FFFFFF"
    readonly property color tileHover: dark ? "#2A2A2A" : "#F9F9F9"
    readonly property color tileSelected: primaryContainer
    readonly property int panelRadius: 22
    readonly property int tileRadius: 16
    readonly property int panelGap: 10

    // Delay quality colours: semantic, so they stay readable in a gray theme.
    readonly property color pingGood: dark ? "#81C784" : "#2E7D32"
    readonly property color pingMedium: dark ? "#FFD54F" : "#C77800"
    readonly property color pingBad: dark ? "#E57373" : "#C62828"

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

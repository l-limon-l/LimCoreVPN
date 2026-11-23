.pragma library

// The user's colors, as on Android (data/ThemeColors.kt, ui/theme/Theme.kt): every theme has its
// own palette — a base (neutral grays, an accent seed with an optional second mix color, or the
// Windows accent), gradients and single colors that override any role. Stored in the settings
// as the Android app's JSON (theme_colors), so palettes move between the phone and the PC.
//
// On Windows three roles stand for the window's own surfaces: BACKGROUND is the window behind
// the panels, SURFACE the panels, SURFACE_CONTAINER the cards in them.

const GROUPS = ["ACCENT", "SURFACES", "TEXT", "LINES", "STATUS"]

// [role, group, Russian label, English label]
const ROLES = [
    ["PRIMARY", "ACCENT", "Акцент", "Accent"],
    ["ON_PRIMARY", "ACCENT", "Текст на акценте", "Text on accent"],
    ["PRIMARY_CONTAINER", "ACCENT", "Контейнер акцента", "Accent container"],
    ["ON_PRIMARY_CONTAINER", "ACCENT", "Текст на контейнере акцента", "Text on accent container"],
    ["INVERSE_PRIMARY", "ACCENT", "Инвертированный акцент", "Inverse accent"],
    ["SECONDARY", "ACCENT", "Вторичный", "Secondary"],
    ["ON_SECONDARY", "ACCENT", "Текст на вторичном", "Text on secondary"],
    ["SECONDARY_CONTAINER", "ACCENT", "Выделение", "Selection"],
    ["ON_SECONDARY_CONTAINER", "ACCENT", "Текст на выделении", "Text on selection"],
    ["TERTIARY", "ACCENT", "Третичный", "Tertiary"],
    ["ON_TERTIARY", "ACCENT", "Текст на третичном", "Text on tertiary"],
    ["TERTIARY_CONTAINER", "ACCENT", "Третичный контейнер", "Tertiary container"],
    ["ON_TERTIARY_CONTAINER", "ACCENT", "Текст на третичном контейнере", "Text on tertiary container"],
    ["BACKGROUND", "SURFACES", "Фон окна", "Window background"],
    ["SURFACE", "SURFACES", "Панели", "Panels"],
    ["SURFACE_VARIANT", "SURFACES", "Вариант поверхности", "Surface variant"],
    ["SURFACE_CONTAINER_LOWEST", "SURFACES", "Поля ввода", "Input fields"],
    ["SURFACE_CONTAINER_LOW", "SURFACES", "Низкий контейнер", "Low container"],
    ["SURFACE_CONTAINER", "SURFACES", "Карточки", "Cards"],
    ["SURFACE_CONTAINER_HIGH", "SURFACES", "Меню", "Menus"],
    ["SURFACE_CONTAINER_HIGHEST", "SURFACES", "Чипы и выключатели", "Chips and switches"],
    ["INVERSE_SURFACE", "SURFACES", "Подсказки и уведомления", "Tooltips and toasts"],
    ["ON_BACKGROUND", "TEXT", "Текст на фоне", "Text on background"],
    ["ON_SURFACE", "TEXT", "Основной текст", "Main text"],
    ["ON_SURFACE_VARIANT", "TEXT", "Вторичный текст и иконки", "Secondary text and icons"],
    ["INVERSE_ON_SURFACE", "TEXT", "Текст подсказок", "Tooltip text"],
    ["OUTLINE", "LINES", "Обводка", "Outline"],
    ["OUTLINE_VARIANT", "LINES", "Разделители", "Dividers"],
    ["ERROR", "STATUS", "Ошибка", "Error"],
    ["ON_ERROR", "STATUS", "Текст на ошибке", "Text on error"],
    ["ERROR_CONTAINER", "STATUS", "Контейнер ошибки", "Error container"],
    ["ON_ERROR_CONTAINER", "STATUS", "Текст на контейнере ошибки", "Text on error container"],
    ["PING_GOOD", "STATUS", "Хорошая задержка", "Good delay"],
    ["PING_MEDIUM", "STATUS", "Средняя задержка", "Medium delay"],
    ["PING_BAD", "STATUS", "Плохая задержка", "Bad delay"],
]

const ROLE_NAMES = ROLES.map(r => r[0])

const GROUP_LABELS = {
    ACCENT: ["Акценты", "Accents"],
    SURFACES: ["Фон и поверхности", "Background and surfaces"],
    TEXT: ["Текст", "Text"],
    LINES: ["Линии", "Lines"],
    STATUS: ["Ошибки и задержки", "Errors and delays"],
}

function rolesOf(group) { return ROLES.filter(r => r[1] === group) }

const DEFAULT_SEED = "#3B82F6"

// Direction of the background gradient in CSS degrees (180 = top to bottom), and the ones offered.
const DEFAULT_ANGLE = 180
const ANGLES = [180, 225, 270, 315, 0, 45, 90, 135]

// Accents offered as ready palettes, and ready two-color mixes.
const SEEDS = ["#3B82F6", "#06B6D4", "#14B8A6", "#22C55E", "#84CC16", "#EAB308", "#F97316", "#EF4444", "#EC4899", "#8B5CF6"]
const MIXES = [
    ["#F97316", "#EC4899"], ["#06B6D4", "#3B82F6"], ["#8B5CF6", "#06B6D4"], ["#EC4899", "#8B5CF6"],
    ["#10B981", "#6366F1"], ["#84CC16", "#14B8A6"], ["#EF4444", "#EAB308"], ["#3B82F6", "#EC4899"],
]

// ---- Colors as "#RRGGBB" / "#AARRGGBB" strings ----

function clamp(v, lo, hi) { return Math.min(hi, Math.max(lo, v)) }

function hex2(v) { return ("0" + Math.round(clamp(v, 0, 255)).toString(16)).slice(-2).toUpperCase() }

/** {r, g, b, a} in 0..255 / 0..1 from "#RGB…" text; null if it isn't one. */
function parse(text) {
    let s = String(text || "").trim().replace(/^#/, "")
    if (!/^[0-9a-fA-F]+$/.test(s) || (s.length !== 6 && s.length !== 8)) return null
    const v = parseInt(s, 16)
    if (s.length === 6) return { r: (v >> 16) & 255, g: (v >> 8) & 255, b: v & 255, a: 1 }
    return { r: (v >>> 16) & 255, g: (v >>> 8) & 255, b: v & 255, a: ((v >>> 24) & 255) / 255 }
}

/** #RRGGBB, or #AARRGGBB when the color isn't opaque (and [alpha] isn't off). */
function format(c, alpha) {
    const rgb = hex2(c.r) + hex2(c.g) + hex2(c.b)
    return (alpha !== false && c.a < 0.999) ? "#" + hex2(c.a * 255) + rgb : "#" + rgb
}

function normalize(text, alpha) { const c = parse(text); return c ? format(c, alpha) : text }

/** Android keeps colors as signed ARGB ints. */
function fromArgb(n) {
    const v = Number(n) >>> 0
    return format({ r: (v >>> 16) & 255, g: (v >>> 8) & 255, b: v & 255, a: ((v >>> 24) & 255) / 255 })
}

function toArgb(text) {
    const c = parse(text)
    return c ? ((Math.round(c.a * 255) << 24) | (c.r << 16) | (c.g << 8) | c.b) | 0 : 0
}

/** Hue (0..360), saturation and lightness (0..1) of a color, as Android's ColorUtils.colorToHSL. */
function toHsl(text) {
    const c = parse(text) || { r: 0, g: 0, b: 0 }
    const r = c.r / 255, g = c.g / 255, b = c.b / 255
    const max = Math.max(r, g, b), min = Math.min(r, g, b)
    const l = (max + min) / 2
    if (max === min) return { h: 0, s: 0, l: l }
    const d = max - min
    const s = l > 0.5 ? d / (2 - max - min) : d / (max + min)
    let h
    if (max === r) h = ((g - b) / d) % 6
    else if (max === g) h = (b - r) / d + 2
    else h = (r - g) / d + 4
    h = (h * 60 + 360) % 360
    return { h: h, s: s, l: l }
}

/** Compose's Color.hsl. */
function hsl(h, s, l) {
    s = clamp(s, 0, 1); l = clamp(l, 0, 1)
    const c = (1 - Math.abs(2 * l - 1)) * s
    const x = c * (1 - Math.abs((h / 60) % 2 - 1))
    const m = l - c / 2
    let r, g, b
    if (h < 60) { r = c; g = x; b = 0 }
    else if (h < 120) { r = x; g = c; b = 0 }
    else if (h < 180) { r = 0; g = c; b = x }
    else if (h < 240) { r = 0; g = x; b = c }
    else if (h < 300) { r = x; g = 0; b = c }
    else { r = c; g = 0; b = x }
    return format({ r: (r + m) * 255, g: (g + m) * 255, b: (b + m) * 255, a: 1 })
}

/** HSV (hue 0..360, saturation and value 0..1) for the picker. */
function toHsv(text) {
    const c = parse(text) || { r: 0, g: 0, b: 0, a: 1 }
    const r = c.r / 255, g = c.g / 255, b = c.b / 255
    const max = Math.max(r, g, b), min = Math.min(r, g, b), d = max - min
    let h = 0
    if (d > 0) {
        if (max === r) h = ((g - b) / d) % 6
        else if (max === g) h = (b - r) / d + 2
        else h = (r - g) / d + 4
        h = (h * 60 + 360) % 360
    }
    return { h: h, s: max === 0 ? 0 : d / max, v: max, a: c.a }
}

function hsv(h, s, v, a) {
    const f = (n) => { const k = (n + h / 60) % 6; return v - v * s * Math.max(0, Math.min(k, 4 - k, 1)) }
    return format({ r: f(5) * 255, g: f(3) * 255, b: f(1) * 255, a: a === undefined ? 1 : a })
}

/** [a] moved [t] of the way to [b]. */
function lerp(a, b, t) {
    const x = parse(a), y = parse(b)
    if (!x || !y) return a
    return format({ r: x.r + (y.r - x.r) * t, g: x.g + (y.g - x.g) * t, b: x.b + (y.b - x.b) * t, a: x.a + (y.a - x.a) * t })
}

function luminance(text) {
    const c = parse(text) || { r: 0, g: 0, b: 0 }
    const lin = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4) }
    return 0.2126 * lin(c.r) + 0.7152 * lin(c.g) + 0.0722 * lin(c.b)
}

// ---- Palettes ----

function defaultPalette() {
    return { base: "NEUTRAL", seed: DEFAULT_SEED, seed2: "", gradientAccent: false, gradientBackground: false,
             backgroundAngle: DEFAULT_ANGLE, overrides: {} }
}

function defaultColors() { return { dark: defaultPalette(), light: defaultPalette() } }

function copyPalette(p) {
    return { base: p.base, seed: p.seed, seed2: p.seed2, gradientAccent: p.gradientAccent, gradientBackground: p.gradientBackground,
             backgroundAngle: p.backgroundAngle, overrides: Object.assign({}, p.overrides) }
}

function readPalette(o) {
    const p = defaultPalette()
    if (!o || typeof o !== "object") return p
    if (["NEUTRAL", "TINTED", "DYNAMIC"].indexOf(o.base) >= 0) p.base = o.base
    if (typeof o.seed === "number") p.seed = fromArgb(o.seed)
    if (typeof o.seed2 === "number") p.seed2 = fromArgb(o.seed2)
    p.gradientAccent = o.gradientAccent === true
    p.gradientBackground = o.gradientBackground === true
    if (typeof o.backgroundAngle === "number") p.backgroundAngle = ((Math.round(o.backgroundAngle) % 360) + 360) % 360
    if (o.overrides && typeof o.overrides === "object")
        for (const role in o.overrides)
            if (ROLE_NAMES.indexOf(role) >= 0 && typeof o.overrides[role] === "number") p.overrides[role] = fromArgb(o.overrides[role])
    return p
}

function writePalette(p) {
    // Defaults are left out, as kotlinx.serialization does.
    const o = {}
    if (p.base !== "NEUTRAL") o.base = p.base
    if (normalize(p.seed) !== DEFAULT_SEED) o.seed = toArgb(p.seed)
    if (p.seed2) o.seed2 = toArgb(p.seed2)
    if (p.gradientAccent) o.gradientAccent = true
    if (p.gradientBackground) o.gradientBackground = true
    if (p.backgroundAngle !== DEFAULT_ANGLE) o.backgroundAngle = p.backgroundAngle
    const roles = Object.keys(p.overrides)
    if (roles.length) {
        o.overrides = {}
        roles.forEach(r => o.overrides[r] = toArgb(p.overrides[r]))
    }
    return o
}

/** The settings' JSON (or an export) → {dark, light}; null when it isn't a color palette. */
function read(json) {
    if (!json || !String(json).trim()) return defaultColors()
    let o
    try { o = JSON.parse(json) } catch (e) { return null }
    if (!o || typeof o !== "object" || Array.isArray(o)) return null
    // An export has at least one theme; a bare {} is the default palette.
    for (const k in o) if (k !== "dark" && k !== "light") return null
    return { dark: readPalette(o.dark), light: readPalette(o.light) }
}

function write(colors, pretty) {
    const o = {}
    const d = writePalette(colors.dark), l = writePalette(colors.light)
    if (Object.keys(d).length) o.dark = d
    if (Object.keys(l).length) o.light = l
    return Object.keys(o).length === 0 && !pretty ? "" : JSON.stringify(o, null, pretty ? 4 : 0)
}

function isDefault(colors) { return write(colors, false) === "" }

// ---- Schemes ----

const NEUTRAL_DARK = {
    PRIMARY: "#E6E6E6", ON_PRIMARY: "#1A1A1A", PRIMARY_CONTAINER: "#3A3A3A", ON_PRIMARY_CONTAINER: "#F0F0F0",
    INVERSE_PRIMARY: "#1F1F1F", SECONDARY: "#BDBDBD", ON_SECONDARY: "#1A1A1A", SECONDARY_CONTAINER: "#333333",
    ON_SECONDARY_CONTAINER: "#EDEDED", TERTIARY: "#CFCFCF", ON_TERTIARY: "#1A1A1A", TERTIARY_CONTAINER: "#3A3A3A",
    ON_TERTIARY_CONTAINER: "#F0F0F0",
    BACKGROUND: "#0A0A0A", SURFACE: "#161616", SURFACE_VARIANT: "#2A2A2A", SURFACE_CONTAINER_LOWEST: "#0D0D0D",
    SURFACE_CONTAINER_LOW: "#1B1B1B", SURFACE_CONTAINER: "#222222", SURFACE_CONTAINER_HIGH: "#2A2A2A",
    SURFACE_CONTAINER_HIGHEST: "#353535", INVERSE_SURFACE: "#E6E6E6",
    ON_BACKGROUND: "#E6E6E6", ON_SURFACE: "#E6E6E6", ON_SURFACE_VARIANT: "#B8B8B8", INVERSE_ON_SURFACE: "#303030",
    OUTLINE: "#8A8A8A", OUTLINE_VARIANT: "#3F3F3F",
    ERROR: "#FFB4AB", ON_ERROR: "#690005", ERROR_CONTAINER: "#93000A", ON_ERROR_CONTAINER: "#FFDAD6",
    PING_GOOD: "#81C784", PING_MEDIUM: "#FFD54F", PING_BAD: "#E57373",
}

const NEUTRAL_LIGHT = {
    PRIMARY: "#1F1F1F", ON_PRIMARY: "#FFFFFF", PRIMARY_CONTAINER: "#DDDDDD", ON_PRIMARY_CONTAINER: "#1B1B1B",
    INVERSE_PRIMARY: "#E6E6E6", SECONDARY: "#5C5C5C", ON_SECONDARY: "#FFFFFF", SECONDARY_CONTAINER: "#E0E0E0",
    ON_SECONDARY_CONTAINER: "#1B1B1B", TERTIARY: "#5A5A5A", ON_TERTIARY: "#FFFFFF", TERTIARY_CONTAINER: "#DDDDDD",
    ON_TERTIARY_CONTAINER: "#1B1B1B",
    BACKGROUND: "#E7E7E7", SURFACE: "#F4F4F4", SURFACE_VARIANT: "#E8E8E8", SURFACE_CONTAINER_LOWEST: "#FFFFFF",
    SURFACE_CONTAINER_LOW: "#F3F3F3", SURFACE_CONTAINER: "#FFFFFF", SURFACE_CONTAINER_HIGH: "#E8E8E8",
    SURFACE_CONTAINER_HIGHEST: "#E2E2E2", INVERSE_SURFACE: "#303030",
    ON_BACKGROUND: "#1B1B1B", ON_SURFACE: "#1B1B1B", ON_SURFACE_VARIANT: "#555555", INVERSE_ON_SURFACE: "#F2F2F2",
    OUTLINE: "#7A7A7A", OUTLINE_VARIANT: "#CACACA",
    ERROR: "#BA1A1A", ON_ERROR: "#FFFFFF", ERROR_CONTAINER: "#FFDAD6", ON_ERROR_CONTAINER: "#410002",
    PING_GOOD: "#2E7D32", PING_MEDIUM: "#C77800", PING_BAD: "#C62828",
}

/**
 * A palette around one accent (as on Android): the accent at a readable lightness, surfaces of
 * its hue with little saturation, a tertiary color from [seed2] or a bit further round the hue circle.
 */
function tinted(seed, seed2, dark) {
    const a = toHsl(seed)
    const h = a.h, s = clamp(a.s, 0, 0.9)
    const b = seed2 ? toHsl(seed2) : null
    const t = b ? b.h : (h + 40) % 360
    const ts = b ? clamp(b.s, 0, 0.9) : s * 0.5
    const c = hsl
    const base = dark ? NEUTRAL_DARK : NEUTRAL_LIGHT
    if (dark) return Object.assign({}, base, {
        PRIMARY: c(h, s, 0.72), ON_PRIMARY: c(h, s, 0.14), PRIMARY_CONTAINER: c(h, s * 0.5, 0.27),
        ON_PRIMARY_CONTAINER: c(h, s * 0.8, 0.9), INVERSE_PRIMARY: c(h, s, 0.4),
        SECONDARY: c(h, s * 0.25, 0.74), ON_SECONDARY: c(h, s * 0.25, 0.15), SECONDARY_CONTAINER: c(h, s * 0.2, 0.25),
        ON_SECONDARY_CONTAINER: c(h, s * 0.25, 0.9),
        TERTIARY: c(t, ts, 0.74), ON_TERTIARY: c(t, ts, 0.15), TERTIARY_CONTAINER: c(t, ts * 0.7, 0.26),
        ON_TERTIARY_CONTAINER: c(t, ts, 0.9),
        // The window, its panels and the cards: as dark as the neutral ones, in the accent's hue.
        BACKGROUND: c(h, s * 0.15, 0.04), SURFACE: c(h, s * 0.14, 0.085), SURFACE_CONTAINER: c(h, s * 0.13, 0.135),
        SURFACE_VARIANT: c(h, s * 0.12, 0.18), SURFACE_CONTAINER_LOWEST: c(h, s * 0.15, 0.05),
        SURFACE_CONTAINER_LOW: c(h, s * 0.13, 0.1), SURFACE_CONTAINER_HIGH: c(h, s * 0.12, 0.165),
        SURFACE_CONTAINER_HIGHEST: c(h, s * 0.1, 0.21), INVERSE_SURFACE: c(h, s * 0.1, 0.9),
        ON_BACKGROUND: c(h, s * 0.1, 0.91), ON_SURFACE: c(h, s * 0.1, 0.91), ON_SURFACE_VARIANT: c(h, s * 0.1, 0.74),
        INVERSE_ON_SURFACE: c(h, s * 0.12, 0.15),
        OUTLINE: c(h, s * 0.08, 0.56), OUTLINE_VARIANT: c(h, s * 0.1, 0.27),
    })
    return Object.assign({}, base, {
        PRIMARY: c(h, s, 0.4), ON_PRIMARY: "#FFFFFF", PRIMARY_CONTAINER: c(h, s * 0.7, 0.88),
        ON_PRIMARY_CONTAINER: c(h, s, 0.15), INVERSE_PRIMARY: c(h, s, 0.78),
        SECONDARY: c(h, s * 0.2, 0.4), ON_SECONDARY: "#FFFFFF", SECONDARY_CONTAINER: c(h, s * 0.3, 0.89),
        ON_SECONDARY_CONTAINER: c(h, s * 0.25, 0.13),
        TERTIARY: c(t, ts * 0.9, 0.4), ON_TERTIARY: "#FFFFFF", TERTIARY_CONTAINER: c(t, ts, 0.89),
        ON_TERTIARY_CONTAINER: c(t, ts * 0.9, 0.14),
        BACKGROUND: c(h, s * 0.2, 0.905), SURFACE: c(h, s * 0.25, 0.96), SURFACE_CONTAINER: "#FFFFFF",
        SURFACE_VARIANT: c(h, s * 0.18, 0.91), SURFACE_CONTAINER_LOWEST: "#FFFFFF",
        SURFACE_CONTAINER_LOW: c(h, s * 0.25, 0.965), SURFACE_CONTAINER_HIGH: c(h, s * 0.2, 0.925),
        SURFACE_CONTAINER_HIGHEST: c(h, s * 0.18, 0.9), INVERSE_SURFACE: c(h, s * 0.1, 0.18),
        ON_BACKGROUND: c(h, s * 0.12, 0.11), ON_SURFACE: c(h, s * 0.12, 0.11), ON_SURFACE_VARIANT: c(h, s * 0.08, 0.34),
        INVERSE_ON_SURFACE: c(h, s * 0.2, 0.95),
        OUTLINE: c(h, s * 0.06, 0.48), OUTLINE_VARIANT: c(h, s * 0.12, 0.8),
    })
}

/** The palette's colors without the user's single colors; [accent] is the Windows accent color. */
function baseScheme(p, dark, accent) {
    if (p.base === "TINTED") return tinted(p.seed, p.seed2, dark)
    if (p.base === "DYNAMIC" && parse(accent)) return tinted(accent, "", dark)
    return Object.assign({}, dark ? NEUTRAL_DARK : NEUTRAL_LIGHT)
}

/** Role → color of [p] in the dark or light theme, the user's single colors applied. */
function scheme(p, dark, accent) {
    const s = baseScheme(p, dark, accent)
    for (const role in p.overrides) s[role] = p.overrides[role]
    return s
}

/**
 * A one-color palette. Coming from a mix it also turns the accent gradient off, the way picking a
 * mix turned it on: on one color it would run into a tertiary the user never chose.
 */
function plain(p, fields) {
    const n = Object.assign(copyPalette(p), fields)
    n.seed2 = ""
    n.gradientAccent = p.gradientAccent && !(p.base === "TINTED" && p.seed2)
    return n
}

/** The meme emoji's original colours: face, details, hand, glasses, glove (ui/MemeScene's roles). */
const MEME_ORIGINAL = ["#FFCB4C", "#65471B", "#F19020", "#111A24", "#D2D2D2"]

/** The user's colours from Android's "#AARRGGBB,…" setting; the original ones when it isn't that. */
function memeColors(text) {
    const parts = String(text || "").split(",").map(c => normalize(c))
    return parts.length === MEME_ORIGINAL.length && parts.every(c => parse(c) !== null) ? parts : MEME_ORIGINAL
}

function writeMemeColors(colors) {
    return colors.map(c => { const v = parse(c); return "#" + hex2(v.a * 255) + hex2(v.r) + hex2(v.g) + hex2(v.b) }).join(",")
}

/** Start and end of a CSS linear-gradient at [degrees] over a w × h box (corners get the end colors). */
function gradientLine(degrees, w, h) {
    const rad = degrees * Math.PI / 180
    const dx = Math.sin(rad), dy = -Math.cos(rad)
    const half = (Math.abs(w * dx) + Math.abs(h * dy)) / 2
    return { x1: w / 2 - dx * half, y1: h / 2 - dy * half, x2: w / 2 + dx * half, y2: h / 2 + dy * half }
}

/** A two-color mix; turning one on from a plain palette also turns its gradients on. */
function withMix(p, start, end) {
    const n = copyPalette(p)
    n.base = "TINTED"
    n.seed = start
    n.seed2 = end
    n.gradientAccent = p.gradientAccent || !p.seed2
    n.gradientBackground = p.gradientBackground || !p.seed2
    return n
}

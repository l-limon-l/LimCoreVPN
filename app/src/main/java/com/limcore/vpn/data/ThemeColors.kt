package com.limcore.vpn.data

import kotlinx.serialization.Serializable

/** What a palette starts from before the user's own colors are applied. */
enum class PaletteBase {
    /** The built-in gray palettes. */
    NEUTRAL,

    /** Generated from [ThemeColors.seed]: a tinted accent and slightly tinted surfaces. */
    TINTED,

    /** Android 12+ wallpaper colors (Material You); neutral on older versions. */
    DYNAMIC,
}

/** A color the user can change; [group] orders the editor's sections. */
enum class ColorRole(val group: ColorGroup) {
    PRIMARY(ColorGroup.ACCENT),
    ON_PRIMARY(ColorGroup.ACCENT),
    PRIMARY_CONTAINER(ColorGroup.ACCENT),
    ON_PRIMARY_CONTAINER(ColorGroup.ACCENT),
    INVERSE_PRIMARY(ColorGroup.ACCENT),
    SECONDARY(ColorGroup.ACCENT),
    ON_SECONDARY(ColorGroup.ACCENT),
    SECONDARY_CONTAINER(ColorGroup.ACCENT),
    ON_SECONDARY_CONTAINER(ColorGroup.ACCENT),
    TERTIARY(ColorGroup.ACCENT),
    ON_TERTIARY(ColorGroup.ACCENT),
    TERTIARY_CONTAINER(ColorGroup.ACCENT),
    ON_TERTIARY_CONTAINER(ColorGroup.ACCENT),
    BACKGROUND(ColorGroup.SURFACES),
    SURFACE(ColorGroup.SURFACES),
    SURFACE_VARIANT(ColorGroup.SURFACES),
    SURFACE_CONTAINER_LOWEST(ColorGroup.SURFACES),
    SURFACE_CONTAINER_LOW(ColorGroup.SURFACES),
    SURFACE_CONTAINER(ColorGroup.SURFACES),
    SURFACE_CONTAINER_HIGH(ColorGroup.SURFACES),
    SURFACE_CONTAINER_HIGHEST(ColorGroup.SURFACES),
    INVERSE_SURFACE(ColorGroup.SURFACES),
    ON_BACKGROUND(ColorGroup.TEXT),
    ON_SURFACE(ColorGroup.TEXT),
    ON_SURFACE_VARIANT(ColorGroup.TEXT),
    INVERSE_ON_SURFACE(ColorGroup.TEXT),
    OUTLINE(ColorGroup.LINES),
    OUTLINE_VARIANT(ColorGroup.LINES),
    ERROR(ColorGroup.STATUS),
    ON_ERROR(ColorGroup.STATUS),
    ERROR_CONTAINER(ColorGroup.STATUS),
    ON_ERROR_CONTAINER(ColorGroup.STATUS),
    PING_GOOD(ColorGroup.STATUS),
    PING_MEDIUM(ColorGroup.STATUS),
    PING_BAD(ColorGroup.STATUS),
}

enum class ColorGroup { ACCENT, SURFACES, TEXT, LINES, STATUS }

/**
 * Colors of one theme: what the palette starts from (base, accent, optional second color
 * of a mix), its gradients and the user's single colors (ARGB ints).
 */
@Serializable
data class ThemePalette(
    val base: PaletteBase = PaletteBase.NEUTRAL,
    val seed: Int = DEFAULT_SEED,
    /** Second color of a two-color mix: the tertiary accent of a [PaletteBase.TINTED] palette. */
    val seed2: Int? = null,
    /** Accent → tertiary gradient on the power button and section titles. */
    val gradientAccent: Boolean = false,
    /** The screens' background shades from the accent at the top to the tertiary color below. */
    val gradientBackground: Boolean = false,
    /** Direction of the background gradient in CSS degrees: 180 runs top to bottom, 90 left to right. */
    val backgroundAngle: Int = DEFAULT_ANGLE,
    val overrides: Map<ColorRole, Int> = emptyMap(),
) {
    /** A two-color mix, whose second color the accent gradient runs to. */
    val isMix: Boolean get() = base == PaletteBase.TINTED && seed2 != null

    /** The accent gradient as drawn: on, and only on a mix. */
    val hasAccentGradient: Boolean get() = gradientAccent && isMix

    fun withColor(role: ColorRole, color: Int?) =
        copy(overrides = if (color == null) overrides - role else overrides + (role to color))

    companion object {
        const val DEFAULT_SEED = 0xFF3B82F6.toInt()
        const val DEFAULT_ANGLE = 180

        /** Background gradient directions offered in the editor. */
        val ANGLES = listOf(180, 225, 270, 315, 0, 45, 90, 135)

        /** Accents offered as ready palettes. */
        val SEEDS = listOf(
            0xFF3B82F6, 0xFF06B6D4, 0xFF14B8A6, 0xFF22C55E, 0xFF84CC16,
            0xFFEAB308, 0xFFF97316, 0xFFEF4444, 0xFFEC4899, 0xFF8B5CF6,
        ).map { it.toInt() }

        /** Ready two-color mixes. */
        val MIXES = listOf(
            0xFFF97316 to 0xFFEC4899,
            0xFF06B6D4 to 0xFF3B82F6,
            0xFF8B5CF6 to 0xFF06B6D4,
            0xFFEC4899 to 0xFF8B5CF6,
            0xFF10B981 to 0xFF6366F1,
            0xFF84CC16 to 0xFF14B8A6,
            0xFFEF4444 to 0xFFEAB308,
            0xFF3B82F6 to 0xFFEC4899,
        ).map { (a, b) -> a.toInt() to b.toInt() }
    }
}

/** The app's colors: the dark and the light theme are customized independently. Exported as JSON. */
@Serializable
data class ThemeColors(
    val dark: ThemePalette = ThemePalette(),
    val light: ThemePalette = ThemePalette(),
) {
    fun palette(darkTheme: Boolean) = if (darkTheme) dark else light

    fun withPalette(darkTheme: Boolean, value: ThemePalette) = if (darkTheme) copy(dark = value) else copy(light = value)
}

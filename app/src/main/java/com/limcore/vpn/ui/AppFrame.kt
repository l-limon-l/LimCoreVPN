package com.limcore.vpn.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.appBackground

val LocalWideAppLayout = staticCompositionLocalOf { false }

/** Persistent chrome. Only the content slot participates in screen transitions. */
@Composable
fun AppFrame(
    section: AppSection,
    onSelect: (AppSection) -> Unit,
    onAdd: (AppAddAction) -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(contentWindowInsets = WindowInsets.safeDrawing, containerColor = Color.Transparent,
        modifier = Modifier.appBackground()) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            val wide = maxWidth >= 600.dp || (maxWidth >= 560.dp && maxWidth > maxHeight)
            CompositionLocalProvider(LocalWideAppLayout provides wide) {
                if (wide) {
                    Row(Modifier.fillMaxSize().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NavigationRail(section, onSelect, onAdd, Modifier.width(56.dp).fillMaxHeight())
                        Box(Modifier.weight(1f).fillMaxHeight().clipToBounds()) { content() }
                    }
                } else {
                    Box(Modifier.fillMaxSize().clipToBounds()) { content() }
                }
            }
        }
    }
}

@Composable
private fun NavigationRail(
    current: AppSection,
    onSelect: (AppSection) -> Unit,
    onAdd: (AppAddAction) -> Unit,
    modifier: Modifier,
) {
    // Add at the top, About at the bottom, the sections centred between them; a rail too short for
    // that scrolls instead.
    Surface(modifier, shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Six 48 dp buttons, the padding and the two least gaps.
            val fits = maxHeight >= 48.dp * 6 + 16.dp + 16.dp
            Column(
                (if (fits) Modifier.fillMaxSize() else Modifier.fillMaxWidth().verticalScroll(rememberScrollState()))
                    .padding(vertical = 8.dp).focusGroup(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AppAddMenu(onAdd)
                Spacer(if (fits) Modifier.weight(1f) else Modifier.height(8.dp))
                AppSection.entries.filter { it != AppSection.ABOUT }.forEach { RailItem(it, current, onSelect) }
                Spacer(if (fits) Modifier.weight(1f) else Modifier.height(8.dp))
                RailItem(AppSection.ABOUT, current, onSelect)
            }
        }
    }
}

@Composable
private fun RailItem(section: AppSection, current: AppSection, onSelect: (AppSection) -> Unit) {
    val active = section == current
    val (icon, label) = when (section) {
        AppSection.SERVERS -> LucideIcons.Globe to R.string.my_servers
        AppSection.SETTINGS -> LucideIcons.Settings to R.string.settings
        AppSection.STATISTICS -> LucideIcons.Activity to R.string.statistics
        AppSection.LOGS -> LucideIcons.SquareTerminal to R.string.logs
        AppSection.ABOUT -> LucideIcons.Info to R.string.about
    }
    Surface(
        onClick = { onSelect(section) },
        modifier = Modifier.size(48.dp).padding(2.dp).semantics { selected = active },
        shape = RoundedCornerShape(14.dp),
        color = if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        contentColor = if (active) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, stringResource(label)) }
    }
}

package com.limcore.vpn.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Compact visual control with a 48 dp touch target and native switch semantics. */
@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = MaterialTheme.colorScheme
    val progress by animateFloatAsState(if (checked) 1f else 0f, tween(180), label = "switchThumb")
    val track by animateColorAsState(if (checked) colors.primary else colors.outline, tween(180), label = "switchTrack")
    val input = if (onCheckedChange != null) Modifier.toggleable(
        value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange,
        interactionSource = remember { MutableInteractionSource() }, indication = null,
    ) else Modifier
    Box(modifier.then(input).minimumInteractiveComponentSize(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(40.dp, 24.dp)) {
            val alpha = if (enabled) 1f else 0.4f
            drawRoundRect(track.copy(alpha = track.alpha * alpha), cornerRadius = CornerRadius(size.height / 2))
            drawCircle(
                colors.surfaceContainerLow.copy(alpha = alpha),
                radius = (7 + 2 * progress).dp.toPx(),
                center = Offset((12 + 16 * progress).dp.toPx(), size.height / 2),
            )
        }
    }
}

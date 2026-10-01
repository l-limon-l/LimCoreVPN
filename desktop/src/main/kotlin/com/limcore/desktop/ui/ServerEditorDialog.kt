package com.limcore.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.DesktopApp
import com.limcore.desktop.ui.morph.MorphIcon
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Happ's "Редактирование конфигурации сервера": the server's Xray JSON in an editor, a warning
 * and "Сохранить". Opened by the arrow on a server row (or "Редактировать" in its menu); the
 * config is checked by Xray before it replaces the server.
 */
@Composable
fun ServerEditorDialog(app: DesktopApp) {
    val editingId by app.editingProfile.collectAsState()
    val data by app.repository.data.collectAsState()
    val profile = data.profiles.firstOrNull { it.id == editingId }
    val visible = profile != null
    // Keep the last server while the card animates out.
    var shown by remember { mutableStateOf(profile) }
    if (profile != null) shown = profile
    val close = { app.editingProfile.value = null }

    val scrim by androidx.compose.animation.core.animateFloatAsState(if (visible) 1f else 0f, tween(220))
    if (scrim > 0f) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f * scrim))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = close),
        )
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + scaleIn(spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.94f) +
            slideInVertically(tween(360, easing = Motion.Arrive)) { it / 16 },
        exit = fadeOut(tween(140)) + scaleOut(tween(160, easing = Motion.Leave), targetScale = 0.96f),
        modifier = Modifier.fillMaxSize(),
    ) {
        val current = shown ?: return@AnimatedVisibility
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EditorCard(app, current.id, current.name, close)
        }
    }
}

@Composable
private fun EditorCard(app: DesktopApp, profileId: String, name: String, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var json by remember(profileId) { mutableStateOf<String?>(null) }
    var error by remember(profileId) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val savedText = tr("Конфигурация сохранена", "Configuration saved")
    LaunchedEffect(profileId) {
        val profile = app.repository.data.value.profiles.firstOrNull { it.id == profileId } ?: return@LaunchedEffect
        json = withContext(Dispatchers.Default) {
            runCatching { XrayConfigBuilder.editableJson(profile) }.getOrElse { profile.xrayJson.orEmpty() }
        }
    }
    val save = save@{
        val text = json ?: return@save
        if (saving) return@save
        saving = true
        scope.launch {
            error = app.saveProfileJson(profileId, name, text)
            saving = false
            if (error == null) {
                app.showMessage(savedText)
                close()
            }
        }
    }

    Column(
        Modifier
            .widthIn(max = 820.dp)
            .fillMaxWidth(0.86f)
            .fillMaxHeight(0.86f)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .onPreviewKeyEvent {
                when {
                    it.type != KeyEventType.KeyDown -> false
                    it.key == Key.Escape -> { close(); true }
                    it.key == Key.S && it.isCtrlPressed -> { save(); true }
                    else -> false
                }
            }
            .padding(24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr("Редактирование конфигурации сервера", "Edit server configuration"),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            IconButtonBox(tr("Закрыть", "Close"), onClick = close) {
                MorphIcon(LucideIcons.X, tr("Закрыть", "Close"), size = 20.dp, tint = colors.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("JSON", fontSize = 12.sp, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(colors.surfaceContainerLowest)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp)),
        ) {
            val text = json
            if (text == null) {
                Text(tr("Загрузка…", "Loading…"), fontSize = 13.sp, color = colors.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
            } else {
                val scroll = rememberScrollState()
                val across = rememberScrollState()
                // Focus in the editor, so Esc and Ctrl+S work at once.
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                // Long lines scroll sideways instead of wrapping, as in a code editor.
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
                val viewport = maxWidth
                BasicTextField(
                    value = text,
                    onValueChange = {
                        json = it
                        error = null
                    },
                    textStyle = TextStyle(color = colors.onSurface, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = MonoFamily),
                    cursorBrush = SolidColor(colors.primary),
                    modifier = Modifier
                        .focusRequester(focus)
                        .fillMaxSize()
                        .smoothWheel(scroll)
                        .verticalScroll(scroll)
                        .horizontalScroll(across)
                        .widthIn(min = viewport)
                        .padding(start = 14.dp, end = 18.dp, top = 12.dp, bottom = 12.dp),
                )
                }
                VerticalScrollbar(
                    rememberScrollbarAdapter(scroll),
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 6.dp, horizontal = 2.dp),
                    style = LocalScrollbarStyle.current.copy(
                        unhoverColor = colors.onSurface.copy(alpha = 0.18f),
                        hoverColor = colors.onSurface.copy(alpha = 0.4f),
                        thickness = 4.dp,
                    ),
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(
            error ?: tr(
                "Не изменяйте параметры, если вы не уверены в их назначении и значениях. Внимательно проверьте разделы маршрутизации и портов.",
                "Don't change parameters you aren't sure about. Check the routing and port sections carefully.",
            ),
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = if (error != null) colors.error else colors.onSurfaceVariant,
            maxLines = 4,
        )
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Ctrl+S — сохранить", "Ctrl+S saves"), fontSize = 12.sp, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f))
            PrimaryButton(
                if (saving) tr("Проверка…", "Checking…") else tr("Сохранить", "Save"),
                Modifier.widthIn(min = 140.dp),
                enabled = json != null && !saving,
            ) { save() }
        }
    }
}

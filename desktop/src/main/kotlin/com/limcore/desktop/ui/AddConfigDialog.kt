package com.limcore.desktop.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.desktop.ui.morph.MorphIcon
import com.limcore.vpn.data.Subscription

/** What the add dialog creates. */
enum class AddType { SUBSCRIPTION, CONFIG }

/**
 * Happ's "Добавить конфигурацию" window, opened by the rail's plus: a subscription (name,
 * URL and its options) or share links / Xray JSON. It floats over the dimmed app.
 */
@Composable
fun AddConfigDialog(
    visible: Boolean,
    onDismiss: () -> Unit,
    onAddSubscription: (url: String, options: Subscription) -> Unit,
    onAddConfig: (text: String) -> Unit,
) {
    val scrim by androidx.compose.animation.core.animateFloatAsState(if (visible) 1f else 0f, tween(220))
    if (scrim > 0f) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f * scrim))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + scaleIn(spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow), initialScale = 0.94f) +
            slideInVertically(tween(360, easing = Motion.Arrive)) { it / 16 },
        exit = fadeOut(tween(140)) + scaleOut(tween(160, easing = Motion.Leave), targetScale = 0.96f),
        modifier = Modifier.fillMaxSize(),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            DialogCard(onDismiss, onAddSubscription, onAddConfig)
        }
    }
}

@Composable
private fun DialogCard(
    onDismiss: () -> Unit,
    onAddSubscription: (url: String, options: Subscription) -> Unit,
    onAddConfig: (text: String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var type by remember { mutableStateOf(AddType.SUBSCRIPTION) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var config by remember { mutableStateOf("") }
    var hideSettings by remember { mutableStateOf(false) }
    var allowInsecure by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val urlValid = url.trim().let { (it.startsWith("https://") || it.startsWith("http://")) && it.length > 10 }
    val canAdd = if (type == AddType.SUBSCRIPTION) urlValid else config.isNotBlank()
    val submit = {
        if (canAdd) {
            if (type == AddType.SUBSCRIPTION) {
                onAddSubscription(
                    url.trim(),
                    Subscription(id = "", url = url.trim(), name = "", customName = name.trim(), hideSettings = hideSettings, allowInsecure = allowInsecure),
                )
            } else {
                onAddConfig(config.trim())
            }
        }
    }

    Column(
        Modifier
            .widthIn(max = 720.dp)
            .fillMaxWidth(0.82f)
            .heightIn(max = 560.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(12.dp))
            // Clicks inside the card don't reach the scrim behind it.
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .onPreviewKeyEvent {
                when {
                    it.type != KeyEventType.KeyDown -> false
                    it.key == Key.Escape -> { onDismiss(); true }
                    it.key == Key.Enter && type == AddType.SUBSCRIPTION -> { submit(); true }
                    else -> false
                }
            }
            .padding(start = 32.dp, end = 24.dp, top = 24.dp, bottom = 24.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Добавить конфигурацию", "Add configuration"), fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onDismiss).pointerHoverIcon(PointerIcon.Hand),
                contentAlignment = Alignment.Center,
            ) { MorphIcon(LucideIcons.X, tr("Закрыть", "Close"), size = 22.dp, tint = colors.onSurfaceVariant) }
        }
        Spacer(Modifier.height(16.dp))
        val scrollState = rememberScrollState()
        Column(Modifier.weight(1f, fill = false).smoothWheel(scrollState).verticalScroll(scrollState).padding(end = 8.dp)) {
            FieldLabel(tr("Тип", "Type"))
            Dropdown(
                AddType.entries,
                type,
                {
                    when (it) {
                        AddType.SUBSCRIPTION -> tr("Подписка", "Subscription")
                        AddType.CONFIG -> tr("Ссылка или JSON", "Link or JSON")
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { type = it }

            // The form changes shape with the type.
            AnimatedContent(
                targetState = type,
                transitionSpec = {
                    (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(tween(300, easing = Motion.Arrive)) { it / 12 }) togetherWith
                        fadeOut(tween(120))
                },
            ) { current ->
                Column {
                    if (current == AddType.SUBSCRIPTION) {
                        FieldLabel(tr("Имя подписки", "Subscription name"))
                        DialogField(name, autofocus = true) { name = it.take(Subscription.MAX_TITLE) }
                        FieldLabel(tr("URL подписки", "Subscription URL"))
                        DialogField(url, trailing = {
                            IconAction(LucideIcons.Clipboard, tr("Вставить из буфера", "Paste")) {
                                clipboard.getText()?.text?.trim()?.let { url = it.take(Subscription.MAX_URL) }
                            }
                        }) { url = it.take(Subscription.MAX_URL) }
                        Spacer(Modifier.height(10.dp))
                        OptionSwitch(
                            tr("Скрыть настройки сервера", "Hide server settings"),
                            tr("Вы не сможете редактировать настройки сервера в этой подписке", "You won't be able to edit the servers of this subscription"),
                            hideSettings,
                        ) { hideSettings = it }
                        OptionSwitch(
                            tr("Зашифрованная подписка", "Encrypted subscription"),
                            tr("Ссылка, которую вы добавляете, зашифрована", "The link you're adding is encrypted"),
                            checked = false,
                            enabled = false,
                        ) {}
                        OptionSwitch(
                            tr("Разрешить небезопасное подключение", "Allow insecure connection"),
                            tr("Загружать подписку, даже если сертификат сервера недействителен", "Download even if the server's certificate is invalid"),
                            allowInsecure,
                            divider = false,
                        ) { allowInsecure = it }
                        Text(
                            tr(
                                "Если включить скрытие настроек сервера, их больше нельзя будет просматривать и редактировать в этой подписке.",
                                "With hidden server settings, the servers of this subscription can't be viewed or edited any more.",
                            ),
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(top = 10.dp),
                        )
                    } else {
                        FieldLabel(tr("Ссылки vless://, vmess://, trojan://, ss:// или JSON-конфиг Xray", "vless://, vmess://, trojan://, ss:// links or an Xray JSON config"))
                        DialogField(config, minHeight = 180, singleLine = false, autofocus = true, trailing = {
                            IconAction(LucideIcons.Clipboard, tr("Вставить из буфера", "Paste")) {
                                clipboard.getText()?.text?.trim()?.let { config = it }
                            }
                        }) { config = it }
                    }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PrimaryButton(tr("Добавить", "Add"), Modifier.width(140.dp), enabled = canAdd) { submit() }
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp))
}

/** Happ's input: a filled box whose bottom edge lights up while it has focus. */
@Composable
private fun DialogField(
    value: String,
    minHeight: Int = 38,
    singleLine: Boolean = true,
    autofocus: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    if (autofocus) LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val underline by androidx.compose.animation.animateColorAsState(if (focused) colors.primary else Color.Transparent, tween(180))
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minHeight.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surfaceContainerHighest),
    ) {
        Row(verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = singleLine,
                textStyle = TextStyle(color = colors.onSurface, fontSize = 13.sp, fontFamily = if (singleLine) null else MonoFamily),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = minHeight.dp)
                    .focusRequester(focus)
                    .onFocusChanged { focused = it.isFocused }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            )
            trailing?.let { Box(Modifier.padding(2.dp)) { it() } }
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp).background(underline))
    }
}

@Composable
private fun OptionSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    divider: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                Text(subtitle, fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
            Text(
                if (checked) tr("Вкл.", "On") else tr("Выкл.", "Off"),
                fontSize = 13.sp,
                color = colors.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.5f),
                modifier = Modifier.padding(end = 10.dp),
            )
            Switch(
                checked = checked,
                onCheckedChange = onChange,
                enabled = enabled,
                modifier = Modifier.height(24.dp),
                colors = SwitchDefaults.colors(checkedTrackColor = colors.primary),
                // ✕ flows into ✓ as the switch turns on (as on Android).
                thumbContent = { MorphIcon(if (checked) LucideIcons.Check else LucideIcons.X, null, size = SwitchDefaults.IconSize) },
            )
        }
        if (divider) RowDivider()
    }
}

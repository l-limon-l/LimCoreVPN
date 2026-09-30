package com.limcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Happ's "Вставить" card: one field for anything that adds servers (subscription URL,
 * share links, Xray JSON, happ:// / limcore:// links).
 */
@Composable
fun AddScreen(onSubmit: (String) -> Unit, onSkip: (() -> Unit)?) {
    var text by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.fillMaxSize().background(Brush.linearGradient(listOf(colors.background, colors.surfaceContainerLowest))),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(440.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(colors.surfaceContainerLow)
                .border(1.dp, colors.outlineVariant, RoundedCornerShape(10.dp))
                .padding(horizontal = 24.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(tr("Вставить", "Paste"), fontSize = 24.sp)
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceContainerLowest)
                    .border(1.dp, colors.outline.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).padding(vertical = 10.dp)) {
                    if (text.isEmpty()) {
                        Text(
                            tr("Подписка или VLESS, VMess, Trojan, Shadowsocks…", "Subscription or VLESS, VMess, Trojan, Shadowsocks…"),
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it },
                        maxLines = 4,
                        textStyle = TextStyle(color = colors.onSurface, fontSize = 13.sp),
                        cursorBrush = SolidColor(colors.primary),
                        modifier = Modifier.fillMaxWidth().onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && !it.isShiftPressed && text.isNotBlank()) {
                                onSubmit(text)
                                true
                            } else {
                                false
                            }
                        },
                    )
                }
                IconAction(LucideIcons.Clipboard, tr("Вставить из буфера", "Paste from clipboard")) {
                    clipboard.getText()?.text?.let { text = it.trim() }
                }
            }
            Spacer(Modifier.height(18.dp))
            PrimaryButton(tr("Поехали", "Let's go"), enabled = text.isNotBlank()) { onSubmit(text) }
            if (onSkip != null) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.Center) { TextAction(tr("Пропустить", "Skip"), onSkip) }
            }
        }
    }
}

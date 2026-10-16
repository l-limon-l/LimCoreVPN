package com.limcore.vpn.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.data.ConfigGroup
import com.limcore.vpn.data.LanReceiver
import com.limcore.vpn.data.Profile
import com.limcore.vpn.ui.settings.lanAddresses
import kotlinx.coroutines.launch

enum class ServerAction { COPY_URL, COPY_JSON, QR, EDIT, MOVE, DELETE }

/** Long-press sheet of a server: share it as a link, JSON or QR code, edit or delete it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerActionsSheet(profile: Profile, canDelete: Boolean, onAction: (ServerAction) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                profile.name,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            )
            val actions = buildList {
                if (profile.outbound != null) add(Triple(ServerAction.COPY_URL, LucideIcons.Link, R.string.copy_url))
                add(Triple(ServerAction.COPY_JSON, LucideIcons.Braces, R.string.copy_json))
                add(Triple(ServerAction.QR, LucideIcons.QrCode, R.string.qr_code))
                add(Triple(ServerAction.EDIT, LucideIcons.Pencil, R.string.edit))
                // Only servers added by hand can be put into config groups.
                if (canDelete) add(Triple(ServerAction.MOVE, LucideIcons.Folder, R.string.move_to_group))
                if (canDelete) add(Triple(ServerAction.DELETE, LucideIcons.Trash, R.string.delete))
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                actions.forEach { (action, icon, label) ->
                    ActionRow(icon, stringResource(label), danger = action == ServerAction.DELETE) { onAction(action) }
                }
            }
        }
    }
}

/** Where to move a hand-added server: "My servers" or one of the config groups. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupPickerSheet(groups: List<ConfigGroup>, current: String?, onPick: (String?) -> Unit, onCreate: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                stringResource(R.string.move_to_group),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                val options = listOf<ConfigGroup?>(null) + groups
                options.forEach { group ->
                    val selected = group?.id == current
                    ActionRow(
                        if (selected) LucideIcons.Check else LucideIcons.Folder,
                        group?.name ?: stringResource(R.string.my_servers),
                        danger = false,
                    ) { onPick(group?.id) }
                }
                ActionRow(LucideIcons.FolderPlus, stringResource(R.string.create_group), danger = false, onClick = onCreate)
            }
        }
    }
}

@Composable
private fun ActionRow(icon: ImageVector, text: String, danger: Boolean, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        Spacer(Modifier.width(16.dp))
        Text(text, fontSize = 16.sp, color = color)
    }
}

/** A QR code on white (scanners need the contrast whatever the theme). */
@Composable
fun QrDialog(title: String, payload: String, onDismiss: () -> Unit, caption: String? = null) {
    val matrix = remember(payload) { runCatching { QrCodec.encode(payload) }.getOrNull() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            if (matrix == null) {
                Text(stringResource(R.string.qr_too_large), textAlign = TextAlign.Center)
            } else Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.White)
                        .padding(12.dp),
                ) {
                    Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
                        val cell = size.minDimension / matrix.width
                        for (y in 0 until matrix.height) {
                            for (x in 0 until matrix.width) {
                                if (matrix[x, y]) {
                                    drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
                                }
                            }
                        }
                    }
                }
                caption?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, textAlign = TextAlign.Center, fontSize = 14.sp, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
    )
}

/**
 * "Send from phone": while open, a page on the local network ([LanReceiver]) takes links typed
 * or pasted on a phone that scans this QR code. Meant for TVs, where typing a link is painful.
 */
@Composable
fun ReceiveFromPhoneDialog(onText: (String) -> Unit, onDismiss: () -> Unit) {
    val currentOnText by rememberUpdatedState(onText)
    val scope = rememberCoroutineScope()
    // Submissions arrive on the receiver's threads.
    val receiver = remember { LanReceiver { text -> scope.launch { currentOnText(text) } } }
    val port = remember { runCatching { receiver.start() }.getOrNull() }
    DisposableEffect(receiver) { onDispose { receiver.stop() } }
    val ip = remember { lanAddresses().firstOrNull() }
    val url = if (ip != null && port != null) "http://$ip:$port/${receiver.token}" else null
    if (url == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.receive_from_phone)) },
            text = { Text(stringResource(R.string.receive_no_network)) },
            confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.done)) } },
        )
    } else {
        QrDialog(stringResource(R.string.receive_from_phone), url, onDismiss, caption = stringResource(R.string.receive_hint, url))
    }
}

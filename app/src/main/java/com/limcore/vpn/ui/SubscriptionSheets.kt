package com.limcore.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.data.Subscription

/** What the ⋮ sheet of a server group can do. */
enum class GroupAction { ROUTING, UPDATE, PING, SETTINGS, EDIT, PIN, DELETE }

/** Happ-style action sheet of a subscription (or of the hand-added servers). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupActionsSheet(group: ServerGroup, onAction: (GroupAction) -> Unit, onDismiss: () -> Unit) {
    val subscription = group.subscription
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                subscription?.title ?: stringResource(R.string.my_servers),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            )
            val actions = buildList {
                if (subscription != null) {
                    add(Triple(GroupAction.ROUTING, LucideIcons.Route, R.string.routing))
                    add(Triple(GroupAction.UPDATE, LucideIcons.Refresh, R.string.update_subscription))
                }
                add(Triple(GroupAction.PING, LucideIcons.Gauge, R.string.test_ping))
                if (subscription != null) {
                    add(Triple(GroupAction.SETTINGS, LucideIcons.Sliders, R.string.settings))
                    add(Triple(GroupAction.EDIT, LucideIcons.Pencil, R.string.edit))
                    if (subscription.pinned) {
                        add(Triple(GroupAction.PIN, LucideIcons.PinOff, R.string.unpin))
                    } else {
                        add(Triple(GroupAction.PIN, LucideIcons.Pin, R.string.pin))
                    }
                }
                add(Triple(GroupAction.DELETE, LucideIcons.Trash, R.string.delete))
            }
            FlatRows {
                actions.forEach { (action, icon, label) ->
                    SheetRow(icon, stringResource(label), danger = action == GroupAction.DELETE) { onAction(action) }
                }
            }
        }
    }
}

/** Full-width rows with thin separators, as in Happ's sheets and settings. */
@Composable
private fun FlatRows(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        verticalArrangement = Arrangement.spacedBy(1.dp),
        content = content,
    )
}

@Composable
private fun SheetRow(icon: ImageVector, text: String, danger: Boolean, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = color)
        Spacer(Modifier.width(18.dp))
        Text(text, fontSize = 17.sp, color = color)
    }
}

/**
 * "Add subscription" / "Edit subscription" sheet: options, an optional title (up to
 * 25 characters, like Happ's profile-title) and the URL. [initial] is null when adding.
 * [onSave] gets the URL and a template carrying the chosen options.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubscriptionEditSheet(
    initial: Subscription?,
    initialUrl: String = "",
    onSave: (url: String, options: Subscription) -> Unit,
    onDismiss: () -> Unit,
) {
    val base = initial ?: Subscription(id = "", url = initialUrl, name = "")
    var hideSettings by rememberSaveable { mutableStateOf(base.hideSettings) }
    var encrypted by rememberSaveable { mutableStateOf(base.encrypted) }
    var allowInsecure by rememberSaveable { mutableStateOf(base.allowInsecure) }
    var hwidInCookie by rememberSaveable { mutableStateOf(base.hwidInCookie) }
    var title by rememberSaveable { mutableStateOf(base.customName.ifEmpty { if (initial != null) base.name else "" }) }
    var url by rememberSaveable { mutableStateOf(base.url) }
    // An encrypted subscription's URL is never revealed, so it can't be edited either.
    val urlLocked = initial != null && initial.urlHidden
    val urlValid = url.trim().let { (it.startsWith("https://") || it.startsWith("http://")) && it.length > 10 }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(if (initial == null) R.string.add_subscription else R.string.edit_subscription),
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            )
            SheetSection(stringResource(R.string.sub_options))
            FlatRows {
                OptionRow(R.string.sub_hide_settings, R.string.sub_hide_settings_hint, hideSettings) { hideSettings = it }
                OptionRow(R.string.sub_encrypted, R.string.sub_encrypted_hint, encrypted) { encrypted = it }
                OptionRow(R.string.sub_allow_insecure, R.string.sub_allow_insecure_hint, allowInsecure) { allowInsecure = it }
                OptionRow(R.string.sub_hwid_cookie, null, hwidInCookie) { hwidInCookie = it }
            }
            SheetSection(stringResource(R.string.sub_title_and_url))
            FlatField(
                value = title,
                placeholder = stringResource(R.string.sub_title_hint),
                onChange = { title = it.take(Subscription.MAX_TITLE) },
            )
            Counter(title.length, Subscription.MAX_TITLE)
            FlatField(
                value = if (urlLocked) stringResource(R.string.url_hidden) else url,
                placeholder = stringResource(R.string.url),
                enabled = !urlLocked,
                keyboardType = KeyboardType.Uri,
                onChange = { url = it.take(Subscription.MAX_URL) },
            )
            if (!urlLocked) Counter(url.length, Subscription.MAX_URL)
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    onSave(
                        if (urlLocked) base.url else url.trim(),
                        base.copy(
                            customName = title.trim().takeIf { it != base.name } ?: "",
                            hideSettings = hideSettings,
                            encrypted = encrypted,
                            allowInsecure = allowInsecure,
                            hwidInCookie = hwidInCookie,
                        ),
                    )
                },
                enabled = urlLocked || urlValid,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .height(54.dp),
            ) {
                Text(stringResource(R.string.save), fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Happ's plain input line: text, a clear button and a line under it. */
@Composable
private fun FlatField(
    value: String,
    placeholder: String,
    onChange: (String) -> Unit,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(fontSize = 18.sp, color = if (enabled) colors.onSurface else colors.onSurfaceVariant),
                cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (value.isEmpty()) Text(placeholder, fontSize = 18.sp, color = colors.onSurfaceVariant)
                    inner()
                },
            )
            if (enabled && value.isNotEmpty()) {
                IconButton(onClick = { onChange("") }) { Icon(LucideIcons.X, stringResource(R.string.clear)) }
            } else {
                Spacer(Modifier.height(48.dp))
            }
        }
        Spacer(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.outline),
        )
    }
}

@Composable
private fun Counter(length: Int, max: Int) {
    Text(
        stringResource(R.string.counter, length, max),
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.End,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
    )
}

@Composable
private fun SheetSection(text: String) {
    Text(
        text,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

/** Switch row; the (i) next to the title reveals what the option does. */
@Composable
private fun OptionRow(title: Int, hint: Int?, checked: Boolean, onChange: (Boolean) -> Unit) {
    var showHint by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), fontSize = 17.sp, modifier = Modifier.weight(1f, fill = false))
            if (hint != null) {
                Icon(
                    LucideIcons.Info,
                    contentDescription = stringResource(R.string.description),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { showHint = !showHint }
                        .padding(4.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = onChange)
        }
        if (showHint && hint != null) {
            Text(
                stringResource(hint),
                fontSize = 13.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, end = 8.dp),
            )
        }
    }
}

package com.limcore.vpn.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.data.Subscription
import com.limcore.vpn.data.SubscriptionLinks
import com.limcore.vpn.ui.morph.MorphIcon

/** What the ⋮ sheet of a server group can do. */
enum class GroupAction { ROUTING, UPDATE, PING, CANCEL_PING, SETTINGS, DEVICE, EDIT, PIN, DELETE }

/** Happ-style action sheet of a subscription (or of the hand-added servers). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupActionsSheet(
    group: ServerGroup,
    pinging: Boolean,
    /** Advanced settings are on: the subscription's own device data can be set. */
    advanced: Boolean,
    onAction: (GroupAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val subscription = group.subscription
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                group.displayName(),
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            val actions = buildList {
                // Hand-added servers share the server list's routing («Список серверов»).
                add(Triple(GroupAction.ROUTING, LucideIcons.Route, R.string.routing))
                if (subscription != null) add(Triple(GroupAction.UPDATE, LucideIcons.Refresh, R.string.update_subscription))
                if (pinging) add(Triple(GroupAction.CANCEL_PING, LucideIcons.X, R.string.cancel_ping))
                else add(Triple(GroupAction.PING, LucideIcons.Gauge, R.string.test_ping))
                if (group.configGroup != null) add(Triple(GroupAction.EDIT, LucideIcons.Pencil, R.string.rename))
                if (subscription != null) {
                    add(Triple(GroupAction.SETTINGS, LucideIcons.Sliders, R.string.settings))
                    if (advanced) add(Triple(GroupAction.DEVICE, LucideIcons.Monitor, R.string.subscription_device))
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
internal fun FlatRows(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        verticalArrangement = Arrangement.spacedBy(1.dp),
        content = content,
    )
}

@Composable
internal fun SheetRow(icon: ImageVector, text: String, danger: Boolean, onClick: () -> Unit) {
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
    val address = remember(url) { SubscriptionLinks.decoded(url.trim()) }
    val urlValid = remember(address) { SubscriptionLinks.validAddress(address) }
    var expanded by rememberSaveable { mutableStateOf(initial != null || hideSettings || encrypted || allowInsecure || hwidInCookie) }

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
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            )
            FlatField(
                value = if (urlLocked) stringResource(R.string.url_hidden) else url,
                placeholder = stringResource(R.string.subscription_url),
                enabled = !urlLocked,
                keyboardType = KeyboardType.Uri,
                error = if (!urlLocked && url.isNotBlank() && !urlValid) stringResource(R.string.subscription_url_error) else null,
                onChange = { url = it.take(Subscription.MAX_URL) },
            )
            if (!urlLocked && url.length > Subscription.MAX_URL - 100) Counter(url.length, Subscription.MAX_URL)
            FlatField(
                value = title,
                placeholder = stringResource(R.string.sub_title_hint),
                onChange = { title = it.take(Subscription.MAX_TITLE) },
            )
            if (title.isNotEmpty()) Counter(title.length, Subscription.MAX_TITLE)
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 56.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.sub_options), fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f))
                MorphIcon(
                    if (expanded) LucideIcons.ChevronDown else LucideIcons.ChevronRight,
                    stringResource(if (expanded) R.string.collapse else R.string.expand), size = 20.dp,
                )
            }
            AnimatedVisibility(expanded) {
                FlatRows {
                    OptionRow(R.string.sub_hide_settings, R.string.sub_hide_settings_hint, hideSettings) { hideSettings = it }
                    OptionRow(R.string.sub_encrypted, R.string.sub_encrypted_hint, encrypted) { encrypted = it }
                    OptionRow(R.string.sub_allow_insecure, R.string.sub_allow_insecure_hint, allowInsecure) { allowInsecure = it }
                    OptionRow(R.string.sub_hwid_cookie, null, hwidInCookie) { hwidInCookie = it }
                }
            }
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    onSave(
                        if (urlLocked) base.url else address,
                        base.copy(
                            customName = title.trim().takeIf { it != base.name } ?: "",
                            hideSettings = hideSettings,
                            encrypted = encrypted,
                            // A switch the user turned wins over the provider's hide-settings / hide-url from now on.
                            hideSettingsByUser = if (hideSettings != base.hideSettings) hideSettings else base.hideSettingsByUser,
                            encryptedByUser = if (encrypted != base.encrypted) encrypted else base.encryptedByUser,
                            allowInsecure = allowInsecure,
                            hwidInCookie = hwidInCookie,
                        ),
                    )
                },
                enabled = urlLocked || urlValid,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .heightIn(min = 52.dp),
            ) {
                Text(stringResource(if (initial == null) R.string.add_subscription else R.string.save), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
        }
    }
}

/** One input of the sheet: the app's filled field with a clear button. */
@Composable
private fun FlatField(
    value: String,
    placeholder: String,
    onChange: (String) -> Unit,
    enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    error: String? = null,
) {
    LimTextField(
        value = value,
        onValueChange = onChange,
        placeholder = placeholder,
        isError = error != null,
        supportingText = error,
        enabled = enabled,
        keyboardType = keyboardType,
        trailing = if (enabled && value.isNotEmpty()) ({ ClearButton { onChange("") } }) else null,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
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

/** Switch row; the (i) next to the title reveals what the option does. */
@Composable
private fun OptionRow(title: Int, hint: Int?, checked: Boolean, onChange: (Boolean) -> Unit) {
    var showHint by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), fontSize = 16.sp, modifier = Modifier.weight(1f))
            if (hint != null) {
                IconButton(onClick = { showHint = !showHint }) {
                    Icon(
                        LucideIcons.Info, stringResource(R.string.description),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            AppSwitch(checked = checked, onCheckedChange = null)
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

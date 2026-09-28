package com.limcore.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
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
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                subscription?.title ?: stringResource(R.string.my_servers),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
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
            Column(
                Modifier
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(20.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                actions.forEach { (action, icon, label) ->
                    SheetRow(icon, stringResource(label), danger = action == GroupAction.DELETE) { onAction(action) }
                }
            }
        }
    }
}

@Composable
private fun SheetRow(icon: ImageVector, text: String, danger: Boolean, onClick: () -> Unit) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = color)
        Spacer(Modifier.width(16.dp))
        Text(text, fontSize = 16.sp, color = color)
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
    var title by rememberSaveable { mutableStateOf(base.customName) }
    var url by rememberSaveable { mutableStateOf(base.url) }
    // An encrypted subscription's URL is never revealed, so it can't be edited either.
    val urlLocked = initial != null && initial.urlHidden
    val urlValid = url.trim().let { (it.startsWith("https://") || it.startsWith("http://")) && it.length > 10 }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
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
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
            )
            SheetSection(stringResource(R.string.sub_options))
            Column(
                Modifier
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(20.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                OptionRow(
                    R.string.sub_hide_settings,
                    R.string.sub_hide_settings_hint,
                    hideSettings || base.providerHidesSettings,
                    lockedByProvider = base.providerHidesSettings,
                ) { hideSettings = it }
                OptionRow(
                    R.string.sub_encrypted,
                    R.string.sub_encrypted_hint,
                    encrypted || base.providerHidesUrl,
                    lockedByProvider = base.providerHidesUrl,
                ) { encrypted = it }
                OptionRow(R.string.sub_allow_insecure, R.string.sub_allow_insecure_hint, allowInsecure) { allowInsecure = it }
                OptionRow(R.string.sub_hwid_cookie, null, hwidInCookie) { hwidInCookie = it }
            }
            SheetSection(stringResource(R.string.sub_title_and_url))
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(Subscription.MAX_TITLE) },
                    label = { Text(stringResource(R.string.sub_title_hint)) },
                    singleLine = true,
                    supportingText = {
                        Counter(title.length, Subscription.MAX_TITLE)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (urlLocked) {
                    OutlinedTextField(
                        value = stringResource(R.string.url_hidden),
                        onValueChange = {},
                        enabled = false,
                        label = { Text(stringResource(R.string.url)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedTextField(
                        value = url,
                        onValueChange = { url = it.take(Subscription.MAX_URL) },
                        label = { Text(stringResource(R.string.url)) },
                        singleLine = true,
                        isError = url.isNotBlank() && !urlValid,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        supportingText = { Counter(url.length, Subscription.MAX_URL) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = {
                        onSave(
                            if (urlLocked) base.url else url.trim(),
                            base.copy(
                                customName = title.trim(),
                                hideSettings = hideSettings,
                                encrypted = encrypted,
                                allowInsecure = allowInsecure,
                                hwidInCookie = hwidInCookie,
                            ),
                        )
                    },
                    enabled = urlLocked || urlValid,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                ) {
                    Text(stringResource(R.string.save), fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun Counter(length: Int, max: Int) {
    Text(
        stringResource(R.string.counter, length, max),
        modifier = Modifier.fillMaxWidth(),
        textAlign = androidx.compose.ui.text.style.TextAlign.End,
    )
}

@Composable
private fun SheetSection(text: String) {
    Text(
        text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 8.dp),
    )
}

/** Switch row; the (i) next to the title reveals what the option does. */
@Composable
private fun OptionRow(
    title: Int,
    hint: Int?,
    checked: Boolean,
    lockedByProvider: Boolean = false,
    onChange: (Boolean) -> Unit,
) {
    var showHint by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(enabled = !lockedByProvider) { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(title), fontSize = 16.sp, modifier = Modifier.weight(1f, fill = false))
            if (hint != null) {
                Icon(
                    LucideIcons.Info,
                    contentDescription = stringResource(R.string.description),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(start = 6.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable { showHint = !showHint }
                        .padding(5.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = onChange, enabled = !lockedByProvider)
        }
        if (lockedByProvider) {
            Text(
                stringResource(R.string.set_by_provider),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (showHint && hint != null) {
            Text(
                stringResource(hint),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp, end = 8.dp),
            )
        }
    }
}

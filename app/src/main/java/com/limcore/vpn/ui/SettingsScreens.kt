package com.limcore.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.ui.theme.MonoFamily

@Composable
fun ScreenTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .height(64.dp)
            .padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) { Icon(LucideIcons.ArrowLeft, stringResource(R.string.back)) }
        Spacer(Modifier.width(8.dp))
        Text(title, fontSize = 22.sp, modifier = Modifier.weight(1f), maxLines = 1)
        actions()
    }
}

@Composable
private fun SectionTitle(text: Int) {
    Text(
        stringResource(text),
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
private fun SettingsGroup(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(20.dp)),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) { content() }
}

@Composable
private fun SettingsRow(title: String, value: String? = null, onClick: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (value != null) {
            SelectionContainer {
                Text(value, fontFamily = MonoFamily, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (onClick != null) {
            Icon(LucideIcons.ChevronRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

class AppInfo(val appVersion: String, val xrayVersion: String, val android: String, val model: String, val hwid: String)

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable { onChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 16.sp)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
fun SettingsScreen(
    info: AppInfo,
    xrayTun: Boolean,
    onXrayTunChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding(),
    ) {
        ScreenTopBar(stringResource(R.string.settings), onBack)
        SectionTitle(R.string.section_tunnel)
        SettingsGroup {
            SwitchRow(stringResource(R.string.xray_tun), stringResource(R.string.xray_tun_hint), xrayTun, onXrayTunChange)
        }
        SectionTitle(R.string.section_other)
        SettingsGroup { SettingsRow(stringResource(R.string.logs), onClick = onOpenLogs) }
        SectionTitle(R.string.section_about)
        SettingsGroup {
            SettingsRow(stringResource(R.string.app_version), info.appVersion)
            SettingsRow(stringResource(R.string.xray_version), info.xrayVersion)
            SettingsRow(stringResource(R.string.android_version), info.android)
            SettingsRow(stringResource(R.string.device_model), info.model)
            SettingsRow("HWID", info.hwid)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun LogsScreen(
    text: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCopy: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding(),
    ) {
        ScreenTopBar(stringResource(R.string.logs), onBack) {
            ActionIcon(LucideIcons.Refresh, R.string.refresh, onRefresh)
            ActionIcon(LucideIcons.Copy, R.string.copy, onCopy)
            ActionIcon(LucideIcons.Send, R.string.share, onShare)
            ActionIcon(LucideIcons.Trash, R.string.clear, onClear)
        }
        SelectionContainer(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            Text(
                text.ifEmpty { stringResource(R.string.logs_empty) },
                fontFamily = MonoFamily,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun ActionIcon(icon: ImageVector, description: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, stringResource(description), Modifier.size(22.dp)) }
}

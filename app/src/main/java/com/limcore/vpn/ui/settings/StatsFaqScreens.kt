package com.limcore.vpn.ui.settings

import android.os.SystemClock
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.TrafficAmount
import com.limcore.vpn.data.TrafficStats
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.displayBytes
import com.limcore.vpn.ui.displaySpeed
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun StatisticsScreen(stats: TrafficStats, onBack: () -> Unit) {
    val days by stats.days.collectAsStateWithLifecycle()
    val session by VpnController.sessionFlow.collectAsStateWithLifecycle()
    val status by VpnController.statusFlow.collectAsStateWithLifecycle()
    var confirmReset by remember { mutableStateOf(false) }
    val summary = TrafficStats.summarize(days)

    val traffic by VpnController.trafficFlow.collectAsStateWithLifecycle()
    val direct by VpnController.directFlow.collectAsStateWithLifecycle()
    // Ticks the connection time.
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(status.state) {
        while (status.state == VpnState.CONNECTED) {
            now = SystemClock.elapsedRealtime()
            delay(1000)
        }
    }

    SettingsPage(stringResource(R.string.statistics), onBack) {
        // Happ's statistics of the running connection.
        if (status.state == VpnState.CONNECTED) {
            SectionTitle(stringResource(R.string.stats_session))
            SettingsGroup {
                ValueRow(stringResource(R.string.stats_server), status.profileName.orEmpty(), onClick = null)
                ValueRow(stringResource(R.string.stats_start_time), formatTime(status.startedAt), onClick = null)
                ValueRow(stringResource(R.string.stats_connect_time), formatDuration(now - status.connectedSince), onClick = null)
                ValueRow(stringResource(R.string.stats_download), displaySpeed(traffic.download), onClick = null)
                ValueRow(stringResource(R.string.stats_upload), displaySpeed(traffic.upload), onClick = null)
                ValueRow(
                    stringResource(R.string.stats_proxy_usage),
                    displayBytes((session.total - direct).coerceAtLeast(0)),
                    onClick = null,
                )
                ValueRow(stringResource(R.string.stats_direct_usage), displayBytes(direct), onClick = null)
            }
        }
        SectionTitle(stringResource(R.string.stats_traffic))
        SettingsGroup {
            TrafficRow(stringResource(R.string.stats_today), summary.today)
            TrafficRow(stringResource(R.string.stats_month), summary.month)
            TrafficRow(
                stringResource(R.string.stats_total),
                summary.total,
                summary.since?.let { stringResource(R.string.stats_since, it) },
            )
        }
        SectionTitle(stringResource(R.string.section_other))
        SettingsGroup {
            NavigationRow(stringResource(R.string.stats_reset), danger = true) { confirmReset = true }
        }
    }
    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.stats_reset_confirm),
            confirmLabel = R.string.reset,
            onConfirm = {
                confirmReset = false
                stats.reset()
            },
            onDismiss = { confirmReset = false },
        )
    }
}

@Composable
private fun TrafficRow(title: String, traffic: TrafficAmount, subtitle: String? = null) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, fontSize = 16.sp, modifier = Modifier.weight(1f))
            Text(displayBytes(traffic.total), fontFamily = MonoFamily, fontSize = 15.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                "↓ ${displayBytes(traffic.download)}",
                fontFamily = MonoFamily,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "↑ ${displayBytes(traffic.upload)}",
                fontFamily = MonoFamily,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val FAQ = listOf(
    R.string.faq_q_connect to R.string.faq_a_connect,
    R.string.faq_q_auto to R.string.faq_a_auto,
    R.string.faq_q_ping to R.string.faq_a_ping,
    R.string.faq_q_apps to R.string.faq_a_apps,
    R.string.faq_q_fragment to R.string.faq_a_fragment,
    R.string.faq_q_tun to R.string.faq_a_tun,
    R.string.faq_q_logs to R.string.faq_a_logs,
)

@Composable
fun FaqScreen(onBack: () -> Unit) {
    var open by rememberSaveable { mutableIntStateOf(-1) }
    SettingsPage("FAQ", onBack) {
        SettingsGroup {
            FAQ.forEachIndexed { index, (question, answer) ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { open = if (open == index) -1 else index }
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                        .animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(question), fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                        Icon(
                            if (open == index) LucideIcons.ChevronUp else LucideIcons.ChevronDown,
                            null,
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (open == index) {
                        Text(
                            stringResource(answer),
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun formatTime(millis: Long): String =
    if (millis <= 0) "—" else SimpleDateFormat("HH:mm:ss dd.MM", Locale.getDefault()).format(Date(millis))

/** 1:02:03 or 2:03. */
private fun formatDuration(millis: Long): String {
    val total = (millis / 1000).coerceAtLeast(0)
    val (h, m, sec) = Triple(total / 3600, total / 60 % 60, total % 60)
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

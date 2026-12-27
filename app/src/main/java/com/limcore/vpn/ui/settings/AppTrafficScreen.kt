package com.limcore.vpn.ui.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.R
import com.limcore.vpn.data.AppSettings
import com.limcore.vpn.data.AppTrafficSort
import com.limcore.vpn.ui.ConfirmDialog
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.displayBytes
import com.limcore.vpn.ui.displaySpeed
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.vpn.AppTraffic
import com.limcore.vpn.vpn.VpnController
import com.limcore.vpn.vpn.VpnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Which apps use the VPN right now and how much they used it (vpn/AppTraffic): the last
 * connection with live speeds, or today / this month / all time from the saved history,
 * also while the VPN is off. Opened by the chart button on the home screen.
 */
@Composable
fun AppTrafficScreen(settings: AppSettings, onBack: () -> Unit) {
    val context = LocalContext.current
    val status by VpnController.statusFlow.collectAsStateWithLifecycle()
    val availability by AppTraffic.availability.collectAsStateWithLifecycle()
    val session by AppTraffic.apps.collectAsStateWithLifecycle()
    val historyVersion by AppTraffic.historyChanges.collectAsStateWithLifecycle()
    val sort by settings.appTrafficSort.state.collectAsStateWithLifecycle()
    val hideSystem by settings.appTrafficHideSystem.state.collectAsStateWithLifecycle()
    val connected = status.state == VpnState.CONNECTED
    // Connected: the live connection; otherwise today, unless the last connection is still there.
    var period by rememberSaveable {
        mutableStateOf(if (connected || AppTraffic.apps.value.isNotEmpty()) AppTraffic.Period.CONNECTION else AppTraffic.Period.TODAY)
    }
    var confirmReset by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { AppTraffic.load(context) } }
    val live = period == AppTraffic.Period.CONNECTION
    val apps = if (live) session else remember(period, historyVersion) { AppTraffic.usage(period) }
    // Speed means nothing for a whole day: those periods sort by total.
    val order = if (!live && sort == AppTrafficSort.SPEED) AppTrafficSort.TOTAL else sort
    val speeds = live && connected

    // Names, icons and the system flag, read off the main thread once per uid.
    val labels = remember { mutableStateMapOf<Int, AppLabel>() }
    val uids = apps.map { it.uid }.toSet()
    LaunchedEffect(uids) {
        val missing = uids.filter { it !in labels }
        if (missing.isEmpty()) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) { missing.associateWith { AppLabels.get(context, it) } }
        labels.putAll(loaded)
    }

    SettingsPage(stringResource(R.string.app_traffic), onBack) {
        val notice = when {
            availability == AppTraffic.Availability.OLD_ANDROID -> R.string.app_traffic_old_android
            connected && availability == AppTraffic.Availability.XRAY_TUN -> R.string.app_traffic_xray_tun
            connected && availability == AppTraffic.Availability.PROXY_ONLY -> R.string.app_traffic_proxy_only
            live && !connected -> R.string.app_traffic_disconnected
            else -> null
        }
        if (notice != null) {
            Spacer(Modifier.height(8.dp))
            InfoCard(stringResource(notice))
        }
        if (availability == AppTraffic.Availability.OLD_ANDROID) return@SettingsPage

        val known = apps.filter { it.uid in labels }
        val shown = known.filter { !hideSystem || labels[it.uid]?.system != true }
        val hidden = known.size - shown.size

        SectionTitle(stringResource(if (speeds) R.string.app_traffic_now else R.string.app_traffic_period))
        SettingsGroup {
            Totals(shown, speeds)
            SegmentedRow(
                null,
                AppTraffic.Period.entries,
                period,
                { stringResource(it.label) },
                { period = it },
            )
            SegmentedRow(
                stringResource(R.string.app_traffic_sort),
                if (live) AppTrafficSort.entries else AppTrafficSort.entries - AppTrafficSort.SPEED,
                order,
                { stringResource(it.label) },
                settings.appTrafficSort::set,
            )
            SwitchRow(
                stringResource(R.string.app_traffic_hide_system),
                hideSystem,
                stringResource(R.string.app_traffic_hide_system_hint),
                settings.appTrafficHideSystem::set,
            )
        }

        SectionTitle(stringResource(R.string.app_traffic_apps) + if (shown.isNotEmpty()) " · ${shown.size}" else "")
        val sorted = when (order) {
            AppTrafficSort.SPEED -> shown.sortedWith(
                compareByDescending<AppTraffic.AppUsage> { it.downloadRate + it.uploadRate }.thenByDescending { it.download + it.upload },
            )
            AppTrafficSort.TOTAL -> shown.sortedByDescending { it.download + it.upload }
            AppTrafficSort.NAME -> shown.sortedBy { labels[it.uid]?.name?.lowercase() }
        }
        // Bars compare apps by what the list is sorted on (speed: current speed).
        val bySpeed = order == AppTrafficSort.SPEED && speeds
        val scale = if (bySpeed) {
            sorted.maxOfOrNull { it.downloadRate + it.uploadRate } ?: 0
        } else {
            sorted.maxOfOrNull { it.download + it.upload } ?: 0
        }
        if (sorted.isEmpty()) {
            InfoCard(stringResource(R.string.app_traffic_empty))
        } else {
            SettingsGroup {
                sorted.forEach { usage ->
                    key(usage.uid) {
                        val share = when {
                            scale <= 0 -> 0f
                            bySpeed -> (usage.downloadRate + usage.uploadRate).toFloat() / scale
                            else -> (usage.download + usage.upload).toFloat() / scale
                        }
                        AppRow(usage, labels[usage.uid], share, speeds)
                    }
                }
            }
        }
        if (hidden > 0) {
            Text(
                stringResource(R.string.app_traffic_hidden, hidden),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 10.dp),
            )
        }
        Text(
            stringResource(R.string.app_traffic_note),
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 10.dp),
        )
        Spacer(Modifier.height(12.dp))
        SettingsGroup {
            NavigationRow(stringResource(R.string.app_traffic_reset), danger = true) { confirmReset = true }
        }
    }
    if (confirmReset) {
        ConfirmDialog(
            title = stringResource(R.string.app_traffic_reset_confirm),
            confirmLabel = R.string.reset,
            onConfirm = {
                confirmReset = false
                AppTraffic.resetHistory()
            },
            onDismiss = { confirmReset = false },
        )
    }
}

private val AppTraffic.Period.label: Int
    get() = when (this) {
        AppTraffic.Period.CONNECTION -> R.string.app_traffic_period_connection
        AppTraffic.Period.TODAY -> R.string.app_traffic_period_today
        AppTraffic.Period.MONTH -> R.string.app_traffic_period_month
        AppTraffic.Period.ALL -> R.string.app_traffic_period_all
    }

private val AppTrafficSort.label: Int
    get() = when (this) {
        AppTrafficSort.SPEED -> R.string.app_traffic_sort_speed
        AppTrafficSort.TOTAL -> R.string.app_traffic_sort_total
        AppTrafficSort.NAME -> R.string.app_traffic_sort_name
    }

/** Speed of the listed apps now (while live), and their bytes in the period. */
@Composable
private fun Totals(apps: List<AppTraffic.AppUsage>, speeds: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (speeds) {
                Text("↓ ${displaySpeed(apps.sumOf { it.downloadRate })}", fontFamily = MonoFamily, fontSize = 16.sp)
                Text("↑ ${displaySpeed(apps.sumOf { it.uploadRate })}", fontFamily = MonoFamily, fontSize = 14.sp, color = colors.onSurfaceVariant)
            } else {
                Text("↓ ${displayBytes(apps.sumOf { it.download })}", fontFamily = MonoFamily, fontSize = 16.sp)
                Text("↑ ${displayBytes(apps.sumOf { it.upload })}", fontFamily = MonoFamily, fontSize = 14.sp, color = colors.onSurfaceVariant)
            }
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.app_traffic_total), fontSize = 12.sp, color = colors.onSurfaceVariant)
            Text(displayBytes(apps.sumOf { it.download + it.upload }), fontFamily = MonoFamily, fontSize = 15.sp)
        }
    }
}

@Composable
private fun AppRow(usage: AppTraffic.AppUsage, label: AppLabel?, share: Float, speeds: Boolean) {
    val colors = MaterialTheme.colorScheme
    val active = usage.downloadRate + usage.uploadRate > 0
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            val icon = label?.icon
            if (icon != null) {
                Image(icon, null, Modifier.size(40.dp))
            } else {
                Box(Modifier.size(40.dp).background(colors.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                    Icon(LucideIcons.Settings, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label?.name.orEmpty(), fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                buildString {
                    append("↓ ").append(displayBytes(usage.download)).append("  ↑ ").append(displayBytes(usage.upload))
                },
                fontFamily = MonoFamily,
                fontSize = 12.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
            )
            ShareBar(share, active)
            if (usage.connections > 0) {
                Text(
                    stringResource(R.string.app_traffic_connections, usage.connections),
                    fontSize = 11.sp,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.widthIn(min = 84.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (speeds) {
                Text(
                    "↓ ${displaySpeed(usage.downloadRate)}",
                    fontFamily = MonoFamily,
                    fontSize = 13.sp,
                    color = if (active) colors.onSurface else colors.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
                Text(
                    "↑ ${displaySpeed(usage.uploadRate)}",
                    fontFamily = MonoFamily,
                    fontSize = 12.sp,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            } else {
                Text(
                    displayBytes(usage.download + usage.upload),
                    fontFamily = MonoFamily,
                    fontSize = 13.sp,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A thin bar: this app against the biggest one in the list. */
@Composable
private fun ShareBar(share: Float, active: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
            .height(3.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(colors.surfaceContainerHighest),
    ) {
        if (share > 0f) {
            Box(
                Modifier
                    .fillMaxWidth(share.coerceIn(0.02f, 1f))
                    .fillMaxHeight()
                    .background(if (active) colors.primary else colors.outline),
            )
        }
    }
}

/** What the list shows for a uid; [system] apps go away with "Hide system". */
private data class AppLabel(val name: String, val icon: ImageBitmap?, val system: Boolean)

private object AppLabels {
    private val cache = ConcurrentHashMap<Int, AppLabel>()

    fun get(context: Context, uid: Int): AppLabel = cache.getOrPut(uid) { load(context, uid) }

    private fun load(context: Context, uid: Int): AppLabel {
        if (uid == AppTraffic.UNKNOWN_UID) return AppLabel(context.getString(R.string.app_traffic_unknown), null, true)
        val pm = context.packageManager
        val packages = runCatching { pm.getPackagesForUid(uid) }.getOrNull().orEmpty().toList()
        val appId = uid % PER_USER_RANGE
        fun icon(info: ApplicationInfo) =
            runCatching { info.loadIcon(pm).toBitmap(96, 96).asImageBitmap() }.getOrNull()
        val infos = packages.mapNotNull { runCatching { pm.getApplicationInfo(it, 0) }.getOrNull() }
        // Root, system, DNS, media and the like: shared uids of Android itself.
        if (appId < Process.FIRST_APPLICATION_UID) {
            val name = if (appId == Process.SYSTEM_UID || "android" in packages) {
                context.getString(R.string.app_traffic_android)
            } else {
                val uidName = runCatching { pm.getNameForUid(uid) }.getOrNull()?.substringBefore(':')
                context.getString(R.string.app_traffic_system_uid, uidName ?: appId.toString())
            }
            return AppLabel(name, infos.firstOrNull { it.packageName == "android" }?.let(::icon), true)
        }
        val launchable = infos.filter {
            pm.getLaunchIntentForPackage(it.packageName) != null || pm.getLeanbackLaunchIntentForPackage(it.packageName) != null
        }
        val main = launchable.firstOrNull() ?: infos.firstOrNull()
            ?: return AppLabel(runCatching { pm.getNameForUid(uid) }.getOrNull() ?: uid.toString(), null, false)
        // Preinstalled apps people open (YouTube, Chrome) stay; services without an icon don't.
        val system = launchable.isEmpty() && infos.all { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
        val name = main.loadLabel(pm).toString() + if (infos.size > 1) " +${infos.size - 1}" else ""
        return AppLabel(name, icon(main), system)
    }

    /** Uids of each Android user (work profile, second user) are 100 000 apart. */
    private const val PER_USER_RANGE = 100_000
}

package com.limcore.vpn

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.limcore.vpn.data.Profile
import com.limcore.vpn.data.StoredData
import com.limcore.vpn.ui.LimTextField
import com.limcore.vpn.ui.LucideIcons
import com.limcore.vpn.ui.matchingServerIds
import com.limcore.vpn.ui.theme.LimCoreTheme
import com.limcore.vpn.vpn.VpnController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A searchable picker on top of the launcher. No main window or automatic refresh on entry. */
class WidgetServerActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.withAppLanguage())
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean = isCallKey(keyCode) || super.onKeyUp(keyCode, event)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val settings = app.settings
            val mode by settings.theme.state.collectAsStateWithLifecycle()
            val fontSize by settings.fontSize.state.collectAsStateWithLifecycle()
            val colors by settings.themeColors.state.collectAsStateWithLifecycle()
            LimCoreTheme(mode, fontSize.scale, colors) {
                val ready by app.profilesReady.collectAsStateWithLifecycle()
                if (!ready) return@LimCoreTheme
                val data by app.repository.data.collectAsStateWithLifecycle()
                WidgetPicker(data, ::finish, onOpen = {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    finish()
                }) { id ->
                    val current = app.repository.data.value
                    if (current.selectedProfileId != id && current.profiles.any { it.id == id }) {
                        app.repository.select(id)
                        VpnController.reconnect()
                    }
                    finish()
                }
            }
        }
    }
}

@Composable
private fun WidgetPicker(data: StoredData, onClose: () -> Unit, onOpen: () -> Unit, onPick: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    val matches = rememberServerMatches(data.profiles, term)
    val profiles = remember(data.profiles, matches, term) {
        when {
            term.isEmpty() -> data.profiles
            matches == null -> emptyList()
            else -> data.profiles.filter { it.id in matches }
        }
    }
    val groups = remember(data.subscriptions, data.groups) {
        data.subscriptions.associate { it.id to it.title } + data.groups.associate { it.id to it.name }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClose)
            .clearAndSetSemantics {})
        Surface(
            modifier = Modifier.safeDrawingPadding().padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().heightIn(max = 600.dp),
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(Modifier.padding(vertical = 8.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.widget_servers), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    IconButton(onClick = onClose) { Icon(LucideIcons.X, stringResource(R.string.cancel)) }
                }
                if (data.profiles.isEmpty()) {
                    Text(stringResource(R.string.empty_hint), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                    TextButton(onClick = onOpen, modifier = Modifier.align(Alignment.End).padding(end = 12.dp)) {
                        Text(stringResource(R.string.widget_open))
                    }
                    return@Column
                }
                if (data.profiles.size > 1 || query.isNotEmpty()) ServerSearch(query) { query = it }
                if (profiles.isEmpty() && matches != null) {
                    Text(stringResource(R.string.server_no_matches), Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                }
                key(term) {
                    val initial = remember { profiles.indexOfFirst { it.id == data.selectedProfileId }.coerceAtLeast(0) }
                    val state = rememberLazyListState(initialFirstVisibleItemIndex = initial)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).selectableGroup(), state = state) {
                        items(profiles, key = { it.id }) { profile ->
                            val selected = data.selectedProfileId == profile.id
                            Row(
                                Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton) { onPick(profile.id) }
                                    .heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(selected, onClick = null)
                                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                    Text(profile.name, style = MaterialTheme.typography.bodyLarge)
                                    val source = groups[profile.subscriptionId ?: profile.groupId]
                                    if (source != null || groups.isNotEmpty()) Text(
                                        source ?: stringResource(R.string.my_servers),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberServerMatches(profiles: List<Profile>, term: String): Set<String>? {
    var matchingIds by remember(profiles, term) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(profiles, term) {
        if (term.isNotEmpty()) {
            matchingIds = withContext(Dispatchers.Default) { profiles.matchingServerIds(term) }
        }
    }
    return matchingIds
}

@Composable
private fun ServerSearch(
    query: String,
    onQuery: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    LimTextField(
        value = query,
        onValueChange = onQuery,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 12.dp),
        placeholder = stringResource(R.string.server_search_short),
        minHeight = 48.dp,
        leading = {
            Icon(LucideIcons.Search, stringResource(R.string.search),
                Modifier.padding(start = 6.dp, end = 10.dp).size(20.dp), colors.onSurfaceVariant)
        },
        trailing = if (query.isEmpty()) null else ({
            IconButton(onClick = { onQuery("") }) {
                Icon(LucideIcons.X, stringResource(R.string.clear), Modifier.size(18.dp))
            }
        }),
    )
}

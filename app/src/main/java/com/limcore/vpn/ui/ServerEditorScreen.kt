package com.limcore.vpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.limcore.vpn.R
import com.limcore.vpn.data.Profile
import com.limcore.vpn.ui.settings.ActionIcon
import com.limcore.vpn.ui.settings.HintText
import com.limcore.vpn.ui.settings.ScreenTopBar
import com.limcore.vpn.ui.settings.SectionTitle
import com.limcore.vpn.ui.theme.LocalPingColors
import com.limcore.vpn.ui.theme.MonoFamily
import com.limcore.vpn.xray.XrayConfigBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Happ's server "Configuration" page: the name and the full Xray JSON, editable with
 * syntax coloring. [onSave] validates and stores; it returns an error message or null.
 */
@Composable
fun ServerEditorScreen(
    profile: Profile,
    canDelete: Boolean,
    onBack: () -> Unit,
    onSave: suspend (name: String, json: String) -> String?,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit,
    onDelete: () -> Unit,
    onMessage: (String) -> Unit,
) {
    var name by remember(profile.id) { mutableStateOf(profile.name) }
    // Not saveable: a large config would overflow the saved-state bundle.
    var json by remember(profile.id) { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val savedText = stringResource(R.string.json_saved)
    LaunchedEffect(profile.id) {
        json = withContext(Dispatchers.Default) {
            runCatching { XrayConfigBuilder.editableJson(profile) }.getOrElse { profile.xrayJson.orEmpty() }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ScreenTopBar(stringResource(R.string.server_profile), onBack) {
            val text = json
            if (text != null) {
                ActionIcon(LucideIcons.Copy, R.string.copy_json) { onCopy(text) }
                ActionIcon(LucideIcons.Share, R.string.share) { onShare(text) }
                if (canDelete) ActionIcon(LucideIcons.Trash, R.string.delete, onDelete)
                if (saving) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                } else {
                    ActionIcon(LucideIcons.Check, R.string.save) {
                        saving = true
                        scope.launch {
                            val error = onSave(name, text)
                            saving = false
                            if (error == null) {
                                onMessage(savedText)
                                onBack()
                            } else {
                                onMessage(error)
                            }
                        }
                    }
                }
            }
        }
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            SectionTitle(stringResource(R.string.json_settings))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.name)) },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
            HintText(stringResource(R.string.json_inbound_hint))
            SectionTitle(stringResource(R.string.json_content))
            val text = json
            if (text == null) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                JsonEditor(text, onChange = { json = it })
            }
        }
    }
}

@Composable
private fun JsonEditor(text: String, onChange: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ping = LocalPingColors.current
    val jsonColors = remember(colors, ping) {
        JsonColors(
            key = colors.primary,
            string = ping.good,
            number = ping.medium,
            literal = ping.bad,
            punctuation = colors.onSurfaceVariant,
        )
    }
    val transformation = remember(jsonColors) { JsonVisualTransformation(jsonColors) }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    ) {
        BasicTextField(
            value = text,
            onValueChange = onChange,
            textStyle = TextStyle(
                fontFamily = MonoFamily,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.onSurface,
            ),
            cursorBrush = SolidColor(colors.primary),
            visualTransformation = transformation,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Ascii,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 200.dp)
                .padding(12.dp),
        )
    }
}

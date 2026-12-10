package com.webmcp.browser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.webmcp.browser.browser.BrowserSettings

/**
 * Settings, grouped the way Via groups them: what the page does, then what the
 * browser keeps, then privacy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    settings: BrowserSettings,
    onUpdate: (Map<String, Any?>) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp),
            ) {
                SectionHeader("Search")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BrowserSettings.ENGINES.forEach { engine ->
                        AssistChip(
                            onClick = { onUpdate(mapOf("searchEngine" to engine)) },
                            label = { Text(engine) },
                            colors = if (engine == settings.searchEngine) {
                                AssistChipDefaults.assistChipColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    labelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            } else {
                                AssistChipDefaults.assistChipColors()
                            },
                        )
                    }
                }

                HorizontalDivider()
                SectionHeader("Page")
                ToggleRow(
                    title = "JavaScript",
                    subtitle = "Required by every MCP tool that reads or drives the page",
                    checked = settings.javascript,
                    onChange = { onUpdate(mapOf("javascript" to it)) },
                )
                ToggleRow(
                    title = "Load images",
                    checked = settings.images,
                    onChange = { onUpdate(mapOf("images" to it)) },
                )
                ToggleRow(
                    title = "Desktop site",
                    subtitle = "Requests the desktop layout and a wider user agent",
                    checked = settings.desktopMode,
                    onChange = { onUpdate(mapOf("desktopMode" to it)) },
                )
                ToggleRow(
                    title = "Reader mode",
                    subtitle = "Simplifies pages that expose an article container",
                    checked = settings.readerMode,
                    onChange = { onUpdate(mapOf("readerMode" to it)) },
                )
                ToggleRow(
                    title = "Autofill",
                    checked = settings.autoFill,
                    onChange = { onUpdate(mapOf("autoFill" to it)) },
                )

                TextZoomRow(settings.textZoom) { onUpdate(mapOf("textZoom" to it)) }

                HorizontalDivider()
                SectionHeader("Privacy")
                ToggleRow(
                    title = "Ad blocking",
                    subtitle = "Hides common ad slots and trackers on load",
                    checked = settings.adblock,
                    onChange = { onUpdate(mapOf("adblock" to it)) },
                )
                ToggleRow(
                    title = "Do Not Track",
                    checked = settings.doNotTrack,
                    onChange = { onUpdate(mapOf("doNotTrack" to it)) },
                )
                ToggleRow(
                    title = "Save history",
                    checked = settings.saveHistory,
                    onChange = { onUpdate(mapOf("saveHistory" to it)) },
                )
                ToggleRow(
                    title = "Night mode",
                    checked = settings.nightMode,
                    onChange = { onUpdate(mapOf("nightMode" to it)) },
                )
                ToggleRow(
                    title = "Follow system theme",
                    checked = settings.nightModeFollowSystem,
                    onChange = { onUpdate(mapOf("nightModeFollowSystem" to it)) },
                )

                Spacer(Modifier.height(24.dp))
                Text(
                    text = "Home page: ${settings.homePage}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let {
            { Text(it, style = MaterialTheme.typography.bodySmall) }
        },
        trailingContent = { Switch(checked = checked, onCheckedChange = onChange) },
    )
}

@Composable
private fun TextZoomRow(textZoom: Int, onCommit: (Int) -> Unit) {
    var value by remember(textZoom) { mutableFloatStateOf(textZoom.toFloat()) }
    ListItem(
        headlineContent = { Text("Text size — ${value.toInt()}%") },
        supportingContent = {
            Slider(
                value = value,
                onValueChange = { value = it },
                onValueChangeFinished = { onCommit(value.toInt()) },
                valueRange = 50f..200f,
            )
        },
    )
}

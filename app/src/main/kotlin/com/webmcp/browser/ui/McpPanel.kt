package com.webmcp.browser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.webmcp.browser.R

/**
 * MCP control panel: the server's state, how to connect a client, and the tools.
 *
 * This is the screen that makes the "MCP-capable browser" claim checkable: it
 * shows the live counters the Rust core reports, so a user can see tool calls
 * arriving as a client drives the browser.
 */
/** The two values the panel can copy; drives the confirmation message. */
private enum class CopiedValue { Endpoint, Token }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpPanel(
    state: BrowserViewModel.UiState,
    endpoint: String,
    token: String,
    coreVersion: String,
    nativeAvailable: Boolean,
    toolNames: List<String>,
    onToggleServer: () -> Unit,
    onRestart: () -> Unit,
    onRotateToken: () -> Unit,
    onSetAuth: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var showToken by remember { mutableStateOf(false) }
    // Which value was just copied, or null. An enum rather than a string so the
    // confirmation text stays translatable and cannot drift from the buttons.
    var copied by remember { mutableStateOf<CopiedValue?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(WebMcpIcons.Server, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.mcp_title), style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.weight(1f))
                StatusChip(state.serverRunning)
            }

            Spacer(Modifier.height(12.dp))

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    LabeledValue(stringResource(R.string.mcp_endpoint), endpoint) {
                        clipboard.setText(AnnotatedString(endpoint))
                        copied = CopiedValue.Endpoint
                    }
                    Spacer(Modifier.height(10.dp))
                    LabeledValue(
                        label = stringResource(R.string.mcp_token),
                        value = when {
                            !nativeAvailable -> stringResource(R.string.mcp_token_core_missing)
                            token.isEmpty() -> stringResource(R.string.mcp_token_auth_disabled)
                            showToken -> token
                            else -> "•".repeat(24)
                        },
                    ) {
                        if (token.isNotEmpty()) {
                            clipboard.setText(AnnotatedString(token))
                            copied = CopiedValue.Token
                        }
                    }
                    Row {
                        TextButton(onClick = { showToken = !showToken }) {
                            Text(
                                stringResource(
                                    if (showToken) R.string.mcp_hide_token else R.string.mcp_show_token,
                                ),
                            )
                        }
                        TextButton(onClick = onRotateToken) { Text(stringResource(R.string.mcp_rotate)) }
                    }
                    copied?.let { value ->
                        Text(
                            stringResource(
                                R.string.mcp_copied,
                                stringResource(
                                    when (value) {
                                        CopiedValue.Token -> R.string.mcp_copied_token
                                        CopiedValue.Endpoint -> R.string.mcp_copied_endpoint
                                    },
                                ),
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.serverRunning) {
                    OutlinedButton(onClick = onToggleServer) { Text(stringResource(R.string.mcp_stop)) }
                    OutlinedButton(onClick = onRestart) { Text(stringResource(R.string.mcp_restart)) }
                } else {
                    FilledTonalButton(onClick = onToggleServer) { Text(stringResource(R.string.mcp_start)) }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))

            ListItem(
                headlineContent = { Text(stringResource(R.string.mcp_require_auth)) },
                supportingContent = {
                    Text(
                        stringResource(R.string.mcp_require_auth_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                trailingContent = {
                    Switch(checked = token.isNotEmpty(), onCheckedChange = onSetAuth)
                },
            )

            Spacer(Modifier.height(8.dp))

            Text(stringResource(R.string.mcp_section_activity), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatCard(stringResource(R.string.mcp_stat_requests), state.requestCount.toString(), Modifier.weight(1f))
                StatCard(stringResource(R.string.mcp_stat_calls), state.callCount.toString(), Modifier.weight(1f))
                StatCard(stringResource(R.string.mcp_stat_errors), state.errorCount.toString(), Modifier.weight(1f))
            }

            Spacer(Modifier.height(16.dp))
            if (state.serverRunning && state.serverPort > 0) {
                Text(
                    stringResource(R.string.mcp_port, state.serverPort),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
            }
            Text(stringResource(R.string.mcp_section_build), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (nativeAvailable) {
                    stringResource(R.string.mcp_build_info, coreVersion, toolNames.size)
                } else {
                    stringResource(R.string.mcp_build_missing)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (nativeAvailable) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            if (state.serverError.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    state.serverError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.mcp_section_connect), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                text = connectSnippet(endpoint, token),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun StatusChip(running: Boolean) {
    AssistChip(
        onClick = {},
        label = {
            Text(
                text = stringResource(
                    if (running) R.string.mcp_status_running else R.string.mcp_status_stopped,
                ),
                style = MaterialTheme.typography.labelMedium,
            )
        },
        leadingIcon = {
            Icon(
                WebMcpIcons.Bolt,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (running) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        },
    )
}

@Composable
private fun LabeledValue(label: String, value: String, onCopy: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            label.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onCopy) { Text(stringResource(R.string.action_copy)) }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        modifier = modifier,
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/**
 * The exact config a desktop MCP client needs, ready to paste. Uses the official
 * `claude mcp add` shape because it is the shortest form that carries a header.
 */
private fun connectSnippet(endpoint: String, token: String): String {
    val header = if (token.isEmpty()) "" else "--header 'Authorization: Bearer TOKEN' "
    return "claude mcp add --transport http webmcp ${endpoint} " +
        header.trimEnd() + "\n\n" +
        "Or in JSON:\n" +
        """{
  "mcpServers": {
    "webmcp": {
      "type": "http",
      "url": "$endpoint",
      "headers": { "Authorization": "Bearer ${if (token.isEmpty()) "<disabled>" else "TOKEN"}" }
    }
  }
}"""
}

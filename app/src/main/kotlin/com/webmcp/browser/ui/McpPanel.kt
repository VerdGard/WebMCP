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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

/**
 * MCP control panel: the server's state, how to connect a client, and the tools.
 *
 * This is the screen that makes the "MCP-capable browser" claim checkable: it
 * shows the live counters the Rust core reports, so a user can see tool calls
 * arriving as a client drives the browser.
 */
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
    var copied by remember { mutableStateOf("") }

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
                Text("MCP server", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.weight(1f))
                StatusChip(state.serverRunning, state.serverState)
            }

            Spacer(Modifier.height(12.dp))

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp)) {
                    LabeledValue("Endpoint", endpoint) {
                        clipboard.setText(AnnotatedString(endpoint))
                        copied = "endpoint"
                    }
                    Spacer(Modifier.height(10.dp))
                    LabeledValue(
                        label = "Token",
                        value = when {
                            !nativeAvailable -> "core unavailable"
                            token.isEmpty() -> "(auth disabled)"
                            showToken -> token
                            else -> "•".repeat(24)
                        },
                    ) {
                        if (token.isNotEmpty()) {
                            clipboard.setText(AnnotatedString(token))
                            copied = "token"
                        }
                    }
                    Row {
                        TextButton(onClick = { showToken = !showToken }) {
                            Text(if (showToken) "Hide token" else "Show token")
                        }
                        TextButton(onClick = onRotateToken) { Text("Rotate") }
                    }
                    if (copied.isNotEmpty()) {
                        Text(
                            "copied $copied",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.serverRunning) {
                    OutlinedButton(onClick = onToggleServer) { Text("Stop") }
                    OutlinedButton(onClick = onRestart) { Text("Restart") }
                } else {
                    FilledTonalButton(onClick = onToggleServer) { Text("Start server") }
                }
            }

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))

            ListItem(
                headlineContent = { Text("Require bearer token") },
                supportingContent = {
                    Text(
                        "Loopback-only server. Turning auth off makes any local app able to drive the browser.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                trailingContent = {
                    Switch(checked = token.isNotEmpty(), onCheckedChange = onSetAuth)
                },
            )

            Spacer(Modifier.height(8.dp))

            Text("Activity", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatCard("Requests", state.requestCount.toString(), Modifier.weight(1f))
                StatCard("Tool calls", state.callCount.toString(), Modifier.weight(1f))
                StatCard("Errors", state.errorCount.toString(), Modifier.weight(1f))
            }

            Spacer(Modifier.height(16.dp))
            Text("Build", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (nativeAvailable) {
                    "Rust core $coreVersion — ${toolNames.size} tools registered"
                } else {
                    "Rust core unavailable for this ABI; tools cannot run"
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
            Text("Connect a client", style = MaterialTheme.typography.titleMedium)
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
private fun StatusChip(running: Boolean, stateName: String) {
    AssistChip(
        onClick = {},
        label = {
            Text(
                text = if (running) "running" else stateName.lowercase(),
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
            TextButton(onClick = onCopy) { Text("Copy") }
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

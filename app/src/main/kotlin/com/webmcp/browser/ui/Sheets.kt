package com.webmcp.browser.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.webmcp.browser.R
import org.json.JSONArray

/** Tab switcher: a grid/list of open tabs, MD3 style. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TabSwitcher(
    state: BrowserViewModel.UiState,
    onSelect: (Int) -> Unit,
    onClose: (Int) -> Unit,
    onNewTab: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.tabs_title, state.tabs.size), style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Button(onClick = onNewTab) {
                    Icon(WebMcpIcons.Plus, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.action_new_tab))
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().height(380.dp),
            ) {
                items(state.tabs, key = { it.id }) { tab ->
                    Card(
                        onClick = { onSelect(tab.id) },
                        colors = CardDefaults.cardColors(
                            containerColor = if (tab.active) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = tab.title.ifBlank { tab.url },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = tab.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { onClose(tab.id) }) {
                                Icon(WebMcpIcons.Close, contentDescription = stringResource(R.string.action_close))
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** History browser with search and range deletion. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySheet(
    loadHistory: (String) -> JSONArray,
    onOpen: (String) -> Unit,
    onClear: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(loadHistory("")) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Scaffold(
            topBar = {
                TopAppBar(title = { Text(stringResource(R.string.history_title)) })
            },
        ) { padding ->
            Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        entries = loadHistory(it)
                    },
                    label = { Text(stringResource(R.string.history_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    listOf(
                        "hour" to R.string.history_range_hour,
                        "day" to R.string.history_range_day,
                        "all" to R.string.history_range_all,
                    ).forEach { (range, labelRes) ->
                        TextButton(onClick = {
                            onClear(range)
                            entries = loadHistory(query)
                        }) { Text(stringResource(labelRes)) }
                    }
                }
                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                    val rows = (0 until entries.length()).map { entries.getJSONObject(it) }
                    items(rows, key = { it.optString("url") + it.optLong("visitedAt") }) { e ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    e.optString("title").ifBlank { e.optString("url") },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    e.optString("url"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            TextButton(onClick = { onOpen(e.optString("url")) }) { Text(stringResource(R.string.action_open)) }
                        }
                    }
                }
            }
        }
    }
}

/** Bookmark list with delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarksSheet(
    load: () -> JSONArray,
    onOpen: (String) -> Unit,
    onDelete: (Long?, String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var entries by remember { mutableStateOf(load()) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.bookmarks_title, entries.length()), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            LazyColumn(Modifier.fillMaxWidth().height(400.dp)) {
                val rows = (0 until entries.length()).map { entries.getJSONObject(it) }
                items(rows, key = { it.optLong("id") }) { b ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                b.optString("title").ifBlank { b.optString("url") },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                b.optString("url"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { onOpen(b.optString("url")) }) { Text(stringResource(R.string.action_open)) }
                        IconButton(onClick = {
                            onDelete(b.optLong("id"), null)
                            entries = load()
                        }) {
                            Icon(WebMcpIcons.Close, contentDescription = stringResource(R.string.action_delete_bookmark))
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Download list, read-only view over DownloadManager records. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsSheet(load: () -> JSONArray, onDismiss: () -> Unit) {
    val entries = remember { load() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text(stringResource(R.string.downloads_title, entries.length()), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))
            if (entries.length() == 0) {
                Text(
                    stringResource(R.string.downloads_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                    val rows = (0 until entries.length()).map { entries.getJSONObject(it) }
                    items(rows, key = { it.optLong("id") }) { d ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(d.optString("name"), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                d.optString("path"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Compact empty state shared by panels. */
@Composable
fun EmptyState(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(20.dp),
            )
        }
    }
}

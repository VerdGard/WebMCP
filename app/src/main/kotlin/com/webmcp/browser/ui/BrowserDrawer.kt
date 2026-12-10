package com.webmcp.browser.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Actions exposed by the overflow menu. */
enum class MenuAction(val label: String) {
    NewTab("New tab"),
    History("History"),
    Bookmarks("Bookmarks"),
    Downloads("Downloads"),
    Share("Share page"),
    AddBookmark("Bookmark this page"),
    DesktopSite("Desktop site"),
    FindInPage("Find in page"),
    Settings("Settings"),
    McpPanel("MCP server"),
}

/**
 * Side drawer holding the actions that do not fit in the toolbar.
 *
 * A drawer instead of a dropdown menu because several entries are destinations
 * (history, bookmarks, settings) and MD3 keeps navigation in a drawer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserDrawer(
    open: Boolean,
    onDismiss: () -> Unit,
    onAction: (MenuAction) -> Unit,
    content: @Composable () -> Unit,
) {
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // `open` is the single source of truth: the drawer follows it in both
    // directions, so a dismiss gesture and a programmatic close stay in sync.
    LaunchedEffect(open) {
        if (open) drawerState.open() else drawerState.close()
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = open,
        drawerContent = {
            ModalDrawerSheet {
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "WebMCP",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 24.dp, top = 24.dp, bottom = 16.dp),
                )
                MenuAction.entries.forEach { action ->
                    NavigationDrawerItem(
                        label = { Text(action.label) },
                        selected = false,
                        onClick = {
                            // Close first, then act: opening a sheet while the
                            // drawer is still animating leaves two scrims stacked.
                            scope.launch {
                                drawerState.close()
                                onDismiss()
                                onAction(action)
                            }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
                ListItem(
                    headlineContent = {
                        Text("WebMCP browser", style = MaterialTheme.typography.labelSmall)
                    },
                    supportingContent = {
                        Text(
                            "Rust MCP core, Kotlin/Compose shell",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    },
                )
            }
        },
    ) {
        Box(Modifier.fillMaxSize()) { content() }
    }
}

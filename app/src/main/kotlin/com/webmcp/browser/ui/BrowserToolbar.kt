package com.webmcp.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.webmcp.browser.R
import com.webmcp.browser.browser.UrlResolver

/**
 * Top chrome: tab strip plus omnibox, in Via's compact single-row spirit but built
 * from MD3 surfaces and type roles.
 *
 * One row: navigation, omnibox, reload, tab counter, overflow. Everything else
 * lives in the drawer or a sheet, which is what keeps the page viewport large.
 */
@Composable
fun BrowserToolbar(
    state: BrowserViewModel.UiState,
    onOmniboxChange: (String) -> Unit,
    onNavigate: (String) -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, enabled = state.canGoBack) {
                    Icon(
                        WebMcpIcons.ArrowBack,
                        contentDescription = stringResource(R.string.action_back),
                        tint = if (state.canGoBack) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        },
                    )
                }
                IconButton(onClick = onForward, enabled = state.canGoForward) {
                    Icon(
                        WebMcpIcons.ArrowForward,
                        contentDescription = stringResource(R.string.action_forward),
                        tint = if (state.canGoForward) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        },
                    )
                }
                Omnibox(
                    state = state,
                    onOmniboxChange = onOmniboxChange,
                    onNavigate = onNavigate,
                    modifier = Modifier.weight(1f),
                )
                if (state.isLoading) {
                    IconButton(onClick = onReload) {
                        Icon(WebMcpIcons.Stop, contentDescription = stringResource(R.string.action_stop))
                    }
                } else {
                    IconButton(onClick = onReload) {
                        Icon(WebMcpIcons.Reload, contentDescription = stringResource(R.string.action_reload))
                    }
                }
                IconButton(onClick = onOpenTabs) {
                    TabCountBadge(count = state.tabs.size)
                }
                IconButton(onClick = onOpenMenu) {
                    Icon(WebMcpIcons.MoreVert, contentDescription = stringResource(R.string.action_menu))
                }
            }

            if (state.isLoading && state.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
            }

            if (state.incognito) {
                IncognitoBanner()
            }
        }
    }
}

@Composable
private fun Omnibox(
    state: BrowserViewModel.UiState,
    onOmniboxChange: (String) -> Unit,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val focusRequester = remember { FocusRequester() }
    val value = if (state.editingOmnibox) state.omnibox else UrlResolver.displayHost(state.url)
    val secure = state.url.startsWith("https://")

    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = modifier
            .padding(horizontal = 4.dp)
            .height(40.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp),
        ) {
            Icon(
                imageVector = if (secure) WebMcpIcons.Lock else WebMcpIcons.Search,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            BasicTextField(
                value = value,
                onValueChange = onOmniboxChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(
                    onGo = {
                        onNavigate(value)
                        focusManager.clearFocus()
                    },
                ),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) {
                            Text(
                                text = stringResource(R.string.omnibox_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        inner()
                    }
                },
            )
            if (state.editingOmnibox && state.omnibox.isNotEmpty()) {
                IconButton(onClick = { onOmniboxChange("") }) {
                    Icon(
                        WebMcpIcons.Close,
                        contentDescription = stringResource(R.string.action_clear),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun TabCountBadge(count: Int) {
    Box(contentAlignment = Alignment.Center) {
        Icon(WebMcpIcons.Tabs, contentDescription = stringResource(R.string.action_tabs))
        if (count > 1) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(start = 16.dp)
                    .size(14.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = count.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun IncognitoBanner() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.incognito_banner),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

/**
 * Bottom action bar: the four actions a mobile browser needs within thumb reach.
 */
@Composable
fun BrowserBottomBar(
    state: BrowserViewModel.UiState,
    onForward: () -> Unit,
    onHome: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenMcp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onHome) {
                Icon(WebMcpIcons.Home, contentDescription = stringResource(R.string.action_home))
            }
            IconButton(onClick = onToggleBookmark) {
                Icon(
                    imageVector = if (state.isBookmarked) WebMcpIcons.StarFilled else WebMcpIcons.Star,
                    contentDescription = stringResource(
                        if (state.isBookmarked) R.string.action_unbookmark else R.string.action_bookmark,
                    ),
                    tint = if (state.isBookmarked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            IconButton(onClick = onOpenMcp) {
                McpStatusDot(running = state.serverRunning)
            }
            IconButton(onClick = onForward, enabled = state.canGoForward) {
                Icon(
                    WebMcpIcons.ArrowForward,
                    contentDescription = stringResource(R.string.action_forward),
                    tint = if (state.canGoForward) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                    },
                )
            }
        }
    }
}

@Composable
private fun McpStatusDot(running: Boolean) {
    Box(contentAlignment = Alignment.Center) {
        Icon(WebMcpIcons.Bolt, contentDescription = stringResource(R.string.action_mcp))
        Box(
            modifier = Modifier
                .padding(start = 14.dp, bottom = 12.dp)
                .size(7.dp)
                .background(
                    color = if (running) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                    shape = RoundedCornerShape(50),
                ),
        )
    }
}

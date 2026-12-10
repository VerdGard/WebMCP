package com.webmcp.browser.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.webmcp.browser.R

/**
 * Menu entries exposed by the drawer.
 *
 * The label is a string resource id, not a literal: the drawer is translated at
 * draw time, so switching the device language does not require rebuilding state.
 */
enum class MenuAction(val labelRes: Int) {
    NewTab(R.string.menu_new_tab),
    History(R.string.menu_history),
    Bookmarks(R.string.menu_bookmarks),
    Downloads(R.string.menu_downloads),
    Share(R.string.menu_share),
    AddBookmark(R.string.menu_add_bookmark),
    DesktopSite(R.string.menu_desktop_site),
    FindInPage(R.string.menu_find_in_page),
    Settings(R.string.menu_settings),
    McpPanel(R.string.menu_mcp_panel),
    ;

    @Composable
    fun label(): String = stringResource(labelRes)
}

//! The tool catalog.
//!
//! This module is the single source of truth for every capability the browser
//! exposes over MCP. Kotlin implements the behaviour, but names, descriptions and
//! input schemas live here so that `tools/list` can never drift from the docs.

use serde_json::{json, Value};
use std::sync::OnceLock;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Group {
    Tabs,
    Navigation,
    Content,
    Interaction,
    Storage,
    Settings,
    System,
}

impl Group {
    pub fn as_str(self) -> &'static str {
        match self {
            Group::Tabs => "tabs",
            Group::Navigation => "navigation",
            Group::Content => "content",
            Group::Interaction => "interaction",
            Group::Storage => "storage",
            Group::Settings => "settings",
            Group::System => "system",
        }
    }
}

#[derive(Clone, Debug)]
pub struct Tool {
    pub name: &'static str,
    pub title: &'static str,
    pub group: Group,
    pub description: &'static str,
    /// Hint for clients: the call cannot change page or browser state.
    pub read_only: bool,
    /// Hint for clients: the call destroys data (history, cookies, tabs...).
    pub destructive: bool,
    /// Hint for clients: the call runs arbitrary page script.
    pub open_world: bool,
    pub schema: Value,
}

impl Tool {
    pub fn to_json(&self) -> Value {
        let mut annotations = json!({
            "title": self.title,
            "readOnlyHint": self.read_only,
            "destructiveHint": self.destructive,
            "idempotentHint": self.read_only,
            "openWorldHint": self.open_world,
        });
        annotations["webmcp/group"] = json!(self.group.as_str());
        json!({
            "name": self.name,
            "title": self.title,
            "description": self.description,
            "inputSchema": self.schema,
            "annotations": annotations,
        })
    }
}

/// `{"type":"object","properties":{...},"required":[...],"additionalProperties":false}`
fn obj(props: Value, required: &[&str]) -> Value {
    json!({
        "type": "object",
        "properties": props,
        "required": required,
        "additionalProperties": false,
    })
}

fn s(desc: &str) -> Value {
    json!({"type": "string", "description": desc})
}
fn s_enum(desc: &str, values: &[&str]) -> Value {
    json!({"type": "string", "description": desc, "enum": values})
}
fn b(desc: &str) -> Value {
    json!({"type": "boolean", "description": desc})
}
fn i(desc: &str, min: i64, max: i64) -> Value {
    json!({"type": "integer", "description": desc, "minimum": min, "maximum": max})
}
fn s_arr(desc: &str) -> Value {
    json!({"type": "array", "description": desc, "items": {"type": "string"}})
}

macro_rules! tool {
    (
        $name:literal, $title:literal, $group:expr, $desc:literal,
        ro: $ro:expr, del: $del:expr, world: $world:expr, schema: $schema:expr
    ) => {
        Tool {
            name: $name,
            title: $title,
            group: $group,
            description: $desc,
            read_only: $ro,
            destructive: $del,
            open_world: $world,
            schema: $schema,
        }
    };
}

fn build() -> Vec<Tool> {
    vec![
        // ---------------------------------------------------------------- tabs
        tool!("tabs_list", "List tabs", Group::Tabs,
            "List every open tab with its id, url, title, and whether it is the active tab.",
            ro: true, del: false, world: false, schema: obj(json!({}), &[])),
        tool!("tab_open", "Open tab", Group::Tabs,
            "Open a URL in a new tab and return its tab id. Use about:blank for an empty tab.",
            ro: false, del: false, world: true, schema: obj(json!({
                "url": s("Absolute URL, or a search query tolerated by the browser."),
                "background": b("Open without switching to it. Default false."),
                "incognito": b("Open in a private tab. Default false."),
            }), &["url"])),
        tool!("tab_close", "Close tab", Group::Tabs,
            "Close one tab, or every tab when tabId is omitted.",
            ro: false, del: true, world: false, schema: obj(json!({
                "tabId": i("Tab id from tabs_list.", 0, 1_000_000),
            }), &[])),
        tool!("tab_select", "Select tab", Group::Tabs,
            "Switch to a tab and bring it to the foreground.",
            ro: false, del: false, world: false, schema: obj(json!({
                "tabId": i("Tab id from tabs_list.", 0, 1_000_000),
            }), &["tabId"])),
        tool!("tab_move", "Move tab", Group::Tabs,
            "Move a tab to another position in the tab strip (0-based index).",
            ro: false, del: false, world: false, schema: obj(json!({
                "tabId": i("Tab id from tabs_list.", 0, 1_000_000),
                "index": i("Destination index.", 0, 1_000_000),
            }), &["tabId", "index"])),
        tool!("tab_duplicate", "Duplicate tab", Group::Tabs,
            "Open a copy of an existing tab next to it and return the new tab id.",
            ro: false, del: false, world: true, schema: obj(json!({
                "tabId": i("Tab id to duplicate. Default: active tab.", 0, 1_000_000),
            }), &[])),
        // ---------------------------------------------------------- navigation
        tool!("navigate", "Navigate", Group::Navigation,
            "Load a URL in the active tab. Bare hosts are upgraded to https, plain words become a search. Returns the final url once loading settles.",
            ro: false, del: false, world: true, schema: obj(json!({
                "url": s("Absolute URL, host, or search terms."),
                "timeoutMs": i("How long to wait for the load to finish. Default 15000.", 0, 120000),
            }), &["url"])),
        tool!("back", "Go back", Group::Navigation,
            "Go back in the active tab history.",
            ro: false, del: false, world: true, schema: obj(json!({}), &[])),
        tool!("forward", "Go forward", Group::Navigation,
            "Go forward in the active tab history.",
            ro: false, del: false, world: true, schema: obj(json!({}), &[])),
        tool!("reload", "Reload", Group::Navigation,
            "Reload the active page, optionally bypassing the cache.",
            ro: false, del: false, world: true, schema: obj(json!({
                "bypassCache": b("Ignore cached responses. Default false."),
            }), &[])),
        tool!("stop_loading", "Stop loading", Group::Navigation,
            "Stop the current page load.",
            ro: false, del: false, world: false, schema: obj(json!({}), &[])),
        tool!("go_home", "Go home", Group::Navigation,
            "Load the configured home page in the active tab.",
            ro: false, del: false, world: true, schema: obj(json!({}), &[])),
        // ------------------------------------------------------------- content
        tool!("get_state", "Page state", Group::Content,
            "Report url, title, loading/error state, history depth, zoom and the active tab id.",
            ro: true, del: false, world: false, schema: obj(json!({}), &[])),
        tool!("get_text", "Read page", Group::Content,
            "Return page content as plain text, raw HTML, or simplified markdown. Long output is truncated at maxChars.",
            ro: true, del: false, world: false, schema: obj(json!({
                "format": s_enum("Output format. Default text.", &["text", "html", "markdown"]),
                "maxChars": i("Truncate after this many characters. Default 20000.", 100, 500000),
                "ref": s("Restrict to a snapshot element ref, e.g. e12. Optional."),
            }), &[])),
        tool!("get_links", "List links", Group::Content,
            "Extract anchors from the page with their absolute href and text.",
            ro: true, del: false, world: false, schema: obj(json!({
                "limit": i("Maximum links to return. Default 100.", 1, 2000),
                "sameOriginOnly": b("Only keep links on the current origin. Default false."),
            }), &[])),
        tool!("snapshot", "Page snapshot", Group::Content,
            "Return an accessibility-style outline of the page in which every interactive element carries a ref (e12). Pass those refs to click, type_text or select_option. This is the primary way to act on a page.",
            ro: true, del: false, world: false, schema: obj(json!({
                "maxNodes": i("Node budget. Default 400.", 10, 3000),
                "includeText": b("Include short static text nodes for context. Default true."),
            }), &[])),
        tool!("screenshot", "Screenshot", Group::Content,
            "Capture the visible viewport (or the full page) as PNG, save it in app storage and return its path and size.",
            ro: true, del: false, world: false, schema: obj(json!({
                "fullPage": b("Capture the entire scrollable page. Default false."),
            }), &[])),
        tool!("find_in_page", "Find in page", Group::Content,
            "Highlight and count occurrences of a string in the page.",
            ro: true, del: false, world: false, schema: obj(json!({
                "text": s("Text to search for."),
                "forward": b("Search forward. Default true."),
                "caseSensitive": b("Match case. Default false."),
            }), &["text"])),
        // --------------------------------------------------------- interaction
        tool!("click", "Click", Group::Interaction,
            "Click an element. Prefer a snapshot ref; a CSS selector or viewport coordinates also work.",
            ro: false, del: false, world: true, schema: obj(json!({
                "ref": s("Snapshot ref such as e12."),
                "selector": s("CSS selector, if no ref is given."),
                "x": i("Viewport x in CSS pixels.", 0, 100000),
                "y": i("Viewport y in CSS pixels.", 0, 100000),
                "waitMs": i("Settle time after the click. Default 300.", 0, 60000),
            }), &[])),
        tool!("type_text", "Type text", Group::Interaction,
            "Focus an input and enter text. Optionally clear it first and submit the form.",
            ro: false, del: false, world: true, schema: obj(json!({
                "ref": s("Snapshot ref of the field."),
                "selector": s("CSS selector, if no ref is given."),
                "text": s("Text to insert."),
                "clear": b("Clear existing content first. Default true."),
                "submit": b("Press Enter afterwards. Default false."),
            }), &["text"])),
        tool!("select_option", "Select option", Group::Interaction,
            "Choose one or more values in a select element.",
            ro: false, del: false, world: true, schema: obj(json!({
                "ref": s("Snapshot ref of the select."),
                "selector": s("CSS selector, if no ref is given."),
                "values": s_arr("Option values or labels to select."),
            }), &["values"])),
        tool!("press_key", "Press key", Group::Interaction,
            "Send a key to the focused element: Enter, Tab, Escape, ArrowDown, Backspace and similar.",
            ro: false, del: false, world: true, schema: obj(json!({
                "key": s("Key name, e.g. Enter."),
            }), &["key"])),
        tool!("scroll", "Scroll", Group::Interaction,
            "Scroll the page or a scrollable element.",
            ro: false, del: false, world: false, schema: obj(json!({
                "direction": s_enum("Direction. Default down.", &["up", "down", "left", "right", "top", "bottom"]),
                "amount": i("Pixels to scroll. Default one viewport height / 600.", 0, 100000),
                "ref": s("Scroll a specific element instead of the page."),
            }), &[])),
        tool!("execute_js", "Execute JavaScript", Group::Interaction,
            "Run arbitrary JavaScript in the page and return its result. Disabled when settings.javascript is off. The script runs with the page origin's privileges.",
            ro: false, del: false, world: true, schema: obj(json!({
                "script": s("JavaScript evaluated as an expression or function body."),
                "awaitPromise": b("Resolve the returned promise first. Default true."),
                "timeoutMs": i("Evaluation timeout. Default 10000.", 0, 60000),
            }), &["script"])),
        tool!("wait_for", "Wait", Group::Interaction,
            "Block until a selector exists, text appears, the page finishes loading, or the network goes idle.",
            ro: true, del: false, world: false, schema: obj(json!({
                "condition": s_enum("What to wait for.", &["selector", "text", "load", "idle", "timeout"]),
                "value": s("Selector or text; ignored for load/idle/timeout."),
                "timeoutMs": i("Give up after this long. Default 10000.", 0, 120000),
            }), &["condition"])),
        // ------------------------------------------------------------- storage
        tool!("history_list", "Search history", Group::Storage,
            "Search the browsing history by title or url, newest first.",
            ro: true, del: false, world: false, schema: obj(json!({
                "query": s("Substring to match. Empty returns everything."),
                "limit": i("Maximum entries. Default 50.", 1, 1000),
            }), &[])),
        tool!("history_clear", "Clear history", Group::Storage,
            "Delete history entries for a time range.",
            ro: false, del: true, world: false, schema: obj(json!({
                "range": s_enum("Range to delete. Default all.", &["all", "hour", "day", "week", "month"]),
            }), &[])),
        tool!("bookmarks_list", "List bookmarks", Group::Storage,
            "List saved bookmarks.",
            ro: true, del: false, world: false, schema: obj(json!({}), &[])),
        tool!("bookmark_add", "Add bookmark", Group::Storage,
            "Save a bookmark. Defaults to the active page.",
            ro: false, del: false, world: false, schema: obj(json!({
                "url": s("URL. Default: active page url."),
                "title": s("Title. Default: active page title."),
                "folder": s("Optional folder name."),
            }), &[])),
        tool!("bookmark_remove", "Remove bookmark", Group::Storage,
            "Delete bookmarks by id or url.",
            ro: false, del: true, world: false, schema: obj(json!({
                "id": i("Bookmark id.", 0, 1_000_000_000),
                "url": s("Bookmark url."),
            }), &[])),
        tool!("downloads_list", "List downloads", Group::Storage,
            "List files downloaded by the browser.",
            ro: true, del: false, world: false, schema: obj(json!({}), &[])),
        tool!("download", "Download", Group::Storage,
            "Download a file to the public Downloads folder, or save page media.",
            ro: false, del: false, world: true, schema: obj(json!({
                "url": s("Absolute file url. Default: current page."),
                "filename": s("Optional target filename."),
            }), &[])),
        tool!("cookies", "Cookies", Group::Storage,
            "Read, set or clear cookies for the active site.",
            ro: false, del: true, world: true, schema: obj(json!({
                "action": s_enum("Operation.", &["list", "set", "clear"]),
                "url": s("Cookie url/domain scope. Default: active page."),
                "name": s("Cookie name for set/clear."),
                "value": s("Cookie value for set."),
            }), &["action"])),
        tool!("clear_data", "Clear browsing data", Group::Storage,
            "Delete cache, cookies, history, form data or site storage.",
            ro: false, del: true, world: false, schema: obj(json!({
                "targets": s_arr("Any of: cache, cookies, history, formdata, localstorage, webview."),
            }), &["targets"])),
        // ------------------------------------------------------------ settings
        tool!("settings_get", "Get settings", Group::Settings,
            "Read browser settings, or a single key when name is given.",
            ro: true, del: false, world: false, schema: obj(json!({
                "name": s("Optional single setting key."),
            }), &[])),
        tool!("settings_set", "Set settings", Group::Settings,
            "Update browser settings. Unknown keys are rejected and valid keys are echoed back.",
            ro: false, del: false, world: false, schema: obj(json!({
                "patch": json!({
                    "type": "object",
                    "description": "Map of setting keys to new values, e.g. {\"nightMode\": true}.",
                    "additionalProperties": true,
                }),
            }), &["patch"])),
        // -------------------------------------------------------------- system
        tool!("toggle_feature", "Toggle feature", Group::System,
            "Flip a browser feature on or off and report the new state.",
            ro: false, del: false, world: false, schema: obj(json!({
                "feature": s_enum("Feature to toggle.",
                    &["desktopMode", "javascript", "images", "nightMode", "adblock", "readerMode", "autoFill", "incognito"]),
            }), &["feature"])),
        tool!("share", "Share", Group::System,
            "Open the system share sheet for a url or text.",
            ro: false, del: false, world: true, schema: obj(json!({
                "text": s("Text to share. Default: active page title and url."),
                "url": s("Url to share."),
            }), &[])),
        tool!("open_external", "Open in app", Group::System,
            "Hand a url to the system so another app (or a custom tab) opens it.",
            ro: false, del: false, world: true, schema: obj(json!({
                "url": s("Absolute url."),
            }), &["url"])),
        tool!("server_status", "Server status", Group::System,
            "Report the MCP server state: port, auth, uptime, request and tool-call counters.",
            ro: true, del: false, world: false, schema: obj(json!({}), &[])),
        tool!("ui_screen", "Screen snapshot", Group::System,
            "Describe the browser chrome the user sees: toolbar mode, visible panels and dialogs.",
            ro: true, del: false, world: false, schema: obj(json!({}), &[])),
    ]
}

static CATALOG: OnceLock<Vec<Tool>> = OnceLock::new();

pub fn tools() -> &'static [Tool] {
    CATALOG.get_or_init(build).as_slice()
}

pub fn find(name: &str) -> Option<&'static Tool> {
    tools().iter().find(|t| t.name == name)
}

pub fn names() -> Vec<&'static str> {
    tools().iter().map(|t| t.name).collect()
}

# WebMCP

An Android browser that exposes itself over the [Model Context Protocol](https://modelcontextprotocol.io), so an
AI agent can actually use the web: open tabs, read pages, click, fill forms, manage history and bookmarks.

Built the way a browser should be built: a **Rust protocol core**, a **Kotlin/Compose shell**, and **no hidden
magic**. The UI follows Via's minimal single-toolbar philosophy on Material Design 3.

```
┌───────────────────────────────────────────────┐
│  Compose UI (MD3) — tabs, omnibox, panels      │
├───────────────────────────────────────────────┤
│  Kotlin host — WebView, storage, intents       │
│    41 tool handlers, one per MCP tool          │
├───────────────────────────────────────────────┤
│  Rust core (libwebmcp_core.so)                 │
│  JSON-RPC 2.0 · MCP 2025-06-18 · HTTP/1.1      │
│  127.0.0.1 only · bearer auth · tool catalog   │
└───────────────────────────────────────────────┘
```

## Why a Rust core

The protocol layer is the part that must not drift: JSON-RPC framing, MCP handshake, argument validation and the
tool schema. Putting it in Rust buys three concrete things over doing it in Kotlin:

* **The catalog is generated, not written twice.** `core/src/registry.rs` is the single source of truth; the
  build exports `app/src/main/assets/mcp/tools.json` from it, and a unit test fails if the Kotlin dispatch table
  and that file disagree.
* **It is testable without a device.** 48 unit tests plus a `webmcp-serve` binary run the real HTTP transport on a
  laptop, so the protocol never needs an emulator to be verified.
* **It is small.** The core is a ~600 KB stripped `cdylib` per ABI with one runtime dependency (`serde_json`).
  No async runtime, no HTTP framework, no TLS stack — the listener is loopback-only plain HTTP by design.

## Install

Grab an APK from the [Actions tab](../../actions) (every green build publishes one) or from
[Releases](../../releases) (tagged builds).

Latest green build: <https://github.com/VerdGard/WebMCP/actions/runs/48519039530>

* `webmcp-debug.apk` — debuggable, application id `com.webmcp.browser.debug`
* `webmcp-release-unsigned.apk` — minified, **signed with the CI debug key**, not store-ready

Requires Android 6.0 (API 23) or newer, `arm64-v8a` or `x86_64`.

## Connect an MCP client

1. Open the app, tap the menu (⋮) → **MCP server**. Start it if it is not running.
2. Copy the endpoint and token from the panel.
3. Register the server with your client:

```bash
claude mcp add --transport http webmcp http://127.0.0.1:8931/mcp \
  --header "Authorization: Bearer <token>"
```

Or as JSON, for clients that read a config file:

```json
{
  "mcpServers": {
    "webmcp": {
      "type": "http",
      "url": "http://127.0.0.1:8931/mcp",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

The desktop client must reach the phone. Either run the client on the phone itself (Termux),
or forward the port over ADB:

```bash
adb reverse tcp:8931 tcp:8931
```

The server binds `127.0.0.1` only. It is not reachable from the network, by design.

## Tools

41 tools in seven groups. The full schemas live in [`app/src/main/assets/mcp/tools.json`](app/src/main/assets/mcp/tools.json)
and are served at `GET /tools`.

| Group | Tools |
| --- | --- |
| tabs | `tabs_list` `tab_open` `tab_close` `tab_select` `tab_move` `tab_duplicate` |
| navigation | `navigate` `back` `forward` `reload` `stop_loading` `go_home` |
| content | `get_state` `get_text` `get_links` `snapshot` `screenshot` `find_in_page` |
| interaction | `click` `type_text` `select_option` `press_key` `scroll` `execute_js` `wait_for` |
| storage | `history_list` `history_clear` `bookmarks_list` `bookmark_add` `bookmark_remove` `downloads_list` `download` `cookies` `clear_data` |
| settings | `settings_get` `settings_set` `toggle_feature` |
| system | `share` `open_external` `server_status` `ui_screen` |

The intended loop is `snapshot` → `click`/`type_text` with the returned refs (`e12`) → `get_text` to confirm.
Refs are handed out by the page agent, not guessed from CSS selectors, which is what makes driving a real site
reliable.

## Build

```bash
# Protocol core: tests + a local HTTP server with a stub host
cd core
cargo test
cargo run --bin webmcp-serve -- --port 8931 --token dev

# APK (needs JDK 17, Android SDK 36, NDK 27.2)
./gradlew assembleDebug
```

`./gradlew` runs `scripts/build-rust.sh` first, which cross-compiles the core for `arm64-v8a` and `x86_64` and
regenerates the tool catalog. If cargo or the NDK is missing the task is skipped, and the app installs but reports
"Rust core unavailable" in the MCP panel.

CI (`.github/workflows/build.yml`) does the same from a clean runner: `cargo fmt`/`clippy`/`test` (48 tests), a
stale-catalog check, then both APKs, uploaded as artifacts and attached to a release on `v*` tags.

Every build cross-compiles the core for both ABIs, so the APK always ships a matching `libwebmcp_core.so`
(`arm64-v8a` and `x86_64`, ~600 KB each).

## Layout

```
core/            Rust: JSON-RPC, MCP session, HTTP/1.1, tool catalog, JNI bridge
app/src/main/
  kotlin/com/webmcp/browser/
    browser/     WebView tabs, page agent injection, settings, SQLite store
    mcp/         JNI binding, server lifecycle, 41 tool handlers
    ui/          Compose MD3: toolbar, sheets, MCP panel, theme
  assets/mcp/    agent.js (page automation) and tools.json (generated catalog)
  jniLibs/       libwebmcp_core.so per ABI (build output, gitignored)
docs/CONTRACT.md The three-way interface: JNI signatures, HTTP endpoints, setting keys
```

## Security notes

* The HTTP server listens on loopback and defaults to requiring a bearer token generated per install.
  Turning auth off in the panel makes any local app able to drive the browser — the panel says so.
* `execute_js` runs model-authored JavaScript with the page's privileges. It respects the JavaScript setting and
  is never enabled silently.
* No `addJavascriptInterface`: pages cannot reach native code, only the injected agent script can, and it is
  injected from a packaged asset.
* Release builds are minified but signed with the CI debug key. Do not treat them as distribution-ready.

## License

Apache-2.0. See [LICENSE](LICENSE).

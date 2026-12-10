//! WebMCP protocol core.
//!
//! Responsibilities: JSON-RPC 2.0 framing, MCP handshake and tool catalog, an
//! HTTP/1.1 transport bound to the loopback interface, and a hand-off queue that
//! lets the Kotlin host execute tool calls on the WebView thread.
//!
//! Everything here is platform independent so it can be unit tested on the host.

pub mod http;
pub mod jsonrpc;
pub mod queue;
pub mod registry;
pub mod server;
pub mod validate;

#[cfg(target_os = "android")]
mod jni_bridge;

pub use registry::Tool;

/// Newest MCP revision this server speaks. Older revisions are accepted too.
pub const PROTOCOL_VERSION: &str = "2025-06-18";

/// Revisions the server will echo back during `initialize`.
pub const SUPPORTED_PROTOCOL_VERSIONS: &[&str] = &["2025-06-18", "2025-03-26", "2024-11-05"];

pub const SERVER_NAME: &str = "webmcp";
pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// The tool catalog as a JSON document, shared with the Kotlin host as an asset.
pub fn tools_document() -> String {
    let tools: Vec<serde_json::Value> = registry::tools().iter().map(|t| t.to_json()).collect();
    serde_json::json!({
        "protocolVersion": PROTOCOL_VERSION,
        "serverInfo": {"name": SERVER_NAME, "version": VERSION},
        "tools": tools,
    })
    .to_string()
}

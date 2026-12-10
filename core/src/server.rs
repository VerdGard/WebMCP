//! MCP protocol state machine, transport agnostic.
//!
//! `Session::dispatch` maps one JSON-RPC message to an optional response body.
//! The HTTP layer only deals with framing, auth and status codes.

use serde_json::{json, Value};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::Instant;

use crate::jsonrpc::{
    self, error, success, Request, RpcError, METHOD_NOT_FOUND, SERVER_NOT_INITIALIZED,
};
use crate::queue::JobQueue;
use crate::registry;
use crate::validate;
use crate::{PROTOCOL_VERSION, SERVER_NAME, SUPPORTED_PROTOCOL_VERSIONS, VERSION};

#[derive(Debug, Default)]
pub struct Stats {
    pub requests: AtomicU64,
    pub tool_calls: AtomicU64,
    pub errors: AtomicU64,
}

impl Stats {
    pub fn snapshot(&self) -> Value {
        json!({
            "requests": self.requests.load(Ordering::Relaxed),
            "toolCalls": self.tool_calls.load(Ordering::Relaxed),
            "errors": self.errors.load(Ordering::Relaxed),
        })
    }
}

pub struct Session {
    queue: Arc<JobQueue>,
    stats: Arc<Stats>,
    started: Instant,
    initialized: AtomicBool,
    /// Empty means "no auth required", which is only safe because we bind loopback.
    token: String,
}

impl Session {
    pub fn new(queue: Arc<JobQueue>, stats: Arc<Stats>, token: impl Into<String>) -> Self {
        Self {
            queue,
            stats,
            started: Instant::now(),
            initialized: AtomicBool::new(false),
            token: token.into(),
        }
    }

    pub fn queue(&self) -> &Arc<JobQueue> {
        &self.queue
    }

    pub fn stats(&self) -> &Arc<Stats> {
        &self.stats
    }

    pub fn auth_required(&self) -> bool {
        !self.token.is_empty()
    }

    pub fn check_token(&self, presented: Option<&str>) -> bool {
        if self.token.is_empty() {
            return true;
        }
        match presented {
            Some(value) => constant_time_eq(value.as_bytes(), self.token.as_bytes()),
            None => false,
        }
    }

    pub fn status(&self, port: u16, bind: &str) -> Value {
        let mut out = self.stats.snapshot();
        out["running"] = json!(true);
        out["port"] = json!(port);
        out["bind"] = json!(bind);
        out["authRequired"] = json!(self.auth_required());
        out["protocolVersion"] = json!(PROTOCOL_VERSION);
        out["serverInfo"] = json!({"name": SERVER_NAME, "version": VERSION});
        out["toolCount"] = json!(registry::tools().len());
        out["uptimeMs"] = json!(self.started.elapsed().as_millis() as u64);
        out["pending"] = json!(self.queue.pending_len());
        out["waiting"] = json!(self.queue.waiting_len());
        out["initialized"] = json!(self.initialized.load(Ordering::SeqCst));
        out
    }

    /// Handle one message. `Ok(None)` means the message was a notification.
    pub fn dispatch(&self, raw: Value) -> Result<Option<Value>, RpcError> {
        let req = jsonrpc::parse(raw)?;
        self.stats.requests.fetch_add(1, Ordering::Relaxed);
        let id = req.id.clone();

        let outcome = self.handle(&req);
        match (id, outcome) {
            (None, _) => Ok(None),
            (Some(id), Ok(result)) => Ok(Some(success(&Some(id), result))),
            (Some(id), Err(err)) => {
                self.stats.errors.fetch_add(1, Ordering::Relaxed);
                Ok(Some(error(&Some(id), &err)))
            }
        }
    }

    fn handle(&self, req: &Request) -> Result<Value, RpcError> {
        match req.method.as_str() {
            "initialize" => self.initialize(req),
            "ping" => Ok(json!({})),

            "tools/list" => Ok(json!({
                "tools": registry::tools().iter().map(|t| t.to_json()).collect::<Vec<_>>(),
            })),

            "tools/call" => self.call_tool(req),

            // Notifications: acknowledged by returning (), never answered.
            "notifications/initialized"
            | "notifications/cancelled"
            | "notifications/roots/list_changed" => Ok(Value::Null),

            // Explicitly unsupported, but answered correctly so clients do not retry blindly.
            "resources/list" => Ok(json!({"resources": []})),
            "resources/templates/list" => Ok(json!({"resourceTemplates": []})),
            "prompts/list" => Ok(json!({"prompts": []})),
            "logging/setLevel" => Ok(json!({})),
            "completion/complete" => Ok(json!({"completion": {"values": []}})),

            other if other.starts_with("notifications/") => Ok(Value::Null),

            other => Err(RpcError::new(
                METHOD_NOT_FOUND,
                format!("method \"{}\" is not supported", other),
            )),
        }
    }

    fn initialize(&self, req: &Request) -> Result<Value, RpcError> {
        let requested = req.param_str("protocolVersion").unwrap_or(PROTOCOL_VERSION);
        let version = if SUPPORTED_PROTOCOL_VERSIONS.contains(&requested) {
            requested
        } else {
            // MCP: answer with a version we do support; the client decides whether
            // to continue.
            PROTOCOL_VERSION
        };
        self.initialized.store(true, Ordering::SeqCst);
        Ok(json!({
            "protocolVersion": version,
            "capabilities": {
                "tools": {"listChanged": false},
                "logging": {},
            },
            "serverInfo": {
                "name": SERVER_NAME,
                "title": "WebMCP Browser",
                "version": VERSION,
            },
            "instructions": INSTRUCTIONS,
        }))
    }

    fn call_tool(&self, req: &Request) -> Result<Value, RpcError> {
        if !self.initialized.load(Ordering::SeqCst) {
            return Err(RpcError::new(
                SERVER_NOT_INITIALIZED,
                "send initialize before tools/call",
            ));
        }
        let name = req
            .param_str("name")
            .ok_or_else(|| RpcError::invalid_params("params.name is required"))?;
        let tool = registry::find(name).ok_or_else(|| {
            RpcError::invalid_params(format!("unknown tool \"{}\"", name)).with_data(json!({
                "available": registry::names(),
            }))
        })?;

        let args = validate::check_arguments(tool, req.params.get("arguments"))?;
        self.stats.tool_calls.fetch_add(1, Ordering::Relaxed);

        let result = self.queue.submit(tool.name, Value::Object(args))?;
        Ok(normalise_result(result))
    }
}

/// The host returns either a full `CallToolResult` or a bare payload; wrap both.
fn normalise_result(value: Value) -> Value {
    match value {
        Value::Object(map) if map.contains_key("content") || map.contains_key("isError") => {
            let mut map = map;
            if !map.contains_key("content") {
                let text = map
                    .get("structuredContent")
                    .map(|v| v.to_string())
                    .unwrap_or_default();
                map.insert("content".into(), json!([{"type": "text", "text": text}]));
            }
            if !map.contains_key("isError") {
                map.insert("isError".into(), json!(false));
            }
            Value::Object(map)
        }
        other => {
            let text = match &other {
                Value::String(s) => s.clone(),
                v => v.to_string(),
            };
            json!({
                "content": [{"type": "text", "text": text}],
                "structuredContent": other,
                "isError": false,
            })
        }
    }
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b) {
        diff |= x ^ y;
    }
    diff == 0
}

const INSTRUCTIONS: &str = "\
WebMCP controls a real Android browser. Recommended loop:
1. tabs_list / navigate to get to a page.
2. snapshot to see its interactive elements; every element has a ref like e12.
3. click / type_text / select_option with those refs.
4. get_text or snapshot again to confirm the result.
Prefer refs over CSS selectors and never guess a selector you have not seen in a snapshot.
execute_js is powerful but fragile; use it only when no structured tool fits.
Long actions can time out: keep each call short and poll with get_state if needed.";

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::thread;
    use std::time::Duration;

    fn offline() -> Arc<Session> {
        Arc::new(Session::new(
            Arc::new(JobQueue::new(Duration::from_secs(2))),
            Arc::new(Stats::default()),
            "",
        ))
    }

    /// Session whose queue is served by a fake host returning `reply`.
    fn with_host(reply: Value) -> (Arc<Session>, thread::JoinHandle<()>) {
        let queue = Arc::new(JobQueue::new(Duration::from_secs(2)));
        let session = Arc::new(Session::new(queue.clone(), Arc::new(Stats::default()), ""));
        let handle = thread::spawn(move || {
            while let Some(job) = queue.take(Duration::from_secs(1)) {
                queue.complete(job.id, reply.clone());
            }
        });
        (session, handle)
    }

    fn init(s: &Session) {
        s.dispatch(json!({"jsonrpc":"2.0","id":0,"method":"initialize","params":{
            "protocolVersion":"2025-06-18","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}))
            .unwrap();
    }

    #[test]
    fn initialize_echoes_supported_version() {
        let s = offline();
        let out = s
            .dispatch(json!({"jsonrpc":"2.0","id":1,"method":"initialize","params":{
                "protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}))
            .unwrap()
            .unwrap();
        assert_eq!(out["result"]["protocolVersion"], json!("2025-03-26"));
        assert_eq!(
            out["result"]["capabilities"]["tools"]["listChanged"],
            json!(false)
        );
        assert_eq!(out["result"]["serverInfo"]["name"], json!("webmcp"));
    }

    #[test]
    fn initialize_falls_back_for_unknown_version() {
        let s = offline();
        let out = s
            .dispatch(json!({"jsonrpc":"2.0","id":1,"method":"initialize","params":{
                "protocolVersion":"1999-01-01","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}))
            .unwrap()
            .unwrap();
        assert_eq!(out["result"]["protocolVersion"], json!(PROTOCOL_VERSION));
    }

    #[test]
    fn notification_produces_no_response() {
        let s = offline();
        assert!(s
            .dispatch(json!({"jsonrpc":"2.0","method":"notifications/initialized"}))
            .unwrap()
            .is_none());
    }

    #[test]
    fn tools_list_covers_catalog() {
        let s = offline();
        let out = s
            .dispatch(json!({"jsonrpc":"2.0","id":2,"method":"tools/list"}))
            .unwrap()
            .unwrap();
        let tools = out["result"]["tools"].as_array().unwrap();
        assert_eq!(tools.len(), registry::tools().len());
        assert!(tools
            .iter()
            .all(|t| t["inputSchema"]["type"] == json!("object")));
    }

    #[test]
    fn tools_call_requires_initialize() {
        let s = offline();
        let out = s
            .dispatch(
                json!({"jsonrpc":"2.0","id":3,"method":"tools/call","params":{
                "name":"get_state","arguments":{}}}),
            )
            .unwrap()
            .unwrap();
        assert_eq!(out["error"]["code"], json!(SERVER_NOT_INITIALIZED));
    }

    #[test]
    fn unknown_tool_reports_available_names() {
        let s = offline();
        init(&s);
        let out = s
            .dispatch(
                json!({"jsonrpc":"2.0","id":4,"method":"tools/call","params":{
                "name":"teleport","arguments":{}}}),
            )
            .unwrap()
            .unwrap();
        assert_eq!(out["error"]["code"], json!(jsonrpc::INVALID_PARAMS));
        assert!(out["error"]["data"]["available"].as_array().unwrap().len() > 20);
    }

    #[test]
    fn bad_arguments_fail_before_dispatch() {
        let s = offline();
        init(&s);
        let out = s
            .dispatch(
                json!({"jsonrpc":"2.0","id":5,"method":"tools/call","params":{
                "name":"navigate","arguments":{}}}),
            )
            .unwrap()
            .unwrap();
        assert_eq!(out["error"]["code"], json!(jsonrpc::INVALID_PARAMS));
    }

    #[test]
    fn tool_call_reaches_host_and_wraps_result() {
        let (s, host) = with_host(json!({"url":"https://example.com","title":"Example"}));
        init(&s);
        let out = s
            .dispatch(
                json!({"jsonrpc":"2.0","id":6,"method":"tools/call","params":{
                "name":"navigate","arguments":{"url":"https://example.com"}}}),
            )
            .unwrap()
            .unwrap();
        let result = &out["result"];
        assert_eq!(result["isError"], json!(false));
        assert_eq!(result["structuredContent"]["title"], json!("Example"));
        assert!(result["content"][0]["text"]
            .as_str()
            .unwrap()
            .contains("example"));
        s.queue().cancel_all();
        host.join().unwrap();
    }

    #[test]
    fn host_supplied_error_result_is_preserved() {
        let (s, host) = with_host(json!({
            "content": [{"type":"text","text":"no such element"}], "isError": true}));
        init(&s);
        let out = s
            .dispatch(
                json!({"jsonrpc":"2.0","id":7,"method":"tools/call","params":{
                "name":"click","arguments":{"ref":"e99"}}}),
            )
            .unwrap()
            .unwrap();
        assert_eq!(out["result"]["isError"], json!(true));
        assert_eq!(
            out["result"]["content"][0]["text"],
            json!("no such element")
        );
        s.queue().cancel_all();
        host.join().unwrap();
    }

    #[test]
    fn unsupported_method_is_method_not_found() {
        let s = offline();
        let out = s
            .dispatch(json!({"jsonrpc":"2.0","id":8,"method":"sampling/createMessage"}))
            .unwrap()
            .unwrap();
        assert_eq!(out["error"]["code"], json!(METHOD_NOT_FOUND));
    }

    #[test]
    fn token_check_is_exact() {
        let s = Session::new(
            Arc::new(JobQueue::new(Duration::from_secs(1))),
            Arc::new(Stats::default()),
            "abc123",
        );
        assert!(s.check_token(Some("abc123")));
        assert!(!s.check_token(Some("abc124")));
        assert!(!s.check_token(Some("abc12")));
        assert!(!s.check_token(None));
        assert!(Session::new(
            Arc::new(JobQueue::new(Duration::from_secs(1))),
            Arc::new(Stats::default()),
            ""
        )
        .check_token(None));
    }

    #[test]
    fn stats_count_errors() {
        let s = offline();
        let _ = s
            .dispatch(json!({"jsonrpc":"2.0","id":9,"method":"nope"}))
            .unwrap();
        let status = s.status(1, "127.0.0.1");
        assert_eq!(status["errors"], json!(1));
        assert_eq!(status["requests"], json!(1));
    }

    #[test]
    fn notification_inside_batch_shape_is_ok() {
        let s = offline();
        let msgs = jsonrpc::split_batch(json!([
            {"jsonrpc":"2.0","id":1,"method":"ping"},
            {"jsonrpc":"2.0","method":"notifications/initialized"}
        ]))
        .unwrap();
        let (a, b) = (
            s.dispatch(msgs[0].clone()).unwrap(),
            s.dispatch(msgs[1].clone()).unwrap(),
        );
        assert!(a.is_some());
        assert!(b.is_none());
    }

    #[test]
    fn internal_never_panics_on_weird_ids() {
        let s = offline();
        let out = s
            .dispatch(json!({"jsonrpc":"2.0","id":null,"method":"ping"}))
            .unwrap();
        assert!(out.is_none());
    }

    #[test]
    fn id_round_trips_through_dispatch() {
        let s = offline();
        let out = s
            .dispatch(json!({"jsonrpc":"2.0","id":42,"method":"ping"}))
            .unwrap()
            .unwrap();
        assert_eq!(out["id"], json!(42));
    }
}

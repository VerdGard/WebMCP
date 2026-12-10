//! HTTP/1.1 transport.
//!
//! Hand-rolled on `std::net` on purpose: the whole daemon is a loopback JSON
//! endpoint, and pulling in a framework would cost megabytes of APK for features
//! (TLS, routing tables, body extraction, compression) that this server will
//! never use. Supports Content-Length bodies, keep-alive, CORS preflight and
//! chunked responses are not needed because every reply is a complete buffer.

use std::io::{BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU16, Ordering};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::Duration;

use serde_json::{json, Value};

use crate::jsonrpc::{RpcError, PARSE_ERROR};
use crate::server::Session;
use crate::{SERVER_NAME, VERSION};

const MAX_HEADER_BYTES: usize = 16 * 1024;
const MAX_BODY_BYTES: usize = 4 * 1024 * 1024;
const READ_TIMEOUT: Duration = Duration::from_secs(30);
/// Requests per connection before we close it (keeps a stuck client from pinning a thread).
const MAX_KEEPALIVE: u32 = 64;

pub struct HttpRequest {
    pub method: String,
    pub path: String,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl HttpRequest {
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case(name))
            .map(|(_, v)| v.as_str())
    }

    pub fn bearer(&self) -> Option<&str> {
        self.header("authorization")
            .and_then(|v| {
                v.strip_prefix("Bearer ")
                    .or_else(|| v.strip_prefix("bearer "))
            })
            .map(str::trim)
    }
}

pub struct HttpResponse {
    pub status: u16,
    pub reason: &'static str,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl HttpResponse {
    fn new(status: u16, reason: &'static str) -> Self {
        Self {
            status,
            reason,
            headers: Vec::new(),
            body: Vec::new(),
        }
    }

    pub fn json(status: u16, reason: &'static str, value: &Value) -> Self {
        let mut r = Self::new(status, reason);
        r.headers.push((
            "Content-Type".into(),
            "application/json; charset=utf-8".into(),
        ));
        r.body = value.to_string().into_bytes();
        r
    }

    pub fn text(status: u16, reason: &'static str, body: &str, content_type: &str) -> Self {
        let mut r = Self::new(status, reason);
        r.headers.push(("Content-Type".into(), content_type.into()));
        r.body = body.as_bytes().to_vec();
        r
    }

    pub fn empty(status: u16, reason: &'static str) -> Self {
        Self::new(status, reason)
    }
}

/// Shared, atomically-controlled listener handle.
pub struct ServerHandle {
    running: AtomicBool,
    port: AtomicU16,
    bind: Mutex<String>,
    session: Mutex<Option<Arc<Session>>>,
    listener: Mutex<Option<TcpListener>>,
}

impl Default for ServerHandle {
    fn default() -> Self {
        Self::new()
    }
}

impl ServerHandle {
    pub fn new() -> Self {
        Self {
            running: AtomicBool::new(false),
            port: AtomicU16::new(0),
            bind: Mutex::new("127.0.0.1".to_string()),
            session: Mutex::new(None),
            listener: Mutex::new(None),
        }
    }

    pub fn is_running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    pub fn port(&self) -> u16 {
        self.port.load(Ordering::SeqCst)
    }

    pub fn bind_addr(&self) -> String {
        self.bind.lock().unwrap().clone()
    }

    pub fn session(&self) -> Option<Arc<Session>> {
        self.session.lock().unwrap().clone()
    }

    pub fn status_json(&self) -> Value {
        match self.session() {
            Some(s) => {
                let mut st = s.status(self.port(), &self.bind_addr());
                st["running"] = json!(true);
                st
            }
            None => json!({
                "running": false,
                "port": 0,
                "bind": self.bind_addr(),
                "authRequired": false,
                "protocolVersion": crate::PROTOCOL_VERSION,
                "serverInfo": {"name": SERVER_NAME, "version": VERSION},
                "toolCount": crate::registry::tools().len(),
                "uptimeMs": 0,
                "requests": 0,
                "toolCalls": 0,
                "errors": 0,
                "pending": 0,
                "waiting": 0,
                "initialized": false,
            }),
        }
    }

    /// Bind and start accepting. `port == 0` picks a free port.
    pub fn start(
        self: &Arc<Self>,
        port: u16,
        bind: &str,
        session: Arc<Session>,
    ) -> std::io::Result<u16> {
        self.stop();
        let listener = TcpListener::bind((bind, port))?;
        listener.set_nonblocking(false)?;
        let actual = listener.local_addr()?.port();

        *self.bind.lock().unwrap() = bind.to_string();
        self.port.store(actual, Ordering::SeqCst);
        *self.session.lock().unwrap() = Some(session);
        *self.listener.lock().unwrap() = Some(listener.try_clone()?);
        self.running.store(true, Ordering::SeqCst);

        let this = Arc::clone(self);
        thread::Builder::new()
            .name("webmcp-http".into())
            .spawn(move || this.accept_loop(listener))
            .map_err(std::io::Error::other)?;

        Ok(actual)
    }

    pub fn stop(&self) {
        self.running.store(false, Ordering::SeqCst);
        if let Some(listener) = self.listener.lock().unwrap().take() {
            // Unblocks the accept loop.
            let addr = listener.local_addr().ok();
            drop(listener);
            if let Some(addr) = addr {
                let _ = TcpStream::connect_timeout(&addr, Duration::from_millis(200));
            }
        }
        if let Some(session) = self.session.lock().unwrap().take() {
            session.queue().cancel_all();
        }
        self.port.store(0, Ordering::SeqCst);
    }

    fn accept_loop(self: Arc<Self>, listener: TcpListener) {
        for incoming in listener.incoming() {
            if !self.running.load(Ordering::SeqCst) {
                break;
            }
            match incoming {
                Ok(stream) => {
                    let this = Arc::clone(&self);
                    let _ = thread::Builder::new()
                        .name("webmcp-conn".into())
                        .spawn(move || this.serve_connection(stream));
                }
                Err(_) => {
                    if !self.running.load(Ordering::SeqCst) {
                        break;
                    }
                    thread::sleep(Duration::from_millis(50));
                }
            }
        }
    }

    fn serve_connection(&self, stream: TcpStream) {
        let _ = stream.set_read_timeout(Some(READ_TIMEOUT));
        let _ = stream.set_write_timeout(Some(READ_TIMEOUT));
        let _ = stream.set_nodelay(true);
        let mut writer = match stream.try_clone() {
            Ok(s) => s,
            Err(_) => return,
        };
        let mut reader = BufReader::new(stream);

        for _ in 0..MAX_KEEPALIVE {
            let request = match read_request(&mut reader) {
                Ok(Some(r)) => r,
                Ok(None) => break,
                Err(status) => {
                    let resp =
                        HttpResponse::text(status, reason_of(status), "bad request", "text/plain");
                    let _ = write_response(&mut writer, &resp, false);
                    break;
                }
            };
            let keep_alive = wants_keep_alive(&request);
            let (response, close_after) = self.route(&request);
            if write_response(&mut writer, &response, keep_alive && !close_after).is_err() {
                break;
            }
            if !keep_alive || close_after {
                break;
            }
        }
        let _ = writer.flush();
    }

    /// Route one request. Second tuple field forces connection close.
    pub fn route(&self, req: &HttpRequest) -> (HttpResponse, bool) {
        let path = req.path.split('?').next().unwrap_or("/").to_string();

        if req.method == "OPTIONS" {
            let mut resp = HttpResponse::empty(204, "No Content");
            resp.headers
                .push(("Allow".into(), "POST, GET, DELETE, OPTIONS".into()));
            return (resp, false);
        }

        // Health is unauthenticated so monitoring works without the token.
        if path == "/health" && req.method == "GET" {
            let mut status = self.status_json();
            status["ok"] = json!(true);
            return (HttpResponse::json(200, "OK", &status), false);
        }

        let Some(session) = self.session() else {
            return (
                HttpResponse::json(
                    503,
                    "Service Unavailable",
                    &json!({"error": "server not running"}),
                ),
                true,
            );
        };

        if !session.check_token(req.bearer()) {
            let mut resp = HttpResponse::json(
                401,
                "Unauthorized",
                &json!({"error": "missing or invalid bearer token"}),
            );
            resp.headers
                .push(("WWW-Authenticate".into(), "Bearer realm=\"webmcp\"".into()));
            return (resp, false);
        }

        match (req.method.as_str(), path.as_str()) {
            ("GET", "/tools") => {
                let catalog: Value =
                    serde_json::from_str(&crate::tools_document()).unwrap_or(Value::Null);
                (HttpResponse::json(200, "OK", &catalog), false)
            }
            ("GET", "/status") => (HttpResponse::json(200, "OK", &self.status_json()), false),
            ("POST", "/mcp") | ("POST", "/") => self.handle_rpc(&session, req),
            ("GET", "/mcp") | ("GET", "/") => (
                HttpResponse::json(
                    405,
                    "Method Not Allowed",
                    &json!({
                        "error": "this server does not stream (no SSE); POST JSON-RPC to /mcp",
                        "capabilities": {"tools": {"listChanged": false}},
                    }),
                ),
                false,
            ),
            ("DELETE", "/mcp") | ("DELETE", "/") => {
                session.queue().cancel_all();
                (HttpResponse::json(200, "OK", &json!({"ok": true})), false)
            }
            _ => (
                HttpResponse::json(
                    404,
                    "Not Found",
                    &json!({
                        "error": "no such endpoint",
                        "endpoints": ["POST /mcp", "GET /health", "GET /tools", "GET /status"],
                    }),
                ),
                false,
            ),
        }
    }

    fn handle_rpc(&self, session: &Arc<Session>, req: &HttpRequest) -> (HttpResponse, bool) {
        if !req.body.is_empty() {
            let ct = req.header("content-type").unwrap_or("application/json");
            if !ct.contains("json") {
                return (
                    HttpResponse::json(
                        415,
                        "Unsupported Media Type",
                        &json!({"error": "Content-Type must be application/json"}),
                    ),
                    false,
                );
            }
        }

        let payload: Value = match serde_json::from_slice(&req.body) {
            Ok(v) => v,
            Err(e) => {
                let err = RpcError::new(PARSE_ERROR, format!("invalid JSON: {}", e));
                return (
                    HttpResponse::json(
                        400,
                        "Bad Request",
                        &json!({"jsonrpc": "2.0", "id": Value::Null,
                                "error": {"code": err.code, "message": err.message}}),
                    ),
                    false,
                );
            }
        };

        let messages = match crate::jsonrpc::split_batch(payload.clone()) {
            Ok(m) => m,
            Err(err) => {
                let body = json!({"jsonrpc": "2.0", "id": Value::Null,
                                  "error": {"code": err.code, "message": err.message}});
                return (HttpResponse::json(400, "Bad Request", &body), false);
            }
        };

        let mut responses = Vec::with_capacity(messages.len());
        let mut saw_request = false;
        for msg in messages {
            match session.dispatch(msg) {
                Ok(Some(resp)) => {
                    saw_request = true;
                    responses.push(resp);
                }
                Ok(None) => {}
                Err(err) => {
                    saw_request = true;
                    responses.push(crate::jsonrpc::error(&None, &err));
                }
            }
        }

        let mut resp = if !saw_request {
            // Only notifications: MCP wants 202 with no body.
            HttpResponse::empty(202, "Accepted")
        } else if payload.is_array() {
            HttpResponse::json(200, "OK", &Value::Array(responses))
        } else {
            HttpResponse::json(200, "OK", &responses.remove(0))
        };

        // Stateless server, but a stable session header keeps clients happy.
        resp.headers
            .push(("Mcp-Session-Id".into(), format!("webmcp-{}", local_pid())));
        resp.headers.push((
            "MCP-Protocol-Version".into(),
            crate::PROTOCOL_VERSION.into(),
        ));
        (resp, false)
    }
}

fn local_pid() -> u32 {
    std::process::id()
}

fn reason_of(status: u16) -> &'static str {
    match status {
        400 => "Bad Request",
        413 => "Payload Too Large",
        431 => "Request Header Fields Too Large",
        _ => "Bad Request",
    }
}

fn wants_keep_alive(req: &HttpRequest) -> bool {
    match req.header("connection") {
        Some(v) => !v.eq_ignore_ascii_case("close"),
        None => true,
    }
}

fn read_request(reader: &mut BufReader<TcpStream>) -> Result<Option<HttpRequest>, u16> {
    let mut line = String::new();
    let n = reader.read_line(&mut line).map_err(|_| 400u16)?;
    if n == 0 {
        return Ok(None);
    }
    let line = line.trim_end_matches(['\r', '\n']);
    if line.is_empty() {
        return Ok(None);
    }
    let mut parts = line.split_whitespace();
    let method = parts.next().ok_or(400u16)?.to_string();
    let path = parts.next().ok_or(400u16)?.to_string();
    let version = parts.next().unwrap_or("HTTP/1.1");
    if !version.starts_with("HTTP/1.") {
        return Err(400);
    }

    let mut headers = Vec::new();
    let mut header_bytes = 0usize;
    loop {
        let mut h = String::new();
        let read = reader.read_line(&mut h).map_err(|_| 400u16)?;
        if read == 0 {
            return Err(400);
        }
        header_bytes += read;
        if header_bytes > MAX_HEADER_BYTES {
            return Err(431);
        }
        let h = h.trim_end_matches(['\r', '\n']);
        if h.is_empty() {
            break;
        }
        if let Some((k, v)) = h.split_once(':') {
            headers.push((k.trim().to_string(), v.trim().to_string()));
        }
    }

    let mut req = HttpRequest {
        method,
        path,
        headers,
        body: Vec::new(),
    };

    if let Some(len) = req.header("content-length") {
        let len: usize = len.parse().map_err(|_| 400u16)?;
        if len > MAX_BODY_BYTES {
            return Err(413);
        }
        let mut body = vec![0u8; len];
        reader.read_exact(&mut body).map_err(|_| 400u16)?;
        req.body = body;
    } else if req
        .header("transfer-encoding")
        .map(|v| v.to_ascii_lowercase().contains("chunked"))
        .unwrap_or(false)
    {
        return Err(400);
    }

    Ok(Some(req))
}

fn write_response(
    writer: &mut TcpStream,
    resp: &HttpResponse,
    keep_alive: bool,
) -> std::io::Result<()> {
    let mut out = Vec::with_capacity(256 + resp.body.len());
    out.extend_from_slice(format!("HTTP/1.1 {} {}\r\n", resp.status, resp.reason).as_bytes());
    let mut wrote_len = false;
    for (k, v) in &resp.headers {
        out.extend_from_slice(format!("{}: {}\r\n", k, v).as_bytes());
        if k.eq_ignore_ascii_case("content-length") {
            wrote_len = true;
        }
    }
    if !wrote_len {
        out.extend_from_slice(format!("Content-Length: {}\r\n", resp.body.len()).as_bytes());
    }
    out.extend_from_slice(b"Connection: ");
    out.extend_from_slice(if keep_alive { b"keep-alive" } else { b"close" });
    out.extend_from_slice(b"\r\n");
    out.extend_from_slice(b"Access-Control-Allow-Origin: *\r\n");
    out.extend_from_slice(b"Access-Control-Allow-Methods: POST, GET, DELETE, OPTIONS\r\n");
    out.extend_from_slice(
        b"Access-Control-Allow-Headers: Content-Type, Authorization, Mcp-Session-Id, MCP-Protocol-Version\r\n",
    );
    out.extend_from_slice(b"Access-Control-Expose-Headers: Mcp-Session-Id\r\n");
    out.extend_from_slice(if keep_alive {
        b"Access-Control-Max-Age: 86400\r\n"
    } else {
        b"\r\n"
    });
    out.extend_from_slice(b"\r\n");
    out.extend_from_slice(&resp.body);
    writer.write_all(&out)?;
    writer.flush()
}

/// Test helper: build a handle without binding a socket.
pub fn test_route(
    handle: &Arc<ServerHandle>,
    method: &str,
    path: &str,
    body: &[u8],
    token: Option<&str>,
) -> (u16, String) {
    let mut headers = vec![("Content-Type".to_string(), "application/json".to_string())];
    if let Some(t) = token {
        headers.push(("Authorization".to_string(), format!("Bearer {}", t)));
    }
    let req = HttpRequest {
        method: method.to_string(),
        path: path.to_string(),
        headers,
        body: body.to_vec(),
    };
    let (resp, _) = handle.route(&req);
    (resp.status, String::from_utf8_lossy(&resp.body).to_string())
}

/// Parse a raw request buffer. Exposed for tests.
pub fn parse_raw(buf: &[u8]) -> Result<Option<HttpRequest>, u16> {
    let mut cursor = std::io::Cursor::new(buf.to_vec());
    // Reuse the same logic through an in-memory TcpStream is impossible; duplicate
    // the minimal parse instead.
    let text = String::from_utf8_lossy(&cursor.get_ref()[..]).to_string();
    let mut lines = text.split("\r\n");
    let first = lines.next().unwrap_or("");
    if first.is_empty() {
        return Ok(None);
    }
    let mut parts = first.split_whitespace();
    let method = parts.next().ok_or(400u16)?.to_string();
    let path = parts.next().ok_or(400u16)?.to_string();
    let mut headers = Vec::new();
    let mut consumed = first.len() + 2;
    for line in lines {
        consumed += line.len() + 2;
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            headers.push((k.trim().to_string(), v.trim().to_string()));
        }
    }
    let body = buf.get(consumed..).unwrap_or(&[]).to_vec();
    let _ = &mut cursor;
    Ok(Some(HttpRequest {
        method,
        path,
        headers,
        body,
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::queue::JobQueue;
    use crate::server::{Session, Stats};
    use std::sync::atomic::AtomicU64;

    fn handle_with(token: &str) -> Arc<ServerHandle> {
        let h = Arc::new(ServerHandle::new());
        let session = Arc::new(Session::new(
            Arc::new(JobQueue::new(Duration::from_millis(300))),
            Arc::new(Stats::default()),
            token,
        ));
        *h.session.lock().unwrap() = Some(session);
        h.running.store(true, Ordering::SeqCst);
        h.port.store(18931, Ordering::SeqCst);
        h
    }

    #[test]
    fn health_is_open_even_with_token() {
        let h = handle_with("secret");
        let (status, body) = test_route(&h, "GET", "/health", b"", None);
        assert_eq!(status, 200);
        assert!(body.contains("\"ok\":true"));
    }

    #[test]
    fn rpc_requires_token_when_configured() {
        let h = handle_with("secret");
        let (status, _) = test_route(
            &h,
            "POST",
            "/mcp",
            br#"{"jsonrpc":"2.0","id":1,"method":"ping"}"#,
            None,
        );
        assert_eq!(status, 401);
        let (status, body) = test_route(
            &h,
            "POST",
            "/mcp",
            br#"{"jsonrpc":"2.0","id":1,"method":"ping"}"#,
            Some("secret"),
        );
        assert_eq!(status, 200);
        assert!(body.contains("\"result\":{}"));
    }

    #[test]
    fn parse_error_returns_400() {
        let h = handle_with("");
        let (status, body) = test_route(&h, "POST", "/mcp", b"{oops", None);
        assert_eq!(status, 400);
        assert!(body.contains("-32700"));
    }

    #[test]
    fn notification_returns_202() {
        let h = handle_with("");
        let (status, body) = test_route(
            &h,
            "POST",
            "/mcp",
            br#"{"jsonrpc":"2.0","method":"notifications/initialized"}"#,
            None,
        );
        assert_eq!(status, 202);
        assert!(body.is_empty());
    }

    #[test]
    fn batch_returns_array() {
        let h = handle_with("");
        let (status, body) = test_route(
            &h,
            "POST",
            "/",
            br#"[{"jsonrpc":"2.0","id":1,"method":"ping"},{"jsonrpc":"2.0","id":2,"method":"ping"}]"#,
            None,
        );
        assert_eq!(status, 200);
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(v.as_array().unwrap().len(), 2);
    }

    #[test]
    fn get_mcp_is_not_allowed() {
        let h = handle_with("");
        let (status, body) = test_route(&h, "GET", "/mcp", b"", None);
        assert_eq!(status, 405);
        assert!(body.contains("does not stream"));
    }

    #[test]
    fn unknown_path_404() {
        let h = handle_with("");
        let (status, _) = test_route(&h, "GET", "/nope", b"", None);
        assert_eq!(status, 404);
    }

    #[test]
    fn tools_endpoint_matches_catalog_size() {
        let h = handle_with("");
        let (status, body) = test_route(&h, "GET", "/tools", b"", None);
        assert_eq!(status, 200);
        let v: Value = serde_json::from_str(&body).unwrap();
        assert_eq!(
            v["tools"].as_array().unwrap().len(),
            crate::registry::tools().len()
        );
    }

    #[test]
    fn wrong_content_type_rejected() {
        let h = handle_with("");
        let req = HttpRequest {
            method: "POST".into(),
            path: "/mcp".into(),
            headers: vec![("Content-Type".into(), "text/plain".into())],
            body: br#"{"jsonrpc":"2.0","id":1,"method":"ping"}"#.to_vec(),
        };
        let (resp, _) = h.route(&req);
        assert_eq!(resp.status, 415);
    }

    #[test]
    fn raw_parser_reads_body() {
        let raw =
            b"POST /mcp HTTP/1.1\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}";
        let req = parse_raw(raw).unwrap().unwrap();
        assert_eq!(req.method, "POST");
        assert_eq!(req.path, "/mcp");
        assert_eq!(req.body, b"{}".to_vec());
    }

    #[test]
    fn bearer_parsing() {
        let req = HttpRequest {
            method: "POST".into(),
            path: "/mcp".into(),
            headers: vec![("Authorization".into(), "Bearer abc".into())],
            body: vec![],
        };
        assert_eq!(req.bearer(), Some("abc"));
    }

    #[test]
    fn real_socket_round_trip() {
        let h = Arc::new(ServerHandle::new());
        let session = Arc::new(Session::new(
            Arc::new(JobQueue::new(Duration::from_millis(200))),
            Arc::new(Stats::default()),
            "",
        ));
        let port = h.start(0, "127.0.0.1", session).expect("bind");
        assert!(port > 0);

        let body = br#"{"jsonrpc":"2.0","id":1,"method":"ping"}"#;
        let mut stream = TcpStream::connect(("127.0.0.1", port)).unwrap();
        let head = format!(
            "POST /mcp HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            body.len()
        );
        stream.write_all(head.as_bytes()).unwrap();
        stream.write_all(body).unwrap();
        let mut buf = String::new();
        stream.read_to_string(&mut buf).unwrap();
        assert!(buf.starts_with("HTTP/1.1 200"), "got: {}", buf);
        assert!(buf.contains("\"result\":{}"));
        h.stop();
        assert!(!h.is_running());
        let _ = AtomicU64::new(0);
    }
}

//! Minimal, strict JSON-RPC 2.0 layer.
//!
//! Only what MCP needs: single requests, notifications, batch arrays, and the
//! spec-mandated error codes plus the few extra codes MCP defines.

use serde_json::{json, Map, Value};

pub const PARSE_ERROR: i64 = -32700;
pub const INVALID_REQUEST: i64 = -32600;
pub const METHOD_NOT_FOUND: i64 = -32601;
pub const INVALID_PARAMS: i64 = -32602;
pub const INTERNAL_ERROR: i64 = -32603;
/// MCP: the tool exists but the host failed to run it.
pub const TOOL_FAILED: i64 = -32000;
/// MCP: the client must finish `initialize` first.
pub const SERVER_NOT_INITIALIZED: i64 = -32002;

#[derive(Debug, Clone, PartialEq)]
pub enum Id {
    Num(i64),
    Str(String),
    Null,
}

impl Id {
    pub fn to_json(&self) -> Value {
        match self {
            Id::Num(n) => json!(n),
            Id::Str(s) => json!(s),
            Id::Null => Value::Null,
        }
    }
}

#[derive(Debug, Clone)]
pub struct Request {
    pub id: Option<Id>,
    pub method: String,
    pub params: Value,
}

impl Request {
    pub fn is_notification(&self) -> bool {
        self.id.is_none()
    }

    /// `params.name` for the MCP methods that carry a name.
    pub fn param_str(&self, key: &str) -> Option<&str> {
        self.params.get(key).and_then(Value::as_str)
    }

    pub fn param_obj(&self, key: &str) -> Option<&Map<String, Value>> {
        self.params.get(key).and_then(Value::as_object)
    }
}

#[derive(Debug)]
pub struct RpcError {
    pub code: i64,
    pub message: String,
    pub data: Option<Value>,
}

impl RpcError {
    pub fn new(code: i64, message: impl Into<String>) -> Self {
        Self {
            code,
            message: message.into(),
            data: None,
        }
    }

    pub fn with_data(mut self, data: Value) -> Self {
        self.data = Some(data);
        self
    }

    pub fn invalid_params(message: impl Into<String>) -> Self {
        Self::new(INVALID_PARAMS, message)
    }

    pub fn to_json(&self) -> Value {
        let mut err = json!({"code": self.code, "message": self.message});
        if let Some(data) = &self.data {
            err["data"] = data.clone();
        }
        json!({"jsonrpc": "2.0", "id": Value::Null, "error": err})
    }
}

impl std::fmt::Display for RpcError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{} ({})", self.message, self.code)
    }
}

/// Parse one JSON-RPC message. `Ok(None)` means "valid notification".
pub fn parse(value: Value) -> Result<Request, RpcError> {
    let obj = value
        .as_object()
        .ok_or_else(|| RpcError::new(INVALID_REQUEST, "request must be a JSON object"))?;

    if obj.get("jsonrpc").and_then(Value::as_str) != Some("2.0") {
        return Err(RpcError::new(
            INVALID_REQUEST,
            "jsonrpc must be exactly \"2.0\"",
        ));
    }
    let method = obj
        .get("method")
        .and_then(Value::as_str)
        .ok_or_else(|| RpcError::new(INVALID_REQUEST, "method must be a string"))?
        .to_string();

    let id = match obj.get("id") {
        None | Some(Value::Null) => None,
        Some(Value::Number(n)) => match n.as_i64() {
            Some(v) => Some(Id::Num(v)),
            None => {
                return Err(RpcError::new(
                    INVALID_REQUEST,
                    "id must be an integer or a string",
                ))
            }
        },
        Some(Value::String(s)) => Some(Id::Str(s.clone())),
        Some(_) => {
            return Err(RpcError::new(
                INVALID_REQUEST,
                "id must be an integer, string or null",
            ))
        }
    };

    let params = match obj.get("params") {
        None => json!({}),
        Some(Value::Object(_)) => obj["params"].clone(),
        // Positional params are legal JSON-RPC but MCP never uses them; treat as
        // empty rather than failing the batch on a technically valid request.
        Some(Value::Array(_)) => json!({}),
        Some(_) => {
            return Err(RpcError::new(
                INVALID_PARAMS,
                "params must be an object or an array",
            ))
        }
    };

    Ok(Request { id, method, params })
}

pub fn success(id: &Option<Id>, result: Value) -> Value {
    json!({
        "jsonrpc": "2.0",
        "id": id.as_ref().map(Id::to_json).unwrap_or(Value::Null),
        "result": result,
    })
}

pub fn error(id: &Option<Id>, err: &RpcError) -> Value {
    let mut out = json!({"jsonrpc": "2.0", "id": Value::Null, "error": Value::Null});
    out["id"] = id.as_ref().map(Id::to_json).unwrap_or(Value::Null);
    out["error"] = json!({"code": err.code, "message": err.message});
    if let Some(data) = &err.data {
        out["error"]["data"] = data.clone();
    }
    out
}

/// Split a body into individual messages. Returns a single message for a normal
/// body, or `Value::Array` members for a batch.
pub fn split_batch(value: Value) -> Result<Vec<Value>, RpcError> {
    match value {
        Value::Array(items) => {
            if items.is_empty() {
                Err(RpcError::new(INVALID_REQUEST, "batch must not be empty"))
            } else {
                Ok(items)
            }
        }
        other => Ok(vec![other]),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_request_with_numeric_id() {
        let req = parse(json!({"jsonrpc":"2.0","id":7,"method":"ping"})).unwrap();
        assert_eq!(req.id, Some(Id::Num(7)));
        assert_eq!(req.method, "ping");
        assert!(!req.is_notification());
    }

    #[test]
    fn notification_has_no_id() {
        let req = parse(json!({"jsonrpc":"2.0","method":"notifications/initialized"})).unwrap();
        assert!(req.is_notification());
    }

    #[test]
    fn string_ids_round_trip() {
        let req = parse(json!({"jsonrpc":"2.0","id":"abc","method":"ping"})).unwrap();
        let out = success(&req.id, json!({}));
        assert_eq!(out["id"], json!("abc"));
    }

    #[test]
    fn rejects_bad_version() {
        let err = parse(json!({"jsonrpc":"1.0","id":1,"method":"ping"})).unwrap_err();
        assert_eq!(err.code, INVALID_REQUEST);
    }

    #[test]
    fn rejects_float_ids() {
        let err = parse(json!({"jsonrpc":"2.0","id":1.5,"method":"ping"})).unwrap_err();
        assert_eq!(err.code, INVALID_REQUEST);
    }

    #[test]
    fn batch_split() {
        let msgs = split_batch(json!([{"jsonrpc":"2.0","id":1,"method":"ping"}])).unwrap();
        assert_eq!(msgs.len(), 1);
        assert!(split_batch(json!([])).is_err());
    }

    #[test]
    fn error_shape_matches_spec() {
        let out = error(&Some(Id::Num(1)), &RpcError::new(METHOD_NOT_FOUND, "nope"));
        assert_eq!(out["error"]["code"], json!(METHOD_NOT_FOUND));
        assert_eq!(out["id"], json!(1));
    }
}

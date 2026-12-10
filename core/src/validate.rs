//! Argument validation against a tool's `inputSchema`.
//!
//! Deliberately small: the schema dialect used by the catalog is a subset of
//! JSON Schema (object/string/integer/boolean/array/enum + required). Anything
//! richer would be a lie, because no validated schema here uses it.

use crate::jsonrpc::RpcError;
use serde_json::{Map, Value};

use crate::registry::Tool;

/// Validate `args` against `tool`. Returns the normalised argument map.
pub fn check_arguments(tool: &Tool, args: Option<&Value>) -> Result<Map<String, Value>, RpcError> {
    let empty = Map::new();
    let args = match args {
        None | Some(Value::Null) => &empty,
        Some(Value::Object(m)) => m,
        Some(_) => {
            return Err(RpcError::invalid_params("arguments must be a JSON object"));
        }
    };

    let schema = &tool.schema;
    let props = schema.get("properties").and_then(Value::as_object);
    let allow_extra = schema
        .get("additionalProperties")
        .and_then(Value::as_bool)
        .unwrap_or(true);

    if let Some(required) = schema.get("required").and_then(Value::as_array) {
        for key in required.iter().filter_map(Value::as_str) {
            if args.get(key).map(Value::is_null).unwrap_or(true) {
                return Err(RpcError::invalid_params(format!(
                    "{}: missing required argument \"{}\"",
                    tool.name, key
                )));
            }
        }
    }

    let mut out = Map::with_capacity(args.len());
    for (key, value) in args {
        let Some(prop) = props.and_then(|p| p.get(key)) else {
            if !allow_extra {
                return Err(RpcError::invalid_params(format!(
                    "{}: unknown argument \"{}\"",
                    tool.name, key
                )));
            }
            out.insert(key.clone(), value.clone());
            continue;
        };
        out.insert(key.clone(), check_value(tool.name, key, prop, value)?);
    }
    Ok(out)
}

fn check_value(tool: &str, key: &str, prop: &Value, value: &Value) -> Result<Value, RpcError> {
    if value.is_null() {
        return Ok(Value::Null);
    }
    let expected = prop.get("type").and_then(Value::as_str).unwrap_or("any");
    let ok = match expected {
        "string" => value.is_string(),
        "boolean" => value.is_boolean(),
        "integer" => value.as_i64().is_some() || value.as_u64().is_some(),
        "number" => value.is_number(),
        "array" => value.is_array(),
        "object" => value.is_object(),
        _ => true,
    };
    if !ok {
        return Err(RpcError::invalid_params(format!(
            "{}: argument \"{}\" must be of type {}",
            tool, key, expected
        )));
    }

    if let (Some(values), Value::String(v)) = (prop.get("enum").and_then(Value::as_array), value) {
        let allowed: Vec<&str> = values.iter().filter_map(Value::as_str).collect();
        if !allowed.contains(&v.as_str()) {
            return Err(RpcError::invalid_params(format!(
                "{}: argument \"{}\" must be one of [{}]",
                tool,
                key,
                allowed.join(", ")
            )));
        }
    }

    if let Some(n) = value.as_i64() {
        if let Some(min) = prop.get("minimum").and_then(Value::as_i64) {
            if n < min {
                return Err(RpcError::invalid_params(format!(
                    "{}: argument \"{}\" must be >= {}",
                    tool, key, min
                )));
            }
        }
        if let Some(max) = prop.get("maximum").and_then(Value::as_i64) {
            if n > max {
                return Err(RpcError::invalid_params(format!(
                    "{}: argument \"{}\" must be <= {}",
                    tool, key, max
                )));
            }
        }
    }

    if let (Some(items), Value::Array(arr)) = (prop.get("items"), value) {
        for (idx, item) in arr.iter().enumerate() {
            if items.get("type").and_then(Value::as_str) == Some("string") && !item.is_string() {
                return Err(RpcError::invalid_params(format!(
                    "{}: argument \"{}\"[{}] must be a string",
                    tool, key, idx
                )));
            }
        }
    }

    Ok(value.clone())
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn tool(name: &str) -> &'static Tool {
        crate::registry::find(name).expect("tool exists")
    }

    #[test]
    fn accepts_minimal_required_args() {
        let args = json!({"url": "https://example.com"});
        let out = check_arguments(tool("navigate"), Some(&args)).unwrap();
        assert_eq!(out["url"], json!("https://example.com"));
    }

    #[test]
    fn rejects_missing_required() {
        let err = check_arguments(tool("navigate"), None).unwrap_err();
        assert_eq!(err.code, crate::jsonrpc::INVALID_PARAMS);
        assert!(err.message.contains("url"));
    }

    #[test]
    fn rejects_unknown_argument() {
        let args = json!({"url": "x", "bogus": 1});
        let err = check_arguments(tool("navigate"), Some(&args)).unwrap_err();
        assert!(err.message.contains("bogus"));
    }

    #[test]
    fn rejects_bad_enum() {
        let args = json!({"condition": "planet"});
        let err = check_arguments(tool("wait_for"), Some(&args)).unwrap_err();
        assert!(err.message.contains("must be one of"));
    }

    #[test]
    fn rejects_out_of_range_integer() {
        let args = json!({"format": "text", "maxChars": 5});
        let err = check_arguments(tool("get_text"), Some(&args)).unwrap_err();
        assert!(err.message.contains(">= 100"));
    }

    #[test]
    fn rejects_wrong_type() {
        let args = json!({"text": 12});
        let err = check_arguments(tool("find_in_page"), Some(&args)).unwrap_err();
        assert!(err.message.contains("must be of type string"));
    }

    #[test]
    fn array_item_type_checked() {
        let args = json!({"targets": ["cache", 5]});
        let err = check_arguments(tool("clear_data"), Some(&args)).unwrap_err();
        assert!(err.message.contains("[1]"));
    }

    #[test]
    fn settings_patch_allows_free_form_object() {
        let args = json!({"patch": {"nightMode": true, "textZoom": 140}});
        check_arguments(tool("settings_set"), Some(&args)).unwrap();
    }

    #[test]
    fn every_catalog_schema_is_valid_json_schema_subset() {
        for t in crate::registry::tools() {
            assert_eq!(t.schema["type"], json!("object"), "{} schema type", t.name);
            let props = t.schema["properties"]
                .as_object()
                .unwrap_or_else(|| panic!("{} has no properties object", t.name));
            if let Some(req) = t.schema["required"].as_array() {
                for r in req {
                    let name = r.as_str().expect("required entries are strings");
                    assert!(
                        props.contains_key(name),
                        "{} requires unknown property {}",
                        t.name,
                        name
                    );
                }
            }
            for (key, prop) in props {
                assert!(
                    prop.get("type").is_some() || prop.get("description").is_some(),
                    "{}.{} has no type",
                    t.name,
                    key
                );
            }
        }
    }
}

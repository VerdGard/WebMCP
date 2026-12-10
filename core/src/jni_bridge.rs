//! JNI surface for the Android host.
//!
//! Six static functions, all returning strings/booleans so that no complex object
//! crosses the boundary. Mirrors `com.webmcp.browser.mcp.McpNative` and
//! `docs/CONTRACT.md` §3.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use jni::objects::{JClass, JString};
use jni::sys::{jboolean, jint, jlong, jstring, JNI_TRUE};
use jni::JNIEnv;
use serde_json::{json, Value};

use crate::http::ServerHandle;
use crate::queue::JobQueue;
use crate::server::{Session, Stats};

struct State {
    handle: Arc<ServerHandle>,
    queue: Mutex<Option<Arc<JobQueue>>>,
    bind: Mutex<String>,
    token: Mutex<String>,
}

fn state() -> &'static State {
    static STATE: OnceLock<State> = OnceLock::new();
    STATE.get_or_init(|| State {
        handle: Arc::new(ServerHandle::new()),
        queue: Mutex::new(None),
        bind: Mutex::new("127.0.0.1".to_string()),
        token: Mutex::new(String::new()),
    })
}

fn to_jstring(env: &mut JNIEnv, text: String) -> jstring {
    match env.new_string(text) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

fn read_java_string(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(|js| js.into()).unwrap_or_default()
}

/// Run `f`, converting a panic into an error string so the JVM never sees an abort.
fn guarded<F: FnOnce() -> String>(f: F) -> String {
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(s) => s,
        Err(payload) => {
            let msg = payload
                .downcast_ref::<&str>()
                .map(|s| s.to_string())
                .or_else(|| payload.downcast_ref::<String>().cloned())
                .unwrap_or_else(|| "panic".to_string());
            json!({"running": false, "error": format!("core panic: {}", msg)}).to_string()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativeVersion(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&mut env, crate::VERSION.to_string())
}

#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativeStart(
    mut env: JNIEnv,
    _class: JClass,
    port: jint,
    token: JString,
    bind: JString,
) -> jstring {
    let token = read_java_string(&mut env, &token);
    let bind = {
        let b = read_java_string(&mut env, &bind);
        if b.is_empty() {
            "127.0.0.1".to_string()
        } else {
            b
        }
    };
    let port = u16::try_from(port).unwrap_or(0);

    let out = guarded(|| {
        let st = state();
        *st.bind.lock().unwrap() = bind.clone();
        *st.token.lock().unwrap() = token.clone();
        let queue = Arc::new(JobQueue::new(Duration::from_secs(60)));
        let session = Arc::new(Session::new(
            Arc::clone(&queue),
            Arc::new(Stats::default()),
            token,
        ));
        match st.handle.start(port, &bind, session) {
            Ok(actual) => {
                *st.queue.lock().unwrap() = Some(queue);
                json!({"running": true, "port": actual, "bind": bind}).to_string()
            }
            Err(e) => json!({
                "running": false,
                "error": format!("bind {}:{} failed: {}", bind, port, e),
            })
            .to_string(),
        }
    });
    to_jstring(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativeStop(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let out = guarded(|| {
        let st = state();
        st.handle.stop();
        if let Some(q) = st.queue.lock().unwrap().take() {
            q.cancel_all();
        }
        json!({"running": false}).to_string()
    });
    to_jstring(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativeStatus(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    let out = guarded(|| {
        let st = state();
        let mut status = st.handle.status_json();
        status["bind"] = json!(st.bind.lock().unwrap().clone());
        status["authRequired"] = json!(!st.token.lock().unwrap().is_empty());
        status.to_string()
    });
    to_jstring(&mut env, out)
}

/// Block for up to `timeout_ms` waiting for a tool call. Empty string = no job.
#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativePoll(
    mut env: JNIEnv,
    _class: JClass,
    timeout_ms: jlong,
) -> jstring {
    let queue = { state().queue.lock().unwrap().clone() };
    let Some(queue) = queue else {
        return to_jstring(&mut env, String::new());
    };
    let wait = Duration::from_millis(timeout_ms.clamp(0, 30_000) as u64);
    let out = match queue.take(wait) {
        Some(job) => job.to_json().to_string(),
        None => String::new(),
    };
    to_jstring(&mut env, out)
}

#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativeComplete(
    mut env: JNIEnv,
    _class: JClass,
    id: jlong,
    result_json: JString,
) -> jboolean {
    let payload = read_java_string(&mut env, &result_json);
    let queue = { state().queue.lock().unwrap().clone() };
    let Some(queue) = queue else {
        return 0;
    };
    let value: Value = serde_json::from_str(&payload).unwrap_or_else(|e| {
        json!({"content": [{"type": "text", "text": format!("host returned invalid JSON: {}", e)}],
               "isError": true})
    });
    if queue.complete(id, value) {
        JNI_TRUE
    } else {
        0
    }
}

#[no_mangle]
pub extern "system" fn Java_com_webmcp_browser_mcp_McpNative_nativeToolsJson(
    mut env: JNIEnv,
    _class: JClass,
) -> jstring {
    to_jstring(&mut env, crate::tools_document())
}

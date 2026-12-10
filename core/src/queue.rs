//! Hand-off queue between the HTTP transport and the browser host.
//!
//! A `tools/call` request parks its HTTP thread on a channel; the host (Kotlin on
//! Android, a stub in tests) pops the job, runs it, and pushes the result back.
//! Nothing in the transport thread touches Android APIs, which keeps the JNI
//! surface down to six plain functions.

use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Condvar, Mutex};
use std::time::{Duration, Instant};

use crate::jsonrpc::{RpcError, TOOL_FAILED};

#[derive(Debug, Clone)]
pub struct Job {
    pub id: i64,
    pub tool: String,
    pub arguments: Value,
}

impl Job {
    pub fn to_json(&self) -> Value {
        json!({"id": self.id, "tool": self.tool, "arguments": self.arguments})
    }
}

struct Inner {
    pending: Vec<Job>,
    /// id -> result channel
    waiting: HashMap<i64, std::sync::mpsc::Sender<Value>>,
    cancelled: bool,
}

pub struct JobQueue {
    inner: Mutex<Inner>,
    signal: Condvar,
    next_id: AtomicI64,
    default_timeout: Mutex<Duration>,
    waiting_count: AtomicU64,
    abandoned: AtomicU64,
    closed: AtomicBool,
}

impl JobQueue {
    pub fn new(timeout: Duration) -> Self {
        Self {
            inner: Mutex::new(Inner {
                pending: Vec::new(),
                waiting: HashMap::new(),
                cancelled: false,
            }),
            signal: Condvar::new(),
            next_id: AtomicI64::new(1),
            default_timeout: Mutex::new(timeout),
            waiting_count: AtomicU64::new(0),
            abandoned: AtomicU64::new(0),
            closed: AtomicBool::new(false),
        }
    }

    pub fn set_timeout(&self, timeout: Duration) {
        *self.default_timeout.lock().unwrap() = timeout;
    }

    pub fn timeout(&self) -> Duration {
        *self.default_timeout.lock().unwrap()
    }

    /// Enqueue a tool call and block until the host answers or the timeout fires.
    pub fn submit(&self, tool: &str, arguments: Value) -> Result<Value, RpcError> {
        if self.closed.load(Ordering::SeqCst) {
            return Err(RpcError::new(TOOL_FAILED, "browser host is shutting down"));
        }
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        let (tx, rx) = std::sync::mpsc::channel();
        {
            let mut guard = self.inner.lock().unwrap();
            guard.waiting.insert(id, tx);
            guard.pending.push(Job {
                id,
                tool: tool.to_string(),
                arguments,
            });
        }
        self.signal.notify_all();
        self.waiting_count.fetch_add(1, Ordering::SeqCst);

        let timeout = self.timeout();
        let result = rx.recv_timeout(timeout);
        self.waiting_count.fetch_sub(1, Ordering::SeqCst);

        // Always clean up: the host may answer after we gave up.
        {
            let mut guard = self.inner.lock().unwrap();
            guard.waiting.remove(&id);
            guard.pending.retain(|j| j.id != id);
        }

        match result {
            Ok(value) => Ok(value),
            Err(_) => {
                self.abandoned.fetch_add(1, Ordering::SeqCst);
                Err(RpcError::new(
                    TOOL_FAILED,
                    format!(
                        "tool \"{}\" did not finish within {}s (is the app in the foreground?)",
                        tool,
                        timeout.as_secs()
                    ),
                ))
            }
        }
    }

    /// Block until a job is queued or the deadline passes. Used by the host poller.
    pub fn take(&self, timeout: Duration) -> Option<Job> {
        let deadline = Instant::now() + timeout;
        let mut guard = self.inner.lock().unwrap();
        loop {
            if let Some(job) = guard.pending.first().cloned() {
                guard.pending.remove(0);
                return Some(job);
            }
            if guard.cancelled {
                return None;
            }
            let now = Instant::now();
            if now >= deadline {
                return None;
            }
            let (g, _) = self.signal.wait_timeout(guard, deadline - now).unwrap();
            guard = g;
        }
    }

    /// Deliver a result produced by the host. Returns false if nobody is waiting.
    pub fn complete(&self, id: i64, value: Value) -> bool {
        let sender = {
            let guard = self.inner.lock().unwrap();
            guard.waiting.get(&id).cloned()
        };
        match sender {
            Some(tx) => tx.send(value).is_ok(),
            None => false,
        }
    }

    /// Wake every parked caller so shutdown is not blocked by a stuck host.
    pub fn cancel_all(&self) {
        self.closed.store(true, Ordering::SeqCst);
        let mut guard = self.inner.lock().unwrap();
        guard.cancelled = true;
        guard.pending.clear();
        drop(guard);
        self.signal.notify_all();
    }

    /// True after `cancel_all`; hosts should stop polling.
    pub fn is_closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    pub fn pending_len(&self) -> usize {
        self.inner.lock().unwrap().pending.len()
    }

    pub fn waiting_len(&self) -> u64 {
        self.waiting_count.load(Ordering::SeqCst)
    }

    pub fn abandoned(&self) -> u64 {
        self.abandoned.load(Ordering::SeqCst)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;
    use std::thread;

    #[test]
    fn submit_and_complete_round_trip() {
        let q = std::sync::Arc::new(JobQueue::new(Duration::from_secs(5)));
        let consumer = q.clone();
        let host = thread::spawn(move || {
            let job = consumer.take(Duration::from_secs(2)).expect("job");
            assert_eq!(job.tool, "navigate");
            assert_eq!(job.arguments["url"], json!("https://example.com"));
            consumer.complete(job.id, json!({"content": [], "isError": false}));
        });
        let value = q
            .submit("navigate", json!({"url": "https://example.com"}))
            .unwrap();
        assert_eq!(value["isError"], json!(false));
        host.join().unwrap();
    }

    #[test]
    fn timeout_reports_tool_failure() {
        let q = JobQueue::new(Duration::from_millis(50));
        let err = q.submit("navigate", json!({})).unwrap_err();
        assert_eq!(err.code, TOOL_FAILED);
        assert!(err.message.contains("did not finish"));
    }

    #[test]
    fn late_completion_is_rejected() {
        let q = JobQueue::new(Duration::from_millis(20));
        let _ = q.submit("x", json!({})).unwrap_err();
        assert!(!q.complete(1, json!({})));
    }

    #[test]
    fn ids_are_unique_and_monotonic() {
        let q = std::sync::Arc::new(JobQueue::new(Duration::from_secs(2)));
        let consumer = q.clone();
        let host = thread::spawn(move || {
            let mut ids = Vec::new();
            for _ in 0..3 {
                let job = consumer.take(Duration::from_secs(1)).unwrap();
                ids.push(job.id);
                consumer.complete(job.id, json!({}));
            }
            ids
        });
        for _ in 0..3 {
            q.submit("x", json!({})).unwrap();
        }
        let ids = host.join().unwrap();
        assert!(ids[0] < ids[1] && ids[1] < ids[2]);
    }

    #[test]
    fn cancel_all_unblocks_waiters() {
        let q = std::sync::Arc::new(JobQueue::new(Duration::from_secs(30)));
        let waiter = q.clone();
        let handle = thread::spawn(move || waiter.submit("x", json!({})));
        thread::sleep(Duration::from_millis(100));
        q.cancel_all();
        let err = handle.join().unwrap().unwrap_err();
        assert_eq!(err.code, TOOL_FAILED);
    }
}

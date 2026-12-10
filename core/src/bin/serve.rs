//! Development harness: run the protocol core on a desktop without Android.
//!
//! It starts the same HTTP transport the app uses, but the "browser host" is a
//! stub that echoes the tool arguments back. That makes the handshake, argument
//! validation, JSON-RPC framing and shutdown paths testable with curl or the MCP
//! Inspector:
//!
//! ```text
//! cargo run --bin webmcp-serve -- --port 8931 --token dev
//! ```

use std::sync::Arc;
use std::thread;
use std::time::Duration;

use serde_json::json;
use webmcp_core::http::ServerHandle;
use webmcp_core::queue::JobQueue;
use webmcp_core::server::{Session, Stats};

fn main() {
    let mut port: u16 = 8931;
    let mut token = String::new();
    let mut bind = "127.0.0.1".to_string();
    let mut seconds: Option<u64> = None;

    let mut args = std::env::args().skip(1);
    while let Some(arg) = args.next() {
        match arg.as_str() {
            "--port" => port = args.next().and_then(|v| v.parse().ok()).unwrap_or(port),
            "--token" => token = args.next().unwrap_or_default(),
            "--bind" => bind = args.next().unwrap_or(bind),
            "--exit-after" => seconds = args.next().and_then(|v| v.parse().ok()),
            "-h" | "--help" => {
                println!(
                    "webmcp-serve [--port 8931] [--token T] [--bind 127.0.0.1] [--exit-after SECS]\n\
                     Runs the MCP HTTP transport with a stub host that echoes tool arguments."
                );
                return;
            }
            other => eprintln!("ignoring unknown argument {other}"),
        }
    }

    let queue = Arc::new(JobQueue::new(Duration::from_secs(10)));
    let session = Arc::new(Session::new(
        queue.clone(),
        Arc::new(Stats::default()),
        token,
    ));
    let handle = Arc::new(ServerHandle::new());

    let actual = match handle.start(port, &bind, session) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("cannot bind {}:{}: {}", bind, port, e);
            std::process::exit(1);
        }
    };
    eprintln!(
        "webmcp core {} listening on http://{}:{}/mcp",
        webmcp_core::VERSION,
        bind,
        actual
    );
    eprintln!("health: http://{}:{}/health", bind, actual);

    let host = {
        let queue = queue.clone();
        thread::spawn(move || loop {
            match queue.take(Duration::from_millis(500)) {
                Some(job) => {
                    queue.complete(
                        job.id,
                        json!({
                            "structuredContent": {
                                "stub": true,
                                "tool": job.tool,
                                "arguments": job.arguments,
                            },
                            "isError": false,
                        }),
                    );
                }
                // An empty poll is normal; only `cancel_all` ends the host loop.
                None => {
                    if queue.is_closed() {
                        break;
                    }
                }
            }
        })
    };

    match seconds {
        Some(s) => thread::sleep(Duration::from_secs(s)),
        None => loop {
            thread::sleep(Duration::from_secs(3600));
        },
    }

    handle.stop();
    queue.cancel_all();
    let _ = host.join();
}

//! Emit the tool catalog as JSON so the Android build can ship it as an asset.
//!
//! `cargo run --bin webmcp-gen-tools -- ../app/src/main/assets/mcp/tools.json`

use std::path::PathBuf;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let doc = webmcp_core::tools_document();
    match args.first() {
        None => println!("{}", doc),
        Some(path) => {
            let path = PathBuf::from(path);
            if let Some(parent) = path.parent() {
                if let Err(e) = std::fs::create_dir_all(parent) {
                    eprintln!("cannot create {}: {}", parent.display(), e);
                    std::process::exit(1);
                }
            }
            let pretty = match serde_json::from_str::<serde_json::Value>(&doc) {
                Ok(v) => serde_json::to_string_pretty(&v).unwrap_or(doc),
                Err(_) => doc,
            };
            if let Err(e) = std::fs::write(&path, pretty + "\n") {
                eprintln!("cannot write {}: {}", path.display(), e);
                std::process::exit(1);
            }
            eprintln!("wrote {}", path.display());
        }
    }
}

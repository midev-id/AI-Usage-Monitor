//! Serves the usage cache as JSON to the Android companion app.
//!
//! Binds only to this PC's Tailscale IPv4, so the figures are reachable from
//! the tailnet and nowhere else. No Tailscale, no relay.

use std::io::{Read, Write};
use std::net::TcpListener;
use std::os::windows::process::CommandExt;
use std::process::Command;
use std::time::Duration;

const PORT: u16 = 8765;
const CREATE_NO_WINDOW: u32 = 0x08000000;

pub fn spawn() {
    std::thread::spawn(|| loop {
        // ponytail: re-detects the IP every minute until Tailscale is up; no hot rebind if the IP changes later.
        if let Some(ip) = tailscale_ip() {
            match TcpListener::bind((ip.as_str(), PORT)) {
                Ok(listener) => {
                    crate::diagnose::log(format!("phone relay listening on {ip}:{PORT}"));
                    serve(listener);
                }
                Err(error) => crate::diagnose::log_error("phone relay bind failed", error),
            }
        }
        std::thread::sleep(Duration::from_secs(60));
    });
}

fn tailscale_ip() -> Option<String> {
    let out = Command::new("tailscale")
        .args(["ip", "-4"])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .ok()?;
    let ip = String::from_utf8_lossy(&out.stdout).lines().next()?.trim().to_string();
    ip.starts_with("100.").then_some(ip)
}

fn serve(listener: TcpListener) {
    for stream in listener.incoming().flatten() {
        let mut stream = stream;
        let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
        let mut request = [0u8; 1024];
        let _ = stream.read(&mut request);
        let body = std::fs::read(crate::app_settings::usage_cache_path())
            .unwrap_or_else(|_| b"{}".to_vec());
        let head = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            body.len()
        );
        let _ = stream.write_all(head.as_bytes());
        let _ = stream.write_all(&body);
    }
}

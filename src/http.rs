//! A small HTTP/1.1 server.
//!
//! `tiny_http` and `axum` both work on Termux, but neither buys much here: the endpoint set
//! is fixed, there is no TLS (loopback only), and every handler is a blocking filesystem
//! call. What we need is request-line parsing, header lookup, and the ability to stream a
//! file - all of which fit in a few hundred lines and keep the release binary small.

use std::collections::HashMap;
use std::io::{self, BufRead, BufReader, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use crate::config::Config;

pub const MAX_HEADER_BYTES: usize = 32 * 1024;

/// How many connections are handled at once.
///
/// <p>Previously every accepted connection got its own `thread::spawn`, so a client opening
/// fifty-thumbnail's worth of sockets at once produced fifty threads, each with an 8 MiB stack
/// reserved. On a phone that is 400 MB of address space from a list scroll, and it is the
/// easiest way to make the daemon die without a bug in it.
///
/// <p>32 is chosen so a grid of thumbnails still loads in parallel - a 3-column grid on a
/// tablet requests about a dozen at a time - while the ceiling is a constant that a single
/// misbehaving client cannot exceed.
pub const MAX_CONNECTIONS: usize = 32;

/// How many connections may wait for a worker before the listener stops accepting.
///
/// <p>Small on purpose: a real backlog is the kernel's job, and accepting a socket we cannot
/// serve only to drop it wastes the client's retry. 64 queued requests is more than a phone
/// screen can ask for.
pub const BACKLOG: usize = 64;
pub const READ_TIMEOUT: Duration = Duration::from_secs(30);
pub const WRITE_TIMEOUT: Duration = Duration::from_secs(60);

pub struct Request {
    pub method: String,
    pub path: String,
    pub query: HashMap<String, String>,
    pub headers: HashMap<String, String>,
    pub body: Vec<u8>,
    pub remote: String,
}

impl Request {
    pub fn param(&self, key: &str) -> Option<&str> {
        self.query.get(key).map(|s| s.as_str())
    }

    pub fn required(&self, key: &str) -> Result<&str, Response> {
        self.param(key)
            .filter(|v| !v.is_empty())
            .ok_or_else(|| Response::bad_request(&format!("missing `{key}`")))
    }

    pub fn header(&self, key: &str) -> Option<&str> {
        self.headers.get(&key.to_ascii_lowercase()).map(|s| s.as_str())
    }
}

pub struct Response {
    pub status: u16,
    pub content_type: String,
    pub body: Body,
    pub extra_headers: Vec<(String, String)>,
}

pub enum Body {
    Bytes(Vec<u8>),
    /// Sent as a stream so a 2 GiB video never lands in memory.
    File {
        file: std::fs::File,
        offset: u64,
        length: u64,
    },
    Empty,
}

impl Response {
    pub fn json(status: u16, value: serde_json::Value) -> Response {
        let text = serde_json::to_vec(&value).unwrap_or_else(|_| b"{\"error\":\"encode\"}".to_vec());
        Response {
            status,
            content_type: "application/json; charset=utf-8".into(),
            body: Body::Bytes(text),
            extra_headers: Vec::new(),
        }
    }

    pub fn ok(value: serde_json::Value) -> Response {
        Response::json(200, value)
    }

    pub fn error(status: u16, code: &str, message: &str) -> Response {
        Response::json(status, serde_json::json!({ "error": code, "message": message }))
    }

    pub fn bad_request(message: &str) -> Response {
        Response::error(400, "bad_request", message)
    }

    pub fn unauthorized() -> Response {
        Response::error(401, "unauthorized", "missing or invalid token")
    }

    pub fn not_found(message: &str) -> Response {
        Response::error(404, "not_found", message)
    }

    pub fn forbidden(message: &str) -> Response {
        Response::error(403, "forbidden", message)
    }

    pub fn server_error(message: &str) -> Response {
        Response::error(500, "server_error", message)
    }

    pub fn text(status: u16, content_type: &str, text: String) -> Response {
        Response {
            status,
            content_type: content_type.into(),
            body: Body::Bytes(text.into_bytes()),
            extra_headers: Vec::new(),
        }
    }

    fn header(&mut self, key: &str, value: &str) {
        self.extra_headers.push((key.to_string(), value.to_string()));
    }

    pub fn content_length(&self) -> u64 {
        match &self.body {
            Body::Bytes(b) => b.len() as u64,
            Body::File { length, .. } => *length,
            Body::Empty => 0,
        }
    }

    fn status_text(&self) -> &'static str {
        match self.status {
            200 => "OK",
            201 => "Created",
            204 => "No Content",
            206 => "Partial Content",
            304 => "Not Modified",
            400 => "Bad Request",
            401 => "Unauthorized",
            403 => "Forbidden",
            404 => "Not Found",
            405 => "Method Not Allowed",
            409 => "Conflict",
            412 => "Precondition Failed",
            413 => "Payload Too Large",
            416 => "Range Not Satisfiable",
            500 => "Internal Server Error",
            _ => "Unknown",
        }
    }
}

pub struct Server {
    config: Arc<Config>,
    token: String,
    /// Completed request count, printed in the log so a hung client is visible.
    served: AtomicU64,
    started: Instant,
}

impl Server {
    pub fn new(config: Arc<Config>, token: String) -> Server {
        Server {
            config,
            token,
            served: AtomicU64::new(0),
            started: Instant::now(),
        }
    }

    pub fn run(self: Arc<Self>) -> io::Result<()> {
        let addr = format!("{}:{}", self.config.bind, self.config.port);
        let listener = TcpListener::bind(&addr)?;
        logf(&format!(
            "sdird {} listening on {addr} roots={}",
            env!("CARGO_PKG_VERSION"),
            self.config
                .roots
                .iter()
                .map(|p| p.display().to_string())
                .collect::<Vec<_>>()
                .join(",")
        ));

        // A fixed pool of workers, fed by a bounded channel.
        //
        // The channel is the backpressure: it holds at most BACKLOG accepted sockets, and the
        // accept loop blocks on a full channel rather than accepting a connection it cannot
        // serve. That is a slower listener under load, which the kernel handles by not accepting
        // from the backlog - the correct behaviour, and it costs no code to get.
        let (tx, rx) = std::sync::mpsc::sync_channel::<TcpStream>(BACKLOG);
        let rx = Arc::new(std::sync::Mutex::new(rx));

        for _ in 0..MAX_CONNECTIONS {
            let rx = Arc::clone(&rx);
            let server = Arc::clone(&self);
            std::thread::spawn(move || loop {
                let stream = {
                    // The lock is held only to take one item; a worker blocked in `handle` must
                    // not block the other workers from taking their own next item.
                    let guard = rx.lock().unwrap_or_else(|e| e.into_inner());
                    guard.recv()
                };
                match stream {
                    Ok(stream) => {
                        if let Err(e) = server.handle(stream) {
                            // A client vanishing mid-response is normal (the app is closed, the
                            // phone slept). Log it quietly.
                            logf(&format!("client dropped: {e}"));
                        }
                    }
                    Err(_) => break,
                }
            });
        }

        for stream in listener.incoming() {
            match stream {
                Ok(stream) => {
                    if tx.send(stream).is_err() {
                        // Every worker is gone, which only happens at shutdown.
                        break;
                    }
                }
                Err(e) => logf(&format!("accept failed: {e}")),
            }
        }
        Ok(())
    }

    fn handle(&self, stream: TcpStream) -> io::Result<()> {
        stream.set_read_timeout(Some(READ_TIMEOUT))?;
        stream.set_write_timeout(Some(WRITE_TIMEOUT))?;
        let remote = stream
            .peer_addr()
            .map(|a| a.to_string())
            .unwrap_or_else(|_| "?".into());

        let mut reader = BufReader::new(stream.try_clone()?);
        let request = match read_request(&mut reader, &remote) {
            Ok(Some(req)) => req,
            Ok(None) => return Ok(()),
            Err(e) => {
                let mut out = stream;
                write_response(&mut out, &Response::bad_request(&e.to_string()), None)?;
                return Ok(());
            }
        };

        let response = if !self.authorized(&request) {
            Response::unauthorized()
        } else {
            crate::api::route(&self.config, &request, &self.stats())
        };

        self.served.fetch_add(1, Ordering::Relaxed);
        let mut out = stream;
        let head_only = request.method == "HEAD";
        write_response(&mut out, &response, Some(head_only))?;
        Ok(())
    }

    /// Bearer header or `?token=`. Query tokens exist for one reason: an `<img src>` in a
    /// WebView cannot set headers. The token is 32 random bytes, and the listener is
    /// loopback-only, so accepting it in a URL costs nothing that is not already lost to a
    /// local process that can read the token file.
    fn authorized(&self, req: &Request) -> bool {
        if let Some(header) = req.header("authorization") {
            if let Some(value) = header.strip_prefix("Bearer ") {
                if constant_time_eq(value.as_bytes(), self.token.as_bytes()) {
                    return true;
                }
            }
        }
        if let Some(value) = req.param("token") {
            if constant_time_eq(value.as_bytes(), self.token.as_bytes()) {
                return true;
            }
        }
        false
    }

    fn stats(&self) -> serde_json::Value {
        serde_json::json!({
            "uptime_secs": self.started.elapsed().as_secs(),
            "requests": self.served.load(Ordering::Relaxed),
            "version": env!("CARGO_PKG_VERSION"),
            "pid": std::process::id(),
        })
    }
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn read_request(reader: &mut BufReader<TcpStream>, remote: &str) -> io::Result<Option<Request>> {
    let mut line = String::new();
    loop {
        line.clear();
        let n = reader.read_line(&mut line)?;
        if n == 0 {
            return Ok(None);
        }
        let trimmed = line.trim_end_matches(['\r', '\n']);
        if trimmed.is_empty() {
            // Stray CRLF between keep-alive requests.
            continue;
        }
        break;
    }

    let mut parts = line.split_whitespace();
    let method = parts.next().unwrap_or("").to_ascii_uppercase();
    let target = parts.next().unwrap_or("/").to_string();
    let _version = parts.next().unwrap_or("HTTP/1.1");

    let (path, query_string) = match target.split_once('?') {
        Some((p, q)) => (percent_decode(p), q.to_string()),
        None => (percent_decode(&target), String::new()),
    };

    let mut headers = HashMap::new();
    let mut header_bytes = 0usize;
    loop {
        let mut hline = String::new();
        let n = reader.read_line(&mut hline)?;
        if n == 0 {
            break;
        }
        header_bytes += n;
        if header_bytes > MAX_HEADER_BYTES {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "headers too large"));
        }
        let trimmed = hline.trim_end_matches(['\r', '\n']);
        if trimmed.is_empty() {
            break;
        }
        if let Some((k, v)) = trimmed.split_once(':') {
            headers
                .entry(k.trim().to_ascii_lowercase())
                .or_insert_with(|| v.trim().to_string());
        }
    }

    let mut body = Vec::new();
    if let Some(len) = headers.get("content-length").and_then(|v| v.parse::<usize>().ok()) {
        if len > crate::api::MAX_BODY_BYTES {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "body too large"));
        }
        body.resize(len, 0);
        reader.read_exact(&mut body)?;
    }

    Ok(Some(Request {
        method,
        path,
        query: parse_query(&query_string),
        headers,
        body,
        remote: remote.to_string(),
    }))
}

pub fn parse_query(raw: &str) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for pair in raw.split('&').filter(|p| !p.is_empty()) {
        let (k, v) = match pair.split_once('=') {
            Some((k, v)) => (k, v),
            None => (pair, ""),
        };
        out.insert(percent_decode(k), percent_decode(v));
    }
    out
}

pub fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'%' if i + 2 < bytes.len() => {
                let hi = (bytes[i + 1] as char).to_digit(16);
                let lo = (bytes[i + 2] as char).to_digit(16);
                match (hi, lo) {
                    (Some(h), Some(l)) => {
                        out.push((h * 16 + l) as u8);
                        i += 3;
                    }
                    _ => {
                        out.push(bytes[i]);
                        i += 1;
                    }
                }
            }
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn percent_encode(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for b in input.as_bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' | b'/' => {
                out.push(*b as char)
            }
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

fn write_response(stream: &mut TcpStream, response: &Response, head_only: Option<bool>) -> io::Result<()> {
    let head_only = head_only.unwrap_or(false);
    let mut head = String::with_capacity(256);
    head.push_str(&format!(
        "HTTP/1.1 {} {}\r\n",
        response.status,
        response.status_text()
    ));
    head.push_str(&format!("Content-Type: {}\r\n", response.content_type));
    head.push_str(&format!("Content-Length: {}\r\n", response.content_length()));
    head.push_str("Connection: close\r\n");
    head.push_str("Cache-Control: no-store\r\n");
    for (k, v) in &response.extra_headers {
        head.push_str(&format!("{k}: {v}\r\n"));
    }
    head.push_str("\r\n");
    stream.write_all(head.as_bytes())?;

    if head_only {
        return Ok(());
    }

    match &response.body {
        Body::Bytes(bytes) => stream.write_all(bytes)?,
        Body::Empty => {}
        Body::File { file, offset, length } => {
            use std::io::{Seek, SeekFrom};
            let mut f = file;
            f.seek(SeekFrom::Start(*offset))?;
            let mut remaining = *length;
            let mut buf = vec![0u8; 64 * 1024];
            while remaining > 0 {
                let want = buf.len().min(remaining as usize);
                let n = f.read(&mut buf[..want])?;
                if n == 0 {
                    break;
                }
                stream.write_all(&buf[..n])?;
                remaining -= n as u64;
            }
        }
    }
    stream.flush()?;
    Ok(())
}

pub fn logf(msg: &str) {
    let ts = crate::now_hms();
    let line = format!("[sdird {ts}] {msg}\n");
    // The daemon is started either by runit (stdout -> its log) or by `start --detach`
    // (stdout -> ~/.sdir/daemon.log). Either way stdout is the log, so there is one
    // destination, not two.
    let mut out = io::stdout();
    let _ = out.write_all(line.as_bytes());
    let _ = out.flush();
}

/// `Range: bytes=start-end` from a request, clamped to the file length.
pub fn parse_range(header: Option<&str>, total: u64) -> Option<(u64, u64)> {
    let value = header?.trim();
    let spec = value.strip_prefix("bytes=")?;
    let (start_s, end_s) = spec.split_once('-')?;
    if start_s.is_empty() {
        // Suffix form: the last N bytes.
        let n: u64 = end_s.parse().ok()?;
        if n == 0 || total == 0 {
            return None;
        }
        let len = n.min(total);
        return Some((total - len, len));
    }
    let start: u64 = start_s.parse().ok()?;
    if start >= total {
        return None;
    }
    let end: u64 = if end_s.is_empty() {
        total - 1
    } else {
        let parsed: u64 = end_s.parse().ok()?;
        parsed.min(total - 1)
    };
    if end < start {
        return None;
    }
    Some((start, end - start + 1))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn query_and_path_are_decoded() {
        let q = parse_query("path=%7E%2Fproject+x&n=5");
        assert_eq!(q.get("path").unwrap(), "~/project x");
        assert_eq!(q.get("n").unwrap(), "5");
    }

    #[test]
    fn encoding_round_trips_utf8() {
        let raw = "/홈/여기에 파일.txt";
        let encoded = percent_encode(raw);
        assert!(!encoded.contains(' '));
        assert_eq!(percent_decode(&encoded), raw);
    }

    #[test]
    fn ranges_are_clamped() {
        assert_eq!(parse_range(Some("bytes=0-99"), 1000), Some((0, 100)));
        assert_eq!(parse_range(Some("bytes=900-"), 1000), Some((900, 100)));
        assert_eq!(parse_range(Some("bytes=-100"), 1000), Some((900, 100)));
        assert_eq!(parse_range(Some("bytes=2000-"), 1000), None);
        assert_eq!(parse_range(None, 1000), None);
    }

    #[test]
    fn token_compare_is_length_safe() {
        assert!(constant_time_eq(b"abc", b"abc"));
        assert!(!constant_time_eq(b"abc", b"abd"));
        assert!(!constant_time_eq(b"abc", b"ab"));
    }
}

//! Remote folders over SFTP.
//!
//! <p>The phone has the user's SSH keys and a working `sftp`; what it lacks is a way to browse
//! another machine from the same screen that browses this one. This module is that: a remote
//! host is listed, read and written through the `sftp` command the system already has.
//!
//! <p>No SFTP client library. A pure-Rust client would mean a TLS/SSH dependency stack, and the
//! binary here is 500 KB on purpose - the release build has to fit on a phone and build in CI in
//! under a minute. `sftp` is a batch tool: give it a command file, read its stdout. The cost is
//! that every listing spawns a process (~80 ms on this device, measured); the benefit is that
//! it uses the user's own `~/.ssh/config`, keys and known_hosts unchanged, including a
//! Tailscale-only host.
//!
//! <p>Paths are confined to the host's home by the remote side, not by us: `sftp` runs with the
//! remote user's own permissions, so a remote listing shows exactly what that user can see.

use std::io::Write;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::config::Config;
use crate::http::{logf, Request, Response};

/// A host the user configured once and can then open like a folder.
#[derive(Serialize, Deserialize, Clone)]
pub struct Host {
    /// Short name, used in URLs and as the row label. Matches `~/.ssh/config` where possible.
    pub name: String,
    pub label: String,
    /// ssh target: an alias from ssh_config, or user@host.
    pub target: String,
    #[serde(default = "default_port")]
    pub port: u16,
    /// Where a listing starts. Empty means the remote home.
    #[serde(default)]
    pub root: String,
}

fn default_port() -> u16 {
    22
}

#[derive(Serialize, Deserialize, Default)]
struct HostsFile {
    #[serde(default)]
    hosts: Vec<Host>,
}

/// How long one `sftp` listing may take. A Tailscale host that is asleep fails at connect; a
/// host that answers but hangs is what this bounds.
const TIMEOUT: Duration = Duration::from_secs(20);

fn hosts_path(config: &Config) -> PathBuf {
    config.rundir.join("hosts.json")
}

/// The default hosts, if the user has none: the two this machine's ssh_config already knows.
/// Written once, so a later edit in the app is not overwritten.
fn default_hosts() -> Vec<Host> {
    vec![
        Host {
            name: "pi".into(),
            label: "Raspberry Pi".into(),
            target: "pi@indev.asuscomm.com".into(),
            port: 2222,
            root: String::new(),
        },
        Host {
            name: "pc".into(),
            label: "Windows PC".into(),
            target: "pc".into(),
            port: 22,
            root: String::new(),
        },
    ]
}

fn load(config: &Config) -> HostsFile {
    match std::fs::read_to_string(hosts_path(config)) {
        Ok(text) => serde_json::from_str(&text).unwrap_or_default(),
        Err(_) => {
            let file = HostsFile { hosts: default_hosts() };
            let _ = save(config, &file);
            file
        }
    }
}

fn save(config: &Config, file: &HostsFile) -> std::io::Result<()> {
    let _ = config.ensure_rundir();
    let tmp = hosts_path(config).with_extension("json.tmp");
    std::fs::write(&tmp, serde_json::to_vec_pretty(file)?)?;
    std::fs::rename(&tmp, hosts_path(config))
}

pub fn route(config: &Config, req: &Request) -> Response {
    match req.path.as_str() {
        "/api/hosts" => list_hosts(config),
        "/api/hosts/list" => remote_list(config, req),
        "/api/hosts/read" => remote_read(config, req),
        "/api/hosts/stat" => remote_stat(config, req),
        "/api/hosts/mkdir" => remote_write(config, req, Op::Mkdir),
        "/api/hosts/rename" => remote_write(config, req, Op::Rename),
        "/api/hosts/delete" => remote_write(config, req, Op::Delete),
        "/api/hosts/copy" => remote_transfer(config, req, false),
        "/api/hosts/move" => remote_transfer(config, req, true),
        other => Response::not_found(&format!("no route for {other}")),
    }
}

fn list_hosts(config: &Config) -> Response {
    let file = load(config);
    Response::ok(json!({ "hosts": file.hosts }))
}

fn find_host(config: &Config, req: &Request) -> Result<Host, Response> {
    let name = req.param("host").unwrap_or("").to_string();
    let file = load(config);
    file.hosts
        .into_iter()
        .find(|h| h.name == name)
        .ok_or_else(|| Response::not_found(&format!("host '{name}' 가 없습니다")))
}

/// One `sftp` invocation with a batch of commands. Returns stdout on success.
///
/// <p>`-b -` reads commands from stdin, which avoids a temp file. `BatchMode=yes` turns an
/// auth prompt into an error instead of a hang - the daemon has no terminal to prompt on.
fn sftp_batch(host: &Host, commands: &[String]) -> Result<String, String> {
    let mut cmd = Command::new("sftp");
    cmd.arg("-b").arg("-")
        .arg("-P").arg(host.port.to_string())
        .arg("-o").arg("BatchMode=yes")
        .arg("-o").arg("ConnectTimeout=8")
        .arg("-o").arg("StrictHostKeyChecking=accept-new")
        .arg("-o").arg("ServerAliveInterval=5")
        .arg(&host.target)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());

    let mut child = cmd.spawn().map_err(|e| format!("sftp 를 실행할 수 없습니다: {e}"))?;
    if let Some(mut stdin) = child.stdin.take() {
        let batch = commands.join("\n") + "\n";
        let _ = stdin.write_all(batch.as_bytes());
    }

    // A remote that stops answering must not hold a thread forever.
    let started = std::time::Instant::now();
    loop {
        match child.try_wait() {
            Ok(Some(_)) => break,
            Ok(None) => {
                if started.elapsed() > TIMEOUT {
                    let _ = child.kill();
                    return Err(format!("{} 응답 없음 ({}초)", host.target, TIMEOUT.as_secs()));
                }
                std::thread::sleep(Duration::from_millis(40));
            }
            Err(e) => return Err(format!("sftp 대기 실패: {e}")),
        }
    }

    let out = child.wait_with_output().map_err(|e| e.to_string())?;
    let stdout = String::from_utf8_lossy(&out.stdout).into_owned();
    let stderr = String::from_utf8_lossy(&out.stderr).into_owned();

    // sftp exits 0 even when a command inside the batch failed; the message goes to stderr.
    // Returning both lets the caller decide: a listing wants stdout and does not care that `ls`
    // was already fine, while a mutation wants to know. Reporting Err on any stderr made a
    // delete that had worked look like a failure.
    if !out.status.success() {
        let message = stderr.trim();
        return Err(if message.is_empty() {
            format!("sftp 실패 (종료 코드 {:?})", out.status.code())
        } else {
            message.to_string()
        });
    }
    if !stderr.trim().is_empty() && stdout.trim().is_empty() {
        // No output and an error: nothing useful happened.
        return Err(stderr.trim().to_string());
    }
    Ok(stdout)
}

/// Remote listing, parsed from `ls -l`.
///
/// <p>`ls -l` is the only listing `sftp` gives that has sizes, dates and permissions together;
/// the plain `ls` has names only. The parser handles both POSIX (`-rw-r--r-- 1 u g 123 Jan 1
/// 12:00 name`) and the `ls -1n` form some servers use.
fn remote_list(config: &Config, req: &Request) -> Response {
    let host = match find_host(config, req) {
        Ok(h) => h,
        Err(r) => return r,
    };
    let path = req.param("path").unwrap_or("").to_string();

    let mut commands = Vec::new();
    if !path.is_empty() {
        commands.push(format!("cd {}", quote(&path)));
    }
    commands.push("pwd".to_string());
    commands.push("ls -l".to_string());

    let out = match sftp_batch(&host, &commands) {
        Ok(o) => o,
        Err(e) => return Response::server_error(&e),
    };

    let mut resolved = String::new();
    let mut entries = Vec::new();
    for line in out.lines() {
        let line = line.trim_end();
        if let Some(rest) = line.strip_prefix("Remote working directory: ") {
            resolved = rest.trim().to_string();
            continue;
        }
        if line.starts_with("sftp>") || line.is_empty() {
            continue;
        }
        if let Some(entry) = parse_ls_line(line) {
            entries.push(entry);
        }
    }

    let mut items = Vec::new();
    for entry in entries {
        let full = if resolved.is_empty() {
            entry.name.clone()
        } else {
            format!("{}/{}", resolved.trim_end_matches('/'), entry.name)
        };
        items.push(json!({
            "name": entry.name,
            "path": full,
            "kind": if entry.is_dir { "dir" } else { "file" },
            "size": entry.size,
            "mtime": 0,
            "mtime_text": entry.date,
            "ext": extension(&entry.name),
            "mime": "",
            "hidden": entry.name.starts_with('.'),
            "symlink": entry.is_link,
            "target": serde_json::Value::Null,
            "preview": preview_for(&entry.name, entry.is_dir),
        }));
    }

    // Folders first, then names: the same order the local listing uses.
    items.sort_by(|a, b| {
        let ka = a["kind"].as_str().unwrap_or("");
        let kb = b["kind"].as_str().unwrap_or("");
        ka.cmp(kb).then_with(|| {
            a["name"].as_str().unwrap_or("").to_lowercase()
                .cmp(&b["name"].as_str().unwrap_or("").to_lowercase())
        })
    });

    let parent = parent_of(&resolved);
    Response::ok(json!({
        "host": host.name,
        "path": resolved,
        "parent": parent,
        "name": resolved.rsplit('/').next().unwrap_or(&resolved),
        "dirs": items.iter().filter(|e| e["kind"] == "dir").count(),
        "files": items.iter().filter(|e| e["kind"] == "file").count(),
        "entries": items,
    }))
}

struct LsEntry {
    name: String,
    size: u64,
    is_dir: bool,
    is_link: bool,
    date: String,
}

/// Parse one `ls -l` line.
///
/// <p>The name is everything after the date field, so a name with spaces survives. That is why
/// the split is by count rather than by whitespace.
fn parse_ls_line(line: &str) -> Option<LsEntry> {
    // A total line, or a directory header when recursion is on.
    if line.starts_with("total ") || line.ends_with(':') {
        return None;
    }
    let parts: Vec<&str> = line.split_whitespace().collect();
    if parts.len() < 9 {
        return None;
    }
    let mode = parts[0];
    if mode.len() < 10 {
        return None;
    }
    let is_dir = mode.starts_with('d');
    let is_link = mode.starts_with('l');
    let size: u64 = parts[4].parse().unwrap_or(0);

    // "Jan 1 12:00 name" or "2026-12-05 12:00 name".
    let (date, name_start) = if parts[5].contains('-') {
        (format!("{} {}", parts[5], parts[6]), 7)
    } else {
        (format!("{} {} {}", parts[5], parts[6], parts[7]), 8)
    };
    if parts.len() <= name_start {
        return None;
    }
    let name = parts[name_start..].join(" ");
    // `ls -l` on a symlink appends " -> target"; the name is only the part before it.
    let name = name.split(" -> ").next().unwrap_or(&name).to_string();
    if name == "." || name == ".." {
        return None;
    }
    Some(LsEntry { name, size, is_dir, is_link, date })
}

fn extension(name: &str) -> String {
    name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default()
}

fn preview_for(name: &str, is_dir: bool) -> &'static str {
    if is_dir {
        return "dir";
    }
    match extension(name).as_str() {
        "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp" | "heic" | "avif" => "image",
        "mp4" | "mkv" | "webm" | "mov" | "avi" | "3gp" => "video",
        "mp3" | "m4a" | "flac" | "ogg" | "wav" | "opus" | "aac" => "audio",
        "md" | "markdown" => "markdown",
        "txt" | "log" | "conf" | "ini" | "env" => "text",
        "rs" | "py" | "js" | "ts" | "java" | "kt" | "c" | "h" | "cpp" | "go" | "sh" | "json"
        | "toml" | "yml" | "yaml" | "xml" | "html" | "css" | "sql" => "code",
        "zip" | "tar" | "gz" | "xz" | "zst" | "7z" | "apk" | "jar" => "archive",
        "pdf" => "pdf",
        _ => "none",
    }
}

fn parent_of(path: &str) -> Option<String> {
    let trimmed = path.trim_end_matches('/');
    if trimmed.is_empty() || trimmed == "/" {
        return None;   // the filesystem root has no parent to go up to
    }
    let cut = trimmed.rfind('/')?;
    if cut == 0 {
        // "/home" -> "/", which is a real place; the loop guard above catches "/" itself.
        return Some("/".to_string());
    }
    Some(trimmed[..cut].to_string())
}

fn remote_stat(config: &Config, req: &Request) -> Response {
    let host = match find_host(config, req) {
        Ok(h) => h,
        Err(r) => return r,
    };
    let path = match req.param("path") {
        Some(p) if !p.is_empty() => p.to_string(),
        _ => return Response::bad_request("`path` 가 필요합니다"),
    };
    let out = match sftp_batch(&host, &[format!("ls -l {}", quote(&path))]) {
        Ok(o) => o,
        Err(e) => return Response::server_error(&e),
    };
    for line in out.lines() {
        if let Some(entry) = parse_ls_line(line.trim_end()) {
            return Response::ok(json!({
                "entry": {
                    "name": entry.name,
                    "path": path,
                    "kind": if entry.is_dir { "dir" } else { "file" },
                    "size": entry.size,
                    "mtime": 0,
                    "mtime_text": entry.date,
                    "ext": extension(&entry.name),
                    "mime": "",
                    "hidden": entry.name.starts_with('.'),
                    "symlink": entry.is_link,
                    "target": serde_json::Value::Null,
                    "preview": preview_for(&entry.name, entry.is_dir),
                }
            }));
        }
    }
    Response::not_found(&path)
}

/// Read a remote file into the daemon, for the editor and the preview.
fn remote_read(config: &Config, req: &Request) -> Response {
    let host = match find_host(config, req) {
        Ok(h) => h,
        Err(r) => return r,
    };
    let path = match req.param("path") {
        Some(p) if !p.is_empty() => p.to_string(),
        _ => return Response::bad_request("`path` 가 필요합니다"),
    };

    // sftp's `get` can write to a local file, and reading through a pipe is not one of its
    // batch commands - so it goes to a temp file and is read back. 16 MB is the editor's cap.
    let tmp = std::env::temp_dir().join(format!("sdir-remote-{}", std::process::id()));
    let _ = std::fs::remove_file(&tmp);
    let commands = vec![format!("get {} {}", quote(&path), quote(&tmp.to_string_lossy()))];
    if let Err(e) = sftp_batch(&host, &commands) {
        let _ = std::fs::remove_file(&tmp);
        return Response::server_error(&e);
    }
    let bytes = std::fs::read(&tmp).unwrap_or_default();
    let _ = std::fs::remove_file(&tmp);
    if bytes.is_empty() {
        return Response::server_error("파일을 받지 못했습니다");
    }
    file_response(&path, bytes)
}

fn file_response(path: &str, bytes: Vec<u8>) -> Response {
    let ext = extension(path.rsplit('/').next().unwrap_or(path));
    let mime = crate::api::mime_for(&ext);
    Response {
        status: 200,
        content_type: mime,
        body: crate::http::Body::Bytes(bytes),
        extra_headers: Vec::new(),
    }
}

enum Op {
    Mkdir,
    Rename,
    Delete,
}

fn remote_write(config: &Config, req: &Request, op: Op) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let host_name = body.get("host").and_then(|v| v.as_str()).unwrap_or("");
    let file = load(config);
    let host = match file.hosts.iter().find(|h| h.name == host_name) {
        Some(h) => h.clone(),
        None => return Response::not_found(&format!("host '{host_name}' 가 없습니다")),
    };

    let path = body.get("path").and_then(|v| v.as_str()).unwrap_or("");
    if path.is_empty() {
        return Response::bad_request("`path` 가 필요합니다");
    }

    let commands = match op {
        Op::Mkdir => {
            let name = body.get("name").and_then(|v| v.as_str()).unwrap_or("");
            if name.is_empty() {
                return Response::bad_request("`name` 이 필요합니다");
            }
            vec![format!("mkdir {}", quote(&format!("{path}/{name}")))]
        }
        Op::Rename => {
            let name = body.get("name").and_then(|v| v.as_str()).unwrap_or("");
            if name.is_empty() {
                return Response::bad_request("`name` 이 필요합니다");
            }
            let parent = parent_of(path).unwrap_or_else(|| ".".to_string());
            vec![format!("rename {} {}", quote(path), quote(&format!("{parent}/{name}")))]
        }
        Op::Delete => {
            // sftp's `rm` removes files and `rmdir` removes folders, and one of the two always
            // fails. Two separate batches rather than one: a failed command aborts the rest of
            // its batch on some servers, so "try both in one batch" deletes nothing.
            let _ = sftp_batch(&host, &[format!("rm {}", quote(path))]);
            let _ = sftp_batch(&host, &[format!("rmdir {}", quote(path))]);
            // Confirm rather than trust: the answer is whether the path still lists. A failed
            // `ls` is the success case - there is nothing there to list - so an error is
            // treated as "gone" rather than as "unknown".
            let gone = match sftp_batch(&host, &[format!("ls {}", quote(path))]) {
                Ok(out) => out.trim().is_empty() || out.contains("not found"),
                Err(_) => true,
            };
            return if gone {
                logf(&format!("remote delete {} on {}", path, host.name));
                Response::ok(json!({ "path": path }))
            } else {
                Response::server_error(&format!("지울 수 없습니다: {path}"))
            };
        }
    };

    match sftp_batch(&host, &commands) {
        Ok(_) => {
            logf(&format!("remote {} {} on {}", match op {
                Op::Mkdir => "mkdir",
                Op::Rename => "rename",
                Op::Delete => "rm",
            }, path, host.name));
            Response::ok(json!({ "path": path }))
        }
        Err(e) => {
            // rm-then-rmdir: one of the two always fails. Ask the server whether the path is
            // still there before reporting a failure, rather than trusting the batch's stderr.
            let check = sftp_batch(&host, &[format!("ls {}", quote(path))]);
            let still_there = check.map(|o| !o.trim().is_empty()).unwrap_or(true);
            if matches!(op, Op::Delete) && !still_there {
                return Response::ok(json!({ "path": path }));
            }
            Response::server_error(&format!("remote {} {}: {}", match op {
                Op::Mkdir => "mkdir",
                Op::Rename => "rename",
                Op::Delete => "delete",
            }, path, e))
        }
    }
}

/// Copy between the phone and a host, or between two hosts.
///
/// <p>The direction is decided by which side has a `host`: a local path and a remote one is an
/// upload or a download, and both remote is a host-to-host copy, which `sftp` cannot do - that
/// case goes through the daemon's own temp directory in two steps.
fn remote_transfer(config: &Config, req: &Request, is_move: bool) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let file = load(config);

    let from_host = body.get("from_host").and_then(|v| v.as_str()).unwrap_or("");
    let to_host = body.get("to_host").and_then(|v| v.as_str()).unwrap_or("");
    let from_path = body.get("from").and_then(|v| v.as_str()).unwrap_or("");
    let to_path = body.get("to").and_then(|v| v.as_str()).unwrap_or("");

    if from_path.is_empty() || to_path.is_empty() {
        return Response::bad_request("`from` 과 `to` 가 필요합니다");
    }

    let find = |name: &str| file.hosts.iter().find(|h| h.name == name).cloned();

    // Local -> remote.
    if from_host.is_empty() && !to_host.is_empty() {
        let host = match find(to_host) {
            Some(h) => h,
            None => return Response::not_found(to_host),
        };
        let local = crate::config::normalize(from_path, &config.home);
        if !local.exists() {
            return Response::not_found(&format!("{}", local.display()));
        }
        let commands = vec![format!("put {} {}", quote(&local.to_string_lossy()), quote(to_path))];
        return match sftp_batch(&host, &commands) {
            Ok(_) => {
                if is_move {
                    let _ = std::fs::remove_file(&local);
                }
                Response::ok(json!({ "from": from_path, "to": to_path }))
            }
            Err(e) => Response::server_error(&e),
        };
    }

    // Remote -> local.
    if !from_host.is_empty() && to_host.is_empty() {
        let host = match find(from_host) {
            Some(h) => h,
            None => return Response::not_found(from_host),
        };
        let local = crate::config::normalize(to_path, &config.home);
        if !crate::config::inside_roots(&local, &config.roots) {
            return Response::forbidden("허용된 범위 밖입니다");
        }
        if let Some(parent) = local.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let commands = vec![format!("get {} {}", quote(from_path), quote(&local.to_string_lossy()))];
        return match sftp_batch(&host, &commands) {
            Ok(_) => {
                if is_move {
                    let delete = vec![format!("rm {}", quote(from_path))];
                    let _ = sftp_batch(&host, &delete);
                }
                Response::ok(json!({ "from": from_path, "to": to_path }))
            }
            Err(e) => Response::server_error(&e),
        };
    }

    // Remote -> remote through the daemon's temp directory.
    if !from_host.is_empty() && !to_host.is_empty() {
        let (from, to) = match (find(from_host), find(to_host)) {
            (Some(f), Some(t)) => (f, t),
            _ => return Response::not_found("host"),
        };
        let tmp = std::env::temp_dir().join(format!("sdir-xfer-{}", std::process::id()));
        let _ = std::fs::remove_file(&tmp);
        if let Err(e) = sftp_batch(&from, &[format!("get {} {}", quote(from_path),
                                                     quote(&tmp.to_string_lossy()))]) {
            return Response::server_error(&format!("받기 실패: {e}"));
        }
        let result = sftp_batch(&to, &[format!("put {} {}", quote(&tmp.to_string_lossy()),
                                                quote(to_path))]);
        let _ = std::fs::remove_file(&tmp);
        return match result {
            Ok(_) => {
                if is_move {
                    let _ = sftp_batch(&from, &[format!("rm {}", quote(from_path))]);
                }
                Response::ok(json!({ "from": from_path, "to": to_path }))
            }
            Err(e) => Response::server_error(&format!("보내기 실패: {e}")),
        };
    }

    Response::bad_request("한쪽은 호스트여야 합니다")
}

/// Quote a path for the sftp batch parser, which uses double quotes and backslash escapes.
fn quote(path: &str) -> String {
    let escaped = path.replace('\\', "\\\\").replace('"', "\\\"");
    format!("\"{escaped}\"")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ls_lines_are_parsed() {
        let e = parse_ls_line("-rw-r--r--    1 pi    pi      1234 Dec  5 12:00 note.txt").unwrap();
        assert_eq!(e.name, "note.txt");
        assert_eq!(e.size, 1234);
        assert!(!e.is_dir);

        let d = parse_ls_line("drwxr-xr-x    2 pi    pi      4096 Dec  5 12:00 projects").unwrap();
        assert!(d.is_dir);
        assert_eq!(d.name, "projects");
    }

    #[test]
    fn names_with_spaces_survive() {
        let e = parse_ls_line("-rw-r--r-- 1 u g 10 Jan 1 12:00 my file name.txt").unwrap();
        assert_eq!(e.name, "my file name.txt");
    }

    #[test]
    fn symlink_target_is_not_part_of_the_name() {
        let e = parse_ls_line("lrwxrwxrwx 1 u g 6 Jan 1 12:00 link -> target").unwrap();
        assert_eq!(e.name, "link");
        assert!(e.is_link);
    }

    #[test]
    fn totals_and_headers_are_skipped() {
        assert!(parse_ls_line("total 48").is_none());
        assert!(parse_ls_line("/home/pi:").is_none());
        assert!(parse_ls_line("").is_none());
    }

    #[test]
    fn parents_stop_at_the_root() {
        assert_eq!(parent_of("/home/pi"), Some("/home".to_string()));
        assert_eq!(parent_of("/home"), Some("/".to_string()));
        assert_eq!(parent_of("/"), None);
    }

    #[test]
    fn paths_are_quoted_for_sftp() {
        assert_eq!(quote("/a/b"), "\"/a/b\"");
        assert_eq!(quote("/a/my file"), "\"/a/my file\"");
        assert_eq!(quote("/a/say \"hi\""), "\"/a/say \\\"hi\\\"\"");
    }
}

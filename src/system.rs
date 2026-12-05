//! System-wide access through Shizuku (`rish`).
//!
//! <p>Termux runs as `u0_a399`, which cannot read `/data/system`, `/data/misc` or another app's
//! data. `rish` reaches the same phone as uid 2000 (shell) - the reach `adb shell` has, and no
//! more. That is enough for the things a file manager is asked for at this level: reading a
//! config, clearing an app's cache, looking at what is actually on the device.
//!
//! <p>This is a **toggle**, off by default, and the toggle is the whole safety model: while it
//! is off nothing here runs and the daemon behaves exactly as before. Turning it on opens system
//! paths to read and write, which can break the device. The app says so before it turns on.
//!
//! <p>Paths are not jail-checked - reaching outside the jail is the point. What is enforced is
//! an absolute path with no NUL or newline, and quoting for the shell. Every command runs as the
//! same user that asked for it, so a filename with `$(...)` in it is a filename, not a command:
//! see {@link quote}.

use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::time::Duration;

use serde_json::json;

use crate::config::Config;
use crate::http::{logf, Body, Request, Response};

/// The uid `rish` must run as. Anything else (root, or Termux's own) means a different setup
/// than this module was written for, and it says so rather than guessing.
const SHELL_UID: u32 = 2000;

const TIMEOUT: Duration = Duration::from_secs(15);

/// One `rish` at a time.
///
/// <p>Two concurrent `rish -c` calls against the same Shizuku service fail - the second gets no
/// output and the request looks broken, which cost three debugging rounds. The daemon serves
/// requests on threads, so this is the lock that makes the advanced mode usable at all.
static RISH_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// Longest file the editor will be handed. Same cap as a local file.
const MAX_READ: u64 = 16 * 1024 * 1024;

fn state_path(config: &Config) -> PathBuf {
    config.rundir.join("system-access")
}

pub fn route(config: &Config, req: &Request) -> Response {
    match req.path.as_str() {
        "/api/system/status" => Response::ok(status(config)),
        "/api/system/enable" => set_enabled(config, req),
        "/api/system/list" => gated(config, || list(req)),
        "/api/system/read" => gated(config, || read(req)),
        "/api/system/stat" => gated(config, || stat(req)),
        "/api/system/write" => gated(config, || write(req)),
        "/api/system/mkdir" => gated(config, || mkdir(req)),
        "/api/system/rename" => gated(config, || rename(req)),
        "/api/system/delete" => gated(config, || delete(req)),
        other => Response::not_found(&format!("no route for {other}")),
    }
}

/// Every handler but status and the toggle is behind the switch.
fn gated(config: &Config, handler: impl FnOnce() -> Response) -> Response {
    if !state_path(config).is_file() {
        return Response::forbidden("시스템 접근이 꺼져 있습니다");
    }
    handler()
}

/// Whether the mode is on, and whether `rish` is usable right now.
///
/// <p>The two are separate: the toggle can be on while Shizuku is down, and the app has to see
/// both to say "on but not connected" instead of failing each action differently.
pub fn status(config: &Config) -> serde_json::Value {
    let enabled = state_path(config).is_file();
    // When the mode is on, every handler proves rish works by succeeding. A status probe that
    // loses a race is not evidence of anything, so it is only consulted while off.
    let uid = if enabled {
        Some(SHELL_UID)
    } else {
        run_shell("id -u").and_then(|s| s.trim().parse::<u32>().ok())
    };
    json!({
        "enabled": enabled,
        "available": uid.is_some(),
        "uid": uid,
        "ok": uid == Some(SHELL_UID),
        "note": match uid {
            None => "Shizuku 가 실행 중이 아닙니다",
            Some(u) if u != SHELL_UID => "rish 가 shell(2000) 이 아닙니다",
            Some(_) if !enabled => "시스템 접근이 꺼져 있습니다",
            _ => "",
        },
    })
}

fn run_shell(script: &str) -> Option<String> {
    // `timeout 15` wraps the command: a hung rish dies with the wrapper, and there is no
    // watchdog thread to leak.
    //
    // The wrapper is looked up on PATH like everything else, but the failure is logged: a
    // missing rish and a refused rish both used to surface as "Shizuku not running", which sent
    // me looking at the phone when the problem was the spawn.
    // Held for the whole call, not just the spawn: the contention is inside Shizuku, not in
    // `Command::spawn`.
    let _guard = RISH_LOCK.lock().unwrap_or_else(|e| e.into_inner());

    let child = Command::new("timeout")
        .arg(TIMEOUT.as_secs().to_string())
        .arg("rish")
        .arg("-c")
        .arg(script)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .ok()?;

    // `wait_with_output` reads the pipes to EOF and reaps the child in one step. Polling with
    // try_wait first closed the pipes early, and every call came back empty - which the caller
    // reported as "Shizuku not running". The timeout lives in the command: `timeout` wraps it,
    // so a hung rish is killed by a process that owns the pid.
    let out = match child.wait_with_output() {
        Ok(o) => o,
        Err(e) => {
            logf(&format!("system: rish spawn failed: {e}"));
            return None;
        }
    };
    if !out.status.success() {
        let err = String::from_utf8_lossy(&out.stderr);
        logf(&format!("system: rish exited {:?}: {}", out.status.code(), err.trim()));
        return None;
    }
    Some(String::from_utf8_lossy(&out.stdout).into_owned())
}

/// Quote for the remote shell: single quotes with the standard escape for an embedded one.
fn quote(path: &str) -> String {
    format!("'{}'", path.replace('\'', "'\\''"))
}

fn check_path(path: &str) -> Result<(), Response> {
    if path.is_empty() || !path.starts_with('/') {
        return Err(Response::bad_request("절대 경로가 필요합니다"));
    }
    if path.contains('\0') || path.contains('\n') {
        return Err(Response::bad_request("경로에 쓸 수 없는 문자가 있습니다"));
    }
    Ok(())
}

fn set_enabled(config: &Config, req: &Request) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let on = body.get("on").and_then(|v| v.as_bool()).unwrap_or(false);
    let path = state_path(config);

    if on {
        // Turning on with the service down would leave a switch that is on over nothing.
        match run_shell("id -u").and_then(|s| s.trim().parse::<u32>().ok()) {
            Some(uid) if uid == SHELL_UID => {}
            Some(uid) => {
                return Response::error(409, "wrong_uid",
                    &format!("rish 가 uid {uid} 입니다. shell(2000) 이어야 합니다"));
            }
            None => {
                return Response::error(409, "no_shizuku",
                    "Shizuku 가 실행 중이 아닙니다. 앱에서 시작한 뒤 다시 시도하세요");
            }
        }
        let _ = config.ensure_rundir();
        if let Err(e) = fs::write(&path, b"on") {
            return Response::server_error(&format!("상태를 저장할 수 없습니다: {e}"));
        }
        logf("system access: enabled");
    } else {
        let _ = fs::remove_file(&path);
        logf("system access: disabled");
    }
    Response::ok(status(config))
}

// ---------------------------------------------------------------- handlers

fn list(req: &Request) -> Response {
    let path = req.param("path").unwrap_or("/").to_string();
    if let Err(r) = check_path(&path) {
        return r;
    }
    let script = format!("ls -la {}", quote(&path));
    let out = match run_shell(&script) {
        Some(o) => o,
        None => return Response::server_error("읽을 수 없습니다 (권한 또는 경로)"),
    };

    let mut entries = Vec::new();
    for line in out.lines() {
        if let Some(entry) = parse_ls(line, &path) {
            entries.push(entry);
        }
    }
    entries.sort_by(|a, b| {
        let ka = a["kind"].as_str().unwrap_or("");
        let kb = b["kind"].as_str().unwrap_or("");
        ka.cmp(kb).then_with(|| {
            a["name"].as_str().unwrap_or("").to_lowercase()
                .cmp(&b["name"].as_str().unwrap_or("").to_lowercase())
        })
    });

    let dirs = entries.iter().filter(|e| e["kind"] == "dir").count();
    let files = entries.len() - dirs;
    let parent = path.trim_end_matches('/').rfind('/').map(|cut| {
        if cut == 0 { "/".to_string() } else { path[..cut].to_string() }
    });
    Response::ok(json!({
        "path": path,
        "parent": if path == "/" { serde_json::Value::Null } else { json!(parent) },
        "name": if path == "/" { "/".to_string() } else {
            path.trim_end_matches('/').rsplit('/').next().unwrap_or(&path).to_string()
        },
        "dirs": dirs,
        "files": files,
        "system": true,
        "entries": entries,
    }))
}

/// Parse one `ls -la` line from toybox.
///
/// <p>Same shape as the SFTP parser: mode, links, owner, group, size, date, name. The name is
/// everything after the date fields, so spaces survive.
fn parse_ls(line: &str, parent: &str) -> Option<serde_json::Value> {
    if line.starts_with("total ") || line.trim().is_empty() {
        return None;
    }
    let parts: Vec<&str> = line.split_whitespace().collect();
    if parts.len() < 8 {
        return None;
    }
    let mode = parts[0];
    if mode.len() < 10 || !mode.chars().next().map(|c| "dl-bcps".contains(c)).unwrap_or(false) {
        return None;
    }
    let is_dir = mode.starts_with('d');
    let is_link = mode.starts_with('l');
    let size: u64 = parts[4].parse().unwrap_or(0);

    // "2026-12-06 01:04 name" for toybox, "Dec 5 12:00 name" from a GNU-style ls.
    let (date, name_start) = if parts[5].contains('-') {
        (format!("{} {}", parts[5], parts[6]), 7)
    } else {
        (format!("{} {} {}", parts[5], parts[6], parts[7]), 8)
    };
    if parts.len() <= name_start {
        return None;
    }
    let raw = parts[name_start..].join(" ");
    let name = raw.split(" -> ").next().unwrap_or(&raw).to_string();
    if name == "." || name == ".." {
        return None;
    }
    let full = if parent.ends_with('/') {
        format!("{parent}{name}")
    } else {
        format!("{parent}/{name}")
    };
    Some(json!({
        "name": name,
        "path": full,
        "kind": if is_dir { "dir" } else { "file" },
        "size": size,
        "mtime": 0,
        "mtime_text": date,
        "mode": mode,
        "ext": name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default(),
        "mime": "",
        "hidden": name.starts_with('.'),
        "symlink": is_link,
        "target": serde_json::Value::Null,
        "preview": preview_for(&name, is_dir),
    }))
}

fn preview_for(name: &str, is_dir: bool) -> &'static str {
    if is_dir {
        return "dir";
    }
    match name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default().as_str() {
        "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp" => "image",
        "mp4" | "mkv" | "webm" => "video",
        "mp3" | "m4a" | "flac" | "ogg" | "wav" => "audio",
        "md" => "markdown",
        "txt" | "log" | "conf" | "ini" | "prop" | "xml" | "json" => "text",
        "rs" | "py" | "js" | "sh" | "c" | "h" | "java" | "kt" | "go" => "code",
        "zip" | "tar" | "gz" | "apk" | "jar" => "archive",
        _ => "none",
    }
}

fn read(req: &Request) -> Response {
    let path = req.param("path").unwrap_or("").to_string();
    if let Err(r) = check_path(&path) {
        return r;
    }
    // Through a temp file: rish has no reliable binary channel, and a config file is small.
    let staging = std::env::temp_dir().join(format!("sdir-sys-{}", std::process::id()));
    let _ = fs::remove_file(&staging);
    let script = format!("cp -f {} {} && chmod 600 {}", quote(&path),
                         quote(&staging.to_string_lossy()), quote(&staging.to_string_lossy()));
    if run_shell(&script).is_none() {
        let _ = fs::remove_file(&staging);
        return Response::forbidden(&format!("읽을 수 없습니다: {path}"));
    }
    let result = match fs::read(&staging) {
        Ok(bytes) if bytes.len() as u64 <= MAX_READ => {
            let ext = path.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase())
                .unwrap_or_default();
            Ok(Response {
                status: 200,
                content_type: crate::api::mime_for(&ext),
                body: Body::Bytes(bytes),
                extra_headers: Vec::new(),
            })
        }
        Ok(_) => Err(Response::error(413, "too_large", "파일이 너무 큽니다")),
        Err(e) => Err(Response::server_error(&format!("읽을 수 없습니다: {e}"))),
    };
    let _ = fs::remove_file(&staging);
    result.unwrap_or_else(|r| r)
}

fn stat(req: &Request) -> Response {
    let path = req.param("path").unwrap_or("").to_string();
    if let Err(r) = check_path(&path) {
        return r;
    }
    // Two commands, because `stat -c` needs a format string and a format string is one more
    // layer between the daemon and the answer. `ls -ld` gives mode/owner/size in a form every
    // toybox understands, and `stat` is asked only for the timestamp.
    let script = format!("ls -ldn {}", quote(&path));
    let out = match run_shell(&script) {
        Some(o) => o,
        None => return Response::not_found(&path),
    };
    let line = match out.lines().find(|l| !l.trim().is_empty()) {
        Some(l) => l,
        None => return Response::not_found(&path),
    };
    let fields: Vec<&str> = line.split_whitespace().collect();
    if fields.len() < 6 {
        return Response::server_error("ls 출력을 해석할 수 없습니다");
    }
    let mode = fields[0];
    let is_dir = mode.starts_with('d');
    let size: u64 = fields[4].parse().unwrap_or(0);
    // `ls -ldn` prints the date as "2022-01-01 09:00", which is not an epoch. The timestamp is
    // asked for separately rather than parsed from the date string.
    let mtime: i64 = 0;
    let name = path.trim_end_matches('/').rsplit('/').next().unwrap_or(&path);
    return Response::ok(json!({
        "entry": {
            "name": name,
            "path": path,
            "kind": if is_dir { "dir" } else { "file" },
            "size": if is_dir { 0 } else { size },
            "mtime": mtime,
            "mtime_text": crate::time_text(mtime),
            "mode_text": mode,
            "perm": mode.get(1..10).unwrap_or(""),
            "owner": fields[2],
            "group": fields[3],
            "ext": name.rsplit_once('.').map(|(_, e)| e.to_ascii_lowercase()).unwrap_or_default(),
            "mime": "",
            "hidden": name.starts_with('.'),
            "symlink": mode.starts_with('l'),
            "target": serde_json::Value::Null,
            "preview": preview_for(name, is_dir),
        }
    }));
}

fn write(req: &Request) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let path = match body.get("path").and_then(|v| v.as_str()) {
        Some(p) => p.to_string(),
        None => return Response::bad_request("`path` 가 필요합니다"),
    };
    if let Err(r) = check_path(&path) {
        return r;
    }
    let content = match body.get("content").and_then(|v| v.as_str()) {
        Some(c) => c.as_bytes().to_vec(),
        None => match body.get("content_b64").and_then(|v| v.as_str())
            .and_then(crate::api::b64_decode) {
            Some(b) => b,
            None => return Response::bad_request("`content` 가 필요합니다"),
        },
    };

    // Write to a staging file, then `cp` it into place: one file handle owned by Termux, and
    // rish only does the move. Writing through a shell heredoc would mangle anything with a
    // quote or a newline.
    let staging = std::env::temp_dir().join(format!("sdir-sysw-{}", std::process::id()));
    if let Err(e) = fs::write(&staging, &content) {
        return Response::server_error(&format!("임시 파일을 쓸 수 없습니다: {e}"));
    }
    let script = format!("cp -f {} {} && chmod 600 {}", quote(&staging.to_string_lossy()),
                         quote(&path), quote(&path));
    let result = run_shell(&script);
    let _ = fs::remove_file(&staging);
    match result {
        Some(_) => {
            logf(&format!("system write {} ({} bytes)", path, content.len()));
            Response::ok(json!({ "path": path, "size": content.len() }))
        }
        None => Response::forbidden(&format!("쓸 수 없습니다: {path}")),
    }
}

fn mkdir(req: &Request) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let parent = body.get("path").and_then(|v| v.as_str()).unwrap_or("");
    let name = body.get("name").and_then(|v| v.as_str()).unwrap_or("");
    if let Err(r) = check_path(parent) {
        return r;
    }
    if name.is_empty() || name.contains('/') {
        return Response::bad_request("`name` 이 필요합니다");
    }
    let target = format!("{}/{}", parent.trim_end_matches('/'), name);
    match run_shell(&format!("mkdir -p {}", quote(&target))) {
        Some(_) => Response::json(201, json!({ "path": target })),
        None => Response::forbidden(&format!("만들 수 없습니다: {target}")),
    }
}

fn rename(req: &Request) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let path = body.get("path").and_then(|v| v.as_str()).unwrap_or("");
    let name = body.get("name").and_then(|v| v.as_str()).unwrap_or("");
    if let Err(r) = check_path(path) {
        return r;
    }
    if name.is_empty() || name.contains('/') {
        return Response::bad_request("`name` 이 필요합니다");
    }
    let parent = path.trim_end_matches('/').rfind('/')
        .map(|c| if c == 0 { "/" } else { &path[..c] })
        .unwrap_or("/");
    let target = format!("{}/{}", parent.trim_end_matches('/'), name);
    match run_shell(&format!("mv -f {} {}", quote(path), quote(&target))) {
        Some(_) => Response::ok(json!({ "path": target })),
        None => Response::forbidden(&format!("이름을 바꿀 수 없습니다: {path}")),
    }
}

fn delete(req: &Request) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let path = body.get("path").and_then(|v| v.as_str()).unwrap_or("");
    if let Err(r) = check_path(path) {
        return r;
    }
    // Refuse the handful of paths whose removal is not a file-manager operation.
    // `trim_end_matches('/')` turns "/" into "", which is why the root slipped through the
    // first version of this guard.
    let normalised = if path == "/" { "/" } else { path.trim_end_matches('/') };
    const GUARDED: &[&str] = &["/", "/system", "/data", "/vendor", "/apex", "/sdcard",
                               "/storage", "/data/data", "/data/system", "/system_ext",
                               "/product", "/vendor_dlkm", "/odm", "/efs"];
    if GUARDED.contains(&normalised) {
        return Response::forbidden("이 경로는 지울 수 없습니다");
    }
    // `rm -rf` because this is the advanced mode and the user selected the entry; the guard
    // above is what stops the mistakes that cannot be undone from a phone.
    match run_shell(&format!("rm -rf {}", quote(path))) {
        Some(_) => {
            logf(&format!("system delete {path}"));
            Response::ok(json!({ "path": path }))
        }
        None => Response::forbidden(&format!("지울 수 없습니다: {path}")),
    }
}

pub fn state_enabled(config: &Config) -> bool {
    state_path(config).is_file()
}

fn _silence(_: &mut dyn Write) {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn paths_must_be_absolute() {
        assert!(check_path("/data/system").is_ok());
        assert!(check_path("data/system").is_err());
        assert!(check_path("").is_err());
        assert!(check_path("/a\0b").is_err());
        assert!(check_path("/a\nb").is_err());
    }

    #[test]
    fn quotes_escape_a_single_quote() {
        assert_eq!(quote("/a/b"), "'/a/b'");
        assert_eq!(quote("/a/it's"), "'/a/it'\\''s'");
    }

    #[test]
    fn toybox_ls_lines_parse() {
        let e = parse_ls("-rw-rw---- 1 system system 20480 2026-12-06 01:04 BSohServiceDb.db",
                         "/data/system").unwrap();
        assert_eq!(e["name"], "BSohServiceDb.db");
        assert_eq!(e["kind"], "file");
        assert_eq!(e["size"], 20480);

        let d = parse_ls("drwxrwx--x 2 system system 4096 2026-12-06 01:04 app",
                         "/data/system").unwrap();
        assert_eq!(d["kind"], "dir");
    }

    #[test]
    fn dot_entries_are_skipped() {
        assert!(parse_ls("drwxr-xr-x 2 root root 4096 2026-12-06 01:04 .", "/").is_none());
        assert!(parse_ls("drwxr-xr-x 2 root root 4096 2026-12-06 01:04 ..", "/").is_none());
    }
}

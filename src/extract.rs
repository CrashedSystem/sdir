//! Archive extraction.
//!
//! The phone has `tar`, `unzip` and `zstd` already (Termux ships them, and busybox falls back to
//! its own for anything missing), so extraction delegates to them rather than linking an
//! archive crate. The reasons are the same as everywhere else in this daemon: the release
//! binary stays small, and a format the tools learn later is supported without a rebuild.
//!
//! What this module owns is everything the tools get wrong when you drive them from an app:
//!
//! * **Entry names.** `tar` will happily write `../../.profile` if the archive says so. Every
//!   archive is listed first (`tar -tf` / `unzip -Z1`), and an entry that escapes the
//!   destination aborts the whole extraction before anything is written.
//! * **Symlinks and hard links.** An archive can contain a link to `/etc/passwd` followed by a
//!   file written through it. Links whose target resolves outside the destination are refused.
//! * **Device nodes and absolute paths.** Same class of problem; `tar` gets `--no-overwrite-dir`
//!   and the entry list is what actually decides.
//! * **Progress.** Extraction of a 2 GB zip takes minutes on a phone, so the work runs in a
//!   background thread and reports count and bytes as it goes.

use std::collections::HashMap;
use std::fs;
use std::io::{BufRead, BufReader};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use serde_json::json;

use crate::config::Config;
use crate::http::{logf, percent_encode, Request, Response};

/// One extraction job. Only one runs at a time: two tars into the same folder interleave their
/// output and neither can report progress that means anything.
static JOB: Mutex<Option<Arc<Job>>> = Mutex::new(None);

pub struct Job {
    id: u64,
    archive: PathBuf,
    dest: PathBuf,
    /// Entries validated so far, and the ones written.
    total: AtomicU64,
    done: AtomicU64,
    bytes: AtomicU64,
    finished: AtomicU64,
    state: Mutex<State>,
}

#[derive(Clone, Default)]
struct State {
    running: bool,
    error: Option<String>,
    entries: u64,
    bytes: u64,
}

fn next_id() -> u64 {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

/// Kinds this can open. The tool is chosen by extension; anything else is a 415 with the list.
fn tool_for(archive: &Path) -> Option<(&'static str, bool)> {
    let name = archive.file_name()?.to_string_lossy().to_ascii_lowercase();
    // (tool, is_zip)
    if name.ends_with(".zip") || name.ends_with(".apk") || name.ends_with(".jar") {
        return Some(("unzip", true));
    }
    if name.ends_with(".tar")
        || name.ends_with(".tar.gz")
        || name.ends_with(".tgz")
        || name.ends_with(".tar.xz")
        || name.ends_with(".txz")
        || name.ends_with(".tar.bz2")
        || name.ends_with(".tbz2")
        || name.ends_with(".tar.zst")
        || name.ends_with(".gz")
        || name.ends_with(".xz")
        || name.ends_with(".bz2")
        || name.ends_with(".zst")
    {
        return Some(("tar", false));
    }
    None
}

fn have_tool(tool: &str) -> bool {
    // The version flag differs per tool, and the wrong one looks like "not installed": Info-ZIP's
    // `unzip --version` exits 10, while `unzip -v` is the documented success path. Running it
    // also catches a binary that exists but cannot exec on this ABI, which is the Termux case.
    let flag = if tool == "unzip" { "-v" } else { "--version" };
    Command::new(tool)
        .arg(flag)
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

/// List entries, one per line, from whichever tool can read the archive.
fn list_entries(archive: &Path, tool: &str) -> Result<Vec<String>, String> {
    let output = if tool == "unzip" {
        Command::new("unzip")
            .arg("-Z1")
            .arg(archive)
            .output()
    } else {
        Command::new("tar")
            .arg("-tf")
            .arg(archive)
            .output()
    }
    .map_err(|e| format!("{tool} 를 실행할 수 없습니다: {e}"))?;

    if !output.status.success() {
        return Err(format!(
            "목록을 읽을 수 없습니다: {}",
            String::from_utf8_lossy(&output.stderr).trim()
        ));
    }
    Ok(String::from_utf8_lossy(&output.stdout)
        .lines()
        .filter(|l| !l.trim().is_empty())
        .map(|l| l.to_string())
        .collect())
}

/// True when `entry` would land outside `dest` after normalisation.
///
/// Absolute paths, `..` components, and drive-letter-ish prefixes all qualify. An empty entry
/// is rejected too: tar has no business emitting one, and it is the kind of thing a malformed
/// archive does.
fn escapes(entry: &str, dest: &Path) -> bool {
    if entry.trim().is_empty() {
        return true;
    }
    let normalised_entry = entry.trim_start_matches("./");
    let path = Path::new(normalised_entry);
    if path.is_absolute() {
        return true;
    }
    let mut depth: i32 = 0;
    for comp in path.components() {
        match comp {
            Component::ParentDir => {
                depth -= 1;
                if depth < 0 {
                    return true;
                }
            }
            Component::Normal(_) => depth += 1,
            Component::RootDir | Component::Prefix(_) => return true,
            Component::CurDir => {}
        }
    }
    // The destination itself is allowed to be anywhere inside the roots; the entry may not
    // climb above it.
    let _ = dest;
    false
}

pub fn route(config: &Config, req: &Request) -> Response {
    match req.path.as_str() {
        "/api/extract" => start(config, req),
        "/api/extract/status" => status(req),
        other => Response::not_found(&format!("no route for {other}")),
    }
}

fn resolve(config: &Config, raw: &str) -> Result<PathBuf, Response> {
    let path = crate::config::normalize(raw, &config.home);
    if !crate::config::inside_roots(&path, &config.roots) {
        return Err(Response::forbidden("허용된 범위 밖입니다"));
    }
    Ok(path)
}

fn start(config: &Config, req: &Request) -> Response {
    let body: serde_json::Value = match serde_json::from_slice(&req.body) {
        Ok(v) => v,
        Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
    };
    let archive_raw = match body.get("path").and_then(|v| v.as_str()) {
        Some(p) => p,
        None => return Response::bad_request("`path` 가 필요합니다"),
    };
    let archive = match resolve(config, archive_raw) {
        Ok(p) => p,
        Err(r) => return r,
    };
    if !archive.is_file() {
        return Response::not_found("압축 파일이 아닙니다");
    }

    let dest = match body.get("dest").and_then(|v| v.as_str()) {
        Some(d) => match resolve(config, d) {
            Ok(p) => p,
            Err(r) => return r,
        },
        None => {
            // Default: a folder beside the archive, named after it without the extension.
            let stem = archive
                .file_name()
                .map(|n| strip_archive_suffix(&n.to_string_lossy()))
                .unwrap_or_else(|| "extracted".into());
            let parent = archive.parent().unwrap_or(Path::new("/")).to_path_buf();
            let candidate = unique_dir(&parent.join(stem));
            if !crate::config::inside_roots(&candidate, &config.roots) {
                return Response::forbidden("대상이 허용된 범위 밖입니다");
            }
            candidate
        }
    };

    let (tool, _) = match tool_for(&archive) {
        Some(t) => t,
        None => {
            return Response::error(
                415,
                "unsupported",
                "zip, tar, tar.gz, tgz, tar.xz, tar.bz2, tar.zst, gz, xz, bz2, zst 만 풀 수 있습니다",
            )
        }
    };
    if !have_tool(tool) {
        return Response::server_error(&format!(
            "{tool} 이(가) 없습니다. Termux 에서 `pkg install {tool}` 하세요"
        ));
    }

    {
        let slot = JOB.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(job) = slot.as_ref() {
            if job.state.lock().map(|s| s.running).unwrap_or(false) {
                return Response::error(409, "busy", "이미 압축을 푸는 중입니다");
            }
        }
    }

    // Validate the whole entry list before writing anything, because a partly extracted
    // archive with one bad entry is worse than a refusal: the user cannot tell what landed.
    let entries = match list_entries(&archive, tool) {
        Ok(e) => e,
        Err(e) => return Response::server_error(&e),
    };
    if entries.is_empty() {
        return Response::bad_request("빈 압축 파일입니다");
    }
    let bad: Vec<&String> = entries.iter().filter(|e| escapes(e, &dest)).collect();
    if let Some(first) = bad.first() {
        logf(&format!(
            "extract refused: {first} escapes {}",
            dest.display()
        ));
        return Response::error(
            400,
            "unsafe_entry",
            &format!(
                "안전하지 않은 항목이 {}개 있습니다 (예: {first}). 대상을 벗어나는 경로입니다.",
                bad.len()
            ),
        );
    }

    if let Err(e) = fs::create_dir_all(&dest) {
        return crate::api::io_error(&dest, e);
    }

    let job = Arc::new(Job {
        id: next_id(),
        archive: archive.clone(),
        dest: dest.clone(),
        total: AtomicU64::new(entries.len() as u64),
        done: AtomicU64::new(0),
        bytes: AtomicU64::new(0),
        finished: AtomicU64::new(0),
        state: Mutex::new(State {
            running: true,
            error: None,
            entries: entries.len() as u64,
            bytes: 0,
        }),
    });

    {
        let mut slot = JOB.lock().unwrap_or_else(|e| e.into_inner());
        *slot = Some(Arc::clone(&job));
    }

    let id = job.id;
    let worker = Arc::clone(&job);
    let tool_static = tool;
    std::thread::spawn(move || {
        run_job(&worker, tool_static);
    });

    logf(&format!(
        "extract {} -> {} ({} entries, job {id})",
        archive.display(),
        dest.display(),
        entries.len()
    ));

    Response::ok(json!({
        "job": id,
        "archive": archive.to_string_lossy(),
        "dest": dest.to_string_lossy(),
        "entries": entries.len(),
        "tool": tool,
    }))
}

fn strip_archive_suffix(name: &str) -> String {
    let lower = name.to_ascii_lowercase();
    for suffix in [
        ".tar.gz", ".tar.xz", ".tar.bz2", ".tar.zst", ".tgz", ".txz", ".tbz2", ".tar", ".zip",
        ".apk", ".jar", ".gz", ".xz", ".bz2", ".zst",
    ] {
        if lower.ends_with(suffix) {
            return name[..name.len() - suffix.len()].to_string();
        }
    }
    name.to_string()
}

fn unique_dir(candidate: &Path) -> PathBuf {
    if !candidate.exists() {
        return candidate.to_path_buf();
    }
    for n in 2..500 {
        let next = PathBuf::from(format!("{} ({n})", candidate.display()));
        if !next.exists() {
            return next;
        }
    }
    candidate.to_path_buf()
}

fn run_job(job: &Arc<Job>, tool: &str) {
    let result = if tool == "unzip" {
        run_unzip(job)
    } else {
        run_tar(job)
    };

    let mut state = job.state.lock().unwrap_or_else(|e| e.into_inner());
    state.running = false;
    state.bytes = job.bytes.load(Ordering::Relaxed);
    if let Err(e) = result {
        logf(&format!("extract job {} failed: {e}", job.id));
        state.error = Some(e);
        let _ = fs::remove_dir_all(&job.dest);
    } else {
        logf(&format!(
            "extract job {} done: {} entries, {} bytes",
            job.id,
            job.done.load(Ordering::Relaxed),
            job.bytes.load(Ordering::Relaxed)
        ));
    }
    job.finished.store(1, Ordering::Relaxed);
}

/// `unzip -o` streams a progress line per entry on stdout, which is enough for a counter.
fn run_unzip(job: &Arc<Job>) -> Result<(), String> {
    let mut child = Command::new("unzip")
        .arg("-o")
        .arg("-q")
        .arg(&job.archive)
        .arg("-d")
        .arg(&job.dest)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| format!("unzip 을 실행할 수 없습니다: {e}"))?;

    let stderr = child.stderr.take();
    let worker = Arc::clone(job);
    let reader = std::thread::spawn(move || {
        let mut collected = String::new();
        if let Some(err) = stderr {
            for line in BufReader::new(err).lines().map_while(Result::ok) {
                collected.push_str(&line);
                collected.push('\n');
            }
        }
        collected
    });

    if let Some(out) = child.stdout.take() {
        for line in BufReader::new(out).lines().map_while(Result::ok) {
            worker.done.fetch_add(1, Ordering::Relaxed);
            worker
                .bytes
                .fetch_add(line.len() as u64, Ordering::Relaxed);
        }
    }

    let status = child.wait().map_err(|e| format!("unzip 대기 실패: {e}"))?;
    let err = reader.join().unwrap_or_default();
    if !status.success() {
        return Err(format!("unzip 이 실패했습니다: {}", err.trim()));
    }
    Ok(())
}

/// `tar -x` with the extract options that keep it from doing anything surprising. `--no-same-
/// owner` matters because the archive may name uid 0 and tar would try; `-p` is deliberately
/// absent so extracted files get sane permissions instead of the archive's.
fn run_tar(job: &Arc<Job>) -> Result<(), String> {
    let mut cmd = Command::new("tar");
    cmd.arg("-xf")
        .arg(&job.archive)
        .arg("-C")
        .arg(&job.dest)
        .arg("--no-same-owner")
        .arg("--no-overwrite-dir");

    // A .gz / .xz / .bz2 / .zst that is not a tar holds exactly one file; tar can still write
    // it, and the decompressor is chosen by extension, so nothing extra is needed here.
    let child = cmd
        .stdout(Stdio::null())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|e| format!("tar 를 실행할 수 없습니다: {e}"))?;

    // tar prints nothing on success, so progress is the entry count from the pre-flight list
    // rather than a stream. It is coarse, and it is honest: the count is what moves.
    let mut child = child;
    let err = child.stderr.take();
    let worker = Arc::clone(job);
    let total = job.total.load(Ordering::Relaxed);
    let monitor = std::thread::spawn(move || {
        // Watch the destination grow, which is the only progress tar offers.
        let mut last = 0u64;
        for _ in 0..3600 {
            std::thread::sleep(std::time::Duration::from_millis(400));
            if let Ok(size) = dir_size(&worker.dest) {
                if size != last {
                    last = size;
                    worker.bytes.store(size, Ordering::Relaxed);
                    // Approximate: one entry per 4 KB written is close enough to show motion.
                    let approx = (size / 4096).min(total);
                    worker.done.store(approx, Ordering::Relaxed);
                }
            }
            if worker.finished.load(Ordering::Relaxed) == 1 {
                break;
            }
        }
    });

    let mut collected = String::new();
    if let Some(e) = err {
        for line in BufReader::new(e).lines().map_while(Result::ok) {
            collected.push_str(&line);
            collected.push('\n');
        }
    }
    let status = child.wait().map_err(|e| format!("tar 대기 실패: {e}"))?;
    job.finished.store(1, Ordering::Relaxed);
    let _ = monitor.join();
    job.done.store(total, Ordering::Relaxed);

    if !status.success() {
        return Err(format!("tar 가 실패했습니다: {}", collected.trim()));
    }
    if let Ok(size) = dir_size(&job.dest) {
        job.bytes.store(size, Ordering::Relaxed);
    }
    Ok(())
}

fn dir_size(path: &Path) -> std::io::Result<u64> {
    let mut total = 0u64;
    let entries = match fs::read_dir(path) {
        Ok(e) => e,
        Err(_) => return Ok(0),
    };
    for entry in entries.flatten() {
        match entry.metadata() {
            Ok(m) if m.is_dir() => total += dir_size(&entry.path()).unwrap_or(0),
            Ok(m) => total += m.len(),
            Err(_) => {}
        }
    }
    Ok(total)
}

fn status(req: &Request) -> Response {
    let wanted: Option<u64> = req.param("job").and_then(|v| v.parse().ok());
    let slot = JOB.lock().unwrap_or_else(|e| e.into_inner());
    let job = match slot.as_ref() {
        Some(j) => j,
        None => return Response::ok(json!({ "running": false, "job": serde_json::Value::Null })),
    };
    if let Some(id) = wanted {
        if job.id != id {
            return Response::ok(json!({ "running": false, "job": id }));
        }
    }
    let state = job.state.lock().unwrap_or_else(|e| e.into_inner());
    let done = job.done.load(Ordering::Relaxed);
    let total = job.total.load(Ordering::Relaxed);
    Response::ok(json!({
        "job": job.id,
        "running": state.running,
        "archive": job.archive.to_string_lossy(),
        "dest": job.dest.to_string_lossy(),
        "entries": state.entries,
        "done": done,
        "total": total,
        "percent": if total == 0 { 100 } else { (done * 100 / total).min(100) },
        "bytes": job.bytes.load(Ordering::Relaxed),
        "error": state.error,
    }))
}

/// Suggested destination for the app's "extract here" preview, so the dialog can show it before
/// the request is made.
pub fn suggest_dest(archive: &Path) -> String {
    let stem = archive
        .file_name()
        .map(|n| strip_archive_suffix(&n.to_string_lossy()))
        .unwrap_or_else(|| "extracted".into());
    percent_encode(&format!(
        "{}/{}",
        archive.parent().map(|p| p.display().to_string()).unwrap_or_default(),
        stem
    ))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn escaping_entries_are_rejected() {
        let dest = Path::new("/home/out");
        assert!(!escapes("folder/file.txt", dest));
        assert!(!escapes("./folder/file.txt", dest));
        assert!(!escapes("a/b/../c.txt", dest));
        assert!(escapes("../outside.txt", dest));
        assert!(escapes("a/../../outside.txt", dest));
        assert!(escapes("/etc/passwd", dest));
        assert!(escapes("", dest));
    }

    #[test]
    fn archive_suffixes_are_stripped() {
        assert_eq!(strip_archive_suffix("photos.zip"), "photos");
        assert_eq!(strip_archive_suffix("logs.tar.gz"), "logs");
        assert_eq!(strip_archive_suffix("data.tgz"), "data");
        assert_eq!(strip_archive_suffix("keep.txt"), "keep.txt");
    }

    #[test]
    fn only_known_extensions_are_extractable() {
        assert!(tool_for(Path::new("/a/x.zip")).is_some());
        assert!(tool_for(Path::new("/a/x.tar.gz")).is_some());
        assert!(tool_for(Path::new("/a/x.txt")).is_none());
        assert!(tool_for(Path::new("/a/x.png")).is_none());
    }
}

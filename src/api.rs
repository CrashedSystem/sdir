//! The API. Every handler is a plain blocking function; the HTTP layer already gave each
//! request its own thread.
//!
//! Shape of the JSON is deliberately flat and stable, because the Android app renders it
//! directly into a list. Anything the app would otherwise have to compute per row - the
//! human size, the mime type, whether it can be previewed - is computed here once.

use std::fs;
use std::os::unix::fs::{MetadataExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use serde::Serialize;
use serde_json::json;

use crate::config::{self, Config};
use crate::http::{percent_encode, Body, Request, Response};

pub const MAX_BODY_BYTES: usize = 128 * 1024 * 1024;

/// Folders whose contents are never interesting in a file manager and can be enormous.
/// Search and recursive size both skip them unless the caller opts in.
const SKIP_DIRS: &[&str] = &[
    "node_modules",
    ".git",
    ".gradle",
    ".cargo",
    "target",
    "__pycache__",
    ".venv",
    "venv",
    ".cache",
];

#[derive(Serialize)]
pub struct Entry {
    pub name: String,
    pub path: String,
    pub kind: &'static str,
    pub size: u64,
    pub mtime: i64,
    pub mtime_text: String,
    pub mode: u32,
    pub ext: String,
    pub mime: String,
    pub hidden: bool,
    pub symlink: bool,
    pub target: Option<String>,
    pub preview: &'static str,
}

pub fn route(config: &Config, req: &Request, stats: &serde_json::Value) -> Response {
    let path = match req.path.as_str() {
        "/api/health" => return Response::ok(stats.clone()),
        "/api/roots" => return roots_response(config),
        "/api/places" => return places_response(config),
        "/api/pins" => return crate::pins::route(config, req),
        "/api/hosts" | "/api/hosts/list" | "/api/hosts/read" | "/api/hosts/stat"
        | "/api/hosts/mkdir" | "/api/hosts/rename" | "/api/hosts/delete"
        | "/api/hosts/copy" | "/api/hosts/move" => return crate::remote::route(config, req),
        "/api/list" => return list_response(config, req),
        "/api/stat" => return stat_response(config, req),
        "/api/search" => return search_response(config, req),
        "/api/read" => return read_response(config, req),
        "/api/write" => return audit(req, write_response(config, req)),
        "/api/mkdir" => return audit(req, mkdir_response(config, req)),
        "/api/rename" => return audit(req, rename_response(config, req)),
        "/api/copy" => return audit(req, copy_response(config, req, false)),
        "/api/move" => return audit(req, copy_response(config, req, true)),
        "/api/delete" => return audit(req, delete_response(config, req)),
        "/api/usage" => return usage_response(config, req),
        "/api/system/status" | "/api/system/enable" | "/api/system/list"
        | "/api/system/read" | "/api/system/stat" | "/api/system/write"
        | "/api/system/mkdir" | "/api/system/rename" | "/api/system/delete"
            => return crate::system::route(config, req),
        "/api/thumb" => return crate::thumb::route(config, req),
        "/api/extract" | "/api/extract/status" => return crate::extract::route(config, req),
        other => other.to_string(),
    };

    // A path this router did not define. Answering with a listing would hide typos in the
    // app, so say so plainly.
    Response::not_found(&format!("no route for {path}"))
}

/// Anything that changes the disk gets a log line naming the client and the outcome.
///
/// The daemon is reachable by any process on the device that can read the token file, so a
/// record of "who deleted what" is the only way to answer that question afterwards.
fn audit(req: &Request, response: Response) -> Response {
    let mut targets: Vec<String> = Vec::new();
    if let Ok(body) = serde_json::from_slice::<serde_json::Value>(&req.body) {
        for key in ["path", "dest"] {
            if let Some(v) = body.get(key).and_then(|v| v.as_str()) {
                targets.push(v.to_string());
            }
        }
        if let Some(items) = body.get("paths").and_then(|v| v.as_array()) {
            for item in items.iter().filter_map(|v| v.as_str()) {
                targets.push(item.to_string());
            }
        }
    }
    crate::http::logf(&format!(
        "{} {} -> {} [{}] {}",
        req.remote,
        req.path,
        response.status,
        targets.join(" "),
        if response.status < 400 { "ok" } else { "refused" }
    ));
    response
}

fn roots_response(config: &Config) -> Response {
    let roots: Vec<serde_json::Value> = config
        .roots
        .iter()
        .map(|root| {
            let (name, label) = match root.to_string_lossy().as_ref() {
                p if p == config.home.to_string_lossy() => ("home", "Termux 홈"),
                "/storage/emulated/0" => ("shared", "내부 저장소"),
                _ => ("other", "다른 위치"),
            };
            json!({
                "name": name,
                "label": label,
                "path": root.to_string_lossy(),
                "writable": config::inside_roots(root, &config.writable_roots)
                    && is_writable(root),
            })
        })
        .collect();
    Response::ok(json!({ "roots": roots, "home": config.home.to_string_lossy() }))
}

/// The sidebar's fixed section: exactly two places.
///
/// <p>It used to be ten guessed locations (DCIM, Movies, Music, Documents...), which is a list
/// nobody read. The two that matter are the tree this app exists for and the phone's shared
/// storage; everything else is a pin the user made, in the section below.
#[derive(Serialize)]
pub struct Place {
    name: &'static str,
    label: &'static str,
    path: String,
    icon: &'static str,
    exists: bool,
}

fn places_response(config: &Config) -> Response {
    let home = config.home.to_string_lossy().into_owned();
    let shared = "/storage/emulated/0".to_string();

    let candidates: Vec<(&'static str, &'static str, String, &'static str)> = vec![
        ("home", "Termux 홈", home.clone(), "home"),
        ("shared", "내부 저장소", shared.clone(), "storage"),
    ];

    let places: Vec<Place> = candidates
        .into_iter()
        .filter(|(_, _, path, _)| config::inside_roots(Path::new(path), &config.roots))
        .map(|(name, label, path, icon)| Place {
            name,
            label,
            exists: Path::new(&path).is_dir(),
            path,
            icon,
        })
        .collect();

    Response::ok(json!({
        "places": places,
        "home": home,
        "icons": crate::pins::ICONS,
    }))
}

fn is_writable(path: &Path) -> bool {
    match fs::metadata(path) {
        Ok(meta) => {
            // The mode bits tell the truth for a process running as the owner, which the
            // daemon always is for these roots.
            meta.permissions().mode() & 0o200 != 0 && (meta.mode() & 0o111 != 0)
        }
        Err(_) => false,
    }
}

/// Resolve `path` from the request and refuse anything outside the allowlist.
fn resolve(config: &Config, req: &Request) -> Result<PathBuf, Response> {
    let raw = req.param("path").unwrap_or("~");
    let path = config::normalize(raw, &config.home);
    if !config::inside_roots(&path, &config.roots) {
        return Err(Response::forbidden(&format!(
            "{} 은(는) 허용된 범위 밖입니다",
            path.display()
        )));
    }
    Ok(path)
}

fn json_path(path: &Path) -> String {
    path.to_string_lossy().into_owned()
}

fn uri(path: &Path) -> String {
    percent_encode(&json_path(path))
}

fn entry_for(path: &Path, name: Option<&str>) -> std::io::Result<Entry> {
    let meta = fs::symlink_metadata(path)?;
    let is_symlink = meta.file_type().is_symlink();
    // For a symlink, report the target's kind and size: a folder reached through a link
    // should open like a folder, not be listed as an opaque blob.
    let effective = if is_symlink {
        fs::metadata(path).unwrap_or_else(|_| meta.clone())
    } else {
        meta.clone()
    };
    let is_dir = effective.is_dir();
    let size = effective.len();
    let mtime = effective
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let file_name = name
        .map(|s| s.to_string())
        .unwrap_or_else(|| path.file_name().map(|s| s.to_string_lossy().into_owned()).unwrap_or_else(|| json_path(path)));
    let ext = path
        .extension()
        .map(|e| e.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();

    let mime = if is_dir {
        "inode/directory".to_string()
    } else {
        mime_for(&ext)
    };
    let preview = preview_kind(&ext, is_dir);

    Ok(Entry {
        hidden: file_name.starts_with('.'),
        name: file_name,
        path: json_path(path),
        kind: if is_dir { "dir" } else { "file" },
        size: if is_dir { 0 } else { size },
        mtime,
        mtime_text: crate::time_text(mtime),
        mode: effective.mode() & 0o7777,
        ext,
        mime,
        symlink: is_symlink,
        target: if is_symlink {
            fs::read_link(path).ok().map(|t| json_path(&t))
        } else {
            None
        },
        preview,
    })
}

fn preview_kind(ext: &str, is_dir: bool) -> &'static str {
    if is_dir {
        return "dir";
    }
    match ext {
        "png" | "jpg" | "jpeg" | "webp" | "gif" | "bmp" | "heic" | "avif" => "image",
        "mp4" | "mkv" | "webm" | "mov" | "3gp" | "avi" => "video",
        "mp3" | "m4a" | "flac" | "ogg" | "wav" | "opus" | "aac" => "audio",
        // Markdown gets its own kind: it is readable as plain text, but it is the one text
        // format where showing the source instead of the rendering is a failure. The app
        // renders it and falls back to the editor for the raw view.
        "md" | "markdown" => "markdown",
        "txt" | "log" | "toml" | "yml" | "yaml" | "conf" | "ini" | "env" => "text",
        "rs" | "py" | "js" | "ts" | "tsx" | "jsx" | "java" | "kt" | "c" | "h" | "cpp" | "go"
        | "sh" | "bash" | "json" | "xml" | "html" | "css" | "sql" => "code",
        "zip" | "tar" | "gz" | "xz" | "zst" | "7z" | "apk" | "jar" => "archive",
        "pdf" => "pdf",
        _ => "none",
    }
}

pub fn mime_for(ext: &str) -> String {
    let m = match ext {
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "bmp" => "image/bmp",
        "heic" => "image/heic",
        "avif" => "image/avif",
        "mp4" => "video/mp4",
        "webm" => "video/webm",
        "mkv" => "video/x-matroska",
        "mov" => "video/quicktime",
        "3gp" => "video/3gpp",
        "mp3" => "audio/mpeg",
        "m4a" => "audio/mp4",
        "flac" => "audio/flac",
        "ogg" | "opus" => "audio/ogg",
        "wav" => "audio/wav",
        "aac" => "audio/aac",
        "pdf" => "application/pdf",
        "zip" => "application/zip",
        "apk" => "application/vnd.android.package-archive",
        "json" => "application/json",
        "txt" | "log" | "md" | "rs" | "py" | "js" | "ts" | "tsx" | "jsx" | "java" | "kt"
        | "c" | "h" | "cpp" | "go" | "sh" | "bash" | "toml" | "yml" | "yaml" | "conf" | "ini"
        | "env" | "xml" | "html" | "css" | "sql" => "text/plain",
        _ => "application/octet-stream",
    };
    m.to_string()
}

fn list_response(config: &Config, req: &Request) -> Response {
    let dir = match resolve(config, req) {
        Ok(p) => p,
        Err(r) => return r,
    };
    let show_hidden = req.param("hidden").map(|v| v == "1" || v == "true").unwrap_or(false);
    let sort = req.param("sort").unwrap_or("name");

    let read = match fs::read_dir(&dir) {
        Ok(r) => r,
        Err(e) => return io_error(&dir, e),
    };

    let mut entries: Vec<Entry> = Vec::new();
    for item in read.flatten() {
        let name = item.file_name().to_string_lossy().into_owned();
        if !show_hidden && name.starts_with('.') {
            continue;
        }
        match entry_for(&item.path(), Some(&name)) {
            Ok(e) => entries.push(e),
            // A file deleted between readdir and stat is normal on a phone; skip it rather
            // than failing the whole listing.
            Err(_) => continue,
        }
    }

    sort_entries(&mut entries, sort);

    // The parent is only offered when it is inside the roots. `/data/data/com.termux` has a
    // parent - `/data/data` - that this process cannot read at all, and Android will not grant
    // it: the directory is execute-only for the app's own uid. Reporting it would draw a
    // breadcrumb chip that answers 403, so the chain simply stops at the outermost root.
    let parent = dir
        .parent()
        .filter(|p| config::inside_roots(p, &config.roots))
        .map(uri);
    let counts = entries.iter().fold((0, 0), |(d, f), e| {
        if e.kind == "dir" {
            (d + 1, f)
        } else {
            (d, f + 1)
        }
    });

    Response::ok(json!({
        "path": json_path(&dir),
        "parent": parent,
        "name": dir.file_name().map(|s| s.to_string_lossy()).unwrap_or_else(|| "/".into()),
        "dirs": counts.0,
        "files": counts.1,
        "entries": entries,
    }))
}

fn sort_entries(entries: &mut [Entry], sort: &str) {
    // "dir" < "file" lexically, so comparing kinds ascending puts folders first - which is
    // what every file manager does and what the app's list assumes.
    match sort {
        "size" => entries.sort_by(|a, b| {
            a.kind
                .cmp(&b.kind)
                .then(b.size.cmp(&a.size))
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        }),
        "mtime" => entries.sort_by(|a, b| {
            a.kind
                .cmp(&b.kind)
                .then(b.mtime.cmp(&a.mtime))
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        }),
        "ext" => entries.sort_by(|a, b| {
            a.kind
                .cmp(&b.kind)
                .then_with(|| a.ext.cmp(&b.ext))
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        }),
        _ => entries.sort_by(|a, b| {
            a.kind
                .cmp(&b.kind)
                .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
        }),
    }
}

fn stat_response(config: &Config, req: &Request) -> Response {
    let path = match resolve(config, req) {
        Ok(p) => p,
        Err(r) => return r,
    };
    match entry_for(&path, None) {
        Ok(entry) => Response::ok(json!({ "entry": entry })),
        Err(e) => io_error(&path, e),
    }
}

fn read_response(config: &Config, req: &Request) -> Response {
    let path = match resolve(config, req) {
        Ok(p) => p,
        Err(r) => return r,
    };
    if !path.exists() {
        return Response::not_found(&json_path(&path));
    }
    if !path.is_file() {
        return Response::bad_request("폴더는 읽을 수 없습니다");
    }

    let meta = match fs::metadata(&path) {
        Ok(m) => m,
        Err(e) => return io_error(&path, e),
    };
    let total = meta.len();
    let ext = path
        .extension()
        .map(|e| e.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    let mime = mime_for(&ext);
    let inline = preview_kind(&ext, false) != "none";

    let mut response = match fs::File::open(&path) {
        Ok(file) => {
            let range = crate::http::parse_range(req.header("range"), total);
            match range {
                Some((offset, length)) => {
                    let mut r = Response {
                        status: 206,
                        content_type: mime.clone(),
                        body: Body::File { file, offset, length },
                        extra_headers: vec![(
                            "Content-Range".to_string(),
                            format!("bytes {}-{}/{}", offset, offset + length - 1, total),
                        )],
                    };
                    r.extra_headers.push(("Accept-Ranges".into(), "bytes".into()));
                    r
                }
                None => Response {
                    status: 200,
                    content_type: mime.clone(),
                    body: Body::File { file, offset: 0, length: total },
                    extra_headers: vec![("Accept-Ranges".into(), "bytes".into())],
                },
            }
        }
        Err(e) => return io_error(&path, e),
    };

    if !inline {
        let name = path.file_name().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
        response.extra_headers.push((
            "Content-Disposition".into(),
            format!("attachment; filename*=UTF-8''{}", percent_encode(&name)),
        ));
    }
    response
}

fn body_json(req: &Request) -> Result<serde_json::Value, Response> {
    if req.body.is_empty() {
        return Ok(json!({}));
    }
    serde_json::from_slice(&req.body)
        .map_err(|e| Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")))
}

/// The one gate every mutating request goes through: read first, then write.
///
/// A path is allowed for reading anywhere inside the roots (so the breadcrumb can walk up to
/// the Termux data directory), but writes are limited to the user's own trees.
fn writable(config: &Config, path: &Path) -> Result<(), Response> {
    let ok = config::inside_roots(path, &config.writable_roots);
    if ok {
        return Ok(());
    }
    Err(Response::forbidden(&format!(
        "{} 은(는) 읽기 전용입니다",
        path.display()
    )))
}

fn path_from(body: &serde_json::Value, key: &str, config: &Config, req: Option<&Request>) -> Result<PathBuf, Response> {
    if let Some(value) = body.get(key).and_then(|v| v.as_str()) {
        let path = config::normalize(value, &config.home);
        if !config::inside_roots(&path, &config.roots) {
            return Err(Response::forbidden(&format!(
                "{} 은(는) 허용된 범위 밖입니다",
                path.display()
            )));
        }
        if matches!(key, "dest") {
            // The destination is where something will be written, so it gets the write check
            // here; the source is only read.
            writable(config, &path)?;
        }
        return Ok(path);
    }
    match req {
        Some(r) => resolve(config, r).map_err(|_| Response::bad_request(&format!("`{key}` 가 필요합니다"))),
        None => Err(Response::bad_request(&format!("`{key}` 가 필요합니다"))),
    }
}

/// Reject names that would escape the folder or confuse the listing.
fn validate_name(name: &str) -> Result<(), Response> {
    if name.is_empty() {
        return Err(Response::bad_request("이름이 비었습니다"));
    }
    if name == "." || name == ".." {
        return Err(Response::bad_request("`.`, `..` 는 이름이 될 수 없습니다"));
    }
    if name.contains('/') || name.contains('\0') {
        return Err(Response::bad_request("이름에 `/` 나 NUL 은 쓸 수 없습니다"));
    }
    if name.len() > 255 {
        return Err(Response::bad_request("이름이 너무 깁니다"));
    }
    Ok(())
}

/// `a/b.txt` -> `b copy.txt`, `b copy 2.txt`, ... The search stops after 500 tries so a
/// listing full of the same name cannot spin forever.
fn unique_path(target: &Path) -> PathBuf {
    if !target.exists() {
        return target.to_path_buf();
    }
    let stem = target
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();
    let ext = target.extension().map(|s| s.to_string_lossy().into_owned());
    let parent = target.parent().map(|p| p.to_path_buf()).unwrap_or_default();
    for n in 1..500 {
        let suffix = if n == 1 { " copy".to_string() } else { format!(" copy {n}") };
        let candidate_name = match &ext {
            Some(e) => format!("{stem}{suffix}.{e}"),
            None => format!("{stem}{suffix}"),
        };
        let candidate = parent.join(candidate_name);
        if !candidate.exists() {
            return candidate;
        }
    }
    target.to_path_buf()
}

fn mkdir_response(config: &Config, req: &Request) -> Response {
    let body = match body_json(req) {
        Ok(v) => v,
        Err(r) => return r,
    };
    let parent = match path_from(&body, "path", config, Some(req)) {
        Ok(p) => p,
        Err(r) => return r,
    };
    let name = match body.get("name").and_then(|v| v.as_str()) {
        Some(n) => n.to_string(),
        None => return Response::bad_request("`name` 이 필요합니다"),
    };
    if let Err(r) = validate_name(&name) {
        return r;
    }
    if let Err(r) = writable(config, &parent) {
        return r;
    }
    let target = parent.join(&name);
    if target.exists() {
        return Response::error(409, "exists", "같은 이름이 이미 있습니다");
    }
    // `create_dir_all` rather than `create_dir`: the app's "new folder" can be the first
    // thing written into a folder that itself does not exist yet, and a parent that is
    // missing is not an error the user needs to see.
    match fs::create_dir_all(&target) {
        Ok(()) => Response::json(201, json!({ "path": json_path(&target) })),
        Err(e) => io_error(&target, e),
    }
}

fn write_response(config: &Config, req: &Request) -> Response {
    let body = match body_json(req) {
        Ok(v) => v,
        Err(r) => return r,
    };
    let target = match path_from(&body, "path", config, None) {
        Ok(p) => p,
        Err(r) => return r,
    };
    let overwrite = body.get("overwrite").and_then(|v| v.as_bool()).unwrap_or(false);
    let content = body
        .get("content_b64")
        .and_then(|v| v.as_str())
        .and_then(|s| b64_decode(s))
        .or_else(|| body.get("content").and_then(|v| v.as_str()).map(|s| s.as_bytes().to_vec()));

    let bytes = match content {
        Some(b) => b,
        None => return Response::bad_request("`content` 또는 `content_b64` 가 필요합니다"),
    };
    if bytes.len() > MAX_BODY_BYTES {
        return Response::error(413, "too_large", "파일이 너무 큽니다");
    }
    if let Err(r) = writable(config, &target) {
        return r;
    }
    if target.exists() && !overwrite {
        return Response::error(409, "exists", "이미 있습니다. 덮어쓰려면 overwrite=true");
    }
    if let Some(parent) = target.parent() {
        if let Err(e) = fs::create_dir_all(parent) {
            return io_error(parent, e);
        }
    }
    match fs::write(&target, &bytes) {
        Ok(()) => Response::ok(json!({ "path": json_path(&target), "size": bytes.len() })),
        Err(e) => io_error(&target, e),
    }
}

fn rename_response(config: &Config, req: &Request) -> Response {
    let body = match body_json(req) {
        Ok(v) => v,
        Err(r) => return r,
    };
    let source = match path_from(&body, "path", config, Some(req)) {
        Ok(p) => p,
        Err(r) => return r,
    };
    let name = match body.get("name").and_then(|v| v.as_str()) {
        Some(n) => n.to_string(),
        None => return Response::bad_request("`name` 이 필요합니다"),
    };
    if let Err(r) = validate_name(&name) {
        return r;
    }
    if !source.exists() {
        return Response::not_found(&json_path(&source));
    }
    let parent = match source.parent() {
        Some(p) => p.to_path_buf(),
        None => return Response::bad_request("루트는 이름을 바꿀 수 없습니다"),
    };
    if let Err(r) = writable(config, &source) {
        return r;
    }
    let target = parent.join(&name);
    if target == source {
        return Response::ok(json!({ "path": json_path(&source) }));
    }
    if target.exists() {
        return Response::error(409, "exists", "같은 이름이 이미 있습니다");
    }
    match fs::rename(&source, &target) {
        Ok(()) => Response::ok(json!({ "path": json_path(&target) })),
        Err(e) => io_error(&target, e),
    }
}

fn copy_response(config: &Config, req: &Request, is_move: bool) -> Response {
    let body = match body_json(req) {
        Ok(v) => v,
        Err(r) => return r,
    };
    let source = match path_from(&body, "path", config, Some(req)) {
        Ok(p) => p,
        Err(r) => return r,
    };
    if !source.exists() {
        return Response::not_found(&json_path(&source));
    }

    let target = match body.get("dest").and_then(|v| v.as_str()) {
        Some(dest) => {
            let raw = config::normalize(dest, &config.home);
            if !config::inside_roots(&raw, &config.roots) {
                return Response::forbidden("대상이 허용된 범위 밖입니다");
            }
            // A directory destination means "put it inside here"; anything else is the
            // full new name.
            if raw.is_dir() {
                match source.file_name() {
                    Some(name) => raw.join(name),
                    None => return Response::bad_request("원본 이름을 알 수 없습니다"),
                }
            } else {
                raw
            }
        }
        None => return Response::bad_request("`dest` 가 필요합니다"),
    };

    if target.starts_with(&source) && source.is_dir() {
        return Response::bad_request("폴더를 자기 안으로 옮길 수 없습니다");
    }

    let rename_ok = body.get("rename").and_then(|v| v.as_bool()).unwrap_or(true);
    let target = if rename_ok { unique_path(&target) } else { target };

    let result = if is_move {
        move_path(&source, &target)
    } else {
        copy_path(&source, &target)
    };

    match result {
        Ok(()) => Response::ok(json!({
            "path": json_path(&target),
            "moved": is_move,
        })),
        Err(e) => io_error(&target, e),
    }
}

fn move_path(source: &Path, target: &Path) -> std::io::Result<()> {
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent)?;
    }
    match fs::rename(source, target) {
        Ok(()) => Ok(()),
        // rename(2) fails with EXDEV across filesystems. That is exactly the home -> shared
        // storage case on Android (different mount), so fall back to copy-then-remove.
        Err(e) if e.raw_os_error() == Some(libc::EXDEV) => {
            copy_path(source, target)?;
            remove_path(source)
        }
        Err(e) => Err(e),
    }
}

fn copy_path(source: &Path, target: &Path) -> std::io::Result<()> {
    let meta = fs::symlink_metadata(source)?;
    if meta.file_type().is_symlink() {
        // Recreate the link rather than following it: copying a link to a 30 GiB video
        // should not copy 30 GiB.
        let dest = fs::read_link(source)?;
        let _ = fs::remove_file(target);
        return std::os::unix::fs::symlink(dest, target);
    }
    if meta.is_dir() {
        fs::create_dir_all(target)?;
        for item in fs::read_dir(source)? {
            let item = item?;
            copy_path(&item.path(), &target.join(item.file_name()))?;
        }
        let _ = fs::set_permissions(target, meta.permissions());
        return Ok(());
    }
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent)?;
    }
    fs::copy(source, target)?;
    let _ = fs::set_permissions(target, meta.permissions());
    Ok(())
}

fn remove_path(path: &Path) -> std::io::Result<()> {
    let meta = fs::symlink_metadata(path)?;
    if meta.is_dir() {
        fs::remove_dir_all(path)
    } else {
        fs::remove_file(path)
    }
}

fn delete_response(config: &Config, req: &Request) -> Response {
    let body = match body_json(req) {
        Ok(v) => v,
        Err(r) => return r,
    };
    let list: Vec<String> = match body.get("paths") {
        Some(serde_json::Value::Array(items)) => items
            .iter()
            .filter_map(|v| v.as_str().map(|s| s.to_string()))
            .collect(),
        _ => match body.get("path").and_then(|v| v.as_str()) {
            Some(one) => vec![one.to_string()],
            None => return Response::bad_request("`paths` 가 필요합니다"),
        },
    };
    if list.is_empty() {
        return Response::bad_request("지울 것이 없습니다");
    }

    let mut removed = Vec::new();
    let mut failed = Vec::new();
    for raw in list {
        let path = config::normalize(&raw, &config.home);
        if !config::inside_roots(&path, &config.roots) {
            failed.push(json!({ "path": raw, "error": "허용된 범위 밖" }));
            continue;
        }
        // Deleting a root itself would leave the app with no place to stand.
        if config.roots.iter().any(|r| r == &path) {
            failed.push(json!({ "path": raw, "error": "루트는 지울 수 없습니다" }));
            continue;
        }
        if !config::inside_roots(&path, &config.writable_roots) {
            failed.push(json!({ "path": raw, "error": "읽기 전용입니다" }));
            continue;
        }
        match remove_path(&path) {
            Ok(()) => removed.push(raw),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {
                // Already gone is the outcome the caller wanted.
                removed.push(raw)
            }
            Err(e) => failed.push(json!({ "path": raw, "error": e.to_string() })),
        }
    }

    // Nothing deleted and something refused is a failure, not a partial success: the app
    // shows one toast, and "200" would make it say the delete worked.
    if removed.is_empty() && !failed.is_empty() {
        return Response::json(403, json!({ "error": "forbidden", "removed": removed, "failed": failed }));
    }
    Response::ok(json!({ "removed": removed, "failed": failed }))
}

/// Recursive search by substring, case-insensitive.
///
/// Bounded three ways - depth, result count, and elapsed time - because the walk runs while
/// the user waits, and a search that takes four minutes is a search the app has to cancel.
fn search_response(config: &Config, req: &Request) -> Response {
    let root = match resolve(config, req) {
        Ok(p) => p,
        Err(r) => return r,
    };
    let needle = match req.param("q") {
        Some(q) if !q.trim().is_empty() => q.trim().to_lowercase(),
        _ => return Response::bad_request("`q` 가 필요합니다"),
    };
    let limit: usize = req
        .param("limit")
        .and_then(|v| v.parse().ok())
        .unwrap_or(300)
        .min(2000);
    let max_depth: usize = req
        .param("depth")
        .and_then(|v| v.parse().ok())
        .unwrap_or(8)
        .min(32);
    let include_hidden = req.param("hidden").map(|v| v == "1").unwrap_or(false);

    let started = std::time::Instant::now();
    let deadline = started + std::time::Duration::from_millis(4000);
    let mut results: Vec<Entry> = Vec::new();
    let mut truncated = false;

    let mut stack: Vec<(PathBuf, usize)> = vec![(root.clone(), 0)];
    while let Some((dir, depth)) = stack.pop() {
        if results.len() >= limit || std::time::Instant::now() > deadline {
            truncated = true;
            break;
        }
        let read = match fs::read_dir(&dir) {
            Ok(r) => r,
            Err(_) => continue,
        };
        for item in read.flatten() {
            let name = item.file_name().to_string_lossy().into_owned();
            if !include_hidden && name.starts_with('.') {
                continue;
            }
            let path = item.path();
            let is_dir = item.file_type().map(|t| t.is_dir()).unwrap_or(false);
            if name.to_lowercase().contains(&needle) {
                if let Ok(entry) = entry_for(&path, Some(&name)) {
                    results.push(entry);
                    if results.len() >= limit {
                        truncated = true;
                        break;
                    }
                }
            }
            if is_dir && depth < max_depth && !SKIP_DIRS.contains(&name.as_str()) {
                stack.push((path, depth + 1));
            }
        }
    }

    Response::ok(json!({
        "query": needle,
        "root": json_path(&root),
        "count": results.len(),
        "truncated": truncated,
        "elapsed_ms": started.elapsed().as_millis(),
        "entries": results,
    }))
}

fn usage_response(config: &Config, req: &Request) -> Response {
    let path = match resolve(config, req) {
        Ok(p) => p,
        Err(r) => return r,
    };
    let (size, files, dirs) = dir_usage(&path, 64);
    Response::ok(json!({
        "path": json_path(&path),
        "bytes": size,
        "human": human_size(size),
        "files": files,
        "dirs": dirs,
    }))
}

/// 1536 -> "1.5 KB". Base 1024, one decimal, matching what the app shows in a row.
fn human_size(bytes: u64) -> String {
    if bytes < 1024 {
        return format!("{bytes} B");
    }
    let units = ["KB", "MB", "GB", "TB"];
    let mut value = bytes as f64;
    let mut unit = 0usize;
    while value >= 1024.0 && unit < units.len() - 1 {
        value /= 1024.0;
        unit += 1;
    }
    if value >= 100.0 {
        format!("{value:.0} {}", units[unit])
    } else {
        format!("{value:.1} {}", units[unit])
    }
}

fn dir_usage(path: &Path, depth_left: u32) -> (u64, u64, u64) {
    let mut size = 0u64;
    let mut files = 0u64;
    let mut dirs = 0u64;
    let read = match fs::read_dir(path) {
        Ok(r) => r,
        Err(_) => return (0, 0, 0),
    };
    for item in read.flatten() {
        let meta = match item.metadata() {
            Ok(m) => m,
            Err(_) => continue,
        };
        if meta.is_dir() {
            dirs += 1;
            if depth_left > 0 {
                let (s, f, d) = dir_usage(&item.path(), depth_left - 1);
                size += s;
                files += f;
                dirs += d;
            }
        } else {
            files += 1;
            size += meta.len();
        }
    }
    (size, files, dirs)
}

pub fn io_error(path: &Path, e: std::io::Error) -> Response {
    let message = format!("{}: {e}", path.display());
    match e.kind() {
        std::io::ErrorKind::NotFound => Response::not_found(&message),
        std::io::ErrorKind::PermissionDenied => Response::forbidden(&message),
        _ => Response::server_error(&message),
    }
}

/// Write a small helper for the `write` endpoint's base64 input, since the app sends bytes
/// as text when it has no multipart support. Hand-rolled to avoid a dependency for one
/// function.
pub fn b64_decode(input: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(input.len() * 3 / 4);
    let mut buf: u32 = 0;
    let mut bits = 0u32;
    for c in input.bytes() {
        let value = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            b'=' => break,
            b'\n' | b'\r' | b' ' | b'\t' => continue,
            _ => return None,
        };
        buf = (buf << 6) | value as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((buf >> bits) as u8);
        }
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_decodes_padding_and_url_alphabet() {
        assert_eq!(b64_decode("aGVsbG8=").unwrap(), b"hello");
        assert_eq!(b64_decode("aGVsbG8").unwrap(), b"hello");
        assert_eq!(b64_decode("-_8=").unwrap(), vec![0xfb, 0xff]);
    }

    #[test]
    fn names_cannot_escape_their_folder() {
        assert!(validate_name("ok.txt").is_ok());
        assert!(validate_name("..").is_err());
        assert!(validate_name("a/b").is_err());
        assert!(validate_name("").is_err());
    }

    #[test]
    fn unique_names_get_a_copy_suffix() {
        let dir = std::env::temp_dir().join(format!("sdir-test-{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let first = dir.join("note.txt");
        fs::write(&first, b"x").unwrap();
        let next = unique_path(&first);
        assert_eq!(next.file_name().unwrap().to_string_lossy(), "note copy.txt");
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn sizes_and_kinds_are_tagged_for_the_app() {
        assert_eq!(preview_kind("png", false), "image");
        assert_eq!(preview_kind("rs", false), "code");
        assert_eq!(preview_kind("", true), "dir");
    }
}

//! Pinned folders: the sidebar's second section.
//!
//! The first section is fixed - the Termux home and the internal storage, the two trees this
//! app exists for. Everything else is what the user pinned, and a pin is a folder plus an
//! icon plus a name they chose. Storing it here rather than in the app's SharedPreferences is
//! deliberate: the same file browser may later be driven by another client (a widget, a
//! desktop shell), and a pin that only exists inside one app is a pin that is lost.

use std::fs;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use serde_json::json;

use crate::config::{self, Config};
use crate::http::{Request, Response};

/// A pinned folder.
#[derive(Serialize, Deserialize, Clone)]
pub struct Pin {
    /// Stable id, so renaming does not move it in the list.
    pub id: u64,
    pub path: String,
    /// What the user typed. Empty means "use the folder's name".
    #[serde(default)]
    pub label: String,
    /// Icon key: folder, home, image, video, audio, code, document, download, storage, star.
    #[serde(default = "default_icon")]
    pub icon: String,
}

fn default_icon() -> String {
    "folder".into()
}

#[derive(Serialize, Deserialize, Default)]
struct PinsFile {
    #[serde(default)]
    pins: Vec<Pin>,
}

fn pins_path(config: &Config) -> PathBuf {
    config.rundir.join("pins.json")
}

fn load(config: &Config) -> PinsFile {
    fs::read_to_string(pins_path(config))
        .ok()
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default()
}

fn save(config: &Config, file: &PinsFile) -> std::io::Result<()> {
    let _ = config.ensure_rundir();
    let path = pins_path(config);
    // Write beside and rename: a half-written pins file would lose every pin, and this file is
    // the only copy.
    let tmp = path.with_extension("json.tmp");
    fs::write(&tmp, serde_json::to_vec_pretty(file)?)?;
    fs::rename(&tmp, &path)
}

pub fn route(config: &Config, req: &Request) -> Response {
    match req.path.as_str() {
        "/api/pins" => {
            if req.method == "POST" || req.method == "DELETE" {
                mutate(config, req)
            } else {
                list(config)
            }
        }
        other => Response::not_found(&format!("no route for {other}")),
    }
}

fn list(config: &Config) -> Response {
    let file = load(config);
    // Drop pins whose folder is gone, and report that they were dropped: a pin to a deleted
    // folder that silently refuses to open is worse than one that disappears.
    let mut kept = Vec::new();
    let mut dropped = Vec::new();
    for pin in file.pins {
        let path = Path::new(&pin.path);
        if path.is_dir() && config::inside_roots(path, &config.roots) {
            kept.push(pin);
        } else {
            dropped.push(pin.path);
        }
    }
    if !dropped.is_empty() {
        let _ = save(config, &PinsFile { pins: kept.clone() });
    }
    Response::ok(json!({ "pins": kept, "dropped": dropped }))
}

fn mutate(config: &Config, req: &Request) -> Response {
    // A DELETE with no body is not a parse error: the id is in the query string. Parsing first
    // made every delete fail with "본문이 JSON 이 아닙니다".
    let body: serde_json::Value = if req.body.is_empty() {
        json!({})
    } else {
        match serde_json::from_slice(&req.body) {
            Ok(v) => v,
            Err(e) => return Response::bad_request(&format!("본문이 JSON 이 아닙니다: {e}")),
        }
    };
    let mut file = load(config);

    if req.method == "DELETE" {
        // The id may arrive in the body or the query; HttpURLConnection will not send a body
        // with DELETE, so the query form is the one the app uses.
        let id = match body
            .get("id")
            .and_then(|v| v.as_u64())
            .or_else(|| req.param("id").and_then(|v| v.parse::<u64>().ok()))
        {
            Some(v) => v,
            None => return Response::bad_request("`id` 가 필요합니다"),
        };
        file.pins.retain(|p| p.id != id);
        return match save(config, &file) {
            Ok(()) => Response::ok(json!({ "removed": id })),
            Err(e) => Response::server_error(&format!("핀을 저장할 수 없습니다: {e}")),
        };
    }

    // POST with an id updates an existing pin (label or icon); without one it creates.
    let raw_path = body.get("path").and_then(|v| v.as_str()).unwrap_or("");
    let existing = body.get("id").and_then(|v| v.as_u64()).and_then(|id| {
        file.pins.iter_mut().find(|p| p.id == id)
    });

    match existing {
        Some(pin) => {
            if let Some(label) = body.get("label").and_then(|v| v.as_str()) {
                pin.label = label.to_string();
            }
            if let Some(icon) = body.get("icon").and_then(|v| v.as_str()) {
                pin.icon = icon.to_string();
            }
            let id = pin.id;
            match save(config, &file) {
                Ok(()) => Response::ok(json!({ "id": id })),
                Err(e) => Response::server_error(&format!("핀을 저장할 수 없습니다: {e}")),
            }
        }
        None => {
            if raw_path.is_empty() {
                return Response::bad_request("`path` 가 필요합니다");
            }
            let path = config::normalize(raw_path, &config.home);
            if !config::inside_roots(&path, &config.roots) {
                return Response::forbidden("허용된 범위 밖입니다");
            }
            if !path.is_dir() {
                return Response::bad_request("폴더만 고정할 수 있습니다");
            }
            let canonical = path.to_string_lossy().into_owned();
            if file.pins.iter().any(|p| p.path == canonical) {
                return Response::error(409, "exists", "이미 고정된 폴더입니다");
            }
            let id = file.pins.iter().map(|p| p.id).max().unwrap_or(0) + 1;
            file.pins.push(Pin {
                id,
                path: canonical,
                label: body.get("label").and_then(|v| v.as_str()).unwrap_or("").to_string(),
                // Default the icon to whatever the folder mostly holds, so a pin to a photo
                // folder already looks like one; the user can change it.
                icon: body
                    .get("icon")
                    .and_then(|v| v.as_str())
                    .map(|s| s.to_string())
                    .unwrap_or_else(|| suggest_icon(&path)),
            });
            match save(config, &file) {
                Ok(()) => Response::json(201, json!({ "id": id })),
                Err(e) => Response::server_error(&format!("핀을 저장할 수 없습니다: {e}")),
            }
        }
    }
}

/// Look at a folder's contents to guess an icon. Cheap: the first dozen entries.
fn suggest_icon(path: &Path) -> String {
    let name = path
        .file_name()
        .map(|n| n.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();
    if name == "home" {
        return "home".into();
    }
    if name.contains("download") {
        return "download".into();
    }
    if name.contains("picture") || name.contains("photo") || name == "dcim" {
        return "image".into();
    }
    if name.contains("movie") || name.contains("video") {
        return "video".into();
    }
    if name.contains("music") || name.contains("audio") {
        return "audio".into();
    }
    if name.contains("doc") {
        return "document".into();
    }

    let mut images = 0;
    let mut code = 0;
    let mut total = 0;
    if let Ok(entries) = fs::read_dir(path) {
        for entry in entries.flatten().take(24) {
            total += 1;
            let ext = entry
                .path()
                .extension()
                .map(|e| e.to_string_lossy().to_ascii_lowercase())
                .unwrap_or_default();
            match ext.as_str() {
                "png" | "jpg" | "jpeg" | "webp" | "gif" | "heic" => images += 1,
                "rs" | "py" | "js" | "ts" | "java" | "kt" | "go" | "c" | "h" | "sh" => code += 1,
                _ => {}
            }
        }
    }
    if total > 0 && images * 2 >= total {
        return "image".into();
    }
    if total > 0 && code * 2 >= total {
        return "code".into();
    }
    "folder".into()
}

/// The icon keys the app knows how to draw. Kept here so the two sides cannot disagree about
/// which names are valid.
pub const ICONS: &[&str] = &[
    "folder", "home", "image", "video", "audio", "code", "document", "download", "storage",
    "star",
];

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn icon_names_are_a_fixed_set() {
        assert!(ICONS.contains(&"folder"));
        assert!(ICONS.contains(&"star"));
        assert_eq!(default_icon(), "folder");
    }
}

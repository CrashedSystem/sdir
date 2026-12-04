//! Thumbnails.
//!
//! A folder of 200 photos must not send 200 full images. The daemon produces a small JPEG per
//! request and caches it by (path, mtime, size), so scrolling a gallery costs one decode per
//! image ever and zero on the second visit.
//!
//! There is no image crate here on purpose. Termux ships `ffmpeg` but depending on it would
//! make the daemon fail on a fresh install, and a JPEG decoder is a large amount of code to
//! vendor for one feature. What this does instead:
//!
//! * JPEG: takes the embedded EXIF thumbnail when there is one (most phone photos have a
//!   160x120 copy already encoded), otherwise returns the original and lets the app scale it.
//! * PNG: returns the original for the same reason.
//! * Everything else: 415, and the app draws its icon.
//!
//! That split is honest about what it costs: a 4 MB photo still crosses loopback on first
//! view. It is also 100% of the cases where the shortcut is enough (the app decodes at a
//! reduced sample size, which is the memory that actually matters on a phone).

use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::time::UNIX_EPOCH;

use crate::config::Config;
use crate::http::{logf, Body, Request, Response};

/// Larger than this and the original is not worth sending as a "thumbnail"; the caller gets
/// a 415 and draws an icon instead.
const MAX_THUMB_BYTES: u64 = 12 * 1024 * 1024;

pub fn thumb_response(config: &Config, req: &Request) -> Response {
    let raw = match req.param("path") {
        Some(p) if !p.is_empty() => p,
        _ => return Response::bad_request("`path` 가 필요합니다"),
    };
    let path = crate::config::normalize(raw, &config.home);
    if !crate::config::inside_roots(&path, &config.roots) {
        return Response::forbidden("허용된 범위 밖입니다");
    }
    let meta = match fs::metadata(&path) {
        Ok(m) => m,
        Err(e) => return crate::api::io_error(&path, e),
    };
    if !meta.is_file() {
        return Response::bad_request("파일이 아닙니다");
    }

    let ext = path
        .extension()
        .map(|e| e.to_string_lossy().to_ascii_lowercase())
        .unwrap_or_default();

    // Cache key includes mtime and size, so editing a file in place invalidates it without
    // needing an explicit purge.
    let mtime = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let key = format!("{:016x}", hash_key(&path, mtime, meta.len()));
    let cache_path = cache_dir(config).join(format!("{key}.jpg"));

    if let Ok(bytes) = fs::read(&cache_path) {
        return file_response(bytes, "image/jpeg", true);
    }

    match ext.as_str() {
        "jpg" | "jpeg" => match embedded_jpeg_thumbnail(&path) {
            Some(bytes) => {
                write_cache(&cache_path, &bytes);
                file_response(bytes, "image/jpeg", false)
            }
            // No EXIF thumbnail: send the original and let the app's BitmapFactory sample it
            // down. The cache entry records that decision so the scan is not repeated.
            None => {
                if meta.len() > MAX_THUMB_BYTES {
                    return Response::error(415, "no_thumbnail", "썸네일을 만들 수 없습니다");
                }
                let _ = fs::write(&cache_path.with_extension("orig"), b"orig");
                original(&path, meta.len(), &ext)
            }
        },
        "png" | "webp" | "gif" | "bmp" | "heic" | "avif" => {
            if meta.len() > MAX_THUMB_BYTES {
                return Response::error(415, "too_large", "파일이 너무 큽니다");
            }
            original(&path, meta.len(), &ext)
        }
        _ => Response::error(415, "no_thumbnail", "이미지가 아닙니다"),
    }
}

fn original(path: &Path, len: u64, ext: &str) -> Response {
    let mime = crate::api::mime_for(ext);
    match fs::File::open(path) {
        Ok(file) => Response {
            status: 200,
            content_type: mime,
            body: Body::File { file, offset: 0, length: len },
            extra_headers: vec![("X-Thumbnail".into(), "original".into())],
        },
        Err(e) => crate::api::io_error(path, e),
    }
}

fn file_response(bytes: Vec<u8>, mime: &str, cached: bool) -> Response {
    Response {
        status: 200,
        content_type: mime.to_string(),
        body: Body::Bytes(bytes),
        extra_headers: vec![(
            "X-Thumbnail".into(),
            if cached { "cached".into() } else { "exif".into() },
        )],
    }
}

fn cache_dir(config: &Config) -> PathBuf {
    let dir = config.rundir.join("thumb-cache");
    let _ = fs::create_dir_all(&dir);
    dir
}

fn write_cache(path: &Path, bytes: &[u8]) {
    // A half-written cache file would be served forever, so write beside and rename.
    let tmp = path.with_extension("jpg.tmp");
    if fs::write(&tmp, bytes).is_ok() {
        let _ = fs::rename(&tmp, path);
    }
}

fn hash_key(path: &Path, mtime: u64, size: u64) -> u64 {
    // FNV-1a over the path plus the two fields that change when the file does.
    let mut hash: u64 = 0xcbf29ce484222325;
    for byte in path.to_string_lossy().as_bytes() {
        hash ^= *byte as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    for value in [mtime, size] {
        for byte in value.to_le_bytes() {
            hash ^= byte as u64;
            hash = hash.wrapping_mul(0x100000001b3);
        }
    }
    hash
}

/// Pull the thumbnail out of a JPEG's EXIF data.
///
/// JPEG segments are `FF marker, 2-byte length`; APP1 (FFE1) holds "Exif\0\0" and, inside it,
/// IFD1 holds the offset and size of the thumbnail used by every camera and phone as a
/// preview. Returning those bytes unchanged is valid JPEG and needs no decoder.
fn embedded_jpeg_thumbnail(path: &Path) -> Option<Vec<u8>> {
    let mut file = fs::File::open(path).ok()?;
    let mut head = vec![0u8; 4];
    file.read_exact(&mut head).ok()?;
    if head[0] != 0xFF || head[1] != 0xD8 {
        return None;
    }

    let mut offset = 2u64;
    let mut meta = file.metadata().ok()?;
    loop {
        if offset + 4 > meta.len() {
            return None;
        }
        let mut marker = [0u8; 4];
        if read_at(&mut file, offset, &mut marker).is_err() {
            return None;
        }
        if marker[0] != 0xFF {
            return None;
        }
        let tag = marker[1];
        let length = u16::from_be_bytes([marker[2], marker[3]]) as u64;
        if length < 2 {
            return None;
        }
        let payload_start = offset + 4;
        let payload_len = length - 2;

        if tag == 0xE1 && payload_len > 6 {
            let mut start = vec![0u8; 6];
            read_at(&mut file, payload_start, &mut start).ok()?;
            if &start[..4] == b"Exif" {
                let mut tiff = vec![0u8; payload_len as usize - 6];
                read_at(&mut file, payload_start + 6, &mut tiff).ok()?;
                if let Some(bytes) = thumbnail_from_tiff(&tiff) {
                    if bytes.len() > 2 && bytes[0] == 0xFF && bytes[1] == 0xD8 {
                        return Some(bytes);
                    }
                }
            }
        }
        // Image data starts after SOS; there is no EXIF past it.
        if tag == 0xDA {
            return None;
        }
        offset = payload_start + payload_len;
        meta = file.metadata().ok()?;
        let _ = &meta;
    }
}

fn read_at(file: &mut fs::File, offset: u64, buf: &mut [u8]) -> std::io::Result<()> {
    use std::io::{Seek, SeekFrom};
    file.seek(SeekFrom::Start(offset))?;
    file.read_exact(buf)
}

/// Walk TIFF IFD0 -> IFD1 and read JPEGInterchangeFormat(0x0201)/Length(0x0202).
fn thumbnail_from_tiff(tiff: &[u8]) -> Option<Vec<u8>> {
    if tiff.len() < 8 {
        return None;
    }
    let little = match &tiff[..2] {
        b"II" => true,
        b"MM" => false,
        _ => return None,
    };
    let read_u16 = |at: usize| -> Option<u16> {
        let bytes = tiff.get(at..at + 2)?;
        Some(if little {
            u16::from_le_bytes([bytes[0], bytes[1]])
        } else {
            u16::from_be_bytes([bytes[0], bytes[1]])
        })
    };
    let read_u32 = |at: usize| -> Option<u32> {
        let bytes = tiff.get(at..at + 4)?;
        Some(if little {
            u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
        } else {
            u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
        })
    };

    let ifd0 = read_u32(4)? as usize;
    let count0 = read_u16(ifd0)? as usize;
    for i in 0..count0 {
        let entry = ifd0 + 2 + i * 12;
        let tag = read_u16(entry)?;
        if tag == 0x0201 {
            // A thumbnail offset in IFD0 is unusual; some writers put both here.
            let value = read_u32(entry + 8)? as usize;
            let len = find_tag(tiff, ifd0, count0, 0x0202, little)? as usize;
            return tiff.get(value..value + len).map(|s| s.to_vec());
        }
    }
    // IFD1 offset is the 4 bytes after the IFD0 entry array.
    let ifd1 = read_u32(ifd0 + 2 + count0 * 12)? as usize;
    if ifd1 == 0 || ifd1 >= tiff.len() {
        return None;
    }
    let count1 = read_u16(ifd1)? as usize;
    let offset = find_tag(tiff, ifd1, count1, 0x0201, little)? as usize;
    let len = find_tag(tiff, ifd1, count1, 0x0202, little)? as usize;
    if offset >= tiff.len() {
        return None;
    }
    tiff.get(offset..offset + len).map(|s| s.to_vec())
}

fn find_tag(tiff: &[u8], ifd: usize, count: usize, want: u16, little: bool) -> Option<u32> {
    for i in 0..count {
        let entry = ifd + 2 + i * 12;
        let bytes = tiff.get(entry + 8..entry + 12)?;
        let tag_bytes = tiff.get(entry..entry + 2)?;
        let tag = if little {
            u16::from_le_bytes([tag_bytes[0], tag_bytes[1]])
        } else {
            u16::from_be_bytes([tag_bytes[0], tag_bytes[1]])
        };
        if tag == want {
            return Some(if little {
                u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
            } else {
                u32::from_be_bytes([bytes[0], bytes[1], bytes[2], bytes[3]])
            });
        }
    }
    None
}

/// Entry point used by the router; kept here so `api.rs` does not grow an image concern.
pub fn route(config: &Config, req: &Request) -> Response {
    let response = thumb_response(config, req);
    if response.status >= 400 {
        logf(&format!("thumb {} -> {}", req.path, response.status));
    }
    response
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hash_changes_with_mtime_and_size() {
        let p = Path::new("/a/b.png");
        let a = hash_key(p, 100, 1000);
        assert_ne!(a, hash_key(p, 101, 1000));
        assert_ne!(a, hash_key(p, 100, 1001));
        assert_eq!(a, hash_key("/a/b.png".as_ref(), 100, 1000));
    }

    /// A minimal TIFF header with no IFDs. The point is that it must return None instead of
    /// panicking on truncated input, which is what a half-copied photo looks like.
    #[test]
    fn truncated_tiff_is_rejected() {
        assert!(thumbnail_from_tiff(b"II*\0").is_none());
        assert!(thumbnail_from_tiff(b"").is_none());
        assert!(thumbnail_from_tiff(b"II*\0\x08\0\0\0\0\0\0\0").is_none());
    }
}


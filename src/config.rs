//! Where the daemon keeps its state, and which paths it is allowed to touch.
//!
//! The root allowlist is the only thing standing between "the app can browse my home" and
//! "the app can read every file Termux's uid can read". Termux can already reach
//! `/storage/emulated/0` with the grant it was installed with, so storage is a root rather
//! than a special case - but nothing outside the list is reachable even if asked.

use std::env;
use std::fs;
use std::io;
use std::path::{Component, Path, PathBuf};

pub const DEFAULT_PORT: u16 = 8792;

#[derive(Clone)]
pub struct Config {
    pub port: u16,
    pub bind: String,
    pub rundir: PathBuf,
    /// Everything the app may read.
    pub roots: Vec<PathBuf>,
    /// The subset it may write to. The Termux data directory is readable so the breadcrumb can
    /// walk up to it, but writing there means writing into the package's own files, which is
    /// not something a file manager should do by accident.
    pub writable_roots: Vec<PathBuf>,
    pub home: PathBuf,
}

fn env_path(key: &str) -> Option<PathBuf> {
    env::var_os(key).filter(|v| !v.is_empty()).map(PathBuf::from)
}

pub fn home() -> PathBuf {
    env_path("HOME").unwrap_or_else(|| PathBuf::from("/"))
}

impl Config {
    pub fn from_env() -> Config {
        let home = home();
        let rundir = env_path("SDIR_RUNDIR").unwrap_or_else(|| home.join(".sdir"));

        let port = env::var("SDIR_PORT")
            .ok()
            .and_then(|v| v.parse().ok())
            .unwrap_or(DEFAULT_PORT);
        let bind = env::var("SDIR_BIND").unwrap_or_else(|_| "127.0.0.1".to_string());

        let mut roots = Vec::new();
        roots.push(home.clone());

        // The Termux app's own data directory, one level above home.
        //
        // Why: the breadcrumb shows the real path, so `com.termux` appears above `files` and
        // `home`. A chip that looks clickable and answers 403 is worse than no chip, and the
        // user's own config (`usr/etc`, `usr/var`) lives up there. Read-only - see
        // `writable_roots`.
        let termux_data = PathBuf::from("/data/data/com.termux");
        if termux_data.is_dir() {
            roots.push(termux_data);
        }

        // Termux creates ~/storage/shared -> /storage/emulated/0 when the user runs
        // `termux-setup-storage`. Both spellings are added: the app shows whichever the
        // user opened, and the canonical form is what the jail compares against.
        let storage = PathBuf::from("/storage/emulated/0");
        roots.push(storage.clone());
        if let Ok(real) = fs::canonicalize(home.join("storage/shared")) {
            roots.push(real);
        }

        if let Some(extra) = env::var("SDIR_ROOTS").ok().filter(|v| !v.is_empty()) {
            for piece in extra.split(':').filter(|p| !p.is_empty()) {
                roots.push(PathBuf::from(piece));
            }
        }

        let writable_roots = writable_roots(&roots, &home);

        Config {
            port,
            bind,
            rundir,
            roots: dedup_canonical(roots),
            writable_roots,
            home,
        }
    }

    pub fn token_file(&self) -> PathBuf {
        self.rundir.join("token")
    }

    pub fn pid_file(&self) -> PathBuf {
        self.rundir.join("sdird.pid")
    }

    pub fn lock_file(&self) -> PathBuf {
        self.rundir.join("sdird.lock")
    }

    pub fn log_file(&self) -> PathBuf {
        self.rundir.join("daemon.log")
    }

    pub fn ensure_rundir(&self) -> io::Result<()> {
        fs::create_dir_all(&self.rundir)?;
        restrict(&self.rundir, 0o700)
    }
}

/// Which of the roots accept writes.
///
/// The home and shared storage are the user's own data. The Termux data directory is not: it
/// holds the package's files, and a stray drag in a file manager should not be able to remove
/// `usr/lib`. Read-only means the breadcrumb still works and nothing else does.
fn writable_roots(roots: &[PathBuf], home: &Path) -> Vec<PathBuf> {
    let readonly = Path::new("/data/data/com.termux");
    let mut out = Vec::new();
    for root in roots {
        let resolved = fs::canonicalize(root).unwrap_or_else(|_| root.clone());
        if resolved == home || !resolved.starts_with(readonly) {
            out.push(resolved);
        }
    }
    out
}

fn dedup_canonical(paths: Vec<PathBuf>) -> Vec<PathBuf> {
    let mut out: Vec<PathBuf> = Vec::new();
    for p in paths {
        let resolved = fs::canonicalize(&p).unwrap_or(p);
        if resolved.parent().is_none() {
            // "/" as a root would allow everything, which is the thing this list exists to
            // prevent. Skip it rather than silently granting the whole filesystem.
            continue;
        }
        if !out.contains(&resolved) {
            out.push(resolved);
        }
    }
    out
}

fn restrict(path: &Path, mode: u32) -> io::Result<()> {
    use std::os::unix::fs::PermissionsExt;
    fs::set_permissions(path, fs::Permissions::from_mode(mode))
}

/// Expand `~`, make the path absolute, and keep it lexically clean.
///
/// `normalize` is deliberately lexical: it removes `..` without touching the disk, so a
/// request for a path that does not exist yet (a new folder, a copy destination) still
/// resolves and the jail can check it.
pub fn normalize(raw: &str, home: &Path) -> PathBuf {
    let expanded: PathBuf = if raw == "~" {
        home.to_path_buf()
    } else if let Some(rest) = raw.strip_prefix("~/") {
        home.join(rest)
    } else {
        PathBuf::from(raw)
    };

    let absolute = if expanded.is_absolute() {
        expanded
    } else {
        home.join(expanded)
    };

    let mut out = PathBuf::new();
    for comp in absolute.components() {
        match comp {
            Component::ParentDir => {
                out.pop();
            }
            Component::CurDir => {}
            other => out.push(other.as_os_str()),
        }
    }
    out
}

/// True when `path` sits inside one of the allowed roots.
///
/// Checks the deepest ancestor that exists and resolves symlinks there, so `~/storage/shared`
/// (a symlink into storage) is judged by where it really points, while a not-yet-created
/// destination under an allowed folder is judged by its parent.
pub fn inside_roots(path: &Path, roots: &[PathBuf]) -> bool {
    let mut probe = path.to_path_buf();
    loop {
        if probe.exists() {
            if let Ok(real) = fs::canonicalize(&probe) {
                return roots.iter().any(|root| real.starts_with(root));
            }
            return false;
        }
        match probe.parent() {
            Some(parent) if parent != probe => probe = parent.to_path_buf(),
            _ => return false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tilde_expands_to_home() {
        let home = Path::new("/data/home");
        assert_eq!(normalize("~", home), PathBuf::from("/data/home"));
        assert_eq!(normalize("~/a/b", home), PathBuf::from("/data/home/a/b"));
    }

    #[test]
    fn parent_dirs_are_removed_lexically() {
        let home = Path::new("/data/home");
        assert_eq!(normalize("/a/b/../c", home), PathBuf::from("/a/c"));
        assert_eq!(normalize("/a/../../c", home), PathBuf::from("/c"));
    }

    #[test]
    fn relative_paths_land_in_home() {
        let home = Path::new("/data/home");
        assert_eq!(normalize("projects", home), PathBuf::from("/data/home/projects"));
    }

    #[test]
    fn escape_attempts_are_flagged() {
        // Real directories: `inside_roots` resolves symlinks, so a fictional path proves
        // nothing. This is the actual shape the daemon sees on the device.
        let base = std::env::temp_dir().join(format!("sdir-jail-{}", std::process::id()));
        let inner = base.join("home/projects");
        let outside = base.join("elsewhere");
        fs::create_dir_all(&inner).unwrap();
        fs::create_dir_all(&outside).unwrap();

        let roots = vec![fs::canonicalize(base.join("home")).unwrap()];
        assert!(inside_roots(&inner, &roots));
        assert!(inside_roots(&base.join("home/new-folder"), &roots));
        assert!(!inside_roots(&outside, &roots));
        assert!(!inside_roots(Path::new("/"), &roots));

        let _ = fs::remove_dir_all(&base);
    }
}

//! sickdird - the Termux side of sickdir.
//!
//! Same shape as fterm's daemon: a process that owns what an Android app cannot reach, a
//! token file, a flock that cannot go stale, and a tiny CLI for runit. The app never sees a
//! path it did not ask for; the daemon refuses anything outside the allowlisted roots.

mod api;
mod config;
mod extract;
mod http;
mod thumb;

use std::fs;
use std::io::{self, Read, Write};
use std::os::unix::fs::PermissionsExt;
use std::os::unix::io::AsRawFd;
use std::path::{Path, PathBuf};
use std::sync::{Arc, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

use config::Config;

const USAGE: &str = "\
sickdird - sickdir 앱을 위한 파일 데몬

  sickdird start            포그라운드 실행 (runit 이 쓰는 형태)
  sickdird start --detach   백그라운드로 띄우고 즉시 반환
  sickdird stop             pidfile + flock 확인 후 SIGTERM
  sickdird restart          stop 뒤 start --detach
  sickdird status           실행 여부와 포트, 루트 (JSON)
  sickdird token            토큰 출력 (없으면 새로 만든다)
  sickdird reset-token      토큰 교체 (앱에 다시 넣어야 한다)
  sickdird roots            허용된 루트 목록
  sickdird version          버전

환경 변수
  SICKDIR_PORT   기본 8792
  SICKDIR_BIND   기본 127.0.0.1
  SICKDIR_RUNDIR 기본 ~/.sickdir
  SICKDIR_ROOTS  콜론으로 구분한 추가 루트 (홈과 /sdcard 는 항상 포함)

API 는 README.md 에 있다.
";

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let cmd = args.get(1).map(|s| s.as_str()).unwrap_or("start");
    let config = Config::from_env();

    let code = match cmd {
        "start" | "run" => {
            let detach = args.iter().any(|a| a == "--detach" || a == "-d");
            if detach {
                detach_self(&config)
            } else {
                start(&config)
            }
        }
        "stop" => stop(&config),
        "restart" => {
            let _ = stop(&config);
            std::thread::sleep(std::time::Duration::from_millis(400));
            detach_self(&config)
        }
        "status" => status(&config),
        "token" => token_command(&config),
        "reset-token" => reset_token(&config),
        "roots" => roots_command(&config),
        "version" => {
            println!("{}", env!("CARGO_PKG_VERSION"));
            0
        }
        "-h" | "--help" | "help" => {
            print!("{USAGE}");
            0
        }
        other => {
            eprintln!("알 수 없는 명령: {other}");
            print!("{USAGE}");
            2
        }
    };
    std::process::exit(code);
}

// ---------------------------------------------------------------- commands

fn start(config: &Config) -> i32 {
    if let Err(e) = config.ensure_rundir() {
        eprintln!("상태 디렉터리를 만들 수 없습니다: {e}");
        return 1;
    }

    // The lock is the source of truth for "is a daemon running". flock is released by the
    // kernel when the process dies however it dies, so a crash leaves nothing to clean up -
    // which is the one thing a pidfile alone cannot promise.
    let lock = match acquire_lock(config) {
        Ok(Some(file)) => file,
        Ok(None) => {
            eprintln!("이미 실행 중입니다 ({}:{})", config.bind, config.port);
            return 1;
        }
        Err(e) => {
            eprintln!("lock 을 잡을 수 없습니다: {e}");
            return 1;
        }
    };

    let token = match ensure_token(config) {
        Ok(t) => t,
        Err(e) => {
            eprintln!("토큰을 준비할 수 없습니다: {e}");
            return 1;
        }
    };

    if let Err(e) = write_pid(config) {
        eprintln!("pidfile 을 쓸 수 없습니다: {e}");
        return 1;
    }
    let _ = restrict(&config.token_file(), 0o600);

    install_term_handler(config);

    let server = Arc::new(http::Server::new(Arc::new(config.clone()), token));
    let result = server.run();

    let _ = fs::remove_file(config.pid_file());
    drop(lock);

    match result {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("서버를 띄울 수 없습니다: {e}");
            if e.kind() == io::ErrorKind::AddrInUse {
                eprintln!("포트 {} 이(가) 이미 쓰이고 있습니다. SICKDIR_PORT 로 바꾸세요.", config.port);
            }
            1
        }
    }
}

fn detach_self(config: &Config) -> i32 {
    if let Ok(true) = lock_is_held(config) {
        eprintln!("이미 실행 중입니다 ({}:{})", config.bind, config.port);
        return 1;
    }
    let exe = match std::env::current_exe() {
        Ok(p) => p,
        Err(e) => {
            eprintln!("실행 파일 경로를 알 수 없습니다: {e}");
            return 1;
        }
    };
    let _ = config.ensure_rundir();
    let log_path = config.log_file();
    let log = match fs::OpenOptions::new().create(true).append(true).open(&log_path) {
        Ok(f) => f,
        Err(e) => {
            eprintln!("로그 파일을 열 수 없습니다: {e}");
            return 1;
        }
    };
    let log_err = match log.try_clone() {
        Ok(f) => f,
        Err(e) => {
            eprintln!("로그 파일을 복제할 수 없습니다: {e}");
            return 1;
        }
    };

    let child = std::process::Command::new(exe)
        .arg("start")
        .env("SICKDIR_PORT", config.port.to_string())
        .env("SICKDIR_BIND", &config.bind)
        .env("SICKDIR_RUNDIR", &config.rundir)
        .stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::from(log))
        .stderr(std::process::Stdio::from(log_err))
        .spawn();

    match child {
        Ok(mut child) => {
            // Give it a moment so "start" that silently failed is reported here rather than
            // looking like success.
            std::thread::sleep(std::time::Duration::from_millis(500));
            match child.try_wait() {
                Ok(Some(status)) => {
                    eprintln!("데몬이 바로 끝났습니다: {status}. {} 를 보세요", log_path.display());
                    1
                }
                Ok(None) => {
                    println!(
                        "sickdird 시작: pid {} {}:{}  루트 {}개",
                        child.id(),
                        config.bind,
                        config.port,
                        config.roots.len()
                    );
                    0
                }
                Err(e) => {
                    eprintln!("상태를 확인할 수 없습니다: {e}");
                    1
                }
            }
        }
        Err(e) => {
            eprintln!("데몬을 띄울 수 없습니다: {e}");
            1
        }
    }
}

fn stop(config: &Config) -> i32 {
    // The pidfile is a convenience; the lock is the truth. runit restarts the daemon without
    // rewriting the pidfile the app unlinked, so `stop` must still find and signal it.
    let pid = match read_pid(config) {
        Some(pid) if pid_alive(pid) && pid_is_ours(pid) => Some(pid),
        _ => find_daemon_pid(config),
    };

    let pid = match pid {
        Some(p) => p,
        None => {
            let _ = fs::remove_file(config.pid_file());
            println!("실행 중이 아닙니다");
            return 0;
        }
    };

    unsafe {
        libc::kill(pid as libc::pid_t, libc::SIGTERM);
    }
    for _ in 0..40 {
        std::thread::sleep(std::time::Duration::from_millis(100));
        if !pid_alive(pid) {
            break;
        }
    }
    if pid_alive(pid) {
        unsafe {
            libc::kill(pid as libc::pid_t, libc::SIGKILL);
        }
        std::thread::sleep(std::time::Duration::from_millis(200));
    }
    let _ = fs::remove_file(config.pid_file());
    println!("sickdird 정지 (pid {pid})");
    0
}

/// Find the daemon by scanning /proc, for the case where the pidfile is gone but the process
/// is not.
///
/// Matching on "a process called sickdird" is not enough: two installs (a released binary on
/// 8792, a working copy on 8891) are both sickdird, and stopping one must not stop the other.
/// The state directory is what tells them apart, so that is the key. `/proc/net/tcp` would be
/// a more direct answer but Android denies it to app uids (EACCES), which is only discoverable
/// by trying - so this does not depend on it.
fn find_daemon_pid(config: &Config) -> Option<u32> {
    let want_rundir = config.rundir.to_string_lossy().into_owned();
    let want_port = format!("SICKDIR_PORT={}", config.port);
    let mut candidates: Vec<u32> = Vec::new();

    for entry in fs::read_dir("/proc").ok()?.flatten() {
        let pid: u32 = match entry.file_name().to_string_lossy().parse() {
            Ok(v) => v,
            Err(_) => continue,
        };
        if pid == std::process::id() || !pid_is_ours(pid) {
            continue;
        }
        // The daemon re-execs with SICKDIR_RUNDIR and SICKDIR_PORT in its environment, so a
        // process that names both is unambiguously ours. This is a stronger signal than the
        // cmdline, which is just "sickdird start" for every instance.
        if let Ok(environ) = fs::read(format!("/proc/{pid}/environ")) {
            let mut rundir_match = false;
            let mut port_match = false;
            for var in environ.split(|b| *b == 0).filter_map(|s| std::str::from_utf8(s).ok()) {
                if var == format!("SICKDIR_RUNDIR={want_rundir}") {
                    rundir_match = true;
                }
                if var == want_port {
                    port_match = true;
                }
            }
            if rundir_match && port_match {
                return Some(pid);
            }
            if rundir_match || port_match {
                candidates.push(pid);
            }
        }
    }

    // Only one candidate, and it is a sickdird: good enough when the environment cannot be
    // read (a process started before this fix, or an older binary).
    if candidates.len() == 1 {
        return candidates.pop();
    }
    None
}

fn status(config: &Config) -> i32 {
    let pid = read_pid(config);
    let pid_ok = pid.map(pid_alive).unwrap_or(false) && pid.map(pid_is_ours).unwrap_or(false);
    // The lock is the authority, not the pidfile. `stop` unlinks the pidfile and the signal
    // handler unlinks it again, so a daemon that runit immediately restarts would otherwise
    // be reported dead while it holds the port. That is exactly what happened here: the
    // keeper kept trying to start a daemon that was already listening.
    let lock_held = lock_is_held(config).unwrap_or(false);
    let alive = pid_ok || lock_held;
    let reachable = if alive { probe_health(config) } else { false };
    let payload = serde_json::json!({
        "pid": if pid_ok { serde_json::json!(pid) } else { serde_json::Value::Null },
        "alive": alive,
        "lock_held": lock_held,
        "reachable": reachable,
        "bind": config.bind,
        "port": config.port,
        "rundir": config.rundir.to_string_lossy(),
        "token_file": config.token_file().to_string_lossy(),
        "roots": config.roots.iter().map(|p| p.to_string_lossy().into_owned()).collect::<Vec<_>>(),
        "version": env!("CARGO_PKG_VERSION"),
    });
    println!("{}", serde_json::to_string(&payload).unwrap_or_else(|_| "{}".into()));
    if alive {
        0
    } else {
        1
    }
}

fn roots_command(config: &Config) -> i32 {
    for root in &config.roots {
        println!("{}", root.display());
    }
    0
}

fn token_command(config: &Config) -> i32 {
    match ensure_token(config) {
        Ok(token) => {
            println!("{token}");
            0
        }
        Err(e) => {
            eprintln!("토큰을 읽을 수 없습니다: {e}");
            1
        }
    }
}

fn reset_token(config: &Config) -> i32 {
    match new_token() {
        Ok(token) => {
            if let Err(e) = fs::write(config.token_file(), &token) {
                eprintln!("토큰을 쓸 수 없습니다: {e}");
                return 1;
            }
            let _ = restrict(&config.token_file(), 0o600);
            println!("{token}");
            0
        }
        Err(e) => {
            eprintln!("난수를 읽을 수 없습니다: {e}");
            1
        }
    }
}

// ---------------------------------------------------------------- helpers

fn acquire_lock(config: &Config) -> io::Result<Option<fs::File>> {
    let file = fs::OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .truncate(false)
        .open(config.lock_file())?;
    let fd = file.as_raw_fd();
    let rc = unsafe { libc::flock(fd, libc::LOCK_EX | libc::LOCK_NB) };
    if rc == 0 {
        Ok(Some(file))
    } else {
        let err = io::Error::last_os_error();
        if err.raw_os_error() == Some(libc::EWOULDBLOCK) {
            Ok(None)
        } else {
            Err(err)
        }
    }
}

fn lock_is_held(config: &Config) -> io::Result<bool> {
    if !config.lock_file().exists() {
        return Ok(false);
    }
    // Taking the lock and letting it drop is the test: success means nothing else held it.
    Ok(acquire_lock(config)?.is_none())
}

fn read_pid(config: &Config) -> Option<u32> {
    fs::read_to_string(config.pid_file())
        .ok()
        .and_then(|s| s.trim().parse::<u32>().ok())
}

fn write_pid(config: &Config) -> io::Result<()> {
    let mut file = fs::File::create(config.pid_file())?;
    file.write_all(std::process::id().to_string().as_bytes())?;
    file.write_all(b"\n")?;
    Ok(())
}

fn pid_alive(pid: u32) -> bool {
    Path::new(&format!("/proc/{pid}")).exists()
}

fn pid_is_ours(pid: u32) -> bool {
    match fs::read(format!("/proc/{pid}/cmdline")) {
        Ok(raw) => {
            let text = String::from_utf8_lossy(&raw);
            text.contains("sickdird")
        }
        Err(_) => false,
    }
}

fn restrict(path: &Path, mode: u32) -> io::Result<()> {
    fs::set_permissions(path, fs::Permissions::from_mode(mode))
}

fn ensure_token(config: &Config) -> io::Result<String> {
    config.ensure_rundir()?;
    if let Ok(existing) = fs::read_to_string(config.token_file()) {
        let trimmed = existing.trim().to_string();
        if trimmed.len() >= 32 {
            return Ok(trimmed);
        }
    }
    let token = new_token()?;
    fs::write(config.token_file(), &token)?;
    let _ = restrict(&config.token_file(), 0o600);
    Ok(token)
}

fn new_token() -> io::Result<String> {
    let mut bytes = [0u8; 32];
    let mut source = fs::File::open("/dev/urandom")?;
    source.read_exact(&mut bytes)?;
    let mut out = String::with_capacity(64);
    for b in bytes {
        out.push_str(&format!("{b:02x}"));
    }
    Ok(out)
}

fn probe_health(config: &Config) -> bool {
    use std::net::{SocketAddr, TcpStream};
    let addr = match format!("{}:{}", config.bind, config.port).parse::<SocketAddr>() {
        Ok(a) => a,
        Err(_) => return false,
    };
    let mut stream = match TcpStream::connect_timeout(&addr, std::time::Duration::from_millis(700)) {
        Ok(s) => s,
        Err(_) => return false,
    };
    let _ = stream.set_read_timeout(Some(std::time::Duration::from_millis(1500)));
    let token = fs::read_to_string(config.token_file())
        .map(|s| s.trim().to_string())
        .unwrap_or_default();
    let request = format!(
        "GET /api/health HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer {token}\r\nConnection: close\r\n\r\n"
    );
    if stream.write_all(request.as_bytes()).is_err() {
        return false;
    }
    let mut buf = [0u8; 64];
    match stream.read(&mut buf) {
        Ok(n) if n > 0 => String::from_utf8_lossy(&buf[..n]).contains("200"),
        _ => false,
    }
}

/// SIGTERM/SIGINT should remove the pidfile. The handler is deliberately minimal: it only
/// unlinks the path recorded at startup, because a handler that allocates or locks can
/// deadlock against whatever the main thread was doing.
fn install_term_handler(config: &Config) {
    static PIDFILE: OnceLock<PathBuf> = OnceLock::new();
    let _ = PIDFILE.set(config.pid_file());

    extern "C" fn on_signal(_sig: libc::c_int) {
        if let Some(path) = PIDFILE.get() {
            if let Some(bytes) = path.to_str().map(|s| s.as_bytes().to_vec()) {
                if let Ok(c) = std::ffi::CString::new(bytes) {
                    unsafe {
                        libc::unlink(c.as_ptr());
                    }
                }
            }
        }
        unsafe {
            libc::_exit(0);
        }
    }

    unsafe {
        libc::signal(libc::SIGTERM, on_signal as *const () as libc::sighandler_t);
        libc::signal(libc::SIGINT, on_signal as *const () as libc::sighandler_t);
    }
}

// ---------------------------------------------------------------- time

/// Offset of the device's timezone, cached for the life of the process. An mtime shown an
/// hour off is the kind of bug that makes a file manager feel broken, so this reads the
/// real zone via localtime_r instead of assuming UTC.
fn local_offset_secs() -> i64 {
    static OFFSET: OnceLock<i64> = OnceLock::new();
    *OFFSET.get_or_init(|| unsafe {
        let now = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs() as libc::time_t)
            .unwrap_or(0);
        let mut tm: libc::tm = std::mem::zeroed();
        if libc::localtime_r(&now, &mut tm).is_null() {
            return 0;
        }
        tm.tm_gmtoff as i64
    })
}

pub fn time_text(epoch: i64) -> String {
    if epoch <= 0 {
        return String::new();
    }
    let local = epoch + local_offset_secs();
    let days = local.div_euclid(86_400);
    let secs = local.rem_euclid(86_400);
    let (y, m, d) = civil_from_days(days);
    format!(
        "{y:04}-{m:02}-{d:02} {:02}:{:02}",
        secs / 3600,
        (secs % 3600) / 60
    )
}

/// Howard Hinnant's days-to-civil conversion. Avoids a date crate for one formula.
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

pub fn now_hms() -> String {
    let now = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    let local = now + local_offset_secs();
    let secs = local.rem_euclid(86_400);
    format!("{:02}:{:02}:{:02}", secs / 3600, (secs % 3600) / 60, secs % 60)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn civil_dates_are_right() {
        assert_eq!(civil_from_days(0), (1970, 1, 1));
        // 2026-12-04 is 20791 days after the epoch.
        assert_eq!(civil_from_days(20_791), (2026, 12, 4));
        assert_eq!(civil_from_days(19_723), (2024, 1, 1));
    }
}

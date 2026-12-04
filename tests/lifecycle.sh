#!/data/data/com.termux/files/usr/bin/bash
# Daemon lifecycle: the cases where a pidfile lies.
#
# `tests/api.sh` covers the HTTP surface. This covers the process surface, which is where
# fterm's own daemon had its bugs: a stale pidfile, a crash that leaves the lock behind, and
# a supervisor that restarts the daemon while the app is told it is dead.
set -uo pipefail

BIN=${BIN:-./target/release/sdird}
PASS=0
FAIL=0

ok()  { PASS=$((PASS+1)); printf '  PASS  %s\n' "$1"; }
bad() { FAIL=$((FAIL+1)); printf '  FAIL  %s\n     expected: %s\n     got:      %s\n' "$1" "$2" "$3"; }
check() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1" "$2" "$3"; fi; }

# An isolated state directory and port, so this never touches a real install.
export SDIR_RUNDIR="$HOME/.sdir-lifecycle-$$"
export SDIR_PORT=${SDIR_PORT:-8891}
PIDFILE="$SDIR_RUNDIR/sdird.pid"
LOCK="$SDIR_RUNDIR/sdird.lock"

cleanup() {
  "$BIN" stop >/dev/null 2>&1
  rm -rf "$SDIR_RUNDIR"
}
trap cleanup EXIT

json() { "$BIN" status 2>/dev/null | sed -n "s/.*\"$1\":\([^,}]*\).*/\1/p"; }

echo "== sdird lifecycle (port $SDIR_PORT) =="

"$BIN" start --detach >/dev/null 2>&1
sleep 1
check "start --detach 뒤 살아 있다" "true" "$(json alive)"
check "status 가 reachable" "true" "$(json reachable)"

# 1. pidfile removed by hand. The flock still says the daemon exists, so status must agree,
#    otherwise a supervisor restarts a daemon that already holds the port.
rm -f "$PIDFILE"
check "pidfile 없이도 alive" "true" "$(json alive)"
check "pidfile 없이도 lock_held" "true" "$(json lock_held)"

# 2. stop must find it anyway, rather than reporting "not running" and leaving it listening.
OUT=$("$BIN" stop 2>&1)
case "$OUT" in
  *정지*) ok "pidfile 없이도 stop 이 프로세스를 찾는다" ;;
  *) bad "stop without pidfile" "정지 메시지" "$OUT" ;;
esac
sleep 1
check "stop 뒤 죽었다" "false" "$(json alive)"

# 3. A crash (SIGKILL) must not leave a lock that blocks the next start: flock is released by
#    the kernel, which is the entire reason it is used instead of a pidfile.
"$BIN" start --detach >/dev/null 2>&1
sleep 1
PID=$(cat "$PIDFILE" 2>/dev/null)
kill -9 "$PID" 2>/dev/null
sleep 1
"$BIN" start --detach >/dev/null 2>&1
sleep 1
check "SIGKILL 뒤에도 다시 뜬다" "true" "$(json alive)"
check "재시작 뒤 reachable" "true" "$(json reachable)"

# 4. Two daemons on one port is the failure that would silently split the app's view of the
#    filesystem. The lock must refuse the second one.
OUT=$("$BIN" start 2>&1)
case "$OUT" in
  *이미*) ok "두 번째 start 는 거부된다" ;;
  *) bad "double start" "이미 실행 중" "$OUT" ;;
esac

# Concurrency cap runs while the daemon is still up.
# Concurrency cap: a burst of simultaneous requests must not create a thread per request.
# This is the regression that matters - an unbounded spawn survived a functional test and only
# showed up as memory pressure while scrolling a folder of thumbnails.
if [ -r "/proc/$("$BIN" status 2>/dev/null | sed -n 's/.*"pid":\([0-9]*\).*/\1/p')/status" ]; then
  PID=$("$BIN" status 2>/dev/null | sed -n 's/.*"pid":\([0-9]*\).*/\1/p')
  BEFORE=$(sed -n 's/^Threads:[[:space:]]*\([0-9]*\)/\1/p' "/proc/$PID/status" 2>/dev/null)
  TOKEN=$("$BIN" token)
  for _ in $(seq 60); do
    curl -s -o /dev/null -H "Authorization: Bearer $TOKEN" \
      "localhost:$SDIR_PORT/api/health" &
  done
  sleep 1
  DURING=$(sed -n 's/^Threads:[[:space:]]*\([0-9]*\)/\1/p' "/proc/$PID/status" 2>/dev/null)
  wait
  sleep 1
  AFTER=$(sed -n 's/^Threads:[[:space:]]*\([0-9]*\)/\1/p' "/proc/$PID/status" 2>/dev/null)

  # The pool is 32 workers plus the main thread; allow a little slack for rustc/runtime
  # internals but nothing close to one thread per request.
  if [ -n "$DURING" ] && [ "$DURING" -lt 60 ]; then
    ok "동시 60 요청에도 스레드가 60개가 되지 않는다 ($BEFORE -> $DURING -> $AFTER)"
  else
    bad "동시 요청 시 스레드 상한" "60 미만" "${DURING:-?}"
  fi
else
  echo "  SKIP  스레드 상한 (procfs 없음)"
fi


"$BIN" stop >/dev/null 2>&1
sleep 1
check "마지막 stop 뒤 죽었다" "false" "$(json alive)"

echo
echo "통과 $PASS, 실패 $FAIL"
[ "$FAIL" -eq 0 ]

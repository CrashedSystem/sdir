#!/data/data/com.termux/files/usr/bin/bash
# End-to-end check of the sdird API against a running daemon.
#
# Every case prints PASS or FAIL with what was expected, so a regression names itself
# instead of leaving "something broke" behind. It writes only under a scratch folder that it
# creates and removes.
set -uo pipefail

BIN=${BIN:-./target/release/sdird}
PORT=${SDIR_PORT:-8792}
BASE="http://127.0.0.1:$PORT"
TOKEN=$("$BIN" token)
SCRATCH="$HOME/.sdir-test-$$"
PASS=0
FAIL=0

auth=(-H "Authorization: Bearer $TOKEN")
json=(-H "Content-Type: application/json")

ok()   { PASS=$((PASS+1)); printf '  PASS  %s\n' "$1"; }
bad()  { FAIL=$((FAIL+1)); printf '  FAIL  %s\n     expected: %s\n     got:      %s\n' "$1" "$2" "$3"; }
check() { # name expected actual
  if [ "$2" = "$3" ]; then ok "$1"; else bad "$1" "$2" "$3"; fi
}

echo "== sdird API =="

# Fail loudly when there is no daemon. Without this, every case reports 401 "token missing"
# and the suite looks like an auth bug rather than "nothing is running". `reachable` rather
# than `alive`: the lock can be held by a daemon on another port while this one is silent.
if ! "$BIN" status 2>/dev/null | grep -q '"reachable":true'; then
  echo "  데몬이 응답하지 않습니다: $BIN start --detach" >&2
  exit 1
fi

resp=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/api/health")
check "토큰 없이 접근하면 401" "401" "$resp"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "$BASE/api/health")
check "토큰 있으면 200" "200" "$resp"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "$BASE/api/list?path=/data/data/com.other")
check "허용 범위 밖은 403" "403" "$resp"

# The old spelling of this test used ~/../../etc, which is now a real directory inside the
# widened roots and so proved nothing. /etc is outside every root and always will be.
resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "$BASE/api/list?path=/etc")
check "/etc 는 범위 밖이라 403" "403" "$resp"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "$BASE/api/list?path=$HOME/../../../system")
check "../../ 탈출은 403" "403" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/list?path=~" | jq -r '.entries | length > 0')
check "홈 목록이 비어 있지 않다" "true" "$resp"

# Everything below works inside a scratch folder this script creates, so it does not depend
# on the runner's or the phone's home containing any particular file.
curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/mkdir" \
  -d "{\"path\":\"$SCRATCH\",\"name\":\"sub\"}" >/dev/null
resp=$(curl -s "${auth[@]}" "$BASE/api/list?path=$SCRATCH" \
  | jq -r '.entries[] | select(.name=="sub") | .kind')
check "만든 폴더가 dir 로 나온다" "dir" "$resp"
[ -d "$SCRATCH/sub" ] && ok "mkdir 이 실제 폴더를 만든다" || bad "mkdir" "폴더 존재" "없음"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "${json[@]}" -X POST "$BASE/api/mkdir" \
  -d "{\"path\":\"$SCRATCH\",\"name\":\"sub\"}")
check "같은 이름 mkdir 은 409" "409" "$resp"

printf 'hello sdir\n' > "$SCRATCH/note.txt"
resp=$(curl -s "${auth[@]}" "$BASE/api/read?path=$SCRATCH/note.txt")
check "텍스트 파일을 그대로 읽는다" "hello sdir" "$resp"

resp=$(curl -s -o /dev/null -w '%{content_type}' "${auth[@]}" "$BASE/api/read?path=$SCRATCH/note.txt")
check "txt 는 text/plain" "text/plain" "$resp"

resp=$(curl -s -H "Range: bytes=0-4" "${auth[@]}" -o /dev/null -w '%{http_code}' "$BASE/api/read?path=$SCRATCH/note.txt")
check "Range 요청은 206" "206" "$resp"

resp=$(curl -s -H "Range: bytes=6-12" "${auth[@]}" "$BASE/api/read?path=$SCRATCH/note.txt")
check "Range 는 그 구간만 준다" "sdir" "$resp"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/write" \
  -d "{\"path\":\"$SCRATCH/새 파일.txt\",\"content\":\"한글 내용\"}" | jq -r .size)
check "write 가 UTF-8 파일을 쓴다" "13" "$resp"

resp=$(cat "$SCRATCH/새 파일.txt")
check "쓴 내용이 디스크에 있다" "한글 내용" "$resp"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/write" \
  -d "{\"path\":\"$SCRATCH/새 파일.txt\",\"content\":\"덮어씀\"}" | jq -r '.error // "no-error"')
check "overwrite 없이 쓰면 exists" "exists" "$resp"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/rename" \
  -d "{\"path\":\"$SCRATCH/note.txt\",\"name\":\"renamed.txt\"}" | jq -r .path)
check "rename 이 새 경로를 돌려준다" "$SCRATCH/renamed.txt" "$resp"

[ -f "$SCRATCH/renamed.txt" ] && [ ! -f "$SCRATCH/note.txt" ] && ok "rename 이 실제로 옮긴다" \
  || bad "rename 파일 이동" "renamed only" "$(ls "$SCRATCH")"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/copy" \
  -d "{\"path\":\"$SCRATCH/renamed.txt\",\"dest\":\"$SCRATCH/renamed.txt\"}" | jq -r .path)
check "같은 이름 복사는 copy 접미사를 붙인다" "$SCRATCH/renamed copy.txt" "$resp"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/move" \
  -d "{\"path\":\"$SCRATCH/renamed copy.txt\",\"dest\":\"$SCRATCH/sub\"}" | jq -r .path)
check "move 가 폴더 안으로 넣는다" "$SCRATCH/sub/renamed copy.txt" "$resp"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "${json[@]}" -X POST "$BASE/api/delete" \
  -d "{\"path\":\"$SCRATCH/sub\"}")
check "delete 는 200" "200" "$resp"
[ ! -d "$SCRATCH/sub" ] && ok "delete 가 폴더를 지운다" || bad "delete" "없음" "남음"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/delete" \
  -d "{\"paths\":[\"$SCRATCH/a.txt\",\"$SCRATCH/b.txt\"]}" | jq -r '.removed | length')
check "없는 파일 삭제도 성공으로 센다" "2" "$resp"

# A file this script named itself, so the search does not depend on what the home contains.
curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/mkdir" \
  -d "{\"path\":\"$SCRATCH\",\"name\":\"findme-edge\"}" >/dev/null
resp=$(curl -s "${auth[@]}" "$BASE/api/search?path=$SCRATCH&q=findme&limit=5" | jq -r '.count')
check "검색이 결과를 낸다" "1" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/search?path=$SCRATCH&q=FINDME" | jq -r '.count')
check "검색은 대소문자를 가리지 않는다" "1" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/search?path=~&q=" | jq -r .error)
check "빈 검색어는 bad_request" "bad_request" "$resp"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "${json[@]}" -X POST "$BASE/api/delete" \
  -d "{\"path\":\"$HOME\"}")
check "루트 자체는 지울 수 없다" "403" "$resp"

resp=$(curl -s "${auth[@]}" -o /dev/null -w '%{http_code}' "$BASE/api/stat?path=$HOME/../../..")
check "stat 탈출 시도는 403" "403" "$resp"

resp=$(curl -s "$BASE/api/list?path=~&token=$TOKEN" | jq -r '.path')
check "쿼리 토큰도 받는다" "$HOME" "$resp"

# The Termux data directory is readable so the breadcrumb can walk up to it, and read-only
# so a stray tap cannot remove the package's files. Only on a device: a CI runner has neither
# that path nor /storage, so these are skipped rather than failed there.
if [ -d /data/data/com.termux ]; then
  resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "$BASE/api/list?path=/data/data/com.termux")
  check "com.termux 는 읽을 수 있다" "200" "$resp"

  resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/mkdir" \
    -d '{"path":"/data/data/com.termux","name":"should-not-exist"}' | jq -r .error)
  check "com.termux 에는 만들 수 없다" "forbidden" "$resp"

  resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/delete" \
    -d '{"path":"/data/data/com.termux/files/usr"}' | jq -r '.failed[0].error')
  check "com.termux 는 지울 수 없다" "읽기 전용입니다" "$resp"
else
  echo "  SKIP  com.termux (이 기기에 없음)"
fi

# Pins: the sidebar's second section. A pin is a path plus an icon, stored in the daemon so it
# survives a reinstall and so another client could read it.
# Count only this script's pin: a real install has pins of its own, and a test that assumes an
# empty list fails on the machine it is most useful on.
curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/pins" \
  -d "{\"path\":\"$SCRATCH\"}" >/dev/null
resp=$(curl -s "${auth[@]}" "$BASE/api/pins" | jq -r --arg p "$SCRATCH" '[.pins[]|select(.path==$p)]|length')
check "핀을 추가하면 목록에 들어간다" "1" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/pins" | jq -r --arg p "$SCRATCH" '.pins[]|select(.path==$p)|.path')
check "핀 경로가 저장된다" "$SCRATCH" "$resp"

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "${json[@]}" -X POST "$BASE/api/pins" \
  -d "{\"path\":\"$SCRATCH\"}")
check "같은 폴더를 두 번 고정하면 409" "409" "$resp"

PIN_ID=$(curl -s "${auth[@]}" "$BASE/api/pins" | jq -r --arg p "$SCRATCH" '.pins[]|select(.path==$p)|.id')
resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/pins" \
  -d "{\"id\":$PIN_ID,\"label\":\"내 핀\",\"icon\":\"star\"}" | jq -r .id)
check "핀의 이름·아이콘을 바꾼다" "$PIN_ID" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/pins" | jq -r --arg p "$SCRATCH" '.pins[]|select(.path==$p)|.icon')
check "아이콘이 저장된다" "star" "$resp"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/pins" \
  -d '{"path":"/etc"}' | jq -r .error)
check "범위 밖 폴더는 고정할 수 없다" "forbidden" "$resp"

resp=$(curl -s "${auth[@]}" "${json[@]}" -X POST "$BASE/api/pins" \
  -d "{\"path\":\"$SCRATCH/note.txt\"}" | jq -r .error)
check "파일은 고정할 수 없다" "bad_request" "$resp"

curl -s -X DELETE "${auth[@]}" "$BASE/api/pins?id=$PIN_ID" >/dev/null
resp=$(curl -s "${auth[@]}" "$BASE/api/pins" | jq -r --arg p "$SCRATCH" '[.pins[]|select(.path==$p)]|length')
check "핀을 해제하면 사라진다" "0" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/places" | jq -r '.places[0].name')
check "첫 장소는 Termux 홈" "home" "$resp"

# Two places on a phone, one on a runner without /storage. The invariant that holds
# everywhere is that home comes first and no guessed locations come after.
if [ -d /storage/emulated/0 ]; then
  resp=$(curl -s "${auth[@]}" "$BASE/api/places" | jq -r '.places | length')
  check "사이드바 고정 장소는 둘" "2" "$resp"
else
  echo "  SKIP  내부 저장소 (CI 러너에 없음)"
fi

# Remote hosts. The list is configuration and always available; a listing needs the network, so
# it is only asserted when the host answers.
resp=$(curl -s "${auth[@]}" "$BASE/api/hosts" | jq -r '.hosts | length > 0')
check "원격 호스트 목록이 있다" "true" "$resp"

resp=$(curl -s "${auth[@]}" "$BASE/api/hosts/list?host=nosuchhost" | jq -r .error)
check "없는 호스트는 not_found" "not_found" "$resp"

# Pi is reachable at indev.asuscomm.com:2222; on a CI runner it is not, so skip rather than fail.
if command -v sftp >/dev/null 2>&1 && timeout 12 sftp -b /dev/null -P 2222 \
    -o BatchMode=yes -o ConnectTimeout=6 -o StrictHostKeyChecking=accept-new \
    pi@indev.asuscomm.com >/dev/null 2>&1; then
  resp=$(curl -s --max-time 30 "${auth[@]}" "$BASE/api/hosts/list?host=pi" | jq -r '.entries | length > 0')
  check "Pi 원격 목록이 나온다" "true" "$resp"
else
  echo "  SKIP  Pi 원격 (여기서 접속 불가)"
fi

resp=$(curl -s -o /dev/null -w '%{http_code}' "${auth[@]}" "$BASE/api/nothing-here")
check "없는 경로는 404" "404" "$resp"

rm -rf "$SCRATCH"
echo
echo "통과 $PASS, 실패 $FAIL"
[ "$FAIL" -eq 0 ]

# sdir

Termux 디렉토리를 안드로이드 앱에서 네이티브로 다루기 위한 프로젝트.

폰에서 `/data/data/com.termux/files/home` 을 열려면 터미널에 `cd` 를 치고 `ls` 를 읽어야 한다. 이 앱은 그 자리를 탭으로 대신한다 — fterm 이 셸 앞에 앉은 것과 같은 방식으로.

```bash
cd ~/projects/some-project
sdir
```

`sdir` 한 단어로 지금 있는 폴더가 앱에서 열린다. 여섯 단계를 탭할 필요가 없다.

| | |
|---|---|
| APK | 91 KB |
| 데몬 RSS | 4 MB |
| 124개 항목 목록 | 13 ms |
| JPEG 썸네일 | 원본의 3.6% |
| 목록 정렬 | 폴더 먼저 |
| 뷰 | 목록 / 아이콘 / 사진 3단계 |
| 테마 | 라이트·다크 (시스템 따라감) |

## 구조

```
앱 (Java, org.json 만 사용)  --HTTP 127.0.0.1:8792-->  sdird (Rust)
                                                         ├ 목록 / 읽기 / 쓰기
                                                         ├ 만들기 / 이름변경 / 복사 / 이동 / 삭제
                                                         ├ 검색 (깊이·개수·시간 3중 제한)
                                                         └ 미리보기용 Range 전송
```

안드로이드 앱 샌드박스는 Termux 홈을 읽을 수 없다. fterm 이 PTY 를 위해 `ftermd` 를 둔 것과 같은 이유로, sdir 는 파일 작업을 위해 데몬을 둔다.

**왜 SFTP 가 아니라 HTTP 인가.** SFTP 는 `stat` 하나·`readdir` 하나마다 왕복 1회다. 사진 2000장 폴더를 열면 그 왕복이 그대로 지연이 된다. HTTP 는 목록 전체를 1회 응답으로 주고, `Range` 로 파일 일부만 잘라 미리보기를 즉시 띄운다. 실측 124개 항목 = 13 ms, 30 MB 파일 = 69 ms.

## 설치

### 1. 데몬

```bash
curl -fsSL https://raw.githubusercontent.com/CrashedSystem/sdir/master/termux-setup.sh | bash
```

데몬 바이너리를 릴리스에서 받아 체크섬을 확인하고, `~/sdir/sdird` 에 설치하고, runit
서비스로 등록한다. 토큰은 **파일로 내보내지 않는다** — 아래 "토큰 전달" 참고.

직접 빌드하려면:

```bash
pkg install rust
cargo build --release
./target/release/sdird start --detach
```

### 2. 앱

APK 는 CI 에서만 나온다. 릴리스에서 받아 설치한다.

```bash
# rish (Shizuku) 가 있으면 터치 없이
curl -fsSL -O https://github.com/CrashedSystem/sdir/releases/latest/download/sdir.apk
rish -c "cp /sdcard/Download/sdir.apk /data/local/tmp/ && pm install -r /data/local/tmp/sdir.apk"

# 또는 adb
adb install -r sdir.apk
```

`pm install` 이 `/sdcard` 를 읽지 못한다. `system_server` 의 SELinux 도메인에서 fuse 마운트가 보이지 않기 때문이다. 그래서 `/data/local/tmp` 를 거친다.

앱을 처음 열면 저장소 권한을 한 번 요청한다. 토큰은 `sdir` 명령이 인텐트로 전달한다.

### 3. `sdir` 명령

Termux 에서 폴더를 열려면 그 폴더로 가서 한 단어면 된다.

```bash
cd ~/projects/sdir
sdir                 # 지금 폴더를 연다
sdir ~/projects      # 다른 폴더
sdir README.md       # 파일 (텍스트는 편집기, 이미지는 미리보기)
sdir --status        # 데몬 상태
sdir --token         # 앱이 읽는 토큰
```

`sdir` 은 데몬이 안 떠 있으면 먼저 띄우고,
`am start ... -e START_PATH <경로>` 로 앱을 연다. 앱이 이미 떠 있으면 그 창의 폴더만
바뀐다(`onNewIntent`, `-f 0x20000000` 로 인텐트를 전달해야 한다).

**`am` 만 있으면 된다.** Termux 의 `termux-am` 패키지가 `am` 명령을 제공하고, 그것은
Shizuku 도 USB 도 root 도 필요 없다 — Termux 앱 자신의 권한으로 안드로이드에 전달한다.
`rish` 와 `adb` 는 `termux-am` 이 없는 기기를 위한 차선이다.

설치:

```bash
ln -sfn ~/projects/sdir/bin/sdir $PREFIX/bin/sdir
```

## API

모든 요청에 `Authorization: Bearer <token>`. `<img src>` 처럼 헤더를 못 쓰는 곳을 위해 `?token=` 도 받는다. 리스너는 `127.0.0.1` 에만 붙는다.

| 엔드포인트 | 설명 |
|---|---|
| `GET /api/health` | uptime, 요청 수, pid |
| `GET /api/roots` | 허용된 루트 |
| `GET /api/list?path=~` | 목록. `sort=name\|size\|mtime\|ext`, `hidden=1` |
| `GET /api/stat?path=` | 한 항목의 메타데이터 |
| `GET /api/search?path=&q=&limit=&depth=` | 이름 부분일치 |
| `GET /api/read?path=` | 파일 내용, `Range` 지원 |
| `POST /api/write` | `{path, content \| content_b64, overwrite}` |
| `POST /api/mkdir` | `{path, name}` |
| `POST /api/rename` | `{path, name}` |
| `POST /api/copy` | `{path, dest, rename}` |
| `POST /api/move` | 같음. 파일시스템 경계는 copy+delete |
| `POST /api/delete` | `{path}` 또는 `{paths: []}` |
| `GET /api/usage?path=` | 재귀 크기·파일 수 |
| `GET /api/thumb?path=` | 썸네일 (JPEG 는 EXIF, 나머지는 원본) |

목록 항목은 앱이 행마다 계산하지 않도록 필요한 것을 미리 담는다:

```json
{
  "name": "miku.png", "path": "/storage/emulated/0/Pictures/miku.png",
  "kind": "file", "size": 1635470, "mtime_text": "2026-12-04 18:02",
  "ext": "png", "mime": "image/png", "preview": "image",
  "hidden": false, "symlink": false, "target": null
}
```

`preview` 는 `dir` `image` `video` `audio` `text` `code` `archive` `pdf` `none` 중 하나다.

## 다른 컴퓨터에서 접속 (SFTP)

폰을 파일 서버로 쓴다. Termux 의 sshd + sftp-server 를 그대로 쓰고, 새로 만든 것은 없다.

```bash
sdir --sftp        # 주소·포트·사용자·예시 명령을 출력
```

| | |
|---|---|
| 호스트 | 테일넷 주소 (Tailscale `100.x.y.z`) |
| 포트 | 8022 — 22 는 root 가 필요하다 |
| 인증 | 공개키만. `~/.ssh/authorized_keys` |

**테일넷에만 리슨한다.** `$PREFIX/var/service/sshd/run` 이 `ListenAddress` 를 테일넷 주소로
고정하므로 LAN 에서는 열리지 않는다.

**인터페이스 이름을 고정하지 않는다.** Tailscale 은 재로그인 후 `tun0`, 재인증 후 `tun1` 을
만든다. 스크립트가 `tun0` 만 찾던 시절에는 재인증 뒤로 sshd 가 5초마다 재시도만 하고
영원히 뜨지 않았다. 지금은 `tun*` 중 IPv4 가 있는 첫 인터페이스를 쓴다.

키 등록:

```bash
cat ~/.ssh/id_ed25519.pub >> ~/.ssh/authorized_keys
```

## 토큰 전달 — 공용 폴더를 쓰지 않는다

초기 구현은 토큰을 `/sdcard/Download/sdir-token` 에 썼다. **틀렸다.** 공용 저장소에는 앱별
권한이 없어서, `MANAGE_EXTERNAL_STORAGE` 를 가진 앱이면 무엇이든(삼성 파일 매니저, 사용자가
권한을 준 아무 앱) 그 파일을 읽고 `127.0.0.1:8792` 에 붙어 Termux 홈을 읽고 쓸 수 있었다.
잘 알려진 경로에 놓인 bearer 토큰은 자격 증명이 아니라 공개 엔드포인트다.

지금은 `sdir` 명령이 토큰을 **인텐트 extra** 로 넘긴다:

```
am start -n io.github.crashedsystem.sdir/.MainActivity \
  -e io.github.crashedsystem.sdir.TOKEN <64자> \
  -e io.github.crashedsystem.sdir.START_PATH <경로>
```

앱은 받은 값을 자기 `SharedPreferences` 에 저장하고 다시 밖으로 쓰지 않는다. 예전 파일이
남아 있으면 읽은 즉시 0으로 덮고 지운다(`TokenBridge.deleteLegacyFiles`).

**남는 한계:** `am` 명령줄은 root와 shell 사용자에게 보인다. Shizuku가 이미 갖는 노출과
같은 수준이고, 영원히 남는 파일보다는 작다. 완전히 없애려면 토큰을 사용자가 한 번 직접
입력해야 한다.

## 동시 접속

연결마다 `std::thread::spawn` 하던 것을 고정 워커 32개 + 채널로 바꿨다. 폰에서 썸네일
폴더를 스크롤하면 수십 개 소켓이 한꺼번에 열리는데, 스레드마다 8 MiB 스택이 예약되어
400 MB 주소 공간이 사라졌다. 이제 `Threads:` 가 33(워커 32 + 메인)에서 움직이지 않는다 —
`tests/lifecycle.sh` 가 동시 60 요청으로 확인한다.

## 서명 키

**키스토어는 저장소에 없다.** 한동안 `app/sdir.jks` 가 공개 저장소에 커밋되어 있었는데,
그건 서명 사고다 — 그 파일과 비밀번호를 가진 누구나 설치된 앱이 받아들이는 업데이트를
서명할 수 있다. 지금 `app/build.sh` 는 이 순서로 키를 찾는다:

1. `SDIR_KEYSTORE_B64` + `SDIR_KEYSTORE_PASS` (+ `SDIR_KEY_ALIAS`) — CI와 릴리스
2. `app/sdir.jks` — 자기 기기에서 빌드하는 개발자 (gitignore)
3. 없으면 **임시 키를 생성**하고 고정 비밀번호를 쓰지 않는다

임시 키로 서명한 APK는 진짜 키로 서명된 앱을 덮어쓸 수 없다. 그게 맞는 결과다 — 정체성이
없는 빌드가 정체성 있는 빌드를 대체하면 안 된다.

## 안전 범위

데몬이 만질 수 있는 곳은 루트 목록뿐이다.

- `$HOME` — `/data/data/com.termux/files/home`
- `/storage/emulated/0` — Termux 가 받은 저장소 권한 그대로
- `SDIR_ROOTS` 로 추가한 경로

`../` 로 나가기, 심링크를 따라 루트 밖으로 나가기, 루트 자체를 지우기는 모두 403 이다. 판정은 심링크를 실제로 해석해서 한다. 변경 요청은 전부 로그에 남는다.

```
[sdird 18:28:17] 127.0.0.1:44196 /api/delete -> 200 [.../sub] ok
```

## 상태 파일

```
~/.sdir/token           0600, 64자 hex
~/.sdir/sdird.pid
~/.sdir/sdird.lock   flock — 프로세스가 어떻게 죽어도 커널이 풀어준다
~/.sdir/daemon.log
```

pidfile 만으로는 크래시 뒤 PID 재사용에 속는다. 그래서 `stop` 은 flock 과 `/proc/<pid>/cmdline` 을 함께 확인한다.

## 개발

```bash
cargo test --release        # 13종: 경로 탈출, 범위 판정, base64, Range, 날짜
./tests/api.sh              # 27종: 인증·목록·읽기·쓰기·이름변경·복사·이동·삭제·검색
./app/build.sh              # APK
./app/install.sh --launch   # rish 로 설치 + 실행
```

빌드는 Gradle 을 쓰지 않는다. 의존성이 플랫폼 jar 와 org.json 뿐이라, aapt2 → javac → d8 → apksigner 네 명령이면 끝난다. 그 네 명령이 폰과 CI 에서 동일하다는 것이 둘이 어긋나지 않게 하는 방법이다.

## 검증 상태

| 항목 | 결과 |
|---|---|
| `cargo test` 18종 | 통과 |
| `tests/api.sh` 27종 | 통과 |
| `/sdcard` 목록·쓰기 | 통과 (u0_a334:media_rw 권한) |
| `~/storage/shared` 심링크 경유 | 통과 |
| 홈 → `/sdcard` 이동 (EXDEV fallback) | 통과 |
| 한글·이모지 파일명 | 통과 |
| 앱 설치 (rish, 터치 없음) | 통과 |
| 폴더 진입·이미지 미리보기 | 통과 |
| 빈 폴더에서 크래시 없음 | 통과 |
| JPEG EXIF 썸네일 추출·캐시·무효화 | 통과 |
| 편집기: 열기·변경 표시·저장 | 통과 |
| Markdown 렌더링 (제목·목록·코드·링크·표) | 통과 |
| `sdir` 명령 (폴더·파일 열기) | 통과 |

CI 가 도는 것: 데몬 유닛 18종, API 29종, lifecycle 10종, Java 68종(뒤로가기·Markdown), APK 빌드와 서명 검증.

## 썸네일

`/api/thumb` 은 JPEG 의 EXIF 에 들어 있는 미리보기를 그대로 꺼낸다. 폰 사진은 대부분
160×120 사본을 이미 품고 있어서, 디코드가 아니라 바이트 복사다. EXIF 가 없으면 원본을
보내고 앱이 `inSampleSize` 로 줄여 디코드한다. PNG·WebP 등은 원본 그대로다.

실측: 12 KB JPEG(EXIF 썸네일 434 B) → **3.6%**. 캐시는 경로+mtime+크기로 키를 잡아,
파일을 고치면 따로 지우지 않아도 무효가 된다.

## Markdown

`.md` 는 문서로 열린다. 제목·목록·코드블록·링크·표·인용을 렌더링하고, 오른쪽 위
**원문** 을 누르면 편집기로 넘어간다. 렌더러는 의존성 없이 직접 쓴다 — Gradle 이 없어서
AAR 을 끌어올 방법이 없고, README 가 쓰는 문법은 그 정도로 작다.

파서(`MarkdownParser`)는 Android 타입을 전혀 쓰지 않는다. 그래야 JVM 에서 실제로 테스트할
수 있다 — `android.jar` 는 스텁이라 `SpannableStringBuilder` 를 만드는 코드는 실행이 안 된다.
문서가 무엇을 말하는지는 파서가 정하고, 어떻게 보이는지는 `Markdown` 이 정한다.

## 앱 화면

폴더에 사진이 있으면 격자로 볼 수 있다. 없는 폴더에는 목록만 제시한다 — 폴더 9개짜리
격자는 목록보다 나쁘기 때문이다.

텍스트·코드 파일을 누르면 **편집기**가 열린다. 로그를 폰에서 열어 한 줄 고치는 것이
두 번째 용도이기 때문이다. 1 MB 초과와 NUL 바이트를 포함한 파일은 이유를 밝히고 거부한다.
변경 여부는 마지막으로 읽은 내용과 비교하므로, 뒤로 가기에서 저장할지 묻는다.

## 다음

- 압축 풀기
- 앱에서 데몬 켜기 (keeper 는 `termux/sdir-keeper` 에 있음)

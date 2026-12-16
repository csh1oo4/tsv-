# 할 일 · 메모 (todo-android)

`com.choi.todomemo` · versionCode 6 · versionName 1.0.5

웹 프리뷰(`https://csh1oo4.github.io/tsv-/todo-preview/`)의 `index.html`을 **바이트 그대로**
`app/src/main/assets/index.html`에 넣고, 안드로이드 WebView로 감싼 앱입니다. 웹과 앱이 같은 파일을
쓰므로 기능이 갈라지지 않습니다.

## v1.0.5 (2026-12-16)

- **백그라운드 장시간 방치 후 흰 화면(백화) 수정** — `WebViewClient.onRenderProcessGone()`(Android 8+)을 오버라이드해
  시스템이 WebView 렌더러 프로세스를 종료했을 때, 죽은 WebView를 부모에서 떼어 `destroy()` 하고 새 WebView를 만들어
  `setBackgroundColor`·`configureWebView()` 를 다시 적용한 뒤 `START_URL`을 다시 연다(`return true`). 짧은 시간에
  반복 종료되면 잠시 대기했다 만드는 가드(30초 안 3회 초과 시 1.5초 백오프)와 `pageReady = false` 초기화를 둔다.
- **`onCreate`에서 `restoreState(savedInstanceState)` 제거** — 프로세스가 죽었다 다시 뜰 때 저장된 WebView 상태를 복원하면
  빈 화면이 남던 문제를 없애고, 항상 `START_URL`을 새로 불러온다.
- `onResume()` / `onPause()`에서 `WebView.onResume()` / `onPause()`를 호출하고, `onResume()`에서 `getUrl()`이 `null`이거나
  `about:`·`chrome-error:` 같은 빈 상태면 `START_URL`을 다시 불러온다. `onDestroy()`에서 WebView를 정리한다.
- 인앱 업데이터 상수(`APK_URL`·폴백 버전)도 `v1.0.5`로 동기화.

## v1.0.4 (2026-12-01)

- **홈 위젯을 앱 화면처럼 다시 만듬** — 정적 `TextView` 7줄(`tw_r1`~`tw_r7`)을 버리고
  `ListView` + `RemoteViewsService`(`TodoWidgetService`)의 **스크롤 목록**으로 바꿨습니다. 4×2·4×4 모두
  높이에 맞춰 꽉 차고, 넘치는 항목은 위젯 안에서 스크롤됩니다.
- **앱 카드형 디자인** — 둥근 패널 + 헤더(앱 이름 · `12월 1일 화요일 · 0/3 완료` · `＋ 추가`),
  할 일마다 둥근 흰 카드·굵은 제목·날짜/시간 줄·**카테고리 배지**(목록 색 그대로, 배지는 픽셀로 그린 둥근 알약).
- **완료 체크가 실제로 눌립** — 44dp 터치 영역의 ○를 누르면 채우기 인텐트(fill-in)로
  `TodoWidgetProvider.toggle()`이 돌고 목록이 즉시 다시 그려집니다. 앱이 떠 있으면 `WIDGET_LIVE` 브로드캐스트로
  바로 `window.onWidgetToggle`, 꺼져 있으면 `pending_toggles`에 쌓아 두고 열 때 `onWidgetToggles`로 적용합니다.
- **위젯에서 바로 ＋ 추가** — `WidgetQuickAddActivity`(다이얼로그 테마)가 떠서 한 줄 입력하면 위젯 목록 맨 위에
  바로 들어가고, `pending_adds`에 쌓여 앱을 열 때 `window.onWidgetAdd`로 목록에 합쳐집니다.
- **글씨 3단계**(보통·크게·아주 크게)와 **테마 8종**(앱 스타일·자동·라이트·다크·반투명 + glass·editorial·oled·pastel·bento·custom)이
  위젯에 그대로 적용됩니다. 커스텀 테마는 페이지가 480px JPEG 축소본을 브리지로 넘겨 위젯 배경 사진으로 쓰고,
  없으면 앱에 넣은 `assets/bg.jpg`를 쓸니다.
- 웹 자기 화면도 같은 값들을 `updateTodoWidget` JSON에 실어 보내도록 `wbridge()`를 넓혔습니다(`cat`·`catColor`·`bg`).
- 명히·지연 님 버전은 같은 위젯 코드로 `v1.0.2`(versionCode 3)를 따로 빌드합니다.

## v1.0.3 (2026-11-30)

- **홈 위젯이 앱 디자인 스타일을 그대로 유지** — `updateTodoWidget` JSON의 `theme`(ui·auto·light·dark·glass)와
  `uiTheme`(glass·editorial·oled·pastel·bento·custom)에 따라 배경·테두리·글자색·완료 동그라미를 바꾼다
  (`TodoWidgetProvider`의 `Palette`, `res/drawable/widget_bg_*`·`widget_row_*`·`widget_check_*`).
- **위젯에서 바로 완료 체크** — 각 줄의 ○가 `PendingIntent` 브로드캐스트로 `TodoWidgetProvider.toggle()`을
  부르고, 저장된 목록을 뒤집어 즉시 다시 그린 뒤 `pending_toggles`에 남긴다. 앱이 떠 있으면
  `<패키지>.WIDGET_LIVE` 브로드캐스트로 `MainActivity`가 바로 `window.onWidgetToggle(id,done)`을 부르고,
  꺼져 있으면 `onPageFinished`/`onResume`의 `drainWidgetToggles()`가 모아서 `window.onWidgetToggles({...})`로 적용한다.
- 위젯 머리에 `n/m 완료`, 목록이 길면 `+N개 더`, 4×2는 3줄·4×4는 7줄까지 보여 준다. 줄 제목을 누르면 그 항목을 연다.
- 페이지는 `save()`마다 위젯에 목록을 다시 밀어(`wbridge()`) 앱과 위젯이 어긋나지 않는다.
- 업데이트 확인이 릴리스 목록을 `per_page=100`으로 받는다 — GitHub이 오래된 `created_at`으로 돌려주는 릴리스가
  1페이지 밖으로 밀려 새 버전을 놓치던 문제를 막는다.
- 함께 들어간 화면 변경: 길게 눌러 다중 선택 삭제, 달력의 TSV 12일 순환 근무(B조 기본·A/C/끄기), 달력 상단 정리.

## v1.0.2 (2026-11-29)

- 할일↔메모 **전 영역 스와이프**: 리스너를 `#mn` 목록에서 `document` 캡처 단계로 넓혀 메모칸·카드·하단 빈 여백
  어디를 밀어도 화면이 넘어갑니다. 버튼·링크·시트·오버레이·하단 입력 독에서는 시작하지 않습니다.
- 메모칸 위에서도 전환되지만 **짧게 누르면 커서·키보드가 그대로** 살아 있고, 420ms 넘게 누른 뒤 끌면
  글자 선택이 유지됩니다(마우스 드래그 선택도 화면 전환 없음).
- 검색 결과 없음 / 할 일이 하나도 없을 때 안내 문구를 구분했습니다.
- `APK_URL`·폴백 버전을 1.0.2로 동기화했습니다.

## v1.0.1 (2026-11-29)

- 승현 님이 직접 입력한 할 일·메모를 지우고 **샘플 할 일 3건**만 기본값(`def()`)에 남겼습니다
  (`오후 3시 팀 회의 준비` / `마트 장보기 (우유, 계란)` / `주간 운동 루틴 체크`, 메모 0건).
- 🎤 **음성 입력**(`AndroidSpeech`)과 🔄 **업데이트 확인·설치**(`AndroidUpdater`)를 네이티브에 붙였습니다.
- 앱 버전은 HTML 상수가 아니라 `AndroidBridge.getAppVersion()`(패키지 versionName)에서 읽습니다.
- 웜 파스텔·에디토리얼 테마에서 `메모` 버튼 글자가 두 줄로 쪼개지던 CSS, 설정 시트에서 제목보다
  위에 붙던 업데이트 카드 순서를 고쳤습니다.

## 구성

| 경로 | 역할 |
| --- | --- |
| `app/src/main/assets/index.html` | 웹 프리뷰와 같은 앱 화면(수정은 프리뷰에서 하고 그대로 복사) |
| `app/src/main/assets/icons/icon_01~10.png` | 설정의 🎨 앱 아이콘 변경 썸네일(160px) |
| `app/src/main/java/com/choi/todomemo/MainActivity.java` | WebView 셸 · `AndroidBridge` · `AndroidIcon` · `AndroidSpeech` · `AndroidUpdater` |
| `app/src/main/java/com/choi/todomemo/ApkProvider.java` | 업데이트 APK를 설치 화면에 넘기는 최소 FileProvider |
| `app/src/main/java/com/choi/todomemo/TodoAlarmReceiver.java` | 완료 시간 알람(AlarmManager + NotificationChannel) |
| `app/src/main/java/com/choi/todomemo/TodoWidgetProvider.java` | 홈 화면 위젯(테마·완료 체크·대기 큐) |
| `app/todo-fixed.p12` | 고정 디버그 서명 키(별칭 `todomemo`, 비밀번호 `todomemo123`) |

### JS 브리지

- `AndroidBridge.saveBackupJson(json, name)` / `saveTextFile(text, name, mime)` → `다운로드/할일/`
- `AndroidBridge.copyToClipboard(text)`, `toast(msg)`, `getAppVersion()` → 실제 versionName
- `AndroidBridge.scheduleTodoAlarm(json)` / `cancelTodoAlarm(id)` → 알람 예약·취소
- `AndroidBridge.updateTodoWidget(json)` → 홈 위젯 데이터(테마·글씨 크기·완료 수 포함)
- 위젯 → 앱: `window.onWidgetToggle(id,done)`·`window.onWidgetToggles(map)` (앱이 꺼져 있는 동안 누른 체크를 열 때 반영)
- `AndroidIcon.setIcon('icon_01'~'icon_10')` / `getCurrentIcon()`
  → `Icon01~Icon10` activity-alias를 **켜고 나서** 나머지를 끄는 순서(아이콘 소실 방지)
- `AndroidSpeech.startVoiceInput()` / `isAvailable()` → 결과는 `window.onNativeVoiceResult(text)`
  (RECORD_AUDIO 런타임 권한, `ko-KR` 인식, 실패 시 빈 문자열로 마이크 표시를 되돌림)
- `AndroidUpdater.downloadAndInstall(url, name)` → `cacheDir/apk/`에 내려받아 설치 화면 실행
  (진행률 `window.onUpdateProgress(pct,msg)`, 실패 `window.onUpdateError(msg)`,
  '출처를 알 수 없는 앱' 권한이 없으면 설정 화면을 열고, 같은 크기로 이미 받아 둔 파일은 다시 받지 않음)

### 권한

`INTERNET`(릴리스 확인·APK 다운로드) · `REQUEST_INSTALL_PACKAGES`(설치 화면) · `RECORD_AUDIO`(음성 입력) ·
`POST_NOTIFICATIONS` · `SCHEDULE_EXACT_ALARM` · `RECEIVE_BOOT_COMPLETED` · `VIBRATE` · `WAKE_LOCK` ·
`WRITE_EXTERNAL_STORAGE(maxSdk 28)`. Android 11+ 음성 인식을 위해 `<queries>`에
`android.speech.RecognitionService`를 선언합니다.

## 빌드

### GitHub Actions

`.github/workflows/build-apk.yml`이 `gradle assembleDebug`로 `app-debug.apk`를 만듭니다.
이 워크플로 파일은 **GitHub App의 workflows 권한이 없어 저장소에 올리지 못했습니다**
(푸시가 `refusing to allow a GitHub App to create or update workflow`로 거부됨).
권한을 주거나 GitHub 웹에서 파일을 추가하면 그때부터 Actions 빌드가 돕니다.

### 로컬

    export JAVA_HOME=<JDK 17>
    export ANDROID_HOME=<Android SDK: platform-34, build-tools 34.0.0>
    echo "sdk.dir=$ANDROID_HOME" > local.properties
    gradle assembleDebug

서명: `apksigner verify --print-certs` → SHA-256
`ff64a1f317e3bae094dd19538b7776368094eba11113dc087117af40c08c4372` (CN=Todo Memo).
같은 키로 계속 빌드하므로 새 버전은 기존 앱 위에 덮어쓰기 설치됩니다.

## 이 작업 공간에서 빌드한 방법

    JDK 17   /workspace/toolchain/jdk-17.0.21.1+2
    SDK      /workspace/toolchain/sdk  (platforms;android-34, build-tools;34.0.0)
    Gradle   /workspace/toolchain/gradle-8.7/bin/gradle

    JAVA_HOME=/workspace/toolchain/jdk-17.0.21.1+2 \
    ANDROID_HOME=/workspace/toolchain/sdk \
    /workspace/toolchain/gradle-8.7/bin/gradle assembleDebug

결과: `app/build/outputs/apk/debug/app-debug.apk` → `downloads/TodoMemo-v1.0.1.apk`

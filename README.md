# 할 일 · 메모 (todo-android)

`com.choi.todomemo` · versionCode 1 · versionName 1.0.0

웹 프리뷰(`https://csh1oo4.github.io/tsv-/todo-preview/`)의 `index.html`을 **바이트 그대로**
`app/src/main/assets/index.html`에 넣고, 안드로이드 WebView로 감싼 앱입니다. 웹과 앱이 같은 파일을
쓰므로 기능이 갈라지지 않습니다.

## 구성

| 경로 | 역할 |
| --- | --- |
| `app/src/main/assets/index.html` | 웹 프리뷰와 같은 앱 화면(수정은 프리뷰에서 하고 그대로 복사) |
| `app/src/main/assets/icons/icon_01~10.png` | 설정의 🎨 앱 아이콘 변경 썸네일(160px) |
| `app/src/main/java/com/choi/todomemo/MainActivity.java` | WebView 셸 · `AndroidBridge` · `AndroidIcon` |
| `app/src/main/java/com/choi/todomemo/TodoAlarmReceiver.java` | 완료 시간 알람(AlarmManager + NotificationChannel) |
| `app/src/main/java/com/choi/todomemo/TodoWidgetProvider.java` | 홈 화면 위젯 |
| `app/todo-fixed.p12` | 고정 디버그 서명 키(별칭 `todomemo`, 비밀번호 `todomemo123`) |

### JS 브리지

- `AndroidBridge.saveBackupJson(json, name)` / `saveTextFile(text, name, mime)` → `다운로드/할일/`
- `AndroidBridge.copyToClipboard(text)`, `toast(msg)`, `getAppVersion()`
- `AndroidBridge.scheduleTodoAlarm(json)` / `cancelTodoAlarm(id)` → 알람 예약·취소
- `AndroidBridge.updateTodoWidget(json)` → 홈 위젯 데이터
- `AndroidIcon.setIcon('icon_01'~'icon_10')` / `getCurrentIcon()`
  → `Icon01~Icon10` activity-alias를 **켜고 나서** 나머지를 끄는 순서(아이콘 소실 방지)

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

결과: `app/build/outputs/apk/debug/app-debug.apk` → `downloads/TodoMemo-v1.0.0.apk`

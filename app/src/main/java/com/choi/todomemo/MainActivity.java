package com.choi.todomemo;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.json.JSONObject;

/**
 * Full-screen WebView shell for 「할 일 · 메모」.
 *
 * The web app lives in assets/index.html and is loaded from
 * file:///android_asset/index.html, untouched — the very same file the web preview
 * serves. Three small bridges add what a bare WebView cannot do:
 *
 *   window.AndroidBridge — 백업 JSON 저장(Downloads/할일), .ics 파일 저장, 클립보드,
 *   파일 선택기(사진·PDF·백업 JSON), 알람 예약/취소(scheduleTodoAlarm /
 *   cancelTodoAlarm → AlarmManager + NotificationChannel) and the home-screen widget's
 *   data (updateTodoWidget).
 *
 *   window.AndroidIcon   — 앱 아이콘 선택. Ten activity-aliases (Icon01..Icon10) each
 *   carry one launcher icon; setIcon('icon_04') switches to it.
 *
 *   window.AndroidSpeech — 음성 입력. startVoiceInput() opens the system recognizer in
 *   Korean and returns what was said through window.onNativeVoiceResult(text).
 *
 *   window.AndroidUpdater — 설정 → 업데이트 확인. downloadAndInstall(url, name) fetches
 *   the new APK and opens the installer; progress goes to window.onUpdateProgress(pct,msg)
 *   and failures to window.onUpdateError(msg).
 *
 * The page only calls these when the bridge exists, so the same index.html also runs
 * as a plain web app.
 */
public class MainActivity extends Activity {

    private static final String TAG = "TodoMemo";
    private static final String START_URL = "file:///android_asset/index.html";

    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_NOTIFICATIONS = 1002;
    private static final int REQ_MIC = 1003;

    private static final String ICON_PREFS = "todo_icon_prefs";

    private static final String[] ICON_KEYS = {
            "icon_01", "icon_02", "icon_03", "icon_04", "icon_05",
            "icon_06", "icon_07", "icon_08", "icon_09", "icon_10"
    };
    private static final String[] ICON_ALIASES = {
            "Icon01", "Icon02", "Icon03", "Icon04", "Icon05",
            "Icon06", "Icon07", "Icon08", "Icon09", "Icon10"
    };

    /** Closes whatever the page has open; '1' means the press was consumed. */
    private static final String BACK_JS =
            "(function(){try{"
                    + "var c=document.getElementById('cfg');if(c&&!c.hidden){cClose();return '1';}"
                    + "var w=document.getElementById('wg');if(w&&!w.hidden){wClose();return '1';}"
                    + "var l=document.getElementById('lb');if(l&&!l.hidden){lbHide();return '1';}"
                    + "if(typeof V!=='undefined'&&V.id){V.id=null;sh();return '1';}"
                    + "return '0';}catch(e){return '0';}})()";

    private FrameLayout rootView;
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private String pendingOpenId;

    /**
     * WebView 렌더러 프로세스가 백그라운드에서 시스템에 의해 종료됐을 때 새 WebView로
     * 다시 만들어 흰 화면을 막는다. 짧은 시간 안에 반복 종료되면 바로바로 재생성하지 않고
     * 잠시 쉬었다 만들도록 횟수를 센다(무한 재생성 방지).
     */
    private static final long RENDERER_RECREATE_WINDOW_MS = 30_000L;
    private static final int RENDERER_RECREATE_MAX = 3;
    private static final long RENDERER_RECREATE_BACKOFF_MS = 1_500L;
    private long rendererRecreateWindowStart;
    private int rendererRecreateCount;
    private boolean rendererRecreatePosted;

    /** 위젯에서 누른 완료 체크를 앱이 떠 있을 때 바로 반영하기 위한 수신기 */
    private BroadcastReceiver widgetReceiver;
    private boolean widgetReceiverOn;
    private boolean pageReady;

    /** 🎤 음성 입력 상태 */
    private SpeechRecognizer recognizer;
    private boolean micStartPending;
    private boolean listening;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        rootView = new FrameLayout(this);
        rootView.setBackgroundColor(getColor(R.color.app_background));
        setContentView(rootView);

        // Always load the local page fresh. Restoring a saved WebView state after the
        // process was killed in the background left a blank (white) WebView on resume.
        createWebViewAndLoad();

        TodoAlarmReceiver.ensureChannel(this);
        TodoAlarmReceiver.rescheduleAll(this);
        requestNotificationPermission();
    }

    /** 새 WebView를 만들어 루트에 붙이고, 브리지·클라이언트를 설정한 뒤 앱 페이지를 연다. */
    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void createWebViewAndLoad() {
        pageReady = false;
        WebView fresh = new WebView(this);
        fresh.setBackgroundColor(getColor(R.color.app_background));
        rootView.addView(fresh, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView = fresh;
        configureWebView();
        fresh.loadUrl(START_URL);
    }

    private void removeAndDestroy(WebView view) {
        if (view == null) {
            return;
        }
        try {
            ViewGroup parent = view.getParent() instanceof ViewGroup
                    ? (ViewGroup) view.getParent() : null;
            if (parent != null) {
                parent.removeView(view);
            }
        } catch (Exception e) {
            Log.w(TAG, "WebView detach failed", e);
        }
        try {
            view.destroy();
        } catch (Exception e) {
            Log.w(TAG, "WebView destroy failed", e);
        }
    }

    /**
     * 시스템이 WebView 렌더러 프로세스를 죽인 뒤(백그라운드 장시간 방치 등) 불린다.
     * 죽은 WebView는 부모에서 떼어 내고 destroy() 한 다음, 새 WebView로 앱 페이지를
     * 다시 연다. 이렇게 해야 흰 화면 대신 내용이 바로 돌아온다.
     */
    private void recoverFromRendererLoss(WebView dead) {
        if (dead == null) {
            return;
        }
        if (dead != webView) {
            // 이미 새 WebView로 바꾼 뒤 늦게 온 콜백 — 남은 것만 정리한다.
            removeAndDestroy(dead);
            return;
        }
        Log.w(TAG, "WebView renderer gone; rebuilding the view");
        pageReady = false;
        webView = null;
        removeAndDestroy(dead);

        if (rootView == null || isFinishing() || isDestroyed()) {
            return;
        }

        long now = SystemClock.uptimeMillis();
        if (rendererRecreateWindowStart == 0
                || now - rendererRecreateWindowStart > RENDERER_RECREATE_WINDOW_MS) {
            rendererRecreateWindowStart = now;
            rendererRecreateCount = 0;
        }
        rendererRecreateCount++;
        // 짧은 시간에 몇 번 넘게 죽으면 잠깐 기다렸다 다시 만든다(재생성 폭주 방지).
        long delay = rendererRecreateCount > RENDERER_RECREATE_MAX
                ? RENDERER_RECREATE_BACKOFF_MS : 0L;
        if (rendererRecreatePosted) {
            return;
        }
        rendererRecreatePosted = true;
        rootView.postDelayed(() -> {
            rendererRecreatePosted = false;
            if (isFinishing() || isDestroyed() || rootView == null || webView != null) {
                return;
            }
            createWebViewAndLoad();
        }, delay);
    }

    /**
     * onResume 안전장치: 백그라운드에 오래 있다 돌아왔을 때 WebView가 빈 상태
     * (getUrl() == null / about:blank / 오류 페이지)면 앱 페이지를 다시 연다.
     */
    private void resumeWebView() {
        WebView view = webView;
        if (view == null) {
            if (!rendererRecreatePosted && rootView != null
                    && !isFinishing() && !isDestroyed()) {
                createWebViewAndLoad();
            }
            return;
        }
        try {
            view.onResume();
            String url = view.getUrl();
            boolean empty = url == null || url.trim().isEmpty()
                    || url.startsWith("about:") || url.startsWith("chrome-error:");
            if (empty) {
                Log.w(TAG, "WebView came back empty (" + url + "); reloading");
                pageReady = false;
                view.loadUrl(START_URL);
            }
        } catch (Exception e) {
            Log.w(TAG, "WebView resume failed; rebuilding", e);
            recoverFromRendererLoss(view);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        try {
            settings.setAllowFileAccessFromFileURLs(true);
        } catch (Throwable ignored) {
            // Not every WebView provider exposes this flag.
        }

        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");
        webView.addJavascriptInterface(new IconBridge(), "AndroidIcon");
        webView.addJavascriptInterface(new SpeechBridge(), "AndroidSpeech");
        webView.addJavascriptInterface(new UpdaterBridge(), "AndroidUpdater");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request != null ? request.getUrl() : null);
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(url != null ? Uri.parse(url) : null);
            }

            @Override
            @TargetApi(Build.VERSION_CODES.O)
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Log.w(TAG, "WebView render process gone (crashed="
                        + (detail != null && detail.didCrash()) + ")");
                // true = 이 액티비티가 직접 처리했다(새 WebView로 복구). false면 앱이 종료된다.
                recoverFromRendererLoss(view);
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (view != webView) {
                    return;
                }
                if (pendingOpenId != null) {
                    String id = pendingOpenId.replace("'", "");
                    pendingOpenId = null;
                    view.evaluateJavascript("try{op('" + id + "')}catch(e){}", null);
                }
                pageReady = true;
                drainWidgetToggles();
                drainWidgetAdds();
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("확인", (dialog, which) -> result.confirm())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("확인", (dialog, which) -> result.confirm())
                        .setNegativeButton("취소", (dialog, which) -> result.cancel())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;

                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,
                        params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE);

                String[] accept = params != null ? params.getAcceptTypes() : null;
                String title = "파일 선택";
                if (accept != null) {
                    List<String> mimes = new ArrayList<>();
                    for (String entry : accept) {
                        if (entry == null) {
                            continue;
                        }
                        String cleaned = entry.split(";")[0].trim();
                        if (cleaned.contains("/") && !cleaned.startsWith(".")) {
                            mimes.add(cleaned);
                        }
                    }
                    if (mimes.isEmpty()) {
                        for (String entry : accept) {
                            if (entry != null
                                    && entry.trim().toLowerCase(Locale.US).contains("json")) {
                                mimes.add("application/json");
                                mimes.add("text/plain");
                            }
                        }
                    }
                    if (!mimes.isEmpty()) {
                        if (mimes.contains("application/json") && !mimes.contains("text/plain")) {
                            mimes.add("text/plain");
                        }
                        intent.putExtra(Intent.EXTRA_MIME_TYPES, mimes.toArray(new String[0]));

                        // accept="image/*" (사진 첨부) should open the gallery / photo picker.
                        boolean onlyImages = true;
                        for (String mime : mimes) {
                            if (!mime.toLowerCase(Locale.US).startsWith("image/")) {
                                onlyImages = false;
                                break;
                            }
                        }
                        if (onlyImages) {
                            intent.setType(mimes.size() == 1 ? mimes.get(0) : "image/*");
                            title = "사진 선택";
                        }
                    }
                }

                try {
                    startActivityForResult(Intent.createChooser(intent, title), REQ_FILE_CHOOSER);
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    toast("파일을 선택할 앱을 찾지 못했어요");
                    return false;
                }
                return true;
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                if (message != null) {
                    Log.d(TAG, message.message() + " @" + message.lineNumber());
                }
                return true;
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) -> {
            if (url == null || url.startsWith("data:") || url.startsWith("blob:")) {
                // The page sends backups and .ics files through AndroidBridge instead,
                // because a blob: URL cannot be handed to DownloadManager.
                return;
            }
            try {
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                if (mimeType != null) {
                    request.setMimeType(mimeType);
                }
                if (userAgent != null) {
                    request.addRequestHeader("User-Agent", userAgent);
                }
                request.setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                String name = "todo-" + System.currentTimeMillis();
                if (contentDisposition != null) {
                    int at = contentDisposition.toLowerCase(Locale.US).indexOf("filename=");
                    if (at >= 0) {
                        name = contentDisposition.substring(at + 9).replace("\"", "").trim();
                    }
                }
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                DownloadManager manager =
                        (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                if (manager != null) {
                    manager.enqueue(request);
                }
            } catch (Exception e) {
                Log.w(TAG, "download failed", e);
            }
        });
    }

    /** Keeps asset pages inside the WebView and sends every other link to its app. */
    private boolean handleUrl(Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        if (scheme.isEmpty() || scheme.equals("file") || scheme.equals("about")) {
            return false;
        }
        if (scheme.equals("http") || scheme.equals("https") || scheme.equals("mailto")
                || scheme.equals("tel") || scheme.equals("sms") || scheme.equals("intent")) {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) {
                toast("이 링크를 열 수 있는 앱이 없어요");
            }
            return true;
        }
        return false;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            String id = intent.getStringExtra("todo_id");
            if (id != null && !id.isEmpty()) {
                pendingOpenId = id;
                evaluate("try{op('" + id.replace("'", "") + "')}catch(e4){}");
            }
        }
    }

    /* ─────────────────── ▦ 홈 위젯에서 누른 완료 체크 받기 ─────────────────── */

    @Override
    protected void onResume() {
        super.onResume();
        registerWidgetReceiver();
        resumeWebView();
        if (pageReady) {
            drainWidgetToggles();
            drainWidgetAdds();
        }
    }

    @Override
    protected void onPause() {
        unregisterWidgetReceiver();
        if (webView != null) {
            try {
                webView.onPause();
            } catch (Exception e) {
                Log.w(TAG, "WebView pause failed", e);
            }
        }
        super.onPause();
    }

    private void registerWidgetReceiver() {
        if (widgetReceiverOn) {
            return;
        }
        if (widgetReceiver == null) {
            widgetReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String id = intent == null ? null : intent.getStringExtra("item_id");
                    boolean done = intent != null && intent.getBooleanExtra("done", true);
                    applyWidgetToggle(id, done);
                }
            };
        }
        try {
            IntentFilter filter = new IntentFilter(TodoWidgetProvider.actionLive(this));
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(widgetReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(widgetReceiver, filter);
            }
            widgetReceiverOn = true;
        } catch (Exception e) {
            Log.w(TAG, "widget receiver register failed", e);
        }
    }

    private void unregisterWidgetReceiver() {
        if (!widgetReceiverOn) {
            return;
        }
        try {
            unregisterReceiver(widgetReceiver);
        } catch (Exception ignored) {
        }
        widgetReceiverOn = false;
    }

    /** 앱이 꺼져 있는 동안 위젯에서 누른 체크를 페이지에 적용하고 큐를 비운다. */
    private void drainWidgetToggles() {
        String pending = TodoWidgetProvider.takePendingJson(this);
        if (pending == null || pending.isEmpty() || "{}".equals(pending)) {
            return;
        }
        evaluate("try{(window.onWidgetToggles&&window.onWidgetToggles(" + pending + "))||'1'}catch(e){'0'}",
                value -> TodoWidgetProvider.clearPending(MainActivity.this));
    }

    /** 위젯 ＋ 추가 로 넣은 할 일을 페이지 목록에도 넣는다(window.onWidgetAdd). */
    private void drainWidgetAdds() {
        String adds = TodoWidgetProvider.takeAddsJson(this);
        if (adds == null || adds.isEmpty() || "[]".equals(adds)) {
            return;
        }
        evaluate("try{(window.onWidgetAdd&&window.onWidgetAdd(" + adds + "))||'1'}catch(e){'0'}",
                value -> TodoWidgetProvider.clearAdds(MainActivity.this));
    }

    private void applyWidgetToggle(String id, boolean done) {
        if (id == null || id.isEmpty()) {
            return;
        }
        evaluate("try{window.onWidgetToggle&&window.onWidgetToggle("
                + JSONObject.quote(id) + "," + (done ? "true" : "false") + ")}catch(e){}");
    }

    @Override
    public void onBackPressed() {
        WebView view = webView;
        if (view == null) {
            finish();
            return;
        }
        try {
            view.evaluateJavascript(BACK_JS, value -> {
                boolean handled = value != null && value.contains("1");
                if (!handled) {
                    finish();
                }
            });
        } catch (Exception e) {
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) {
                return;
            }
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                ClipData clip = data.getClipData();
                if (clip != null) {
                    results = new Uri[clip.getItemCount()];
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        results[i] = clip.getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void toast(String message) {
        runOnUiThread(() -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show());
    }

    private SharedPreferences iconPrefs() {
        return getSharedPreferences(ICON_PREFS, Context.MODE_PRIVATE);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) {
            return;
        }
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFICATIONS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_MIC && micStartPending) {
            micStartPending = false;
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                startRecognizer();
            } else {
                toast("마이크 권한을 허용해 주세요");
                sendVoiceResult("");
            }
        }
    }

    /* ────────────────────────── 🎤 음성 입력 ────────────────────────── */

    private void sendVoiceResult(String text) {
        String js = "try{window.onNativeVoiceResult&&window.onNativeVoiceResult("
                + JSONObject.quote(text == null ? "" : text) + ")}catch(e){}";
        evaluate(js);
    }

    /** Runs JS in the page; safe after the view is gone (a late download result). */
    private void evaluate(String js) {
        evaluate(js, null);
    }

    private void evaluate(String js, ValueCallback<String> callback) {
        try {
            if (webView != null) {
                webView.evaluateJavascript(js, callback);
            }
        } catch (Exception e) {
            Log.w(TAG, "evaluateJavascript failed", e);
        }
    }

    private void startRecognizer() {
        if (listening) {
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("이 기기에는 음성 인식 앱이 없어요 · 키보드 음성 입력을 써 주세요");
            sendVoiceResult("");
            return;
        }
        try {
            if (recognizer == null) {
                recognizer = SpeechRecognizer.createSpeechRecognizer(this);
                recognizer.setRecognitionListener(new RecognitionListener() {
                    @Override
                    public void onReadyForSpeech(Bundle params) {
                    }

                    @Override
                    public void onBeginningOfSpeech() {
                    }

                    @Override
                    public void onRmsChanged(float rmsdB) {
                    }

                    @Override
                    public void onBufferReceived(byte[] buffer) {
                    }

                    @Override
                    public void onEndOfSpeech() {
                    }

                    @Override
                    public void onError(int error) {
                        listening = false;
                        String message;
                        switch (error) {
                            case SpeechRecognizer.ERROR_NO_MATCH:
                            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                                message = "말소리를 듣지 못했어요 · 다시 눌러 주세요";
                                break;
                            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                                message = "마이크 권한을 허용해 주세요";
                                break;
                            case SpeechRecognizer.ERROR_NETWORK:
                            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                                message = "음성 인식 서버에 연결하지 못했어요 · 다시 눌러 주세요";
                                break;
                            default:
                                message = "음성 입력을 쓰지 못했어요 · 잠시 뒤 다시 눌러 주세요";
                                break;
                        }
                        toast(message);
                        sendVoiceResult("");
                    }

                    @Override
                    public void onResults(Bundle results) {
                        listening = false;
                        String text = "";
                        if (results != null) {
                            ArrayList<String> list = results.getStringArrayList(
                                    SpeechRecognizer.RESULTS_RECOGNITION);
                            if (list != null && !list.isEmpty() && list.get(0) != null) {
                                text = list.get(0);
                            }
                        }
                        sendVoiceResult(text);
                    }

                    @Override
                    public void onPartialResults(Bundle partialResults) {
                    }

                    @Override
                    public void onEvent(int eventType, Bundle params) {
                    }
                });
            }
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR");
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
            listening = true;
            recognizer.startListening(intent);
        } catch (Exception e) {
            listening = false;
            Log.w(TAG, "startRecognizer failed", e);
            toast("음성 입력을 시작하지 못했어요");
            sendVoiceResult("");
        }
    }

    @Override
    protected void onDestroy() {
        if (recognizer != null) {
            try {
                recognizer.destroy();
            } catch (Exception ignored) {
            }
            recognizer = null;
        }
        WebView view = webView;
        webView = null;
        removeAndDestroy(view);
        super.onDestroy();
    }

    /* ─────────────────────── 🔄 업데이트(APK) 설치 ─────────────────────── */

    private void updateProgress(int percent, String message) {
        String js = "try{window.onUpdateProgress&&window.onUpdateProgress("
                + percent + "," + JSONObject.quote(message == null ? "" : message) + ")}catch(e){}";
        runOnUiThread(() -> evaluate(js));
    }

    private void updateError(String message) {
        String js = "try{window.onUpdateError&&window.onUpdateError("
                + JSONObject.quote(message == null ? "" : message) + ")}catch(e){}";
        runOnUiThread(() -> {
            toast(message == null ? "업데이트에 실패했어요" : message);
            evaluate(js);
        });
    }

    /**
     * Downloads the release APK into cacheDir/apk and hands it to the package installer.
     * A file already downloaded at the same size is reused, so a second tap does not
     * download it again after the user grants the install permission.
     */
    private void downloadAndInstall(final String rawUrl, final String rawName) {
        final String url = rawUrl == null ? "" : rawUrl.trim();
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            updateError("내려받을 주소가 올바르지 않아요");
            return;
        }
        String name = rawName == null ? "" : rawName.replaceAll("[\\\\/:*?\"<>| ]", "_");
        if (name.isEmpty() || !name.toLowerCase(Locale.US).endsWith(".apk")) {
            name = "TodoMemo-update.apk";
        }
        final String fileName = name;
        updateProgress(0, "다운로드 준비 중…");
        new Thread(() -> {
            HttpURLConnection connection = null;
            File part = new File(ApkProvider.dir(this), fileName + ".part");
            File target = new File(ApkProvider.dir(this), fileName);
            try {
                URL parsed = new URL(url);
                String current = url;
                int redirects = 0;
                while (true) {
                    connection = (HttpURLConnection) new URL(current).openConnection();
                    connection.setInstanceFollowRedirects(true);
                    connection.setConnectTimeout(15000);
                    connection.setReadTimeout(30000);
                    connection.setRequestProperty("User-Agent", "TodoMemo-Updater/" + appVersion());
                    int code = connection.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String location = connection.getHeaderField("Location");
                        connection.disconnect();
                        connection = null;
                        if (location == null || redirects++ >= 5) {
                            throw new IllegalStateException("redirect");
                        }
                        current = new URL(parsed, location).toString();
                        continue;
                    }
                    if (code != 200) {
                        updateError("다운로드에 실패했어요 · HTTP " + code);
                        return;
                    }
                    break;
                }
                long total = connection.getContentLengthLong();

                if (target.exists() && target.length() > 0
                        && (total <= 0 || target.length() == total)) {
                    updateProgress(100, "설치 화면을 여는 중…");
                    runOnUiThread(() -> installApk(target));
                    return;
                }

                long done = 0;
                int lastPercent = -1;
                try (InputStream in = connection.getInputStream();
                     FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                        done += read;
                        int percent = total > 0 ? (int) (done * 100 / total)
                                : (int) Math.min(99, done / (512 * 1024));
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            updateProgress(percent, total > 0
                                    ? "새 버전 내려받는 중… " + percent + "%"
                                    : "새 버전 내려받는 중… " + (done / 1048576) + "MB");
                        }
                    }
                }
                if (part.length() <= 0) {
                    throw new IllegalStateException("empty download");
                }
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                if (!part.renameTo(target)) {
                    throw new IllegalStateException("rename failed");
                }
                updateProgress(100, "설치 화면을 여는 중…");
                runOnUiThread(() -> installApk(target));
            } catch (Exception e) {
                Log.w(TAG, "downloadAndInstall failed", e);
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                updateError("업데이트에 실패했어요 · 네트워크를 확인한 뒤 다시 눌러 주세요");
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }, "todo-update").start();
    }

    private void installApk(File apk) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast("설치를 허용한 뒤 업데이트 확인을 다시 눌러 주세요");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                Log.w(TAG, "open install settings failed", e);
            }
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(ApkProvider.uriFor(this, apk),
                    "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Log.w(TAG, "install intent failed", e);
            toast("설치 화면을 열지 못했어요");
        }
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "1.0.1";
        }
    }

    /**
     * Writes a text file into Downloads/할일 and tells the user where it went.
     * API 29+ uses MediaStore (no permission); older devices write the public folder.
     */
    private void saveTextFileInternal(String text, String fileName, String mime) {
        String raw = fileName == null || fileName.trim().isEmpty() ? "todo-backup.json" : fileName;
        final String safe = raw.replaceAll("[\\\\/:*?\"<>|]", "_");
        final byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        final String type = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
        new Thread(() -> {
            String where = null;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safe);
                    values.put(MediaStore.Downloads.MIME_TYPE, type);
                    values.put(MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/할일");
                    Uri uri = getContentResolver()
                            .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) {
                        throw new IllegalStateException("MediaStore insert failed");
                    }
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) {
                            throw new IllegalStateException("no stream");
                        }
                        out.write(bytes);
                    }
                    where = "다운로드/할일/" + safe;
                } else {
                    File dir = new File(Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS), "할일");
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw new IllegalStateException("mkdirs failed");
                    }
                    File file = new File(dir, safe);
                    try (FileOutputStream out = new FileOutputStream(file)) {
                        out.write(bytes);
                    }
                    MediaScannerConnection.scanFile(this,
                            new String[]{file.getAbsolutePath()}, null, null);
                    where = "다운로드/할일/" + safe;
                }
            } catch (Exception e) {
                Log.w(TAG, "save failed", e);
            }
            final String saved = where;
            runOnUiThread(() -> toast(saved != null
                    ? "저장했어요 · " + saved : "파일을 저장하지 못했어요"));
        }).start();
    }

    /** JS-facing API: window.AndroidBridge.* */
    public class Bridge {

        /** 백업 내보내기: the page hands over the JSON it built (attachments excluded). */
        @JavascriptInterface
        public void saveBackupJson(String json, String fileName) {
            saveTextFileInternal(json, fileName, "application/json");
        }

        /** .ics 달력 파일 — the page uses this instead of a blob download in the app. */
        @JavascriptInterface
        public void saveTextFile(String text, String fileName, String mime) {
            saveTextFileInternal(text, fileName, mime);
        }

        @JavascriptInterface
        public boolean copyToClipboard(final String text) {
            if (text == null) {
                return false;
            }
            runOnUiThread(() -> {
                try {
                    ClipboardManager manager =
                            (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (manager != null) {
                        manager.setPrimaryClip(ClipData.newPlainText("할 일", text));
                    }
                } catch (Exception e) {
                    Log.w(TAG, "clipboard failed", e);
                }
            });
            return true;
        }

        @JavascriptInterface
        public void toast(String message) {
            if (message != null) {
                MainActivity.this.toast(message);
            }
        }

        /** 완료 시간 알람 예약: {id,title,date,time,beforeMin,at} as a JSON string. */
        @JavascriptInterface
        public void scheduleTodoAlarm(String json) {
            try {
                TodoAlarmReceiver.apply(MainActivity.this, json);
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread(MainActivity.this::requestNotificationPermission);
                }
            } catch (Exception e) {
                Log.w(TAG, "scheduleTodoAlarm failed", e);
            }
        }

        @JavascriptInterface
        public void cancelTodoAlarm(String id) {
            TodoAlarmReceiver.cancel(MainActivity.this, id);
        }

        /** 홈 화면 위젯에 지금 보이는 목록을 넘긴다. */
        @JavascriptInterface
        public void updateTodoWidget(String json) {
            TodoWidgetProvider.update(MainActivity.this, json);
        }

        @JavascriptInterface
        public String getAppVersion() {
            return appVersion();
        }
    }

    /** JS-facing API: window.AndroidSpeech.* */
    public class SpeechBridge {

        /** 🎤 버튼: 마이크 권한이 있으면 바로 듣고, 없으면 먼저 권한을 묻는다. */
        @JavascriptInterface
        public void startVoiceInput() {
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    micStartPending = true;
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
                    return;
                }
                startRecognizer();
            });
        }

        @JavascriptInterface
        public boolean isAvailable() {
            return SpeechRecognizer.isRecognitionAvailable(MainActivity.this);
        }
    }

    /** JS-facing API: window.AndroidUpdater.* */
    public class UpdaterBridge {

        /** 새 APK 를 내려받아 설치 화면을 연 뒤, 진행률을 window.onUpdateProgress 로 보낸다. */
        @JavascriptInterface
        public void downloadAndInstall(final String url, final String name) {
            MainActivity.this.downloadAndInstall(url, name);
        }
    }

    /**
     * JS-facing API: window.AndroidIcon.*
     *
     * Ten activity-aliases carry the ten launcher icons. Switching means enabling the
     * chosen alias first and only then disabling the other nine: disabling first would
     * leave the app with no launcher entry for a moment, and some launchers drop the
     * icon for good.
     */
    public class IconBridge {

        @JavascriptInterface
        public String getCurrentIcon() {
            return iconPrefs().getString("icon", "icon_01");
        }

        @JavascriptInterface
        public void setIcon(final String key) {
            runOnUiThread(() -> {
                int target = -1;
                for (int i = 0; i < ICON_KEYS.length; i++) {
                    if (ICON_KEYS[i].equals(key)) {
                        target = i;
                    }
                }
                if (target < 0) {
                    toast("그 아이콘은 없어요");
                    return;
                }
                try {
                    PackageManager pm = getPackageManager();
                    String pkg = getPackageName();
                    pm.setComponentEnabledSetting(
                            new ComponentName(pkg, pkg + "." + ICON_ALIASES[target]),
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP);
                    for (int i = 0; i < ICON_ALIASES.length; i++) {
                        if (i == target) {
                            continue;
                        }
                        pm.setComponentEnabledSetting(
                                new ComponentName(pkg, pkg + "." + ICON_ALIASES[i]),
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                PackageManager.DONT_KILL_APP);
                    }
                    iconPrefs().edit().putString("icon", key).apply();
                } catch (Exception e) {
                    Log.w(TAG, "setIcon failed", e);
                }
            });
        }
    }
}

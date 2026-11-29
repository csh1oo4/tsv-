package com.choi.todomemo;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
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
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
 * The page only calls these when the bridge exists, so the same index.html also runs
 * as a plain web app.
 */
public class MainActivity extends Activity {

    private static final String TAG = "TodoMemo";
    private static final String START_URL = "file:///android_asset/index.html";

    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_NOTIFICATIONS = 1002;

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

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private String pendingOpenId;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(getColor(R.color.app_background));
        webView = new WebView(this);
        webView.setBackgroundColor(getColor(R.color.app_background));
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        configureWebView();

        TodoAlarmReceiver.ensureChannel(this);
        TodoAlarmReceiver.rescheduleAll(this);
        requestNotificationPermission();

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl(START_URL);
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
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (pendingOpenId != null) {
                    String id = pendingOpenId.replace("'", "");
                    pendingOpenId = null;
                    view.evaluateJavascript("try{op('" + id + "')}catch(e){}", null);
                }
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
                webView.evaluateJavascript("try{op('" + id.replace("'", "") + "')}catch(e4){}", null);
            }
        }
    }

    @Override
    public void onBackPressed() {
        webView.evaluateJavascript(BACK_JS, value -> {
            boolean handled = value != null && value.contains("1");
            if (!handled) {
                finish();
            }
        });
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
            return "1.0.0";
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

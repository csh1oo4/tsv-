package com.choi.todomemo;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Home-screen widget for 「할 일」 — app-card style list (v1.0.4).
 *
 * The page's 🧩 위젯 미리보기 calls window.AndroidBridge.updateTodoWidget(json) whenever its
 * widget settings or list change. That JSON ({size, filter, theme, uiTheme, font, bg,
 * items[{id,title,done,date,time,cal,alarm,cat,catColor}], doneCount, total}) is kept in
 * SharedPreferences so the widget draws without opening the app, and every save repaints it.
 *
 * Layout: a rounded panel in the app's design style, a header (title · date · n/m 완료 · ＋ 추가)
 * and a scrolling ListView (TodoWidgetService) of rounded cards with a big ○ touch target and a
 * category badge. Tapping ○ toggles the task right here: the stored list is flipped, a note is
 * queued in "pending_toggles", and a live broadcast reaches MainActivity while the app is open.
 * The page applies the queued notes (window.onWidgetToggles), then pushes its fresh list back.
 *
 * ＋ 추가 opens WidgetQuickAddActivity; the new task is added to the widget list at once and
 * queued in "pending_adds" so the page picks it up (window.onWidgetAdd) on the next open.
 */
public class TodoWidgetProvider extends AppWidgetProvider {

    static final String TAG = "TodoWidget";
    static final String PREFS = "todo_widget";
    static final String KEY = "widget_json";
    static final String KEY_PENDING = "pending_toggles";
    static final String KEY_ADDS = "pending_adds";

    /** Widget → this provider: row ○ pressed (collection fill-in intent). */
    private static final String SUFFIX_CLICK = ".WIDGET_CLICK";
    /** Widget → this provider: the ○ button was pressed (single-row legacy path). */
    private static final String SUFFIX_TOGGLE = ".WIDGET_TOGGLE";
    /** This provider → MainActivity: the app is open, apply the toggle now. */
    private static final String SUFFIX_LIVE = ".WIDGET_LIVE";

    static String actionClick(Context context) {
        return context.getPackageName() + SUFFIX_CLICK;
    }

    static String actionToggle(Context context) {
        return context.getPackageName() + SUFFIX_TOGGLE;
    }

    static String actionLive(Context context) {
        return context.getPackageName() + SUFFIX_LIVE;
    }

    /* 앱 디자인 스타일별 팔레트 — 프리뷰 위젯(.wgt.ui-*)의 색을 그대로 옮겼다. */
    private static final Palette P_LIGHT =
            new Palette(R.drawable.widget_bg_light, R.drawable.widget_card_light,
                    R.drawable.widget_check_open_light, 0xFF1A1D29, 0xFF64748B, false, false);
    private static final Palette P_DARK =
            new Palette(R.drawable.widget_bg_dark, R.drawable.widget_card_dark,
                    R.drawable.widget_check_open_dark, 0xFFECEEF6, 0xFF9AA3BB, true, false);
    private static final Palette P_GLASS =
            new Palette(R.drawable.widget_bg_glass, R.drawable.widget_card_glass,
                    R.drawable.widget_check_open_light, 0xFF1E293B, 0xFF475569, false, false);
    private static final Palette P_EDITORIAL =
            new Palette(R.drawable.widget_bg_editorial, R.drawable.widget_card_editorial,
                    R.drawable.widget_check_open_light, 0xFF292524, 0xFF8C8175, false, false);
    private static final Palette P_OLED =
            new Palette(R.drawable.widget_bg_oled, R.drawable.widget_card_oled,
                    R.drawable.widget_check_open_dark, 0xFFF1F5F9, 0xFF9AA3BB, true, false);
    private static final Palette P_PASTEL =
            new Palette(R.drawable.widget_bg_pastel, R.drawable.widget_card_pastel,
                    R.drawable.widget_check_open_pastel, 0xFF3F332C, 0xFF9C8574, false, false);
    private static final Palette P_BENTO =
            new Palette(R.drawable.widget_bg_bento, R.drawable.widget_card_bento,
                    R.drawable.widget_check_open_bento, 0xFF0F172A, 0xFF7B879B, false, false);
    private static final Palette P_CUSTOM =
            new Palette(R.drawable.widget_bg_custom, R.drawable.widget_card_custom,
                    R.drawable.widget_check_open_light, 0xFF111827, 0xFF475569, false, true);

    /* 배경 사진은 한 번만 디코드해 둔다(위젯을 그릴 때마다 디코드하면 느려진다). */
    private static Bitmap bgCache;
    private static String bgCacheKey = "";

    public static void update(Context context, String json) {
        if (context == null) {
            return;
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, json).apply();
        refreshAll(context);
    }

    static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName name = new ComponentName(context, TodoWidgetProvider.class);
        int[] ids = manager.getAppWidgetIds(name);
        for (int id : ids) {
            draw(context, manager, id);
        }
        if (ids.length > 0) {
            try {
                manager.notifyAppWidgetViewDataChanged(ids, R.id.tw_list);
            } catch (Exception e) {
                Log.w(TAG, "notify list failed", e);
            }
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) {
            draw(context, manager, id);
        }
        if (ids != null && ids.length > 0) {
            manager.notifyAppWidgetViewDataChanged(ids, R.id.tw_list);
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager,
                                          int id, android.os.Bundle newOptions) {
        draw(context, manager, id);
        manager.notifyAppWidgetViewDataChanged(id, R.id.tw_list);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (actionClick(context).equals(action)) {
            String op = intent.getStringExtra("op");
            String itemId = intent.getStringExtra("id");
            if (itemId == null) {
                itemId = intent.getStringExtra("item_id");
            }
            if ("toggle".equals(op)) {
                toggle(context, itemId, intent.getBooleanExtra("done", true));
            }
            return;
        }
        if (actionToggle(context).equals(action)) {
            toggle(context, intent.getStringExtra("item_id"), intent.getBooleanExtra("done", true));
            return;
        }
        super.onReceive(context, intent);
    }

    /* ───────────────────────── 위젯에서 바로 완료 체크 ───────────────────────── */

    private static void toggle(Context context, String itemId, boolean done) {
        if (itemId == null || itemId.isEmpty()) {
            return;
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String json = prefs.getString(KEY, "");
        try {
            JSONObject cfg = new JSONObject(json == null || json.isEmpty() ? "{}" : json);
            JSONArray items = cfg.optJSONArray("items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject item = items.optJSONObject(i);
                    if (item == null || !itemId.equals(item.optString("id", ""))) {
                        continue;
                    }
                    boolean was = item.optBoolean("done", false);
                    item.put("done", done);
                    if (was != done) {
                        int count = cfg.optInt("doneCount", 0);
                        int total = cfg.optInt("total", items.length());
                        cfg.put("doneCount", done ? Math.min(total, count + 1) : Math.max(0, count - 1));
                    }
                    break;
                }
            }
            prefs.edit().putString(KEY, cfg.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "toggle failed", e);
        }

        queuePending(context, itemId, done);
        refreshAll(context);

        // 앱이 떠 있으면 그 자리에서 같은 상태로 맞춘다(꺼져 있으면 큐에 남아 다음 실행 때 적용).
        try {
            Intent live = new Intent(actionLive(context));
            live.setPackage(context.getPackageName());
            live.putExtra("item_id", itemId);
            live.putExtra("done", done);
            context.sendBroadcast(live);
        } catch (Exception e) {
            Log.w(TAG, "live broadcast failed", e);
        }
    }

    private static void queuePending(Context context, String itemId, boolean done) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONObject pending = new JSONObject(prefs.getString(KEY_PENDING, "{}"));
            pending.put(itemId, done);
            prefs.edit().putString(KEY_PENDING, pending.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "queuePending failed", e);
        }
    }

    /** 앱이 화면을 열 때 아직 반영되지 않은 위젯 체크를 가져간다. {"id":true} */
    static String takePendingJson(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PENDING, "{}");
    }

    static void clearPending(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_PENDING).apply();
    }

    /* ───────────────────────── 위젯에서 바로 ＋ 추가 ───────────────────────── */

    /** WidgetQuickAddActivity 가 부른다 — 위젯 목록 맨 위에 넣고 앱이 열릴 때 넘길 큐에 쌓는다. */
    static void quickAdd(Context context, String title) {
        String text = title == null ? "" : title.trim();
        if (text.isEmpty()) {
            return;
        }
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.KOREAN).format(new Date());
        String id = "w" + System.currentTimeMillis();
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        try {
            JSONObject cfg = new JSONObject(prefs.getString(KEY, "{}"));
            JSONArray items = cfg.optJSONArray("items");
            if (items == null) {
                items = new JSONArray();
            }
            JSONObject item = new JSONObject();
            item.put("id", id);
            item.put("title", text);
            item.put("done", false);
            item.put("date", today);
            item.put("time", "");
            item.put("cal", false);
            item.put("alarm", false);
            item.put("cat", "");
            item.put("catColor", "");
            items.put(item);

            JSONArray sorted = new JSONArray();
            sorted.put(item);
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it != null && !id.equals(it.optString("id", ""))) {
                    sorted.put(it);
                }
            }
            cfg.put("items", sorted);
            if ("today".equals(cfg.optString("filter", "today"))) {
                cfg.put("total", cfg.optInt("total", sorted.length()) + 1);
            }
            prefs.edit().putString(KEY, cfg.toString()).apply();

            JSONArray adds;
            try {
                adds = new JSONArray(prefs.getString(KEY_ADDS, "[]"));
            } catch (Exception e) {
                adds = new JSONArray();
            }
            adds.put(item);
            prefs.edit().putString(KEY_ADDS, adds.toString()).apply();
        } catch (Exception e) {
            Log.w(TAG, "quickAdd failed", e);
        }
        refreshAll(context);
    }

    /** 앱이 열릴 때 아직 넣지 않은 위젯 추가분을 가져간다. [{id,title,date,time}] */
    static String takeAddsJson(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ADDS, "[]");
    }

    static void clearAdds(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_ADDS).apply();
    }

    /* ───────────────────────────── 위젯 그리기 ───────────────────────────── */

    private static void draw(Context context, AppWidgetManager manager, int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.todo_widget);
        String json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "");

        JSONArray items = new JSONArray();
        String filter = "today";
        String theme = "ui";
        String uiTheme = "bento";
        String font = "normal";
        String bg = "";
        int doneCount = 0;
        int total = 0;
        try {
            if (json != null && !json.isEmpty()) {
                JSONObject cfg = new JSONObject(json);
                JSONArray passed = cfg.optJSONArray("items");
                if (passed != null) {
                    items = passed;
                }
                filter = cfg.optString("filter", "today");
                theme = cfg.optString("theme", "ui");
                uiTheme = cfg.optString("uiTheme", "bento");
                font = cfg.optString("font", "normal");
                bg = cfg.optString("bg", "");
                doneCount = cfg.optInt("doneCount", 0);
                total = cfg.optInt("total", items.length());
            }
        } catch (Exception e) {
            Log.w(TAG, "bad widget json", e);
        }

        Palette p = palette(context, theme, uiTheme);

        views.setInt(R.id.tw_panel, "setBackgroundResource", p.panel);
        views.setTextColor(R.id.tw_title, p.text);
        views.setTextColor(R.id.tw_sub, p.muted);
        views.setTextColor(R.id.tw_empty, p.muted);
        views.setTextViewTextSize(R.id.tw_title, TypedValue.COMPLEX_UNIT_SP, headerSize(font, true));
        views.setTextViewTextSize(R.id.tw_sub, TypedValue.COMPLEX_UNIT_SP, headerSize(font, false));
        views.setTextViewTextSize(R.id.tw_empty, TypedValue.COMPLEX_UNIT_SP, rowSize(font, false) + 1f);
        views.setTextViewTextSize(R.id.tw_add_pill, TypedValue.COMPLEX_UNIT_SP, headerSize(font, false) + 1.5f);

        String today = new SimpleDateFormat("M월 d일 E요일", Locale.KOREAN).format(new Date());
        views.setTextViewText(R.id.tw_title, context.getString(R.string.app_name));
        views.setTextViewText(R.id.tw_sub, total > 0
                ? today + " · " + doneCount + "/" + total + " 완료"
                : today);

        // 커스텀 배경 사진: 페이지가 넘겨준 축소본을 쓰고, 없으면 앱에 들어 있는 기본 배경을 쓴다.
        if (p.photoBg) {
            Bitmap bmp = bgBitmap(context, bg);
            if (bmp != null) {
                views.setViewVisibility(R.id.tw_bgimg, View.VISIBLE);
                views.setImageViewBitmap(R.id.tw_bgimg, bmp);
            } else {
                views.setViewVisibility(R.id.tw_bgimg, View.GONE);
            }
        } else {
            views.setViewVisibility(R.id.tw_bgimg, View.GONE);
        }

        views.setEmptyView(R.id.tw_list, R.id.tw_empty);
        views.setTextViewText(R.id.tw_empty, emptyText(filter));

        // ListView 어댑터(RemoteViewsService)
        Intent svc = new Intent(context, TodoWidgetService.class);
        svc.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId);
        svc.setData(Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME)));
        views.setRemoteAdapter(R.id.tw_list, svc);

        // 줄 안의 ○ 는 채우기 인텐트(fill-in)로 이 템플릿에 실려 온다.
        // 채우기 인텐트를 받으려면 템플릿 PendingIntent 가 바뀔 수 있어야 한다(FLAG_MUTABLE).
        Intent click = new Intent(actionClick(context));
        click.setPackage(context.getPackageName());
        views.setPendingIntentTemplate(R.id.tw_list, template(context, 900, click));

        // 헤더: ＋ 추가 = 빠른 입력, 제목 줄 = 앱 열기
        Intent add = new Intent(context, WidgetQuickAddActivity.class);
        add.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        views.setOnClickPendingIntent(R.id.tw_add, activity(context, 901, add));

        Intent open = new Intent(context, MainActivity.class);
        views.setOnClickPendingIntent(R.id.tw_head, activity(context, 902, open));

        manager.updateAppWidget(widgetId, views);
    }

    private static String emptyText(String filter) {
        if ("cal".equals(filter)) {
            return "달력 연동된 일정이 없어요";
        }
        if ("undone".equals(filter)) {
            return "미완료 할 일이 없어요";
        }
        return "오늘 할 일이 없어요 · ＋ 추가로 바로 넣어 보세요";
    }

    static float rowSize(String font, boolean title) {
        String f = font == null ? "normal" : font;
        if ("xlarge".equals(f)) {
            return title ? 17f : 13f;
        }
        if ("large".equals(f)) {
            return title ? 15.5f : 12f;
        }
        return title ? 14f : 11f;
    }

    private static float headerSize(String font, boolean title) {
        String f = font == null ? "normal" : font;
        if ("xlarge".equals(f)) {
            return title ? 17.5f : 13.5f;
        }
        if ("large".equals(f)) {
            return title ? 16f : 12.5f;
        }
        return title ? 15f : 11.5f;
    }

    static Palette palette(Context context, String theme, String uiTheme) {
        String t = theme == null ? "ui" : theme;
        if ("auto".equals(t)) {
            return isNight(context) ? P_DARK : P_LIGHT;
        }
        if ("dark".equals(t)) {
            return P_DARK;
        }
        if ("light".equals(t)) {
            return P_LIGHT;
        }
        if ("glass".equals(t)) {
            return P_GLASS;
        }
        String u = uiTheme == null ? "bento" : uiTheme;
        switch (u) {
            case "glass":
                return P_GLASS;
            case "editorial":
                return P_EDITORIAL;
            case "oled":
                return P_OLED;
            case "pastel":
                return P_PASTEL;
            case "custom":
                return P_CUSTOM;
            case "bento":
                return P_BENTO;
            default:
                return isNight(context) ? P_DARK : P_BENTO;
        }
    }

    private static boolean isNight(Context context) {
        int mode = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private static synchronized Bitmap bgBitmap(Context context, String dataUrl) {
        String key = dataUrl == null ? "" : (dataUrl.length() + ":" + dataUrl.hashCode());
        if (bgCache != null && key.equals(bgCacheKey)) {
            return bgCache;
        }
        Bitmap bmp = null;
        try {
            if (dataUrl != null && dataUrl.startsWith("data:")) {
                int comma = dataUrl.indexOf(',');
                byte[] raw = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
                BitmapFactory.Options probe = new BitmapFactory.Options();
                probe.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(raw, 0, raw.length, probe);
                BitmapFactory.Options opts = new BitmapFactory.Options();
                int w = probe.outWidth > 0 ? probe.outWidth : 480;
                while (w / (opts.inSampleSize * 2) >= 640) {
                    opts.inSampleSize *= 2;
                }
                bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
            }
            if (bmp == null) {
                InputStream in = context.getAssets().open("bg.jpg");
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inSampleSize = 2;
                bmp = BitmapFactory.decodeStream(in, null, opts);
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "bg decode failed", e);
        }
        bgCache = bmp;
        bgCacheKey = key;
        return bmp;
    }

    static PendingIntent broadcast(Context context, int requestCode, Intent intent) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }

    /** 위젯 목록의 채우기 인텐트(fill-in)를 받을 템플릿 — Android 12+ 에서는 MUTABLE 이어야 전달된다. */
    private static PendingIntent template(Context context, int requestCode, Intent intent) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) {
            flags |= PendingIntent.FLAG_MUTABLE;
        }
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }

    static PendingIntent activity(Context context, int requestCode, Intent intent) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(context, requestCode, intent, flags);
    }

    static final class Palette {
        final int panel;
        final int card;
        final int check;
        final int text;
        final int muted;
        final boolean dark;
        final boolean photoBg;

        Palette(int panel, int card, int check, int text, int muted, boolean dark, boolean photoBg) {
            this.panel = panel;
            this.card = card;
            this.check = check;
            this.text = text;
            this.muted = muted;
            this.dark = dark;
            this.photoBg = photoBg;
        }
    }
}

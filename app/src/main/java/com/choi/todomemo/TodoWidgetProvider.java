package com.choi.todomemo;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Home-screen widget for 「할 일」.
 *
 * The page's 🧩 위젯 미리보기 calls window.AndroidBridge.updateTodoWidget(json) with the
 * items it is currently showing ({size, filter, theme, uiTheme, font, items[{id,title,done,
 * date,time,cal,alarm}], doneCount, total}). That JSON is kept in SharedPreferences so the
 * widget can draw without opening the app, and every save repaints the widget at once.
 *
 * Two things the widget does on its own:
 *  - it paints itself in the app design style the page selected (theme / uiTheme), so the
 *    home screen keeps looking like the app;
 *  - its ○ button toggles a task right here: the stored list is flipped, a note is queued in
 *    "pending_toggles", and a live broadcast reaches MainActivity when the app is open. The
 *    page applies the queued notes on load/resume (window.onWidgetToggle), then pushes the
 *    fresh list back — so the app and the widget stay one list.
 */
public class TodoWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "TodoWidget";
    private static final String PREFS = "todo_widget";
    private static final String KEY = "widget_json";
    private static final String KEY_PENDING = "pending_toggles";

    /** Widget → this provider: the ○ button was pressed. */
    private static final String SUFFIX_TOGGLE = ".WIDGET_TOGGLE";
    /** This provider → MainActivity: the app is open, apply the toggle now. */
    private static final String SUFFIX_LIVE = ".WIDGET_LIVE";

    private static final int[] ROWBOX = {
            R.id.tw_row1, R.id.tw_row2, R.id.tw_row3, R.id.tw_row4,
            R.id.tw_row5, R.id.tw_row6, R.id.tw_row7
    };
    private static final int[] CHECKS = {
            R.id.tw_c1, R.id.tw_c2, R.id.tw_c3, R.id.tw_c4,
            R.id.tw_c5, R.id.tw_c6, R.id.tw_c7
    };
    private static final int[] ROWS = {
            R.id.tw_r1, R.id.tw_r2, R.id.tw_r3, R.id.tw_r4,
            R.id.tw_r5, R.id.tw_r6, R.id.tw_r7
    };
    private static final int[] TIMES = {
            R.id.tw_t1, R.id.tw_t2, R.id.tw_t3, R.id.tw_t4,
            R.id.tw_t5, R.id.tw_t6, R.id.tw_t7
    };

    /* 앱 디자인 스타일별 팔레트 — 프리뷰 위젯(.wgt.ui-*)의 색을 그대로 옮겼다. */
    private static final Palette P_LIGHT =
            new Palette(R.drawable.widget_bg_light, 0, R.drawable.widget_check_open_light,
                    0xFF1A1D29, 0xFF8B90A3);
    private static final Palette P_DARK =
            new Palette(R.drawable.widget_bg_dark, 0, R.drawable.widget_check_open_dark,
                    0xFFECEEF6, 0xFF9AA3BB);
    private static final Palette P_GLASS =
            new Palette(R.drawable.widget_bg_glass, R.drawable.widget_row_glass,
                    R.drawable.widget_check_open_light, 0xFF1E293B, 0x99334155);
    private static final Palette P_EDITORIAL =
            new Palette(R.drawable.widget_bg_editorial, 0, R.drawable.widget_check_open_light,
                    0xFF292524, 0xFF8C8175);
    private static final Palette P_OLED =
            new Palette(R.drawable.widget_bg_oled, R.drawable.widget_row_oled,
                    R.drawable.widget_check_open_dark, 0xFFF1F5F9, 0xFF9AA3BB);
    private static final Palette P_PASTEL =
            new Palette(R.drawable.widget_bg_pastel, R.drawable.widget_row_pastel,
                    R.drawable.widget_check_open_pastel, 0xFF3F332C, 0xFF9C8574);
    private static final Palette P_BENTO =
            new Palette(R.drawable.widget_bg_bento, R.drawable.widget_row_bento,
                    R.drawable.widget_check_open_bento, 0xFF0F172A, 0xFF7B879B);
    private static final Palette P_CUSTOM =
            new Palette(R.drawable.widget_bg_custom, R.drawable.widget_row_glass,
                    R.drawable.widget_check_open_light, 0xFF111827, 0x99374151);

    public static void update(Context context, String json) {
        if (context == null) {
            return;
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY, json).apply();
        refreshAll(context);
    }

    static String actionToggle(Context context) {
        return context.getPackageName() + SUFFIX_TOGGLE;
    }

    static String actionLive(Context context) {
        return context.getPackageName() + SUFFIX_LIVE;
    }

    static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        ComponentName name = new ComponentName(context, TodoWidgetProvider.class);
        for (int id : manager.getAppWidgetIds(name)) {
            draw(context, manager, id);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) {
            draw(context, manager, id);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if (actionToggle(context).equals(action)) {
            String itemId = intent.getStringExtra("item_id");
            boolean done = intent.getBooleanExtra("done", true);
            toggle(context, itemId, done);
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

    /* ───────────────────────────── 위젯 그리기 ───────────────────────────── */

    private static void draw(Context context, AppWidgetManager manager, int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.todo_widget);
        String json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "");

        JSONArray items = new JSONArray();
        String filter = "today";
        String theme = "ui";
        String uiTheme = "bento";
        String font = "normal";
        String size = "4x2";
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
                size = cfg.optString("size", "4x2");
                doneCount = cfg.optInt("doneCount", 0);
                total = cfg.optInt("total", items.length());
            }
        } catch (Exception e) {
            Log.w(TAG, "bad widget json", e);
        }

        Palette palette = palette(context, theme, uiTheme);
        boolean largeFont = "large".equals(font);
        int max = "4x4".equals(size) ? ROWBOX.length : 3;

        views.setInt(R.id.tw_root, "setBackgroundResource", palette.bg);
        views.setTextColor(R.id.tw_title, palette.text);
        views.setTextColor(R.id.tw_count, palette.muted);
        views.setTextColor(R.id.tw_empty, palette.muted);
        views.setTextColor(R.id.tw_more, palette.muted);
        views.setTextViewTextSize(R.id.tw_title, TypedValue.COMPLEX_UNIT_SP, largeFont ? 14 : 13);
        views.setTextViewTextSize(R.id.tw_count, TypedValue.COMPLEX_UNIT_SP, largeFont ? 11 : 10);
        views.setTextViewTextSize(R.id.tw_empty, TypedValue.COMPLEX_UNIT_SP, largeFont ? 13 : 12);
        views.setTextViewTextSize(R.id.tw_more, TypedValue.COMPLEX_UNIT_SP, largeFont ? 11 : 10);

        String today = new SimpleDateFormat("M월 d일 E요일", Locale.KOREAN).format(new Date());
        views.setTextViewText(R.id.tw_title, "📋 " + today);
        views.setTextViewText(R.id.tw_count, total > 0 ? doneCount + "/" + total + " 완료" : "");

        boolean any = false;
        for (int i = 0; i < ROWBOX.length; i++) {
            if (i < items.length() && i < max) {
                JSONObject item = items.optJSONObject(i);
                String id = item == null ? "" : item.optString("id", "");
                String title = item == null ? "" : item.optString("title", "");
                String time = item == null ? "" : item.optString("time", "");
                String date = item == null ? "" : item.optString("date", "");
                boolean done = item != null && item.optBoolean("done", false);

                views.setViewVisibility(ROWBOX[i], View.VISIBLE);
                views.setInt(ROWBOX[i], "setBackgroundResource", palette.row);
                views.setInt(CHECKS[i], "setBackgroundResource",
                        done ? R.drawable.widget_check_done : palette.check);
                views.setTextViewText(CHECKS[i], done ? "✓" : "");
                views.setTextColor(CHECKS[i], 0xFFFFFFFF);
                views.setTextViewText(ROWS[i], title);
                views.setTextColor(ROWS[i], done ? palette.muted : palette.text);
                views.setTextViewTextSize(ROWS[i], TypedValue.COMPLEX_UNIT_SP, largeFont ? 13 : 11);

                String when = shortWhen(date, time);
                views.setTextViewText(TIMES[i], when);
                views.setTextColor(TIMES[i], palette.muted);
                views.setTextViewTextSize(TIMES[i], TypedValue.COMPLEX_UNIT_SP, largeFont ? 11 : 10);
                views.setViewVisibility(TIMES[i], when.isEmpty() ? View.GONE : View.VISIBLE);

                if (!id.isEmpty()) {
                    views.setOnClickPendingIntent(CHECKS[i],
                            toggleIntent(context, id, !done));
                    views.setOnClickPendingIntent(ROWS[i], openItemIntent(context, id));
                }
                any = true;
            } else {
                views.setViewVisibility(ROWBOX[i], View.GONE);
            }
        }

        int hidden = Math.max(0, Math.min(items.length() - max, 99));
        views.setTextViewText(R.id.tw_more, hidden > 0 ? "+" + hidden + "개 더" : "");
        views.setViewVisibility(R.id.tw_more, hidden > 0 ? View.VISIBLE : View.GONE);

        views.setViewVisibility(R.id.tw_empty, any ? View.GONE : View.VISIBLE);
        views.setTextViewText(R.id.tw_empty, "cal".equals(filter)
                ? "달력 연동된 일정이 없어요" : "할 일이 없어요 · 앱을 열어 추가해 보세요");

        Intent open = new Intent(context, MainActivity.class);
        views.setOnClickPendingIntent(R.id.tw_root, pending(context, 0, open, 0));
        manager.updateAppWidget(widgetId, views);
    }

    private static String shortWhen(String date, String time) {
        if (date == null || date.isEmpty()) {
            return time == null ? "" : time;
        }
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.KOREAN).format(new Date());
        if (today.equals(date)) {
            return time == null || time.isEmpty() ? "오늘" : time;
        }
        try {
            String mm = String.valueOf(Integer.parseInt(date.substring(5, 7)));
            String dd = String.valueOf(Integer.parseInt(date.substring(8, 10)));
            return mm + "/" + dd + (time == null || time.isEmpty() ? "" : " " + time);
        } catch (Exception e) {
            return time == null ? "" : time;
        }
    }

    private static PendingIntent toggleIntent(Context context, String itemId, boolean done) {
        Intent intent = new Intent(actionToggle(context));
        intent.setPackage(context.getPackageName());
        intent.putExtra("item_id", itemId);
        intent.putExtra("done", done);
        return pending(context, itemId.hashCode(), intent, 1);
    }

    private static PendingIntent openItemIntent(Context context, String itemId) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.putExtra("todo_id", itemId);
        return pending(context, itemId.hashCode() + 77, intent, 2);
    }

    private static PendingIntent pending(Context context, int requestCode, Intent intent, int kind) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        if (kind == 0) {
            return PendingIntent.getActivity(context, requestCode, intent, flags);
        }
        if (kind == 1) {
            return PendingIntent.getBroadcast(context, requestCode, intent, flags);
        }
        return PendingIntent.getActivity(context, requestCode, intent, flags);
    }

    private static boolean isNight(Context context) {
        int mode = context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private static Palette palette(Context context, String theme, String uiTheme) {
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

    private static final class Palette {
        final int bg;
        final int row;
        final int check;
        final int text;
        final int muted;

        Palette(int bg, int row, int check, int text, int muted) {
            this.bg = bg;
            this.row = row;
            this.check = check;
            this.text = text;
            this.muted = muted;
        }
    }
}

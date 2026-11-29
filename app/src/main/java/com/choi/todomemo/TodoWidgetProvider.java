package com.choi.todomemo;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;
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
 * items it is currently showing ({size, filter, theme, font, items[{id,title,done,date,
 * time,cal,alarm}]}). That JSON is kept in SharedPreferences so the widget can draw
 * without opening the app, and every save repaints the widget at once.
 */
public class TodoWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "TodoWidget";
    private static final String PREFS = "todo_widget";
    private static final String KEY = "widget_json";

    private static final int[] ROWS = {
            R.id.tw_r1, R.id.tw_r2, R.id.tw_r3, R.id.tw_r4, R.id.tw_r5, R.id.tw_r6
    };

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

    private static void draw(Context context, AppWidgetManager manager, int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.todo_widget);
        String json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "");
        JSONArray items = new JSONArray();
        String filter = "today";
        try {
            if (json != null && !json.isEmpty()) {
                JSONObject cfg = new JSONObject(json);
                JSONArray passed = cfg.optJSONArray("items");
                if (passed != null) {
                    items = passed;
                }
                filter = cfg.optString("filter", "today");
            }
        } catch (Exception e) {
            Log.w(TAG, "bad widget json", e);
        }

        String today = new SimpleDateFormat("M월 d일 E요일", Locale.KOREAN).format(new Date());
        views.setTextViewText(R.id.tw_title,
                "📋 " + today + (items.length() > 0 ? " · " + items.length() + "개" : ""));

        boolean any = false;
        for (int i = 0; i < ROWS.length; i++) {
            if (i < items.length()) {
                JSONObject item = items.optJSONObject(i);
                String title = item == null ? "" : item.optString("title", "");
                String time = item == null ? "" : item.optString("time", "");
                boolean done = item != null && item.optBoolean("done", false);
                views.setTextViewText(ROWS[i],
                        (done ? "✓ " : "○ ") + title + (time.isEmpty() ? "" : "  " + time));
                views.setViewVisibility(ROWS[i], View.VISIBLE);
                any = true;
            } else {
                views.setViewVisibility(ROWS[i], View.GONE);
            }
        }
        views.setViewVisibility(R.id.tw_empty, any ? View.GONE : View.VISIBLE);
        views.setTextViewText(R.id.tw_empty, "cal".equals(filter)
                ? "달력 연동된 일정이 없어요" : "할 일이 없어요 · 앱을 열어 추가해 보세요");

        Intent open = new Intent(context, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        views.setOnClickPendingIntent(R.id.tw_root,
                PendingIntent.getActivity(context, 0, open, flags));
        manager.updateAppWidget(widgetId, views);
    }
}

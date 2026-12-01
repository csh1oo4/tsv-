package com.choi.todomemo;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Scrollable list of the home-screen widget: one rounded card per task with a 44dp ○ touch
 * target, the task title, a short date/time line and the category badge (the list's colour).
 *
 * The data is the same JSON the page pushes through updateTodoWidget; the factory re-reads it
 * for every draw, so a check or a quick add shows up immediately.
 */
public class TodoWidgetService extends RemoteViewsService {

    @Override
    public RemoteViewsFactory onGetViewFactory(Intent intent) {
        return new TodoFactory(getApplicationContext());
    }

    static class TodoFactory implements RemoteViewsFactory {

        private static final String TAG = "TodoWidgetList";
        private static final Map<String, Bitmap> BADGES = new HashMap<>();

        private final Context context;
        private JSONArray items = new JSONArray();
        private String font = "normal";
        private TodoWidgetProvider.Palette palette =
                TodoWidgetProvider.palette(null, "ui", "bento");
        private String today = "";

        TodoFactory(Context context) {
            this.context = context;
        }

        @Override
        public void onCreate() {
            load();
        }

        @Override
        public void onDataSetChanged() {
            load();
        }

        private void load() {
            today = new SimpleDateFormat("yyyy-MM-dd", Locale.KOREAN).format(new Date());
            String theme = "ui";
            String uiTheme = "bento";
            JSONArray list = new JSONArray();
            try {
                SharedPreferences prefs =
                        context.getSharedPreferences(TodoWidgetProvider.PREFS, Context.MODE_PRIVATE);
                String json = prefs.getString(TodoWidgetProvider.KEY, "");
                if (json != null && !json.isEmpty()) {
                    JSONObject cfg = new JSONObject(json);
                    JSONArray passed = cfg.optJSONArray("items");
                    if (passed != null) {
                        list = passed;
                    }
                    theme = cfg.optString("theme", "ui");
                    uiTheme = cfg.optString("uiTheme", "bento");
                    font = cfg.optString("font", "normal");
                }
            } catch (Exception e) {
                Log.w(TAG, "load failed", e);
            }
            items = list;
            palette = TodoWidgetProvider.palette(context, theme, uiTheme);
        }

        @Override
        public void onDestroy() {
            items = new JSONArray();
        }

        @Override
        public int getCount() {
            return items.length();
        }

        @Override
        public RemoteViews getViewAt(int position) {
            if (position < 0 || position >= items.length()) {
                return null;
            }
            JSONObject item = items.optJSONObject(position);
            if (item == null) {
                return null;
            }
            String id = item.optString("id", "");
            String title = item.optString("title", "");
            boolean done = item.optBoolean("done", false);
            String date = item.optString("date", "");
            String time = item.optString("time", "");
            boolean alarm = item.optBoolean("alarm", false);
            boolean cal = item.optBoolean("cal", false);
            String cat = item.optString("cat", "");
            String catColor = item.optString("catColor", "");

            RemoteViews row = new RemoteViews(context.getPackageName(), R.layout.widget_todo_row);
            row.setInt(R.id.tw_row_card, "setBackgroundResource", palette.card);

            float titleSp = TodoWidgetProvider.rowSize(font, true);
            float metaSp = TodoWidgetProvider.rowSize(font, false);

            row.setTextViewTextSize(R.id.tw_row_title, TypedValue.COMPLEX_UNIT_SP, titleSp);
            row.setTextViewTextSize(R.id.tw_row_meta, TypedValue.COMPLEX_UNIT_SP, metaSp);
            row.setTextViewText(R.id.tw_row_title, title);
            row.setTextColor(R.id.tw_row_title, done ? palette.muted : palette.text);

            row.setInt(R.id.tw_row_dot, "setBackgroundResource",
                    done ? R.drawable.widget_check_done : palette.check);
            row.setTextViewText(R.id.tw_row_dot, done ? "✓" : "");
            row.setTextColor(R.id.tw_row_dot, 0xFFFFFFFF);
            row.setTextViewTextSize(R.id.tw_row_dot, TypedValue.COMPLEX_UNIT_SP, 12f);

            StringBuilder meta = new StringBuilder();
            String when = shortWhen(date, time);
            if (!TextUtils.isEmpty(when)) {
                meta.append(when);
            }
            if (alarm) {
                if (meta.length() > 0) {
                    meta.append(" · ");
                }
                meta.append("🔔");
            }
            if (cal) {
                if (meta.length() > 0) {
                    meta.append(" · ");
                }
                meta.append("📅");
            }
            row.setTextViewText(R.id.tw_row_meta, meta.toString());
            row.setTextColor(R.id.tw_row_meta, palette.muted);
            row.setViewVisibility(R.id.tw_row_meta, meta.length() == 0 ? View.GONE : View.VISIBLE);

            Bitmap badge = TextUtils.isEmpty(cat) ? null : badge(cat, parseColor(catColor), metaSp);
            if (badge != null) {
                row.setViewVisibility(R.id.tw_row_cat, View.VISIBLE);
                row.setImageViewBitmap(R.id.tw_row_cat, badge);
            } else {
                row.setViewVisibility(R.id.tw_row_cat, View.GONE);
            }

            // ○ (44dp 터치 영역) — 채우기 인텐트가 헤더의 템플릿(브로드캐스트)에 실려 간다.
            Intent fill = new Intent();
            fill.putExtra("op", "toggle");
            fill.putExtra("id", id);
            fill.putExtra("done", !done);
            row.setOnClickFillInIntent(R.id.tw_row_check, fill);

            return row;
        }

        @Override
        public RemoteViews getLoadingView() {
            return null;
        }

        @Override
        public int getViewTypeCount() {
            return 1;
        }

        @Override
        public long getItemId(int position) {
            if (position >= 0 && position < items.length()) {
                JSONObject item = items.optJSONObject(position);
                if (item != null) {
                    return item.optString("id", "").hashCode();
                }
            }
            return position;
        }

        @Override
        public boolean hasStableIds() {
            return false;
        }

        private String shortWhen(String date, String time) {
            if (TextUtils.isEmpty(date)) {
                return time == null ? "" : time;
            }
            if (date.equals(today)) {
                return TextUtils.isEmpty(time) ? "오늘" : time;
            }
            try {
                int month = Integer.parseInt(date.substring(5, 7));
                int day = Integer.parseInt(date.substring(8, 10));
                return month + "/" + day + (TextUtils.isEmpty(time) ? "" : " " + time);
            } catch (Exception e) {
                return time == null ? "" : time;
            }
        }

        private static int parseColor(String hex) {
            try {
                return Color.parseColor(hex == null ? "" : hex.trim());
            } catch (Exception e) {
                return 0xFF5B6CFF;
            }
        }

        /** 카테고리 배지 — 목록 색 그대로 둥근 알약을 픽셀로 그린다(RemoteViews 는 색 지정 배경을 못 준다). */
        private Bitmap badge(String label, int color, float textSp) {
            float density = context.getResources().getDisplayMetrics().density;
            String key = label + "|" + color + "|" + Math.round(textSp * 10);
            Bitmap cached = BADGES.get(key);
            if (cached != null && !cached.isRecycled()) {
                return cached;
            }
            try {
                float textPx = textSp * context.getResources().getDisplayMetrics().scaledDensity;
                Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
                text.setColor(Color.WHITE);
                text.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
                text.setTextSize(textPx);

                int padH = Math.round(7 * density);
                int height = Math.max(Math.round(19 * density), Math.round(textPx + 8 * density));
                int width = Math.round(text.measureText(label)) + padH * 2;

                Bitmap bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bmp);
                Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
                pill.setColor(color);
                canvas.drawRoundRect(0, 0, width, height, height / 2f, height / 2f, pill);
                float baseline = height / 2f - (text.descent() + text.ascent()) / 2f;
                canvas.drawText(label, padH, baseline, text);
                BADGES.put(key, bmp);
                return bmp;
            } catch (Exception e) {
                Log.w(TAG, "badge failed", e);
                return null;
            }
        }
    }
}

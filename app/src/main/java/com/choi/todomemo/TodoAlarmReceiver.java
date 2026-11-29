package com.choi.todomemo;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Native side of the page's per-task alarms.
 *
 * The page calls window.AndroidBridge.scheduleTodoAlarm(json) / cancelTodoAlarm(id)
 * with {id, title, date:"yyyy-MM-dd", time:"HH:mm", beforeMin, at}. This class keeps
 * those alarms in SharedPreferences and in AlarmManager, fires a notification when one
 * is due, and re-arms everything that is still in the future after a reboot or an app
 * update (AlarmManager drops all alarms across a reboot).
 */
public class TodoAlarmReceiver extends BroadcastReceiver {

    private static final String TAG = "TodoAlarm";

    public static final String ACTION_FIRE = "com.choi.todomemo.ALARM_FIRE";
    public static final String CHANNEL_ID = "todo_alarm_v1";

    private static final String PREFS = "todo_alarms";
    private static final String KEY_MAP = "alarm_map";

    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static JSONObject map(Context context) {
        try {
            return new JSONObject(prefs(context).getString(KEY_MAP, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void storeMap(Context context, JSONObject map) {
        prefs(context).edit().putString(KEY_MAP, map.toString()).apply();
    }

    /** The channel has to exist before the first notification is posted. */
    public static void ensureChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26 || context == null) {
            return;
        }
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "할 일 알람", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("할 일의 완료 시간에 알려드려요");
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), attrs);
        channel.enableVibration(true);
        channel.setVibrationPattern(new long[]{0, 300, 200, 300});
        nm.createNotificationChannel(channel);
    }

    /** Schedules (or replaces) one task's alarm. Called from the page's bridge. */
    public static void apply(Context context, String json) {
        if (context == null) {
            return;
        }
        try {
            JSONObject alarm = new JSONObject(json == null || json.trim().isEmpty() ? "{}" : json);
            String id = alarm.optString("id", "").trim();
            if (id.isEmpty()) {
                return;
            }
            long at = alarm.optLong("at", 0L);
            if (at <= 0L) {
                at = computeAt(alarm);
            }
            if (at <= 0L) {
                cancel(context, id);
                return;
            }
            alarm.put("at", at);
            JSONObject map = map(context);
            map.put(id, alarm);
            storeMap(context, map);
            if (at <= System.currentTimeMillis()) {
                Log.i(TAG, "apply: " + id + " is already in the past, not arming");
                return;
            }
            ensureChannel(context);
            arm(context, alarm);
        } catch (Exception e) {
            Log.w(TAG, "apply failed", e);
        }
    }

    public static void cancel(Context context, String id) {
        if (context == null || id == null) {
            return;
        }
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = fireIntent(context, id, null, null);
            if (am != null) {
                am.cancel(pi);
            }
            JSONObject map = map(context);
            map.remove(id);
            storeMap(context, map);
        } catch (Exception e) {
            Log.w(TAG, "cancel failed", e);
        }
    }

    /** Re-arms every stored alarm that is still in the future. */
    public static void rescheduleAll(Context context) {
        if (context == null) {
            return;
        }
        ensureChannel(context);
        JSONObject map = map(context);
        long now = System.currentTimeMillis();
        java.util.ArrayList<String> stale = new java.util.ArrayList<>();
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        Iterator<String> keys = map.keys();
        while (keys.hasNext()) {
            ids.add(keys.next());
        }
        for (String id : ids) {
            JSONObject alarm = map.optJSONObject(id);
            if (alarm == null) {
                continue;
            }
            long at = alarm.optLong("at", 0L);
            if (at <= now) {
                stale.add(id);
                continue;
            }
            try {
                arm(context, alarm);
            } catch (Exception e) {
                Log.w(TAG, "rescheduleAll: " + id + " failed", e);
            }
        }
        if (!stale.isEmpty()) {
            for (String id : stale) {
                map.remove(id);
            }
            storeMap(context, map);
        }
    }

    private static long computeAt(JSONObject alarm) {
        try {
            String date = alarm.optString("date", "");
            String time = alarm.optString("time", "");
            if (date.isEmpty() || time.isEmpty()) {
                return 0L;
            }
            SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
            fmt.setTimeZone(TimeZone.getDefault());
            Date parsed = fmt.parse(date + " " + time);
            if (parsed == null) {
                return 0L;
            }
            return parsed.getTime() - (alarm.optInt("beforeMin", 0) * 60000L);
        } catch (Exception e) {
            return 0L;
        }
    }

    private static String body(JSONObject alarm) {
        String date = alarm.optString("date", "");
        String time = alarm.optString("time", "");
        int before = alarm.optInt("beforeMin", 0);
        StringBuilder sb = new StringBuilder();
        if (!date.isEmpty()) {
            sb.append(date);
        }
        if (!time.isEmpty()) {
            sb.append(sb.length() > 0 ? " " : "").append(time);
        }
        if (before > 0) {
            sb.append(before >= 60 ? " · 1시간 전 알림" : " · " + before + "분 전 알림");
        }
        return sb.toString();
    }

    private static PendingIntent fireIntent(Context context, String id, String title, String body) {
        Intent intent = new Intent(context, TodoAlarmReceiver.class);
        intent.setAction(ACTION_FIRE);
        // A per-id data URI keeps two alarms with colliding hash codes apart.
        intent.setData(Uri.parse("todomemo://alarm/" + Uri.encode(id)));
        intent.putExtra("id", id);
        if (title != null) {
            intent.putExtra("title", title);
        }
        if (body != null) {
            intent.putExtra("body", body);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(context, id.hashCode(), intent, flags);
    }

    private static PendingIntent showIntent(Context context, String id) {
        Intent open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        open.putExtra("todo_id", id);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(context, id.hashCode() + 7, open, flags);
    }

    private static void arm(Context context, JSONObject alarm) {
        long at = alarm.optLong("at", 0L);
        String id = alarm.optString("id", "");
        String title = alarm.optString("title", "할 일");
        if (at <= 0L || id.isEmpty()) {
            return;
        }
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) {
            return;
        }
        PendingIntent pi = fireIntent(context, id, title, body(alarm));
        boolean exact = true;
        if (Build.VERSION.SDK_INT >= 31) {
            exact = am.canScheduleExactAlarms();
        }
        if (exact) {
            try {
                // Alarm-clock alarms fire on the minute, come through Doze, and show the
                // status-bar alarm icon — the closest match to "이 시간에 알려줘".
                am.setAlarmClock(
                        new AlarmManager.AlarmClockInfo(at, showIntent(context, id)), pi);
                return;
            } catch (Exception e) {
                Log.w(TAG, "setAlarmClock failed, falling back", e);
            }
            try {
                if (Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                } else {
                    am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
                }
                return;
            } catch (Exception e) {
                Log.w(TAG, "setExact failed, falling back", e);
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception e) {
            Log.w(TAG, "arm failed", e);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : String.valueOf(intent.getAction());
        if (ACTION_FIRE.equals(action)) {
            String id = intent.getStringExtra("id");
            String title = intent.getStringExtra("title");
            String body = intent.getStringExtra("body");
            post(context, id, title, body);
            if (id != null) {
                JSONObject map = map(context);
                map.remove(id);
                storeMap(context, map);
            }
            return;
        }
        // BOOT_COMPLETED / MY_PACKAGE_REPLACED / QUICKBOOT_POWERON
        rescheduleAll(context);
    }

    private static void post(Context context, String id, String title, String body) {
        ensureChannel(context);
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        String safeTitle = title == null || title.trim().isEmpty() ? "할 일" : title;
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL_ID)
                : new Notification.Builder(context);
        builder.setSmallIcon(R.drawable.ic_stat_todo)
                .setContentTitle("🔔 " + safeTitle)
                .setContentText(body == null ? "" : body)
                .setStyle(new Notification.BigTextStyle().bigText(
                        (body == null ? "" : body) + "\n앱을 열어 완료로 표시해 보세요"))
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .setContentIntent(showIntent(context, id == null ? "todo" : id));
        if (Build.VERSION.SDK_INT < 26) {
            builder.setPriority(Notification.PRIORITY_HIGH);
            builder.setDefaults(Notification.DEFAULT_VIBRATE);
        }
        try {
            nm.notify(id == null ? 1 : id.hashCode(), builder.build());
        } catch (Exception e) {
            Log.w(TAG, "notify failed", e);
        }
    }
}

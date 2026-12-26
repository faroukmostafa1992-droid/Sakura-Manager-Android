package com.sakura.manager;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class OrderReminderScheduler {
    static final String PREFS = "sakura_order_reminders";
    static final String KEY_ORDERS = "pending_orders";
    private static final long FIVE_DAYS = 5L * 24L * 60L * 60L * 1000L;
    private static final long ONE_DAY = 24L * 60L * 60L * 1000L;

    private OrderReminderScheduler() {}

    public static void sync(Context context, String json) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_ORDERS, json).apply();
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        JSONArray orders;
        try { orders = new JSONArray(json); } catch (Exception e) { orders = new JSONArray(); }
        for (int i = 0; i < orders.length(); i++) {
            JSONObject o = orders.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            String date = o.optString("date", "");
            long created;
            try { created = Instant.parse(date).toEpochMilli(); } catch (Exception e) { continue; }
            schedule(context, alarms, id, o.optString("number", "Order"), o.optString("customer", ""), created + FIVE_DAYS);
        }
    }

    static void schedule(Context context, AlarmManager alarms, String id, String number, String customer, long at) {
        if (id == null || id.isEmpty()) return;
        Intent intent = new Intent(context, OrderReminderReceiver.class);
        intent.putExtra("order_id", id);
        intent.putExtra("order_number", number);
        intent.putExtra("customer", customer);
        PendingIntent pi = PendingIntent.getBroadcast(context, id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        long when = Math.max(System.currentTimeMillis() + 1000L, at);
        if (Build.VERSION.SDK_INT >= 23) alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        else alarms.set(AlarmManager.RTC_WAKEUP, when, pi);
    }

    static void scheduleNextDay(Context context, String id, String number, String customer) {
        AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        schedule(context, alarms, id, number, customer, System.currentTimeMillis() + ONE_DAY);
    }

    public static void restoreAfterBoot(Context context) {
        String json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_ORDERS, "[]");
        sync(context, json);
    }
}

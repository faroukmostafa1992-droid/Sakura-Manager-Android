package com.sakura.manager;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import java.util.HashSet;
import java.util.Set;

public class OrderReminderReceiver extends BroadcastReceiver {
    private static final String CHANNEL = "sakura_order_overdue";

    @Override public void onReceive(Context context, Intent intent) {
        String id = intent.getStringExtra("order_id");
        String number = intent.getStringExtra("order_number");
        String customer = intent.getStringExtra("customer");
        if (id == null || id.isEmpty()) return;

        android.content.SharedPreferences prefs = context.getSharedPreferences(OrderReminderScheduler.PREFS, Context.MODE_PRIVATE);
        Set<String> notified = new HashSet<>(prefs.getStringSet(OrderReminderScheduler.KEY_NOTIFIED, new HashSet<>()));
        if (!notified.add(id)) return;
        prefs.edit().putStringSet(OrderReminderScheduler.KEY_NOTIFIED, notified).apply();

        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "تنبيهات تأخير الطلبات", NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription("تنبيه واحد عند مرور 3 أيام على الطلب دون تسليم أو إلغاء");
            manager.createNotificationChannel(channel);
        }
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        android.app.PendingIntent content = open == null ? null : android.app.PendingIntent.getActivity(
                context, 0, open, android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        builder.setSmallIcon(context.getApplicationInfo().icon)
                .setContentTitle("طلب متأخر – Sakura Manager")
                .setContentText("الطلب " + (number == null ? "" : number) + (customer == null || customer.isEmpty() ? "" : " · " + customer) + " لم يتم تسليمه أو إلغاؤه")
                .setStyle(new Notification.BigTextStyle().bigText("مرّ 3 أيام على الطلب " + (number == null ? "" : number) + " ولم يتم تسليمه أو إلغاؤه. افتح Sakura Manager لمتابعته."))
                .setAutoCancel(true).setPriority(Notification.PRIORITY_HIGH);
        if (content != null) builder.setContentIntent(content);
        if (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            manager.notify(id.hashCode(), builder.build());
        }
    }
}

package com.jmi.timetable;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.util.List;

public class Notifier {

    public static final String CH_CHANGE = "change";
    public static final String CH_CLASS = "class";

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel a = new NotificationChannel(CH_CHANGE, "课表变动", NotificationManager.IMPORTANCE_DEFAULT);
        a.setDescription("调课、换教室、课程取消等变动提醒");
        nm.createNotificationChannel(a);
        NotificationChannel b = new NotificationChannel(CH_CLASS, "上课提醒", NotificationManager.IMPORTANCE_HIGH);
        b.setDescription("上课前提醒，含课程与教室");
        nm.createNotificationChannel(b);
    }

    private static PendingIntent openApp(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class);
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(ctx, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    public static void notifyChange(Context ctx, List<String> changes) {
        if (changes == null || changes.isEmpty()) return;
        ensureChannels(ctx);
        String title;
        String body;
        if (changes.size() == 1) {
            title = "课表有变动";
            body = changes.get(0);
        } else {
            title = "课表有 " + changes.size() + " 处变动";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < changes.size() && i < 6; i++) {
                if (i > 0) sb.append('\n');
                sb.append("· ").append(changes.get(i));
            }
            body = sb.toString();
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, CH_CHANGE)
                : new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx));
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(1001, b.build());
    }

    public static void notifyNeedLogin(Context ctx) {
        Store st = new Store(ctx);
        long last = st.getLong("lastLoginWarn", 0L);
        if (System.currentTimeMillis() - last < 6L * 3600 * 1000) return;
        st.putLong("lastLoginWarn", System.currentTimeMillis());
        ensureChannels(ctx);
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, CH_CHANGE)
                : new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentTitle("教务系统登录已过期")
                .setContentText("账号密码已填好，只需补一次验证码")
                .setStyle(new Notification.BigTextStyle().bigText("点开应用，账号密码会自动填好，你只需输入 4 位验证码即可恢复自动同步。"))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx));
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(1002, b.build());
    }

    public static void notifyClass(Context ctx, String name, String room, int minutes) {
        ensureChannels(ctx);
        String body = (minutes <= 0 ? "即将上课" : "还有 " + minutes + " 分钟")
                + (room != null && room.length() > 0 ? " · " + room : "");
        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(ctx, CH_CLASS)
                : new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(name)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setContentIntent(openApp(ctx));
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(name.hashCode() & 0x7fffffff, b.build());
    }
}

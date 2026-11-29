package com.jmi.timetable;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 按课表把"上课前提醒"排进系统闹钟；每次同步后重排未来 48 小时。 */
public class AlarmScheduler {

    public static void reschedule(Context ctx, Store st, List<ScheduleParser.Course> courses) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        SyncEngine.ensureCustomTimes(ctx);
        String w1 = st.week1();
        if (w1 == null || w1.length() == 0) return;
        int before = st.remindBefore();
        long now = System.currentTimeMillis();
        long limit = now + 48L * 3600 * 1000;

        Date week1;
        try {
            week1 = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(w1);
        } catch (Throwable t) {
            return;
        }

        for (ScheduleParser.Course c : courses) {
            int sIdx = Math.max(1, Math.min(12, c.s1));
            int startMin = SyncEngine.SECTION_START[sIdx];
            for (Integer week : c.weeks) {
                Calendar cl = Calendar.getInstance();
                cl.setTime(week1);
                cl.add(Calendar.DAY_OF_MONTH, (week.intValue() - 1) * 7 + (c.day - 1));
                cl.set(Calendar.HOUR_OF_DAY, 0);
                cl.set(Calendar.MINUTE, 0);
                cl.set(Calendar.SECOND, 0);
                cl.set(Calendar.MILLISECOND, 0);
                long base = cl.getTimeInMillis() + startMin * 60000L;
                long fireAt = base - before * 60000L;
                if (fireAt <= now || fireAt > limit) continue;

                int reqCode = (c.day * 100) + (c.s1 * 10) + (week.intValue() % 10);
                Intent i = new Intent(ctx, ReminderReceiver.class);
                i.putExtra("name", c.name);
                i.putExtra("room", c.room);
                i.putExtra("minutes", before);
                PendingIntent pi = PendingIntent.getBroadcast(ctx, reqCode, i,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                            && !am.canScheduleExactAlarms()) {
                        am.set(AlarmManager.RTC_WAKEUP, fireAt, pi);
                    } else {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, fireAt, pi);
                    }
                } catch (Throwable t) {
                    try {
                        am.set(AlarmManager.RTC_WAKEUP, fireAt, pi);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
    }
}

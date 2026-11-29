package com.jmi.timetable;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class ReminderReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String name = intent.getStringExtra("name");
        String room = intent.getStringExtra("room");
        int minutes = intent.getIntExtra("minutes", 15);
        if (name != null) {
            Notifier.notifyClass(context, name, room, minutes);
        }
    }
}

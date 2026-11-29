package com.jmi.timetable;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            Store st = new Store(context);
            if (st.autoSync() && st.loggedOnce()) {
                SyncJobService.schedule(context, true, 3L * 3600 * 1000);
            }
        } catch (Throwable ignored) {
        }
    }
}

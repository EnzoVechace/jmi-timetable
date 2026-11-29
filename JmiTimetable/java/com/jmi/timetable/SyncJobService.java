package com.jmi.timetable;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.os.Build;

/**
 * 两个后台任务：
 *  - JOB_SYNC：每 3 小时完整同步一次（拉课表、对比变动、重排提醒）
 *  - JOB_KEEP：每 20 分钟轻量 ping 一次主页面，把登录会话"焐"住，避免频繁重新登录
 */
public class SyncJobService extends JobService {

    public static final int JOB_SYNC = 1001;
    public static final int JOB_KEEP = 1002;

    @Override
    public boolean onStartJob(final JobParameters params) {
        final Context ctx = this;
        final int id = params.getJobId();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Store st = new Store(ctx);
                    Net.EXTRA_COOKIE = st.get("ck", "");
                    if (!st.autoSync() || !st.loggedOnce()) {
                        jobFinished(params, false);
                        return;
                    }
                    if (id == JOB_SYNC) {
                        SyncEngine.sync(ctx, false);
                    } else if (id == JOB_KEEP) {
                        if (!ZfClient.isLoggedIn()) {
                            Notifier.notifyNeedLogin(ctx);
                        }
                    }
                } catch (Throwable ignored) {
                }
                jobFinished(params, false);
            }
        }).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }

    public static void schedule(Context ctx, boolean periodic, long intervalMs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        schedule(ctx, JOB_SYNC, periodic, intervalMs);
        // 保活任务：20 分钟一次（系统最小 15 分钟）
        schedule(ctx, JOB_KEEP, periodic, 20L * 60 * 1000);
    }

    private static void schedule(Context ctx, int jobId, boolean periodic, long intervalMs) {
        android.app.job.JobScheduler js =
                (android.app.job.JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js == null) return;
        android.app.job.JobInfo.Builder b =
                new android.app.job.JobInfo.Builder(jobId, new android.content.ComponentName(ctx, SyncJobService.class))
                        .setPersisted(true)
                        .setRequiredNetworkType(android.app.job.JobInfo.NETWORK_TYPE_ANY);
        if (periodic) {
            b.setPeriodic(Math.max(15 * 60 * 1000L, intervalMs));
        }
        try {
            js.schedule(b.build());
        } catch (Throwable ignored) {
        }
    }

    public static void cancel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        android.app.job.JobScheduler js =
                (android.app.job.JobScheduler) ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (js != null) {
            js.cancel(JOB_SYNC);
            js.cancel(JOB_KEEP);
        }
    }
}

package com.jmi.timetable;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.content.Context;
import android.os.Build;

/**
 * 两个后台任务：
 *  - JOB_SYNC：每 3 小时完整同步一次（拉课表、对比变动、重排提醒）
 *  - JOB_KEEP：每 15 分钟真打一次课表页，把登录会话"焐"住；失效时记标记、只提醒一次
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
                        boolean ok = ZfClient.isLoggedIn();
                        String prev = st.get("dead", "0");
                        st.put("dead", ok ? "0" : "1");
                        if (ok) {
                            try {
                                String ck = Net.allCookies();
                                if (ck != null && ck.length() > 0) {
                                    st.put("ck", ck);
                                    Net.EXTRA_COOKIE = ck;
                                }
                            } catch (Throwable ignored) {
                            }
                        } else if (!"1".equals(prev)) {
                            // 只在"由有效变失效"那一刻提醒一次，避免每 15 分钟弹一次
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
        // 保活任务：15 分钟一次（系统最小周期；比教务系统 30 分钟会话超时更密）
        schedule(ctx, JOB_KEEP, periodic, 15L * 60 * 1000);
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


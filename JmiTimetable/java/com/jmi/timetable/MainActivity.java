package com.jmi.timetable;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class MainActivity extends Activity {

    private WebView web;
    private Store store;
    /** 学校域名上的隐藏 WebView：用它自己的会话抓课表，绕开原生请求与 WebView 之间的 Cookie 差异 */
    private WebView webFetch;
    private boolean webFetchBusy = false;
    private boolean webFetchSilent = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        Net.EXTRA_COOKIE = store.get("ck", "");
        Notifier.ensureChannels(this);

        web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // 硬件层渲染 + 去掉滚动条/回弹，滑动时少很多重绘
        try {
            web.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        } catch (Throwable ignored) {
        }
        web.setBackgroundColor(Color.parseColor("#F2F4F9"));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setTextZoom(100);                       // 跟随系统字体可能导致布局错乱，这里固定
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        if (Build.VERSION.SDK_INT >= 23) {
            s.setOffscreenPreRaster(true);        // 预光栅化，滚动更顺
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(web, true);
        }

        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Native");
        web.loadUrl("file:///android_asset/index.html");

        requestNotifPermission();

        if (store.autoSync() && store.loggedOnce()) {
            SyncJobService.schedule(this, true, 3L * 3600 * 1000);
        }
    }

    private void requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 11);
            } catch (Throwable ignored) {
            }
        }
    }

    private void runJs(final String js) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    web.evaluateJavascript(js, null);
                } catch (Throwable ignored) {
                }
            }
        });
    }

    private void pushToJs(String type, JSONObject payload) {
        try {
            payload.put("type", type);
            runJs("window.__onNative(" + JSONObject.quote(payload.toString()) + ")");
        } catch (Throwable ignored) {
        }
    }

    // ---------------- JS 桥 ----------------
    private class Bridge {

        @JavascriptInterface
        public String getState() {
            JSONObject o = new JSONObject();
            try {
                SyncEngine.ensureCustomTimes(MainActivity.this);
                JSONObject st = new JSONObject();
                st.put("account", store.account());
                st.put("hasPwd", store.hasPassword());
                st.put("autoSync", store.autoSync());
                st.put("notifyChange", store.notifyChange());
                st.put("remindBefore", store.remindBefore());
                st.put("week1", store.week1());
                st.put("termLabel", store.termLabel());
                st.put("loggedOnce", store.loggedOnce());
                st.put("dead", store.get("dead", "0"));
                long t = store.lastSync();
                if (t > 0) {
                    st.put("lastSyncText", new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
                            .format(new Date(t)));
                } else {
                    st.put("lastSyncText", "—");
                }
                o.put("settings", st);

                JSONArray arr = new JSONArray();
                String sj = store.scheduleJson();
                if (sj != null && sj.length() > 1) {
                    try {
                        arr = new JSONArray(sj);
                    } catch (Throwable ignored) {
                    }
                }
                o.put("courses", arr);

                JSONArray stArr = new JSONArray();
                JSONArray enArr = new JSONArray();
                stArr.put("");
                enArr.put("");
                for (int i = 1; i <= 13; i++) {
                    if (i < SyncEngine.SECTION_START.length) {
                        stArr.put(fmt(SyncEngine.SECTION_START[i]));
                        enArr.put(fmt(SyncEngine.SECTION_END[i]));
                    } else {
                        stArr.put("");
                        enArr.put("");
                    }
                }
                o.put("sectionStart", stArr);
                o.put("sectionEnd", enArr);

                int cw = 0;
                try {
                    cw = Integer.parseInt(store.get("cw", "0"));
                } catch (Throwable ignored) {
                }
                o.put("serverWeek", cw);
            } catch (Throwable t) {
                // 返回空对象也能让前端不崩
            }
            return o.toString();
        }

        @JavascriptInterface
        public String shouldAutoSync() {
            return (store.loggedOnce() && Net.networkAvailable(MainActivity.this)) ? "1" : "0";
        }

        @JavascriptInterface
        public void sync() {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final JSONObject r = SyncEngine.sync(MainActivity.this, true);
                    if (r.optBoolean("needLogin")) {
                        // 原生请求被服务器判"未登录"，但页面会话可能还是好的：立刻用隐藏 WebView 再抓一次
                        webSyncAsync(false);
                        return;
                    }
                    pushToJs("sync", r);
                }
            }).start();
        }

        @JavascriptInterface
        public void login() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Intent i = new Intent(MainActivity.this, LoginActivity.class);
                    startActivityForResult(i, 100);
                }
            });
        }

        @JavascriptInterface
        public void setBool(String json) {
            try {
                JSONObject o = new JSONObject(json);
                String k = o.optString("key");
                boolean v = o.optBoolean("value");
                if ("autoSync".equals(k)) {
                    store.setAutoSync(v);
                    if (v) SyncJobService.schedule(MainActivity.this, true, 3L * 3600 * 1000);
                    else SyncJobService.cancel(MainActivity.this);
                } else if ("notifyChange".equals(k)) {
                    store.setNotifyChange(v);
                }
            } catch (Throwable ignored) {
            }
        }

        @JavascriptInterface
        public void setInt(String json) {
            try {
                JSONObject o = new JSONObject(json);
                String k = o.optString("key");
                int v = o.optInt("value");
                if ("remindBefore".equals(k)) store.setRemindBefore(v);
            } catch (Throwable ignored) {
            }
        }

        @JavascriptInterface
        public void setWeek1(String d) {
            store.setWeek1(d);
        }

        /** 用户自定义上下课时间：{"start":[13 个分钟值],"end":[...]}，同时驱动上课前提醒 */
        @JavascriptInterface
        public void setSectionTimes(String json) {
            if (json == null || json.length() < 8) return;
            store.put("sectionTimes", json);
            SyncEngine.applyCustomTimes(json);
            JSONObject r = new JSONObject();
            try {
                r.put("ok", true);
            } catch (Throwable ignored) {
            }
            pushToJs("times", r);
        }

        /** 把最近一次抓到的课表原始页复制到剪贴板，方便反馈解析问题 */
        @JavascriptInterface
        public void exportRaw() {
            JSONObject r = new JSONObject();
            try {
                File f = new File(getFilesDir(), "last_raw.html");
                if (!f.exists()) {
                    r.put("message", "还没有抓取过课表，先同步一次");
                } else {
                    byte[] buf = new byte[(int) f.length()];
                    FileInputStream in = new FileInputStream(f);
                    in.read(buf);
                    in.close();
                    String text = new String(buf, "UTF-8");
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("课表原始页", text));
                        r.put("message", "已复制课表原始页到剪贴板（" + text.length() + " 字符）");
                    }
                }
            } catch (Throwable t) {
                try {
                    r.put("message", "导出失败：" + t.getMessage());
                } catch (Throwable ignored) {
                }
            }
            pushToJs("raw", r);
        }

        /** 诊断：把 cookie 与会话探测结果整理成一段文字，复制到剪贴板发给开发者 */
        @JavascriptInterface
        public void copyDebug() {
            StringBuilder sb = new StringBuilder();
            try {
                sb.append("海事课表 v").append(versionName()).append(" 诊断\n");
                sb.append("账号：").append(store.account().length() == 0 ? "(空)" : store.account()).append('\n');
                sb.append("保存过密码：").append(store.hasPassword() ? "是" : "否").append('\n');
                sb.append("登录过：").append(store.loggedOnce() ? "是" : "否").append('\n');

                String cm = "";
                try {
                    cm = CookieManager.getInstance().getCookie(Net.BASE);
                } catch (Throwable ignored) {
                }
                sb.append("Cookie(/ )：").append(cookieNames(cm)).append('\n');
                try {
                    String cm2 = CookieManager.getInstance().getCookie(Net.BASE + "/jsxsd/xskb/xskb_list.do");
                    sb.append("Cookie(/jsxsd)：").append(cookieNames(cm2)).append('\n');
                } catch (Throwable ignored) {
                }
                sb.append("本地快照 Cookie：").append(cookieNames(store.get("ck", ""))).append('\n');

                sb.append("会话探测：").append(ZfClient.probeText()).append('\n');
                sb.append("UA：").append(Net.UA).append('\n');
                String lgl = store.get("lgLog", "");
                sb.append("登录日志：").append(lgl.length() == 0 ? "（本次没进过登录页）" : lgl).append('\n');
                sb.append("版本：").append(versionName()).append(" / targetSdk 34");
            } catch (Throwable t) {
                sb.append("\n诊断出错：").append(t.getClass().getSimpleName());
            }
            final String text = sb.toString();
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ClipboardManager cm2 = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm2.setPrimaryClip(ClipData.newPlainText("课表诊断", text));
                        android.widget.Toast.makeText(MainActivity.this,
                                "诊断信息已复制到剪贴板（粘贴发给我即可）",
                                android.widget.Toast.LENGTH_LONG).show();
                    } catch (Throwable ignored) {
                    }
                }
            });
        }

        /** 只列 cookie 名，不暴露取值 */
        private String cookieNames(String header) {
            if (header == null || header.trim().length() == 0) return "(空)";
            StringBuilder sb = new StringBuilder();
            for (String part : header.split(";")) {
                int eq = part.indexOf('=');
                String name = eq > 0 ? part.substring(0, eq).trim() : part.trim();
                if (name.length() == 0) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(name);
            }
            return sb.length() == 0 ? "(空)" : sb.toString();
        }

        /** 真实安装版本，诊断里别再写死数字 */
        private String versionName() {
            try {
                return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Throwable t) {
                return "?";
            }
        }

        @JavascriptInterface
        public void logout() {
            try {
                CookieManager.getInstance().removeAllCookies(null);
                CookieManager.getInstance().flush();
                store.setAccount("");
                store.setPassword("");
                store.setScheduleJson("");
                store.setScheduleHash("");
                store.setTerm("", "");
                store.setTermLabel("");
                store.setLoggedOnce(false);
                store.setLastSync(0);
                store.put("ck", "");
                Net.EXTRA_COOKIE = "";
                SyncJobService.cancel(MainActivity.this);
            } catch (Throwable ignored) {
            }
        }

        @JavascriptInterface
        public void toast(final String msg) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    android.widget.Toast.makeText(MainActivity.this, msg, android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }

        /** 前端根据系统深色模式回调，让状态栏/导航栏配色跟上 */
        @JavascriptInterface
        public void setTheme(String dark) {
            final boolean d = "1".equals(dark);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    applyBars(d);
                }
            });
        }
    }

    private void applyBars(boolean dark) {
        int bg = dark ? 0xFF0E1116 : 0xFFF2F4F9;
        int navBg = dark ? 0xFF0E1116 : 0xFFFFFFFF;
        if (Build.VERSION.SDK_INT >= 21) {
            getWindow().setStatusBarColor(bg);
            getWindow().setNavigationBarColor(navBg);
        }
        if (web != null) web.setBackgroundColor(bg);
        try {
            View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            if (!dark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(flags);
        } catch (Throwable ignored) {
        }
    }

    private static String fmt(int minutes) {
        return String.format(Locale.US, "%02d:%02d", minutes / 60, minutes % 60);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 100 && resultCode == RESULT_OK) {
            runJs("window.refreshFromNative && window.refreshFromNative()");
            // 登录页里已经用 WebView 会话把课表抓下来了：这次别再跑原生同步，
            // 否则原生请求万一还是被服务器判"未登录"，会立刻把 dead 标回 1，看起来像"登录没成功"。
            if ("1".equals(store.get("htmlSynced", "0"))) {
                runJs("window.toastJs && window.toastJs('已登录，课表已更新')");
                return;
            }
            new Thread(new Runnable() {
                @Override
                public void run() {
                    final JSONObject r = SyncEngine.sync(MainActivity.this, true);
                    pushToJs("sync", r);
                }
            }).start();
        }
    }

    /**
     * 用"学校域名上的隐藏 WebView"去抓课表：请求来自页面自己的上下文，
     * Cookie、UA、Referer 全都和登录页一致，服务器一定认这个会话。
     * 前台同步优先走这条路；原生 HTTP 只留给后台任务当备用。
     */
    private void webSyncAsync(final boolean silent) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webFetchBusy) return;
                if (!Net.networkAvailable(MainActivity.this)) return;
                webFetchBusy = true;
                webFetchSilent = silent;
                try {
                    if (webFetch == null) {
                        webFetch = new WebView(MainActivity.this);
                        WebSettings s = webFetch.getSettings();
                        s.setJavaScriptEnabled(true);
                        s.setDomStorageEnabled(true);
                        s.setUserAgentString(Net.UA);
                        if (Build.VERSION.SDK_INT >= 21) {
                            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
                            CookieManager.getInstance().setAcceptThirdPartyCookies(webFetch, true);
                        }
                        webFetch.setLayoutParams(new ViewGroup.LayoutParams(1, 1));
                        try {
                            // 挂到界面上但完全透明、只有 1px，避免个别机型上"没挂载的 WebView 不执行 JS"
                            webFetch.setAlpha(0f);
                            ((ViewGroup) findViewById(android.R.id.content)).addView(webFetch);
                        } catch (Throwable ignored) {
                        }
                        webFetch.addJavascriptInterface(new WebFetchBridge(), "Cap");
                        webFetch.setWebViewClient(new WebViewClient() {
                            @Override
                            public void onPageFinished(WebView v, String url) {
                                super.onPageFinished(v, url);
                                if (webFetchBusy) fetchInWebView();
                            }
                        });
                        webFetch.loadUrl(ZfClient.MAIN_URL);
                        return;      // onPageFinished 会接着抓
                    }
                    fetchInWebView();
                } catch (Throwable t) {
                    webFetchBusy = false;
                }
            }
        });
    }

    private void fetchInWebView() {
        try {
            webFetch.evaluateJavascript(
                    "(function(){try{fetch('/jsxsd/xskb/xskb_list.do',{method:'POST',credentials:'include',"
                            + "headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'xn=&xq=&zc='})"
                            + ".then(function(r){return r.text();})"
                            + ".then(function(t){Cap.page(t);})"
                            + ".catch(function(e){Cap.page('ERR:'+(e&&e.message));});"
                            + "}catch(e){Cap.page('ERR:'+e);}})()", null);
        } catch (Throwable t) {
            webFetchBusy = false;
        }
    }

    public class WebFetchBridge {
        @JavascriptInterface
        public void page(final String payload) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    onWebFetched(payload);
                }
            });
        }
    }

    private void onWebFetched(String payload) {
        webFetchBusy = false;
        if (payload == null || payload.length() == 0 || payload.startsWith("ERR:")) {
            if (!webFetchSilent) toastText("页面会话抓取失败，稍后再试");
            return;
        }
        if (payload.length() < 1000 || ZfClient.looksLikeLoginPage(payload)) {
            // 页面会话都拿不到课表，那就是真的掉线了：标失效、亮提示条
            store.put("dead", "1");
            runJs("window.showLoginHint && window.showLoginHint()");
            if (!webFetchSilent) toastText("会话已失效：" + ZfClient.snippet(payload, 40));
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                JSONObject r = SyncEngine.syncFromHtml(MainActivity.this, payload);
                if (webFetchSilent && r.optBoolean("ok")) {
                    try {
                        r.put("silent", true);
                        r.put("message", "自动同步完成");
                    } catch (Throwable ignored) {
                    }
                }
                pushToJs("sync", r);
                if (r.optBoolean("ok")) {
                    runJs("window.reloadState && window.reloadState()");
                }
            }
        }).start();
    }

    private void toastText(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                } catch (Throwable ignored) {
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 后台同步过就刷新一下数据，但不改变当前浏览的周次
        runJs("window.reloadState && window.reloadState()");
        webSyncAsync(true);
    }

    /**
     * 打开 App / 回到前台就顺手用页面会话抓一次课表：
     * 拿到 241KB 就是在线（顺便清掉失效标记、刷新 Cookie 快照）；
     * 页面自己都拿不到才标失效、亮提示条 —— 这样不会因为原生请求的偶发失败误报"未登录"。
     */
    private void keepAliveAsync() {
        if (!store.loggedOnce()) return;
        webSyncAsync(true);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try {
                web.destroy();
            } catch (Throwable ignored) {
            }
        }
        if (webFetch != null) {
            try {
                webFetch.destroy();
            } catch (Throwable ignored) {
            }
            webFetch = null;
        }
        super.onDestroy();
    }
}


package com.jmi.timetable;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

/**
 * 内嵌教务系统登录页。
 * 用户只需要在这里输一次"账号+密码+验证码"（有保存密码时账号密码已自动填好，只需填验证码），
 * 登录成功后 Cookie 被系统 CookieManager 保存，之后所有同步都在后台自动完成。
 */
public class LoginActivity extends Activity {

    private WebView web;
    private Store store;
    private boolean finished = false;
    private boolean verifying = false;
    /** 本页是不是教务系统返回的 JSON 结果页（登录失败时会出现） */
    private boolean jsonPage = false;
    private String lastJson = "";
    /** 用户上一次点击/回车提交登录的时间；用来判断"提交后又回到登录页" */
    private long submittedAt = 0;
    /** 上一次弹出"被弹回登录页"提示的时间，避免刷屏 */
    private long lastBounceTip = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        store.put("htmlSynced", "0");

        web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(Net.UA);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            cm.setAcceptThirdPartyCookies(web, true);
        }

        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Cap(), "Cap");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                autofill();
                checkLogin(url);
            }
        });

        web.loadUrl(Net.BASE + "/");
    }

    /** 自动填账号密码 + 实时记一份明文（教务系统提交前会把密码框清空，只能提前抓） */
    private void autofill() {
        String acc = store.account();
        String pwd = store.password();
        StringBuilder js = new StringBuilder();
        js.append("(function(){");
        js.append("var u=document.getElementById('userAccount');");
        js.append("var p=document.getElementById('userPassword');");
        js.append("if(u && u.value===''){u.value=").append(JSONObject.quote(acc)).append(";}");
        js.append("if(p && p.value===''){p.value=").append(JSONObject.quote(pwd)).append(";}");
        // 只要这两个框里的值变了就记下来（用户手输、回车登录、点按钮登录都能抓到）
        js.append("function mir(){try{window.__cap={u:(u?u.value:''),p:(p?p.value:'')};}catch(e){}}");
        js.append("if(u && !u.__mir){u.__mir=1;u.addEventListener('input',mir);}");
        js.append("if(p && !p.__mir){p.__mir=1;p.addEventListener('input',mir);}");
        js.append("var b=document.getElementById('btn-login');");
        js.append("if(b && !b.__cap){b.__cap=1;b.addEventListener('click',mir,true);}");
        // 兜底：每 0.7 秒把两个框的当前值记一遍。回车登录、脚本提交、页面自己清空都能抓到
        js.append("if(!window.__capTick){window.__capTick=setInterval(mir,700);}");
        // 直接把抓到的值推到原生侧：不管这次登录成不成功，账号密码都不会白输
        js.append("if(!window.__capPush){window.__capPush=setInterval(function(){try{Cap.cap(JSON.stringify(window.__cap||{}));}catch(e){}},1500);}");
        js.append("try{var f=document.getElementById('loginForm');if(f&&!f.__cap){f.__cap=1;f.addEventListener('submit',mir,true);}}catch(e){}");
        // 记录"用户提交了登录"，用来捕捉"提交后被服务器弹回登录页"这种无声失败
        js.append("try{if(b&&!b.__sub){b.__sub=1;b.addEventListener('click',function(){try{Cap.submitted('click');}catch(e){}},true);}}catch(e){}");
        js.append("try{var f2=document.getElementById('loginForm');if(f2&&!f2.__sub){f2.__sub=1;f2.addEventListener('submit',function(){try{Cap.submitted('submit');}catch(e){}},true);}}catch(e){}");
        js.append("try{if(!window.__subKey){window.__subKey=1;document.addEventListener('keydown',function(e){if(e.keyCode===13){try{Cap.submitted('enter');}catch(err){}}},true);}}catch(e){}");
        js.append("mir();");
        // 把上一次失败原因直接钉在页面顶部：截图就能看到，不用回忆弹窗内容
        String lastErr = store.get("lgLastErr", "");
        if (lastErr.length() > 0 && acc.length() >= 0) {
            js.append("try{")
                    .append("var o=document.getElementById('__jmiTip');")
                    .append("if(!o){o=document.createElement('div');o.id='__jmiTip';")
                    .append("o.style.cssText='position:fixed;left:0;right:0;top:0;z-index:99999;background:#FFE9E6;color:#B42318;"
                            + "font:13px/1.5 -apple-system,sans-serif;padding:8px 10px;border-bottom:1px solid #F5B5AD;';")
                    .append("document.body.appendChild(o);}")
                    .append("o.textContent=").append(JSONObject.quote("上次登录失败：" + lastErr)).append(";")
                    .append("}catch(e){}");
        } else {
            js.append("try{var o=document.getElementById('__jmiTip');if(o)o.parentNode.removeChild(o);}catch(e){}");
        }
        js.append("var rc=document.getElementById('RANDOMCODE');");
        js.append("if(rc && ").append(acc.length() > 0 ? "true" : "false").append("){rc.focus();}");
        js.append("})();");
        try {
            web.evaluateJavascript(js.toString(), null);
        } catch (Throwable ignored) {
        }
    }

    /** 在登录页顶部钉一条中文提示（截图可见） */
    private void showTipOnPage(String msg) {
        try {
            StringBuilder js = new StringBuilder("(function(){try{");
            js.append("var o=document.getElementById('__jmiTip');");
            js.append("if(!o){o=document.createElement('div');o.id='__jmiTip';");
            js.append("o.style.cssText='position:fixed;left:0;right:0;top:0;z-index:99999;background:#FFE9E6;color:#B42318;"
                    + "font:13px/1.5 -apple-system,sans-serif;padding:8px 10px;border-bottom:1px solid #F5B5AD;';");
            js.append("document.body.appendChild(o);}");
            js.append("o.textContent=").append(JSONObject.quote(msg)).append(";");
            js.append("}catch(e){}})();");
            web.evaluateJavascript(js.toString(), null);
        } catch (Throwable ignored) {
        }
    }

    private void checkLogin(String url) {
        if (finished || verifying) return;
        if (url == null || !url.startsWith("http")) return;
        try {
            // 一次拿到"页面上还有没有登录表单" + "正文前 400 字"，避免两次异步回调抢先后
            web.evaluateJavascript(
                    "(function(){try{var h=document.getElementById('loginForm')?'1':'0';"
                            + "var t=document.body?document.body.innerText:'';"
                            + "if(t.length>400)t=t.substring(0,400);"
                            + "return h+'@@'+t;}catch(e){return '0@@';}})()",
                    new android.webkit.ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String value) {
                            if (finished || verifying) return;
                            String v = jsonUnquote(value);
                            if (v == null) return;
                            int sep = v.indexOf("@@");
                            String hasForm = sep > 0 ? v.substring(0, sep) : "";
                            String body = sep > 0 ? v.substring(sep + 2) : "";
                            if ("1".equals(hasForm)) {
                                jsonPage = false;
                                // 用户刚提交过，页面却又回到登录表单 —— 说明这次登录被服务器打回来了
                                long since = System.currentTimeMillis() - submittedAt;
                                if (submittedAt > 0 && since > 1800 && since < 90_000L) {
                                    String b0 = body == null ? "" : body.trim();
                                    String tip;
                                    if (b0.contains("验证码")) tip = "登录没成功：验证码不对（已换新验证码，重输这 4 位即可）";
                                    else if (b0.contains("密码")) tip = "登录没成功：密码不对";
                                    else if (b0.contains("账号")) tip = "登录没成功：账号不对";
                                    else tip = "登录没成功：服务器又把你送回登录页（多为验证码或密码不对）";
                                    if (System.currentTimeMillis() - lastBounceTip > 3000) {
                                        lastBounceTip = System.currentTimeMillis();
                                        store.put("lgLastErr", tip);
                                        lg("提交后被弹回登录页：" + (b0.length() > 0 ? b0.substring(0, Math.min(80, b0.length())) : "无提示文字"));
                                        toastLater(tip);
                                        showTipOnPage(tip);
                                    }
                                }
                                return;                 // 还在登录页，等用户输入
                            }
                            String b = body == null ? "" : body.trim();
                            if (b.startsWith("{") && (b.contains("\"flag\"") || b.contains("\"flag1\""))) {
                                jsonPage = true;
                                lastJson = b;
                                onJsonResult(b);
                                return;
                            }
                            jsonPage = false;
                            verify();
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    /** evaluateJavascript 返回的是 JSON 字符串字面量，这里去掉外层引号和转义 */
    private static String jsonUnquote(String raw) {
        if (raw == null) return null;
        try {
            if (raw.startsWith("\"")) {
                return new JSONObject("{\"x\":" + raw + "}").optString("x");
            }
            if ("null".equals(raw)) return null;
            return raw;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 教务系统登录失败时不再跳回登录页，而是直接吐一段 JSON：
     * {"flag":2,"msgContent":"验证码错误，请重新登录"}
     * 以前这会被当成普通网页显示成白屏 + 一段乱码，现在读出提示并自动回到登录页重新输入。
     */
    private void onJsonResult(String s) {
        int flag = -1;
        String msg = "";
        try {
            int end = s.lastIndexOf('}');
            JSONObject o = new JSONObject(end > 0 ? s.substring(0, end + 1) : s);
            flag = o.optInt("flag", o.optInt("flag1", -1));
            msg = o.optString("msgContent", "");
        } catch (Throwable ignored) {
        }

        if (flag == 1) {
            // 登录成功了，但没有自动跳转，手动进主框架页
            if (msg.startsWith("http")) web.loadUrl(msg);
            else web.loadUrl(ZfClient.MAIN_URL);
            return;
        }

        if (msg == null || msg.trim().length() == 0) {
            msg = "登录失败：账号、密码或验证码不正确";
        }
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
        store.put("lgLastErr", msg);
        lg("登录失败（服务器 JSON）：" + s);

        // 自动回到登录页：验证码会换一张新的，账号密码已自动填好
        web.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!finished) web.loadUrl(Net.BASE + "/");
            }
        }, 1200);
    }

    /** 把 WebView 里的 cookie 存一份，原生请求读不到时兜底 */
    private void snapshotCookie() {
        try {
            // 只取根路径会漏掉 /jsxsd 下的会话 cookie（bzb_jsxsd），所以几个关键路径一起取
            String ck = Net.allCookies();
            if (ck != null && ck.length() > 0) {
                Net.EXTRA_COOKIE = ck;
                store.put("ck", ck);
            }
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 真正验证一次会话：用原生请求去打主框架页，只有后端也认这个会话才算登录成功。
     * 这样不会出现"页面刚跳转就关闭、然后主界面立刻报登录失效"。
     */
    private void verify() {
        fetchVerify();
    }

    /**
     * 用登录页自己的 WebView 去打课表接口：同一个页面上下文、同一套 Cookie 和 UA，
     * 服务器一定认这个会话。这样"页面明明登录成功了、原生请求却被判未登录"的坑就绕过了。
     */
    private void fetchVerify() {
        if (finished || verifying) return;
        verifying = true;
        lg("开始抓课表（WebView 上下文）");
        try {
            web.evaluateJavascript(
                    "(function(){try{fetch('/jsxsd/xskb/xskb_list.do',{method:'POST',credentials:'include',"
                            + "headers:{'Content-Type':'application/x-www-form-urlencoded'},body:'xn=&xq=&zc='})"
                            + ".then(function(r){return r.text();})"
                            + ".then(function(t){Cap.page(t);})"
                            + ".catch(function(e){Cap.page('ERR:'+(e&&e.message));});"
                            + "}catch(e){Cap.page('ERR:'+e);}})()", null);
        } catch (Throwable t) {
            verifying = false;
            nativeVerify();
        }
    }

    /** WebView 抓回来的课表 HTML（或服务器原话） */
    private void onPagePayload(final String payload) {
        if (finished) return;
        verifying = false;
        if (payload == null || payload.length() == 0) {
            lg("WebView 抓到空内容");
            nativeVerify();
            return;
        }
        if (payload.startsWith("ERR:")) {
            lg("WebView 抓取失败：" + payload.substring(0, Math.min(80, payload.length())));
            nativeVerify();
            return;
        }
        if (ZfClient.looksLikeLoginPage(payload)) {
            lg("WebView 抓到的是登录页（会话没建立）");
            store.put("lgLastErr", "页面又回到登录页，会话没建立");
            toastLater("还没登录成功：页面又回到了登录页，请重输验证码");
            backToLogin(1200);
            return;
        }
        if (payload.length() < 1000) {
            String s = payload.trim();
            lg("WebView 抓到短响应 " + payload.length() + " 字符：" + s);
            String msg = ZfClient.bodySaysRelogin(s)
                    ? "还没登录成功：教务系统说「" + ZfClient.snippet(s, 60) + "」"
                    : "还没登录成功：教务系统返回「" + ZfClient.snippet(s, 60) + "」";
            store.put("lgLastErr", msg);
            toastLater(msg);
            backToLogin(1600);
            return;
        }
        lg("WebView 抓到课表 " + payload.length() + " 字符，交给解析器");
        store.put("htmlSynced", "1");
        android.os.Handler h = new android.os.Handler(getMainLooper());
        new Thread(new Runnable() {
            @Override
            public void run() {
                final org.json.JSONObject r = SyncEngine.syncFromHtml(LoginActivity.this, payload);
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (finished) return;
                        lg("解析结果：" + (r.optBoolean("ok") ? "成功，"
                                + r.optInt("count") + " 条排课" : "失败 —— " + r.optString("message")));
                        succeed();
                    }
                });
            }
        }).start();
    }

    private void toastLater(final String msg) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                android.widget.Toast.makeText(LoginActivity.this, msg, android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    private void backToLogin(final long delay) {
        web.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!finished) web.loadUrl(Net.BASE + "/");
            }
        }, delay);
    }

    /** 登录过程日志：写进诊断，用户不用描述、直接复制就行 */
    private void lg(String s) {
        try {
            String ts = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.CHINA)
                    .format(new java.util.Date());
            store.put("lgLog", "[" + ts + "] " + s);
        } catch (Throwable ignored) {
        }
    }

    /** 页面里的 JS 通过 Cap 把账号密码和抓到的内容推回来 */
    public class Cap {
        @android.webkit.JavascriptInterface
        public void cap(final String json) {
            if (json == null || json.length() < 2) return;
            try {
                JSONObject o = new JSONObject(json);
                final String u = o.optString("u", "");
                final String p = o.optString("p", "");
                if (u.length() > 0) store.setAccount(u);
                if (p.length() > 0) store.setPassword(p);
            } catch (Throwable ignored) {
            }
        }

        @android.webkit.JavascriptInterface
        public void submitted(final String how) {
            submittedAt = System.currentTimeMillis();
            lg("用户提交登录（" + how + "）");
        }

        @android.webkit.JavascriptInterface
        public void page(final String payload) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    onPagePayload(payload);
                }
            });
        }
    }

    /**
     * 原生 HTTP 探测（兜底）：WebView 里 fetch 不通时再用这个判断。
     * 只有后端也认这个会话才算登录成功，避免"页面刚跳转就关闭、主界面立刻报失效"。
     */
    private void nativeVerify() {
        if (finished || verifying) return;
        verifying = true;
        snapshotCookie();
        new Thread(new Runnable() {
            @Override
            public void run() {
                final int p = ZfClient.probe();
                String detail = "";
                if (p != 0) {
                    try {
                        Net.Resp r = ZfClient.fetchSchedule(null, null);
                        if (r.body != null && r.body.length() < 1000) detail = ZfClient.snippet(r.body, 60);
                    } catch (Throwable ignored) {
                    }
                }
                final String d = detail;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        verifying = false;
                        if (finished) return;
                        if (p == 0) {
                            lg("原生探测：课表页正常，登录确认成功");
                            succeed();
                            return;
                        }
                        lg("原生探测失败 p=" + p + " 服务端原话=" + d);
                        store.put("lgLastErr", "原生探测 p=" + p + " " + d);
                        String msg;
                        if (p == 1) {
                            msg = d.length() > 0
                                    ? "还没登录成功：教务系统说「" + d + "」，请重新输验证码再点登录"
                                    : "还没登录成功：后台访问教务系统仍看到登录页，请重新输入验证码再点登录";
                        } else if (p == 2) {
                            msg = "网络异常，没能确认登录状态，请稍后再试";
                        } else {
                            msg = d.length() > 0
                                    ? "教务系统返回了异常内容「" + d + "」，请再试一次"
                                    : "教务系统返回的页面异常，请稍后再试";
                        }
                        android.widget.Toast.makeText(LoginActivity.this, msg,
                                android.widget.Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    private void succeed() {
        if (finished) return;
        store.put("lgLastErr", "");
        finished = true;
        // 保存这次输入的账号密码
        try {
            web.evaluateJavascript("(function(){try{return JSON.stringify(window.__cap||{});}catch(e){return '{}';}})()",
                    new android.webkit.ValueCallback<String>() {
                        @Override
                        public void onReceiveValue(String v) {
                            try {
                                String raw = v;
                                if (raw != null && raw.length() > 2 && raw.startsWith("\"")) {
                                    // evaluateJavascript 返回的是 JSON 字符串字面量，去掉外层引号和转义
                                    raw = new JSONObject("{\"x\":" + raw + "}").optString("x");
                                }
                                JSONObject o = new JSONObject(raw == null ? "{}" : raw);
                                String u = o.optString("u");
                                String p = o.optString("p");
                                if (u.length() > 0) store.setAccount(u);
                                if (p.length() > 0) {
                                    store.setPassword(p);
                                }
                            } catch (Throwable ignored) {
                            }
                            store.setLoggedOnce(true);
                            store.setLastSync(System.currentTimeMillis());
                            snapshotCookie();
                            CookieManager.getInstance().flush();
                            setResult(RESULT_OK, new Intent());
                            finish();
                        }
                    });
        } catch (Throwable t) {
            store.setLoggedOnce(true);
            setResult(RESULT_OK, new Intent());
            finish();
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            setResult(RESULT_CANCELED);
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try {
                web.destroy();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }
}



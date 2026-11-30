package com.jmi.timetable;

import android.webkit.CookieManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.List;
import java.util.Map;

/**
 * 极简 HTTP 客户端。
 * 关键点：所有请求复用 WebView 里登录后拿到的 Cookie（写入 CookieManager），
 * 这样用户只在登录页输一次账号密码+验证码，之后全部由后台自动完成。
 */
public class Net {

    public static final String BASE = "https://jxpt.jmi.edu.cn";
    static final String UA =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/121.0.0.0 Mobile Safari/537.36";

    public static class Resp {
        public int code;
        public String body = "";
        public String url = "";
        public String contentType = "";

        public boolean ok() {
            return code >= 200 && code < 400;
        }
    }

    /** 登录页里拿到的 Cookie 快照。个别机型上 CookieManager 读不到时用它兜底。 */
    public static String EXTRA_COOKIE = "";

    /** 把 CookieManager 里的 cookie 和兜底快照合并（同名以 CookieManager 为准，顺序保持原样）。 */
    private static String cookieFor(String url) {
        String fromCm = "";
        try {
            String c = CookieManager.getInstance().getCookie(url);
            fromCm = c == null ? "" : c;
        } catch (Throwable ignored) {
        }
        String extra = EXTRA_COOKIE == null ? "" : EXTRA_COOKIE.trim();
        if (extra.length() == 0) return dedup(fromCm);
        if (fromCm.length() == 0) return dedup(extra);

        String base = dedup(fromCm);
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<String>();
        for (String part : base.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq > 0) names.add(p.substring(0, eq).trim());
        }
        StringBuilder sb = new StringBuilder(base);
        for (String part : dedup(extra).split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String nm = p.substring(0, eq).trim();
            if (names.contains(nm)) continue;     // CookieManager 已有同名，就不拿旧快照盖它
            if (sb.length() > 0) sb.append("; ");
            sb.append(p);
        }
        return sb.toString();
    }

    /**
     * 只去掉"完全相同"的重复项，保留顺序和同名的多份。
     * 原因：本校 bzb_jsxsd 在 / 和 /jsxsd 各存一份（值可能不同），WebView 是把两份按顺序都发出去的，
     * 服务端认靠前那份（更具体的 path）。以前按名字合并成"最后一份"，等于把 /jsxsd 的有效会话
     * 换成了根路径下的旧值，服务器就直接回 {"flag1":2,"msgContent":"请先登录系统"}。
     */
    private static String dedup(String header) {
        if (header == null) return "";
        StringBuilder sb = new StringBuilder();
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<String>();
        for (String part : header.split(";")) {
            String p = part.trim();
            if (p.length() == 0) continue;
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            if (!seen.add(p)) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(p);
        }
        return sb.toString();
    }

    private static String join(java.util.LinkedHashMap<String, String> m) {
        StringBuilder sb = new StringBuilder();
        for (java.util.Map.Entry<String, String> e : m.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** 一次性把几个关键路径下的 cookie 拼起来（登录后存快照用，/jsxsd 下的 session 不会丢） */
    public static String allCookies() {
        String[] urls = {BASE, BASE + "/", BASE + "/jsxsd/", Net.BASE + "/jsxsd/framework/xsMain.jspx",
                BASE + "/jsxsd/xskb/xskb_list.do"};
        StringBuilder sb = new StringBuilder();
        for (String u : urls) {
            try {
                String c = CookieManager.getInstance().getCookie(u);
                if (c == null || c.length() == 0) continue;
                if (sb.length() > 0) sb.append("; ");
                sb.append(c);
            } catch (Throwable ignored) {
            }
        }
        return dedup(sb.toString());
    }

    private static void addPairs(java.util.Map<String, String> into, String header, boolean lastWins) {
        if (header == null) return;
        for (String part : header.split(";")) {
            String p = part.trim();
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            String name = p.substring(0, eq).trim();
            String val = p.substring(eq + 1).trim();
            if (name.length() == 0) continue;
            if (lastWins || !into.containsKey(name)) into.put(name, val);
        }
    }

    /** 会话失效/被弹回登录页的响应：这种响应里的 Set-Cookie 不能写回 CookieManager */
    private static boolean isFailBody(String body) {
        if (body == null) return false;
        if (body.contains("name=\"userAccount\"") || body.contains("id=\"loginForm\"")
                || body.contains("verifycode.servlet")) return true;
        String s = body.trim();
        if (s.length() > 0 && s.length() < 400 && s.startsWith("{") && s.contains("登录")) return true;
        return false;
    }

    private static void absorbCookies(String url, HttpURLConnection conn) {
        try {
            Map<String, List<String>> h = conn.getHeaderFields();
            for (Map.Entry<String, List<String>> e : h.entrySet()) {
                if (e.getKey() == null) continue;
                if (!"set-cookie".equalsIgnoreCase(e.getKey())) continue;
                for (String v : e.getValue()) {
                    if (v == null) continue;
                    String pair = v.split(";", 2)[0].trim();
                    if (pair.contains("=")) {
                        CookieManager.getInstance().setCookie(url, pair);
                    }
                }
            }
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }
    }

    public static String formEncode(Map<String, String> form) {
        StringBuilder sb = new StringBuilder();
        if (form != null) {
            for (Map.Entry<String, String> e : form.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                try {
                    sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                            .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
                } catch (IOException ignored) {
                }
            }
        }
        return sb.toString();
    }

    public static Resp request(String url, String method, Map<String, String> form, String referer)
            throws IOException {
        String cur = url;
        String curMethod = method;
        String body = form == null ? null : formEncode(form);

        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(cur).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(25000);
            conn.setRequestMethod(curMethod);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "text/html,application/json,application/xhtml+xml,*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            String ck = cookieFor(cur);
            if (ck.length() > 0) conn.setRequestProperty("Cookie", ck);
            if (referer != null && referer.length() > 0) conn.setRequestProperty("Referer", referer);
            if ("POST".equals(curMethod)) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
                conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
                conn.setRequestProperty("Origin", BASE);
                OutputStream os = conn.getOutputStream();
                os.write((body == null ? "" : body).getBytes("UTF-8"));
                os.flush();
                os.close();
            }

            int code = conn.getResponseCode();

            String loc = conn.getHeaderField("Location");
            if (code >= 300 && code < 400 && loc != null && hop < 5) {
                cur = loc.startsWith("http") ? loc : new URL(new URL(cur), loc).toString();
                // 302 之后按浏览器行为降级为 GET
                curMethod = "GET";
                body = null;
                referer = url;
                conn.disconnect();
                continue;
            }

            Resp r = new Resp();
            r.code = code;
            r.url = cur;
            r.contentType = conn.getContentType() == null ? "" : conn.getContentType();
            InputStream is = null;
            try {
                is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            } catch (Throwable t) {
                is = conn.getErrorStream();
            }
            if (is != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                is.close();
                r.body = decode(bos.toByteArray(), r.contentType);
            }
            // 只有正常响应才吸收 Set-Cookie：会话失效时服务器下发的匿名 cookie
            // 会把 CookieManager 里有效的会话覆盖掉，这正是"用一会儿就掉线"的来源之一
            if (!isFailBody(r.body)) absorbCookies(cur, conn);
            conn.disconnect();
            return r;
        }
        Resp r = new Resp();
        r.code = -1;
        r.url = cur;
        return r;
    }

    /** 先看响应头 charset，再看 HTML 里的 meta，最后按 UTF-8/GBK 兜底判断。 */
    public static String decode(byte[] data, String contentType) {
        String charset = null;
        if (contentType != null) {
            String lc = contentType.toLowerCase();
            int i = lc.indexOf("charset=");
            if (i >= 0) {
                charset = contentType.substring(i + 8).trim().replace("\"", "").split(";")[0];
            }
        }
        if (charset == null) {
            String head = new String(data, 0, Math.min(data.length, 2048), java.nio.charset.Charset.forName("ISO-8859-1"));
            String lc = head.toLowerCase();
            int i = lc.indexOf("charset=");
            if (i >= 0) {
                String v = head.substring(i + 8, Math.min(head.length(), i + 30)).trim();
                String picked = v.replace("\"", "").replace("'", "").split("[\\s;/>]")[0];
                if (picked.length() >= 3) charset = picked;
            }
        }
        try {
            if (charset == null || charset.length() == 0) charset = "UTF-8";
            if (charset.toLowerCase().contains("gb")) charset = "GBK";
            return new String(data, charset);
        } catch (Throwable t) {
            return new String(data, java.nio.charset.Charset.forName("UTF-8"));
        }
    }

    public static boolean networkAvailable(android.content.Context c) {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) c.getSystemService(android.content.Context.CONNECTIVITY_SERVICE);
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Throwable t) {
            return true;
        }
    }
}

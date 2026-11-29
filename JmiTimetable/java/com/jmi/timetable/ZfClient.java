package com.jmi.timetable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 正方教务（jsxsd）客户端：只负责“取”，解析交给 ScheduleParser。 */
public class ZfClient {

    public static final String MAIN_URL = Net.BASE + "/jsxsd/framework/xsMain.jspx";
    public static final String KB_URL = Net.BASE + "/jsxsd/xskb/xskb_list.do";

    public static class Term {
        public String xn = "";
        public String xq = "";
        public String label = "";
    }

    /** 判断返回的页面是不是登录页（会话失效）。 */
    public static boolean looksLikeLoginPage(String html) {
        if (html == null || html.length() < 200) return true;
        String h = html;
        if (h.contains("name=\"userAccount\"") || h.contains("id=\"loginForm\"")
                || h.contains("verifycode.servlet")) return true;
        if (h.contains("用户登录") && h.contains("验证码")) return true;
        return false;
    }

    /** 取正文开头一小段（去掉换行/多余空白），用于诊断和错误提示 */
    public static String snippet(String body, int n) {
        if (body == null) return "";
        String s = body.replaceAll("\\s+", " ").trim();
        if (s.length() <= n) return s;
        return s.substring(0, n) + "…";
    }

    /**
     * 会话失效时教务系统不再回登录页，而是直接吐一段 JSON，
     * 例如 {"flag":2,"msgContent":"登录超时，请重新登录"}。
     */
    public static boolean bodySaysRelogin(String body) {
        if (body == null) return false;
        String s = body.trim();
        if (s.length() > 400) return false;
        if (!s.startsWith("{")) return false;
        return s.contains("重新登录") || s.contains("登录失效") || s.contains("登录超时")
                || s.contains("未登录") || s.contains("请登录") || s.contains("会话");
    }

    /** 会话是否还有效。 */
    public static boolean isLoggedIn() {
        return probe() == 0;
    }

    /**
     * 探一次"到底能不能拿到课表"，返回诊断码：
     * 0 = 正常（拿到的就是课表页）, 1 = 被弹回登录页/会话失效, 2 = HTTP/网络异常, 3 = 页面过短但不像登录失效
     *
     * 注意：不要用 xsMain.jspx 判断登录状态——本校直接 GET 主框架页时，
     * 即使会话有效也会被回一个登录页（len≈17742），用它判断会一直误报"登录失效"。
     */
    public static int probe() {
        try {
            Net.Resp r = fetchSchedule(null, null);
            if (r.code != 200) return 2;
            if (r.body == null || r.body.length() == 0) return 3;
            if (r.body.length() < 1000) return bodySaysRelogin(r.body) ? 1 : 3;
            if (looksLikeLoginPage(r.body)) return 1;
            return 0;
        } catch (Throwable t) {
            return 2;
        }
    }

    /** 诊断用：主框架页 + 课表页各探一次，附带响应开头，方便用户复制反馈。 */
    public static String probeText() {
        StringBuilder sb = new StringBuilder();
        try {
            Net.Resp a = Net.request(MAIN_URL, "GET", null, Net.BASE + "/");
            sb.append("主框架页 code=").append(a.code)
                    .append(" len=").append(a.body == null ? 0 : a.body.length())
                    .append(" login=").append(looksLikeLoginPage(a.body) ? "yes" : "no")
                    .append(" head=[").append(snippet(a.body, 60)).append("] ");
        } catch (Throwable t) {
            sb.append("主框架页 err=").append(t.getClass().getSimpleName()).append(' ');
        }
        try {
            Net.Resp b = fetchSchedule(null, null);
            sb.append("课表页 code=").append(b.code)
                    .append(" len=").append(b.body == null ? 0 : b.body.length())
                    .append(" login=").append(looksLikeLoginPage(b.body) ? "yes" : "no")
                    .append(" relogin=").append(bodySaysRelogin(b.body) ? "yes" : "no")
                    .append(" head=[").append(snippet(b.body, 60)).append(']');
        } catch (Throwable t) {
            sb.append("课表页 err=").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }

    /** 拉取课表原始 HTML。xn/xq 为空则用教务系统默认的当前学期。 */
    public static Net.Resp fetchSchedule(String xn, String xq) throws IOException {
        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("xn", xn == null ? "" : xn);
        form.put("xq", xq == null ? "" : xq);
        // 本校实际使用 xnxq01id（值形如 2026-2027-1），zc 为空表示显示全部周次
        if (xn != null && xn.length() > 0 && xq != null && xq.length() > 0) {
            form.put("xnxq01id", xn + "-" + xq);
        }
        form.put("zc", "");
        return Net.request(KB_URL, "POST", form, MAIN_URL);
    }

    /** 解析页面里可选学年学期。 */
    public static List<Term> parseTerms(String html) {
        List<Term> out = new ArrayList<Term>();
        if (html == null) return out;

        // 本校模板：<select name="xnxq01id">，option 值形如 2026-2027-1
        List<String[]> combos = optionValues(html, "xnxq01id");
        if (!combos.isEmpty()) {
            String selected = optionSelected(html, "xnxq01id");
            if (!selected.isEmpty()) {
                String[] first = new String[]{selected, selected};
                out.add(toTerm(first));
            }
            for (String[] v : combos) {
                Term t = toTerm(v);
                if (t.xn.length() == 0) continue;
                boolean dup = false;
                for (Term e : out) {
                    if (e.xn.equals(t.xn) && e.xq.equals(t.xq)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) out.add(t);
            }
            return out;
        }

        String xnSelected = optionSelected(html, "xn");
        String xqSelected = optionSelected(html, "xq");
        List<String[]> xns = optionValues(html, "xn");
        List<String[]> xqs = optionValues(html, "xq");
        if (xns.isEmpty()) {
            Term t = new Term();
            t.xn = xnSelected;
            t.xq = xqSelected;
            t.label = label(t.xn, t.xq);
            if (t.xn.length() > 0) out.add(t);
            return out;
        }
        for (String[] xn : xns) {
            if (xqs.isEmpty()) {
                Term t = new Term();
                t.xn = xn[0];
                t.xq = xqSelected.length() > 0 ? xqSelected : "1";
                t.label = label(t.xn, t.xq);
                out.add(t);
            } else {
                for (String[] xq : xqs) {
                    Term t = new Term();
                    t.xn = xn[0];
                    t.xq = xq[0];
                    t.label = label(t.xn, t.xq);
                    out.add(t);
                }
            }
        }
        return out;
    }

    /** "2026-2027-1" -> xn=2026-2027, xq=1 */
    private static Term toTerm(String[] pair) {
        Term t = new Term();
        String raw = pair[0] == null ? "" : pair[0].trim();
        Matcher m = Pattern.compile("^(\\d{4})\\s*[-—~]\\s*(\\d{4})\\s*[-—]\\s*([1-4])$").matcher(raw);
        if (m.find()) {
            t.xn = m.group(1) + "-" + m.group(2);
            t.xq = m.group(3);
        } else {
            Matcher m2 = Pattern.compile("(\\d{4})\\s*[-—~]\\s*(\\d{4})").matcher(raw);
            if (m2.find()) {
                t.xn = m2.group(1) + "-" + m2.group(2);
                t.xq = pair.length > 1 && pair[1].contains("二") ? "2" : "1";
            }
        }
        t.label = label(t.xn, t.xq);
        return t;
    }

    public static String label(String xn, String xq) {
        String s = xn == null ? "" : xn;
        if (s.length() == 0) return "";
        String q;
        if ("1".equals(xq)) q = "第一学期";
        else if ("2".equals(xq)) q = "第二学期";
        else if ("3".equals(xq)) q = "第三学期";
        else q = "第" + (xq == null ? "" : xq) + "学期";
        return s + "学年" + q;
    }

    private static String optionSelected(String html, String key) {
        String sel = selectBlock(html, key);
        if (sel == null) return "";
        Matcher m = Pattern.compile("<option[^>]*value=\"([^\"]*)\"[^>]*selected[^>]*>", Pattern.CASE_INSENSITIVE).matcher(sel);
        if (m.find()) return m.group(1);
        m = Pattern.compile("<option[^>]*selected[^>]*value=\"([^\"]*)\"", Pattern.CASE_INSENSITIVE).matcher(sel);
        if (m.find()) return m.group(1);
        return "";
    }

    private static List<String[]> optionValues(String html, String key) {
        List<String[]> out = new ArrayList<String[]>();
        String sel = selectBlock(html, key);
        if (sel == null) return out;
        Matcher m = Pattern.compile("<option([^>]*)>([\\s\\S]*?)</option>", Pattern.CASE_INSENSITIVE).matcher(sel);
        while (m.find()) {
            String attrs = m.group(1);
            String text = ScheduleParser.clean(m.group(2));
            String val = null;
            Matcher v = Pattern.compile("value=\"([^\"]*)\"").matcher(attrs);
            if (v.find()) val = v.group(1);
            if (val == null || val.length() == 0) val = text;
            if (val == null || val.length() == 0) continue;
            out.add(new String[]{val, text});
        }
        return out;
    }

    private static String selectBlock(String html, String key) {
        Matcher m = Pattern.compile("<select[^>]*(?:name|id)=\"" + key + "\"[^>]*>([\\s\\S]*?)</select>",
                Pattern.CASE_INSENSITIVE).matcher(html);
        if (m.find()) return m.group(1);
        return null;
    }
}

package com.jmi.timetable;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 一次完整同步：取课表 → 解析 → 对比 → 落盘 → 发提醒。UI 和后台任务共用。 */
public class SyncEngine {

    /** 默认作息：第 n 节课的开始时间（分钟数，从 0 点算）。两节一块，块内对半分。 */
    static final int[] DEFAULT_START = {
            0,
            8 * 60 + 15, 9 * 60, 10 * 60 + 5, 10 * 60 + 50,
            13 * 60 + 40, 14 * 60 + 25, 15 * 60 + 20, 16 * 60 + 5,
            18 * 60 + 30, 19 * 60 + 15, 20 * 60 + 10, 20 * 60 + 55
    };
    static final int[] DEFAULT_END = {
            0,
            9 * 60, 9 * 60 + 45, 10 * 60 + 50, 11 * 60 + 35,
            14 * 60 + 25, 15 * 60 + 10, 16 * 60 + 5, 16 * 60 + 50,
            19 * 60 + 15, 20 * 60, 20 * 60 + 55, 21 * 60 + 40
    };
    static int[] SECTION_START = DEFAULT_START.clone();
    static int[] SECTION_END = DEFAULT_END.clone();

    /** 用户自定义作息只加载一次（后台闹钟/前台界面共用同一份静态数组） */
    private static boolean customLoaded = false;

    static void ensureCustomTimes(Context ctx) {
        if (customLoaded || ctx == null) return;
        customLoaded = true;
        try {
            applyCustomTimes(new Store(ctx).get("sectionTimes", ""));
        } catch (Throwable ignored) {
        }
    }

    /** 解析 {"start":[13 个分钟值],"end":[...]}，非法数据直接忽略，保留原值 */
    static void applyCustomTimes(String json) {
        if (json == null || json.length() < 8) return;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray a = o.optJSONArray("start");
            JSONArray b = o.optJSONArray("end");
            if (a == null || b == null) return;
            int n = Math.min(a.length(), b.length());
            int[] ns = DEFAULT_START.clone();
            int[] ne = DEFAULT_END.clone();
            for (int i = 0; i < ns.length && i < n; i++) {
                ns[i] = a.optInt(i, DEFAULT_START[i]);
                ne[i] = b.optInt(i, DEFAULT_END[i]);
            }
            ns[0] = 0;
            ne[0] = 0;
            for (int i = 1; i < ns.length; i++) {
                if (ns[i] < 0 || ne[i] <= 0 || ne[i] <= ns[i] || ne[i] > 24 * 60) return;
            }
            SECTION_START = ns;
            SECTION_END = ne;
        } catch (Throwable ignored) {
        }
    }

    public static JSONObject sync(Context ctx, boolean manual) {
        return sync(ctx, manual, null);
    }

    /**
     * 登录页里已经用 WebView 自己的会话把课表 HTML 抓回来了：直接解析收尾。
     * 这条路径完全不依赖原生 HTTP 的 Cookie，登录刚成功时最可靠。
     */
    public static JSONObject syncFromHtml(Context ctx, String body) {
        return sync(ctx, true, body);
    }

    public static JSONObject sync(Context ctx, boolean manual, String body) {
        JSONObject out = new JSONObject();
        Store st = new Store(ctx);
        ensureCustomTimes(ctx);
        try {
            // 登录时存下的 cookie 快照：个别机型 CookieManager 读不到时兜底
            Net.EXTRA_COOKIE = st.get("ck", "");

            if (body == null && !Net.networkAvailable(ctx)) {
                out.put("ok", false);
                out.put("error", "NETWORK");
                out.put("message", "当前没有网络");
                return out;
            }

            String html = body;
            if (html == null) {
            // 直接用"能不能拿到课表"判断登录状态，不再先探主框架页
            Net.Resp resp = ZfClient.fetchSchedule(st.termXn(), st.termXq());
            if (resp.code != 200) {
                out.put("ok", false);
                out.put("error", "HTTP");
                out.put("message", "教务系统返回异常（HTTP " + resp.code + "）");
                return out;
            }
            if (resp.body == null || resp.body.length() == 0) {
                out.put("ok", false);
                out.put("error", "EMPTY");
                out.put("message", "教务系统返回了空页面（HTTP 200），多半是网关抽风，稍后再同步一次");
                return out;
            }
            // 会话失效时，教务系统会直接吐一段 JSON 而不是登录页
            if (resp.body.length() < 1000) {
                out.put("ok", false);
                out.put("needLogin", true);
                out.put("short", true);
                st.put("dead", "1");
                Notifier.notifyNeedLogin(ctx);
                if (ZfClient.bodySaysRelogin(resp.body)) {
                    out.put("message", "教务系统说「" + ZfClient.snippet(resp.body, 60)
                            + "」——会话已过期，请补一次验证码重新登录");
                } else {
                    out.put("message", "教务系统返回了异常短响应（" + resp.body.length()
                            + " 字符）：" + ZfClient.snippet(resp.body, 60));
                }
                return out;
            }
            if (ZfClient.looksLikeLoginPage(resp.body)) {
                out.put("ok", false);
                out.put("needLogin", true);
                st.put("dead", "1");
                Notifier.notifyNeedLogin(ctx);
                out.put("message", "登录状态已失效，需要重新登录一次");
                return out;
            }
            html = resp.body;
            } else {
                st.put("dead", "0");
            }

            saveRaw(ctx, html);

            ScheduleParser.Result pr = ScheduleParser.parse(html);
            if (pr.error.equals("NEED_LOGIN")) {
                out.put("ok", false);
                out.put("needLogin", true);
                st.put("dead", "1");
                Notifier.notifyNeedLogin(ctx);
                out.put("message", "会话已过期，请重新登录教务系统");
                return out;
            }
            if (!pr.error.isEmpty() && pr.courses.isEmpty()) {
                out.put("ok", false);
                out.put("error", "PARSE");
                out.put("message", "课表解析失败：" + pr.error);
                return out;
            }

            // 学期信息
            String termLabel = pr.termLabel;
            for (ZfClient.Term t : pr.terms) {
                if (t.xn.equals(st.termXn()) && t.xq.equals(st.termXq())) {
                    termLabel = t.label;
                    break;
                }
            }
            if (termLabel == null || termLabel.length() == 0) termLabel = st.termLabel();
            st.setTermLabel(termLabel);

            if (pr.currentWeek > 0) st.put("cw", String.valueOf(pr.currentWeek));

            // 首次解析出"第 N 周"时，反推开学的第一周周一
            if (st.week1().length() == 0 && pr.currentWeek > 0) {
                st.setWeek1(week1FromCurrentWeek(pr.currentWeek));
            }

            JSONArray courses = toJson(pr.courses);
            String hash = hashOf(courses);
            List<String> changes = diff(st.scheduleJson(), courses);

            st.setScheduleJson(courses.toString());
            st.setScheduleHash(hash);
            st.setLastSync(System.currentTimeMillis());
            st.setLoggedOnce(true);
            // 会话确认有效：清掉"失效"标记，并把最新 cookie 存成快照（含 /jsxsd 下的会话 cookie）
            st.put("dead", "0");
            try {
                String ck = Net.allCookies();
                if (ck != null && ck.length() > 0) {
                    st.put("ck", ck);
                    Net.EXTRA_COOKIE = ck;
                }
            } catch (Throwable ignored) {
            }

            if (!changes.isEmpty() && st.notifyChange()) {
                Notifier.notifyChange(ctx, changes);
            }

            AlarmScheduler.reschedule(ctx, st, pr.courses);

            out.put("ok", true);
            out.put("termLabel", termLabel);
            out.put("currentWeek", pr.currentWeek);
            out.put("week1", st.week1());
            out.put("count", courses.length());
            int distinct = 0;
            Set<String> names = new HashSet<String>();
            for (ScheduleParser.Course c : pr.courses) names.add(c.name);
            distinct = names.size();
            out.put("changes", new JSONArray(changes));
            out.put("message", manual ? "已同步 " + distinct + " 门课（" + courses.length() + " 条排课）" : "自动同步完成");
            return out;
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", "EXCEPTION");
                out.put("message", "同步出错：" + t.getClass().getSimpleName() + " " + t.getMessage());
            } catch (Throwable ignored) {
            }
            return out;
        }
    }

    /** 留一份原始页，解析出问题时用户可一键复制反馈 */
    static void saveRaw(Context ctx, String html) {
        try {
            java.io.FileOutputStream fo = new java.io.FileOutputStream(
                    new java.io.File(ctx.getFilesDir(), "last_raw.html"));
            fo.write(html == null ? new byte[0] : html.getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignored) {
        }
    }

    static JSONArray toJson(List<ScheduleParser.Course> list) {
        JSONArray arr = new JSONArray();
        for (ScheduleParser.Course c : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("name", c.name);
                o.put("teacher", c.teacher);
                o.put("room", c.room);
                o.put("day", c.day);
                o.put("s1", c.s1);
                o.put("s2", c.s2);
                JSONArray w = new JSONArray();
                for (Integer i : c.weeks) w.put(i.intValue());
                o.put("weeks", w);
                o.put("raw", c.raw);
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    static String weekOfKey(JSONObject o) {
        return o.optInt("day") + "|" + o.optInt("s1") + "|" + o.optInt("s2") + "|" + o.optString("name");
    }

    static String hashOf(JSONArray arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            sb.append(weekOfKey(o)).append('|').append(o.optString("room"))
                    .append('|').append(o.optString("teacher")).append(';');
        }
        return Integer.toHexString(sb.toString().hashCode());
    }

    /** 返回人类可读的变动描述，例如 “周一 第1-2节 高等数学 换教室：A101 → A203” */
    static List<String> diff(String oldJson, JSONArray now) {
        List<String> out = new ArrayList<String>();
        if (oldJson == null || oldJson.length() == 0) return out;
        JSONArray old = null;
        try {
            old = new JSONArray(oldJson);
        } catch (Throwable t) {
            return out;
        }
        Map<String, JSONObject> oldMap = new HashMap<String, JSONObject>();
        for (int i = 0; i < old.length(); i++) {
            JSONObject o = old.optJSONObject(i);
            if (o != null) oldMap.put(weekOfKey(o), o);
        }
        Map<String, JSONObject> newMap = new HashMap<String, JSONObject>();
        for (int i = 0; i < now.length(); i++) {
            JSONObject o = now.optJSONObject(i);
            if (o != null) newMap.put(weekOfKey(o), o);
        }

        for (Map.Entry<String, JSONObject> e : newMap.entrySet()) {
            JSONObject n = e.getValue();
            JSONObject o = oldMap.get(e.getKey());
            String where = dayName(n.optInt("day")) + " 第" + n.optInt("s1") + "-" + n.optInt("s2") + "节 ";
            if (o == null) {
                out.add(where + n.optString("name") + " 新增（教室 " + n.optString("room") + "）");
            } else {
                String or = o.optString("room");
                String nr = n.optString("room");
                String ot = o.optString("teacher");
                String nt = n.optString("teacher");
                if (!or.equals(nr) && nr.length() > 0) {
                    out.add(where + n.optString("name") + " 教室 " + or + " → " + nr);
                }
                if (!ot.equals(nt) && nt.length() > 0) {
                    out.add(where + n.optString("name") + " 教师 " + ot + " → " + nt);
                }
            }
        }
        Set<String> removed = new HashSet<String>(oldMap.keySet());
        removed.removeAll(newMap.keySet());
        for (String k : removed) {
            JSONObject o = oldMap.get(k);
            if (o != null) {
                out.add(dayName(o.optInt("day")) + " 第" + o.optInt("s1") + "-" + o.optInt("s2") + "节 "
                        + o.optString("name") + " 已取消/调走");
            }
        }
        return out;
    }

    static String dayName(int d) {
        String[] n = {"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"};
        return d >= 1 && d <= 7 ? n[d] : "周?";
    }

    static String week1FromCurrentWeek(int currentWeek) {
        Calendar c = Calendar.getInstance();
        // 退回到本周周一
        int dow = c.get(Calendar.DAY_OF_WEEK);
        int back = (dow == Calendar.SUNDAY) ? 6 : dow - Calendar.MONDAY;
        c.add(Calendar.DAY_OF_MONTH, -back);
        // 再往前退 (currentWeek-1) 周
        c.add(Calendar.DAY_OF_MONTH, -(currentWeek - 1) * 7);
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.getTime());
    }

    /** 供 UI 展示用：节次的默认起止时间 */
    public static String sectionTime(int s) {
        int idx = Math.max(1, Math.min(SECTION_START.length - 1, s));
        return String.format(Locale.US, "%02d:%02d", SECTION_START[idx] / 60, SECTION_START[idx] % 60);
    }
}


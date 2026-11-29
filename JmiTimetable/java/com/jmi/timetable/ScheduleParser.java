package com.jmi.timetable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 课表解析器（适配江苏海事职业技术学院 "学期理论课表" 模板）。
 *
 * 真实页面特征：
 *   - 表格 id="timetable"，表头用 <th>星期一..星期日</th>，行首 <th>第一二节</th>
 *   - 每个日期格是 <td>，里面若干 <div class="kbcontent">，一个 div 里可能堆多门课，
 *     用一整串 "----------------------" 分隔
 *   - 每门课的字段写成 <font title='教师'>陶金</font> / title='教室' / title='周次(节次)'
 *     周次形如 5-7,9-12(周)[01-02节]，节次信息就藏在 [01-02节] 里
 *   - 课程名是那个没有 title 属性的 <font>
 *
 * 同时保留对标准正方 jsxsd 模板（纯 <td> + kbcontent + 换行分字段）的兼容。
 */
public class ScheduleParser {

    public static class Course {
        public String name = "";
        public String teacher = "";
        public String room = "";
        public int day = 0;
        public int s1 = 0;
        public int s2 = 0;
        public List<Integer> weeks = new ArrayList<Integer>();
        public String raw = "";
    }

    public static class Result {
        public List<Course> courses = new ArrayList<Course>();
        public List<ZfClient.Term> terms = new ArrayList<ZfClient.Term>();
        public String termLabel = "";
        public int currentWeek = 0;
        public String error = "";
    }

    private static final Pattern TABLE = Pattern.compile("<table([^>]*)>([\\s\\S]*?)</table>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TR = Pattern.compile("<tr([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CELL_START = Pattern.compile("<t[dh]([^>]*)>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_RS = Pattern.compile("rowspan\\s*=\\s*[\"']?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTR_CS = Pattern.compile("colspan\\s*=\\s*[\"']?(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern KBC_OPEN = Pattern.compile("<div[^>]*class\\s*=\\s*[\"']?[^\"'>]*kbcontent",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern DASH = Pattern.compile("[-—]{5,}");
    private static final Pattern SECT_BRACKET = Pattern.compile("[\\[【]\\s*((?:\\d{1,2}\\s*[-~－]?\\s*)+)\\s*节\\s*[\\]】]");

    public static Result parse(String html) {
        Result res = new Result();
        if (html == null || html.length() < 100) {
            res.error = "页面为空";
            return res;
        }
        if (ZfClient.looksLikeLoginPage(html)) {
            res.error = "NEED_LOGIN";
            return res;
        }
        res.terms = ZfClient.parseTerms(html);
        for (ZfClient.Term t : res.terms) {
            if (t.xn.length() > 0) {
                res.termLabel = t.label;
                break;
            }
        }
        res.currentWeek = parseCurrentWeek(html);

        String grid = pickTable(html);
        if (grid == null) {
            res.error = "没找到课表表格";
            return res;
        }
        res.courses = parseGrid(grid);
        if (res.courses.isEmpty()) res.error = "表格解析出 0 门课";
        return res;
    }

    // ---------- 选表：优先 id="timetable" ----------
    private static String pickTable(String html) {
        String best = null;
        int bestScore = -1;
        Matcher m = TABLE.matcher(html);
        while (m.find()) {
            String attrs = (m.group(1) == null ? "" : m.group(1)).toLowerCase();
            String inner = m.group(2);
            int tdCount = count(inner, "<td") + count(inner, "<th");
            boolean day = inner.contains("星期一") || inner.contains("周一");
            int score = tdCount + (day ? 900 : 0);
            if (attrs.contains("id=\"timetable\"") || attrs.contains("id='timetable'")) score += 2000;
            if (attrs.contains("kbgrid")) score += 1500;
            if (inner.contains("kbcontent")) score += 1200;
            if (score > bestScore) {
                bestScore = score;
                best = inner;
            }
        }
        return best;
    }

    // ---------- 网格化 ----------
    private static class Cell {
        int r, c, rs, cs;
        String text;
        String raw;
    }

    private static List<Course> parseGrid(String tableInner) {
        Matcher trm = TR.matcher(tableInner);
        List<Integer> rowStarts = new ArrayList<Integer>();
        while (trm.find()) rowStarts.add(trm.end());
        if (rowStarts.isEmpty()) return new ArrayList<Course>();

        java.util.HashMap<String, Cell> occupied = new java.util.HashMap<String, Cell>();
        List<Cell> cells = new ArrayList<Cell>();
        int headerRow = -1;
        int dayCol = -1;
        int rows = rowStarts.size();

        for (int i = 0; i < rows; i++) {
            int start = rowStarts.get(i);
            int end = i + 1 < rows ? rowStarts.get(i + 1) : tableInner.length();
            String body = tableInner.substring(start, end);
            int close = body.lastIndexOf("</tr>");
            if (close > 0) body = body.substring(0, close);

            Matcher cm = CELL_START.matcher(body);
            List<Integer> starts = new ArrayList<Integer>();
            List<String> attrsList = new ArrayList<String>();
            while (cm.find()) {
                starts.add(cm.start());
                attrsList.add(cm.group(1) == null ? "" : cm.group(1));
            }

            int c = 0;
            for (int k = 0; k < starts.size(); k++) {
                int from = starts.get(k);
                int to = k + 1 < starts.size() ? starts.get(k + 1) : body.length();
                String inner = body.substring(from, to);
                // 去掉开标签本身
                int gt = inner.indexOf('>');
                if (gt >= 0) inner = inner.substring(gt + 1);

                String attrs = attrsList.get(k);
                while (occupied.containsKey(i + "," + c)) c++;
                int rs = intAttr(ATTR_RS, attrs, 1);
                int cs = intAttr(ATTR_CS, attrs, 1);
                if (rs > 14) rs = 14;
                if (cs > 10) cs = 10;

                Cell cell = new Cell();
                cell.r = i;
                cell.c = c;
                cell.rs = rs;
                cell.cs = cs;
                cell.text = clean(inner);
                cell.raw = inner;
                cells.add(cell);
                for (int rr = i; rr < i + rs; rr++) {
                    for (int cc = c; cc < c + cs; cc++) {
                        occupied.put(rr + "," + cc, cell);
                    }
                }
                if (headerRow < 0 && cell.text.length() < 14
                        && (cell.text.contains("星期一") || cell.text.contains("周一"))) {
                    headerRow = i;
                    dayCol = c;
                }
                c += cs;
            }
        }

        if (dayCol < 0) {
            headerRow = 0;
            dayCol = 1;
        }
        int sectCol = dayCol - 1;
        if (sectCol < 0) sectCol = 0;

        List<Course> out = new ArrayList<Course>();
        for (Cell cell : cells) {
            if (cell.r <= headerRow) continue;
            if (cell.c < dayCol || cell.c >= dayCol + 7) continue;
            if (cell.text.length() == 0) continue;
            if (isNoise(cell.text)) continue;

            int day = cell.c - dayCol + 1;
            int r1 = cell.r;
            int r2 = cell.r + cell.rs - 1;
            int[] first = sectionRangeAt(occupied, sectCol, r1, headerRow);
            int s1 = first[0];
            int s2;
            if (cell.rs > 1) {
                s2 = sectionRangeAt(occupied, sectCol, r2, headerRow)[1];
            } else {
                s2 = first[1];
            }
            if (s2 < s1) s2 = s1;

            for (String block : splitBlocks(cell.raw)) {
                Course course = parseBlock(block);
                if (course == null) continue;
                if (!saneName(course.name)) continue;
                course.day = day;
                if (course.s1 <= 0) {
                    course.s1 = s1;
                    course.s2 = s2;
                }
                if (course.s2 < course.s1) course.s2 = course.s1;
                out.add(course);
            }
        }
        return dedupe(out);
    }

    /** 同一格里的 "精简版 + 带教师详细版" 会重复，保留信息更全的那条 */
    private static List<Course> dedupe(List<Course> in) {
        List<Course> out = new ArrayList<Course>();
        for (Course c : in) {
            Course hit = null;
            for (Course e : out) {
                if (e.day == c.day && e.s1 == c.s1 && e.s2 == c.s2
                        && e.name.equals(c.name) && e.weeks.equals(c.weeks)) {
                    hit = e;
                    break;
                }
            }
            if (hit == null) {
                out.add(c);
            } else {
                if (hit.teacher.length() == 0 && c.teacher.length() > 0) hit.teacher = c.teacher;
                if (hit.room.length() < c.room.length()) hit.room = c.room;
            }
        }
        return out;
    }

    private static boolean saneName(String name) {
        if (name == null) return false;
        String t = name.trim();
        if (t.length() < 2 || t.length() > 60) return false;
        if (t.contains("kbcontent") || t.contains("class=") || t.contains("style=")) return false;
        if (t.startsWith("\"") || t.startsWith("'") || t.startsWith("<")) return false;
        if (t.startsWith(">") || t.startsWith("=")) return false;
        return true;
    }

    /** 返回该行"节次列"对应的 [起始节, 结束节] */
    private static int[] sectionRangeAt(java.util.HashMap<String, Cell> map, int sectCol, int row, int headerRow) {
        Cell c = map.get(row + "," + sectCol);
        if (c != null) {
            int[] r = labelSections(c.text);
            if (r != null) return r;
        }
        int start = (row - headerRow) * 2 - 1;
        if (start < 1) start = 1;
        return new int[]{start, start + 1};
    }

    /** "第一二节" -> {1,2}；"第三四节" -> {3,4}；纯数字 "3" -> {3,4} */
    private static int[] labelSections(String text) {
        if (text == null) return null;
        String t = text.replaceAll("\\s", "");
        if (t.length() == 0) return null;
        Matcher m = Pattern.compile("^(\\d{1,2})$").matcher(t);
        if (m.find()) {
            int v = safeInt(m.group(1));
            if (v < 1 || v > 20) return null;
            return new int[]{v, v + 1};
        }
        List<Integer> nums = cnNumbers(t);
        if (nums.isEmpty()) return null;
        int first = nums.get(0);
        int last = nums.get(nums.size() - 1);
        if (first < 1 || first > 20) return null;
        if (last < first) last = first;
        return new int[]{first, last};
    }

    /** 从"第一二节""第九十节"这类标签里抽出序号 */
    private static List<Integer> cnNumbers(String t) {
        List<Integer> out = new ArrayList<Integer>();
        String digits = "一二三四五六七八九十";
        String values = "123456789十";
        // 先处理阿拉伯数字
        if (t.matches(".*\\d.*") && !t.contains("第")) {
            Matcher m = Pattern.compile("\\d{1,2}").matcher(t);
            while (m.find()) {
                try {
                    out.add(Integer.parseInt(m.group()));
                } catch (Throwable ignored) {
                }
            }
            return out;
        }
        for (int i = 1; i < t.length(); i++) {
            char ch = t.charAt(i);
            int idx = "一二三四五六七八九十".indexOf(ch);
            if (idx < 0) continue;
            // "第十" 表示 10
            if (idx == 9) out.add(10);
            else out.add(idx + 1);
        }
        return out;
    }

    // ---------- 单元格 -> 课程块 ----------
    private static List<String> splitBlocks(String raw) {
        List<String> blocks = new ArrayList<String>();
        if (raw == null) return blocks;

        // 1) 先按 <div class="kbcontent"> 切
        List<int[]> divs = new ArrayList<int[]>();
        Matcher m = KBC_OPEN.matcher(raw);
        while (m.find()) divs.add(new int[]{m.start(), m.end()});
        List<String> divContents = new ArrayList<String>();
        for (int i = 0; i < divs.size(); i++) {
            int from = divs.get(i)[1];
            // 开标签可能还没结束（匹配停在 class="kbcontent" 上），要跳到 ">"
            int gt = raw.indexOf('>', from);
            if (gt < 0 || gt >= raw.length()) continue;
            from = gt + 1;
            int to = i + 1 < divs.size() ? divs.get(i + 1)[0] : raw.length();
            if (to > raw.length() || to <= from) continue;
            divContents.add(raw.substring(from, to));
        }
        if (divContents.isEmpty()) divContents.add(raw);

        // 同一格里常有两份：一份精简（无 title 标注）、一份带教师/教室 title 标注。
        // 有带标注的就只用带标注的，避免同一门课记两遍、节次还算错。
        boolean hasStructured = false;
        for (String d : divContents) {
            if (d.contains("title='教师'") || d.contains("title=\"教师\"")) {
                hasStructured = true;
                break;
            }
        }

        // 2) 每个 div 里按 "------" 分隔符切多门课
        for (String d : divContents) {
            if (hasStructured && !(d.contains("title='教师'") || d.contains("title=\"教师\""))) continue;
            String[] parts = DASH.split(d);
            for (String p : parts) {
                if (clean(p).length() > 0) blocks.add(p);
            }
        }
        return blocks;
    }

    /** 解析一门课；返回 null 表示这块不是课 */
    private static Course parseBlock(String block) {
        String raw = block;
        String name = fontByTitle(raw, "");
        String teacher = fontByTitle(raw, "教师");
        String room = fontByTitle(raw, "教室");
        String building = fontByTitle(raw, "教学楼");
        String weekText = fontByTitle(raw, "周次(节次)");

        Course c = new Course();
        c.raw = clean(raw);

        if (name.length() == 0) name = firstName(raw);
        if (name.length() == 0) {
            // 老模板：按行
            Course legacy = parseLegacyBlock(raw);
            return legacy;
        }
        c.name = name.length() > 40 ? name.substring(0, 40) : name;

        if (teacher.length() > 0) c.teacher = teacher;
        if (room.length() > 0) {
            String b = building.replace("【", "").replace("】", "").trim();
            if (b.length() > 0 && !room.contains(b)) {
                c.room = b + " " + room;
            } else {
                c.room = room;
            }
        }

        String meta = weekText.length() > 0 ? weekText : c.raw;
        c.weeks = parseWeeks(meta);
        int[] sect = parseSectionRange(meta);
        if (sect != null) {
            c.s1 = sect[0];
            c.s2 = sect[1];
        }

        // 没有 title 标注的老模板，退回按行识别教室/教师
        if (c.room.length() == 0 || c.teacher.length() == 0) {
            Course guess = parseLegacyBlock(raw);
            if (guess != null) {
                if (c.room.length() == 0) c.room = guess.room;
                if (c.teacher.length() == 0) c.teacher = guess.teacher;
                if (c.weeks.isEmpty()) c.weeks = guess.weeks;
                if (c.name.length() == 0) c.name = guess.name;
            }
        }
        if (c.name.length() == 0) return null;
        if (c.weeks.isEmpty()) c.weeks = parseWeeks(c.raw);
        return c;
    }

    /** 取指定 title 的 <font> 内容；title 为空表示取第一个"没有 title 且不隐藏"的 font */
    private static String fontByTitle(String raw, String title) {
        Matcher m = Pattern.compile("<font([^>]*)>([\\s\\S]*?)</font>", Pattern.CASE_INSENSITIVE).matcher(raw);
        while (m.find()) {
            String attrs = m.group(1) == null ? "" : m.group(1);
            String lower = attrs.toLowerCase();
            boolean hidden = lower.contains("display:none");
            boolean hasTitle = lower.contains("title=");

            if (title.length() == 0) {
                if (hasTitle || hidden) continue;
                String t = oneLine(clean(m.group(2)));
                if (t.length() > 0) return t;
            } else {
                if (!hasTitle) continue;
                Matcher tm = Pattern.compile("title\\s*=\\s*['\"]" + Pattern.quote(title) + "['\"]", Pattern.CASE_INSENSITIVE)
                        .matcher(attrs);
                if (!tm.find()) continue;
                String t = oneLine(clean(m.group(2)));
                if (t.length() > 0) return t;
            }
        }
        return "";
    }

    private static String firstName(String raw) {
        return fontByTitle(raw, "");
    }

    /** 兜底：标准正方模板的纯文本行解析 */
    private static Course parseLegacyBlock(String raw) {
        String text = clean(raw);
        if (text.length() == 0) return null;
        Course c = new Course();
        c.raw = text;
        c.weeks = parseWeeks(text);

        List<String> content = new ArrayList<String>();
        List<String> all = new ArrayList<String>();
        for (String s : text.split("\n")) {
            String t = s.trim();
            if (t.length() == 0) continue;
            all.add(t);
            String stripped = stripMeta(t);
            if (stripped.length() > 0) content.add(stripped);
        }
        if (content.isEmpty()) {
            c.name = all.isEmpty() ? "" : stripMeta(all.get(0));
            if (c.name.length() == 0 && !all.isEmpty()) c.name = all.get(0);
            return c;
        }
        if (content.size() == 1) {
            c.name = content.get(0);
            return c;
        }
        int roomIdx = -1;
        for (int i = content.size() - 1; i >= 1; i--) {
            if (isRoomLike(content.get(i))) {
                roomIdx = i;
                c.room = content.get(i);
                break;
            }
        }
        int teacherIdx = -1;
        for (int i = content.size() - 1; i >= 1; i--) {
            if (i == roomIdx) continue;
            if (isTeacherLike(content.get(i))) {
                teacherIdx = i;
                c.teacher = content.get(i);
                break;
            }
        }
        List<String> rest = new ArrayList<String>();
        for (int i = 0; i < content.size(); i++) {
            if (i == roomIdx || i == teacherIdx) continue;
            rest.add(content.get(i));
        }
        c.name = rest.isEmpty() ? content.get(0) : rest.get(0);
        if (c.name.length() > 40) c.name = c.name.substring(0, 40);
        return c;
    }

    // ---------- 周次 ----------
    public static List<Integer> parseWeeks(String text) {
        List<Integer> weeks = new ArrayList<Integer>();
        if (text == null || text.length() == 0) return weeks;

        boolean odd = text.contains("单周");
        boolean even = text.contains("双周");

        // 取"周"之前的表达式，例如 5-7,9-12(周)
        String expr = text;
        int idx = text.indexOf("周");
        if (idx > 0) expr = text.substring(0, idx);

        // 保留数字与分隔符
        expr = expr.replaceAll("[^0-9,，、\\-~－—至到]", " ");
        for (String token : expr.split("[,，、]")) {
            String t = token.trim();
            if (t.length() == 0) continue;
            Matcher range = Pattern.compile("(\\d{1,2})\\s*[-~－—至到]\\s*(\\d{1,2})").matcher(t);
            boolean matched = false;
            while (range.find()) {
                matched = true;
                int a = safeInt(range.group(1));
                int b = safeInt(range.group(2));
                if (a > b) {
                    int tmp = a;
                    a = b;
                    b = tmp;
                }
                for (int i = a; i <= b && i <= 30; i++) if (!weeks.contains(i)) weeks.add(i);
            }
            if (!matched) {
                Matcher single = Pattern.compile("(\\d{1,2})").matcher(t);
                while (single.find()) {
                    int v = safeInt(single.group());
                    if (v >= 1 && v <= 30 && !weeks.contains(v)) weeks.add(v);
                }
            }
        }

        if (odd || even) {
            List<Integer> f = new ArrayList<Integer>();
            for (Integer w : weeks) {
                boolean isOdd = (w.intValue() % 2 == 1);
                if (odd && !even && !isOdd) continue;
                if (even && !odd && isOdd) continue;
                f.add(w);
            }
            weeks = f;
        }
        if (weeks.isEmpty()) {
            for (int i = 1; i <= 20; i++) weeks.add(i);
        }
        return weeks;
    }

    /** 从 "[01-02节]" / "[01-02-03-04节]" 里取出节次范围 */
    private static int[] parseSectionRange(String text) {
        if (text == null) return null;
        Matcher m = SECT_BRACKET.matcher(text);
        if (!m.find()) return null;
        List<Integer> nums = new ArrayList<Integer>();
        Matcher n = Pattern.compile("\\d{1,2}").matcher(m.group(1));
        while (n.find()) {
            int v = safeInt(n.group());
            if (v >= 1 && v <= 20) nums.add(v);
        }
        if (nums.isEmpty()) return null;
        int min = nums.get(0), max = nums.get(0);
        for (Integer v : nums) {
            if (v < min) min = v;
            if (v > max) max = v;
        }
        return new int[]{min, max};
    }

    // ---------- 当前周次 ----------
    private static int parseCurrentWeek(String html) {
        Matcher sel = Pattern.compile("<select[^>]*(?:name|id)=\"([^\"]*(?:zc|week|zhou)[^\"]*)\"[^>]*>([\\s\\S]*?)</select>",
                Pattern.CASE_INSENSITIVE).matcher(html);
        while (sel.find()) {
            String body = sel.group(2);
            Matcher opt = Pattern.compile("<option[^>]*value=\"(\\d{1,2})\"[^>]*selected", Pattern.CASE_INSENSITIVE).matcher(body);
            if (opt.find()) return safeInt(opt.group(1));
            opt = Pattern.compile("<option[^>]*selected[^>]*value=\"(\\d{1,2})\"", Pattern.CASE_INSENSITIVE).matcher(body);
            if (opt.find()) return safeInt(opt.group(1));
        }
        Matcher m = Pattern.compile("当前.{0,6}第\\s*(\\d{1,2})\\s*周").matcher(html);
        if (m.find()) return safeInt(m.group(1));
        return 0;
    }

    // ---------- 文本工具 ----------
    private static boolean isNoise(String txt) {
        String t = txt.trim();
        if (t.length() == 0) return true;
        if (t.length() <= 2 && firstInt(t) > 0) return true;
        if (t.matches("星期[一二三四五六日]")) return true;
        if (t.endsWith("节") && t.length() <= 6) return true;
        if (t.contains("暂无") || t.equals("-")) return true;
        return false;
    }

    public static String clean(String s) {
        if (s == null) return "";
        String t = s;
        t = t.replaceAll("(?i)<br\\s*/?>", "\n");
        t = t.replaceAll("(?i)</(div|p|li|h\\d|td|tr|th)>", "\n");
        t = t.replaceAll("(?i)<(div|p|li|h\\d)[^>]*>", "\n");
        t = t.replaceAll("(?i)<[^>]+>", "");
        t = t.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
                .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
        t = t.replaceAll("[ \\t\\r\\f\\u00a0]+", " ");
        StringBuilder sb = new StringBuilder();
        boolean lastBlank = false;
        for (String line : t.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.length() == 0) {
                if (!lastBlank) sb.append('\n');
                lastBlank = true;
            } else {
                sb.append(trimmed).append('\n');
                lastBlank = false;
            }
        }
        return sb.toString().trim();
    }

    private static String oneLine(String s) {
        return s.replace('\n', ' ').replaceAll("\\s+", " ").trim();
    }

    private static String stripMeta(String s) {
        String t = s;
        t = t.replaceAll("[（(]?[\\d,，、\\-~－—至到\\s]*[)）]?\\s*周", " ");
        t = t.replaceAll("[\\[【][\\s\\d\\-~－]*(?:节)?[\\]】]", " ");
        t = t.replaceAll("第?\\s*\\d{1,2}(?:\\s*[,，\\-~－]\\s*\\d{1,2})?\\s*节", " ");
        t = t.replaceAll("\\s+", " ").trim();
        t = t.replaceAll("^(?:[-—~至到,，、周节*\\s])+", "").replaceAll("(?:[-—~至到,，、周节*\\s])+$", "");
        if (t.length() <= 1) return "";
        return t;
    }

    private static boolean isRoomLike(String s) {
        if (s.length() < 2) return false;
        if (s.contains("楼") || s.contains("室") || s.contains("馆") || s.contains("场")
                || s.contains("机房") || s.contains("中心") || s.contains("校区") || s.contains("实验")) return true;
        if (!s.matches(".*[\\dA-Za-z].*")) return false;
        return s.matches("^[\\u4e00-\\u9fa5A-Za-z]{0,4}\\d{1,4}([-－]\\d{1,4})?\\s*[室]?$")
                || s.matches("^[A-Za-z]{1,2}\\d{2,4}$");
    }

    private static boolean isTeacherLike(String s) {
        if (s.length() < 2 || s.length() > 16) return false;
        if (s.matches(".*[\\dA-Za-z].*")) return false;
        if (isRoomLike(s)) return false;
        if (s.contains("节") || s.contains("课")) return false;
        return s.matches("^[\\u4e00-\\u9fa5·]{2,6}([、,，/][\\u4e00-\\u9fa5·]{2,6})*$");
    }

    private static int intAttr(Pattern p, String attrs, int def) {
        Matcher m = p.matcher(attrs);
        if (m.find()) return safeInt(m.group(1), def);
        return def;
    }

    private static int safeInt(String s) {
        return safeInt(s, 0);
    }

    private static int safeInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static int firstInt(String s) {
        if (s == null) return 0;
        Matcher m = Pattern.compile("(\\d{1,2})").matcher(s);
        if (m.find()) return safeInt(m.group(1));
        return 0;
    }

    private static int count(String hay, String needle) {
        int n = 0, i = 0;
        while (true) {
            i = hay.indexOf(needle, i);
            if (i < 0) break;
            n++;
            i += needle.length();
        }
        return n;
    }
}

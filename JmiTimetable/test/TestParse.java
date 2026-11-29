import com.jmi.timetable.ScheduleParser;

import java.nio.file.Files;
import java.nio.file.Paths;

public class TestParse {
    public static void main(String[] args) throws Exception {
        String html = new String(Files.readAllBytes(Paths.get(args[0])), "UTF-8");
        ScheduleParser.Result r = ScheduleParser.parse(html);
        System.out.println("error=" + r.error + "  courses=" + r.courses.size());
        for (ScheduleParser.Course c : r.courses) {
            System.out.println(String.format("day=%d  节%d-%d  name=%-18s teacher=%-6s room=%-14s weeks=%s",
                    c.day, c.s1, c.s2, c.name, c.teacher, c.room, thin(c.weeks.toString())));
        }
    }

    static String thin(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "..." : s;
    }
}

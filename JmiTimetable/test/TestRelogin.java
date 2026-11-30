public class TestRelogin {
    public static void main(String[] a) throws Exception {
        String[] cases = {
            "{\"flag\":2,\"msgContent\":\"登录超时，请重新登录\"}",
            "{\"flag\":2,\"msgContent\":\"请重新登录\"}",
            "{\"flag\":1,\"msgContent\":\"ok\"}",
            "{\"flag1\":2,\"msgContent\":\"请先登录系统\"}",
            "<html><body>timetable here</body></html>"
        };
        for (String c : cases) {
            System.out.println("relogin=" + com.jmi.timetable.ZfClient.bodySaysRelogin(c)
                    + " | snippet=[" + com.jmi.timetable.ZfClient.snippet(c, 60) + "]");
        }
        // 真实课表页回归
        java.nio.file.Path p = java.nio.file.Paths.get(a[0]);
        String real = new String(java.nio.file.Files.readAllBytes(p), "UTF-8");
        System.out.println("real len=" + real.length()
                + " relogin=" + com.jmi.timetable.ZfClient.bodySaysRelogin(real)
                + " looksLogin=" + com.jmi.timetable.ZfClient.looksLikeLoginPage(real));
    }
}



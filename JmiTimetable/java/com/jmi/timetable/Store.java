package com.jmi.timetable;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.util.Base64;

import java.security.MessageDigest;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** 本地配置与课表缓存。密码用设备相关密钥做 AES 加密后再落盘。 */
public class Store {

    private static final String FILE = "jmi_timetable";
    private final SharedPreferences sp;
    private final String aesKeySeed;

    public Store(Context c) {
        sp = c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
        String id = "";
        try {
            id = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Throwable ignored) {
        }
        if (id == null) id = "";
        aesKeySeed = "jmi.timetable.v1." + id + "|" + c.getPackageName();
    }

    // ---------- 基础读写 ----------
    public String get(String k, String def) {
        return sp.getString(k, def);
    }

    public void put(String k, String v) {
        sp.edit().putString(k, v).apply();
    }

    public int getInt(String k, int def) {
        return sp.getInt(k, def);
    }

    public void putInt(String k, int v) {
        sp.edit().putInt(k, v).apply();
    }

    public boolean getBool(String k, boolean def) {
        return sp.getBoolean(k, def);
    }

    public void putBool(String k, boolean v) {
        sp.edit().putBoolean(k, v).apply();
    }

    public long getLong(String k, long def) {
        return sp.getLong(k, def);
    }

    public void putLong(String k, long v) {
        sp.edit().putLong(k, v).apply();
    }

    // ---------- 账号密码 ----------
    public String account() {
        return get("account", "");
    }

    public void setAccount(String a) {
        put("account", a == null ? "" : a.trim());
    }

    /** 加密保存密码；传空串表示不保存密码（只留 cookie 会话）。 */
    public void setPassword(String pwd) {
        if (pwd == null || pwd.length() == 0) {
            put("pwd", "");
            return;
        }
        try {
            byte[] key = sha256(aesKeySeed);
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            put("pwd", Base64.encodeToString(c.doFinal(pwd.getBytes("UTF-8")), Base64.NO_WRAP));
        } catch (Throwable t) {
            put("pwd", "");
        }
    }

    public String password() {
        String enc = get("pwd", "");
        if (enc.length() == 0) return "";
        try {
            byte[] key = sha256(aesKeySeed);
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            return new String(c.doFinal(Base64.decode(enc, Base64.NO_WRAP)), "UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    public boolean hasPassword() {
        return get("pwd", "").length() > 0;
    }

    private static byte[] sha256(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return md.digest(s.getBytes("UTF-8"));
    }

    // ---------- 课表 / 学期 ----------
    public String scheduleJson() {
        return get("schedule", "");
    }

    public void setScheduleJson(String json) {
        put("schedule", json == null ? "" : json);
    }

    public String termXn() {
        return get("xn", "");
    }

    public String termXq() {
        return get("xq", "");
    }

    public void setTerm(String xn, String xq) {
        put("xn", xn);
        put("xq", xq);
    }

    public String termLabel() {
        return get("termLabel", "");
    }

    public void setTermLabel(String s) {
        put("termLabel", s == null ? "" : s);
    }

    /** 开学第一周周一的日期 yyyy-MM-dd */
    public String week1() {
        return get("week1", "");
    }

    public void setWeek1(String d) {
        put("week1", d == null ? "" : d);
    }

    public long lastSync() {
        return getLong("lastSync", 0L);
    }

    public void setLastSync(long t) {
        putLong("lastSync", t);
    }

    public String userName() {
        return get("userName", "");
    }

    public void setUserName(String n) {
        put("userName", n == null ? "" : n);
    }

    public boolean autoSync() {
        return getBool("autoSync", true);
    }

    public void setAutoSync(boolean b) {
        putBool("autoSync", b);
    }

    public int remindBefore() {
        return getInt("remindBefore", 15);
    }

    public void setRemindBefore(int m) {
        putInt("remindBefore", m);
    }

    public boolean notifyChange() {
        return getBool("notifyChange", true);
    }

    public void setNotifyChange(boolean b) {
        putBool("notifyChange", b);
    }

    /** 最近一次课表内容的指纹，用来判断有没有调课 */
    public String scheduleHash() {
        return get("hash", "");
    }

    public void setScheduleHash(String h) {
        put("hash", h);
    }

    public boolean loggedOnce() {
        return getBool("loggedOnce", false);
    }

    public void setLoggedOnce(boolean b) {
        putBool("loggedOnce", b);
    }

    public void clearSession() {
        putBool("loggedOnce", false);
        put("hash", "");
    }
}

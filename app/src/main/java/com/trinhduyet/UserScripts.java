package com.trinhduyet;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Userscript kiểu Tampermonkey (mức cơ bản): đọc @name, @match, @include, @exclude.
 * Chạy sau khi trang tải xong. Có sẵn GM_addStyle, GM_log, GM_getValue, GM_setValue,
 * GM_deleteValue, GM_openInTab, unsafeWindow. Chưa hỗ trợ GM_xmlhttpRequest.
 */
final class UserScripts {

    static final class Script {
        String name;
        String code;
        boolean enabled = true;
        final ArrayList<String> includes = new ArrayList<>();
        final ArrayList<String> excludes = new ArrayList<>();
    }

    private static final Pattern META = Pattern.compile("^\\s*//\\s*@([\\w:-]+)\\s*(.*?)\\s*$");

    private static final String POLY =
            "var unsafeWindow=window;"
                    + "var GM_info={script:{}};"
                    + "var GM_addStyle=function(c){var s=document.createElement('style');"
                    + "s.textContent=c;(document.head||document.documentElement).appendChild(s);return s;};"
                    + "var GM_log=function(){console.log.apply(console,arguments);};"
                    + "var GM_getValue=function(k,d){try{var v=localStorage.getItem('__gm_'+k);"
                    + "return v===null?d:JSON.parse(v);}catch(e){return d;}};"
                    + "var GM_setValue=function(k,v){try{localStorage.setItem('__gm_'+k,JSON.stringify(v));}catch(e){}};"
                    + "var GM_deleteValue=function(k){try{localStorage.removeItem('__gm_'+k);}catch(e){}};"
                    + "var GM_openInTab=function(u){window.open(u);};";

    private final File file;
    private final ArrayList<Script> list = new ArrayList<>();

    UserScripts(File dir) {
        file = new File(dir, "userscripts.json");
        load();
    }

    int size() {
        return list.size();
    }

    Script get(int i) {
        return list.get(i);
    }

    /** Thêm script từ mã nguồn, trả về tên script. */
    String add(String code) {
        Script s = parse(code, "Script " + (list.size() + 1));
        list.add(s);
        save();
        return s.name;
    }

    void remove(int i) {
        list.remove(i);
        save();
    }

    void setEnabled(int i, boolean on) {
        list.get(i).enabled = on;
        save();
    }

    /** Mã JS gộp của các script đang bật và khớp địa chỉ; null nếu không có script nào. */
    String buildInjection(String url) {
        StringBuilder sb = null;
        for (Script s : list) {
            if (!s.enabled || !matches(s, url)) continue;
            if (sb == null) sb = new StringBuilder();
            sb.append("(function(){try{").append(POLY).append('\n')
                    .append(s.code)
                    .append("\n}catch(e){console.error('[userscript] '+e);}})();\n");
        }
        return sb == null ? null : sb.toString();
    }

    // ------------------------------------------------------------------ phân tích

    private static Script parse(String code, String defName) {
        Script s = new Script();
        s.code = code;
        s.name = defName;
        boolean inHeader = false;
        for (String line : code.split("\\r?\\n")) {
            if (line.contains("==UserScript==")) {
                inHeader = true;
                continue;
            }
            if (line.contains("==/UserScript==")) break;
            if (!inHeader) continue;
            Matcher m = META.matcher(line);
            if (!m.matches()) continue;
            String k = m.group(1);
            String v = m.group(2);
            if (k.equals("name") && !v.isEmpty()) {
                s.name = v;
            } else if (k.equals("match") || k.equals("include")) {
                s.includes.add(v);
            } else if (k.equals("exclude") || k.equals("exclude-match")) {
                s.excludes.add(v);
            }
        }
        return s;
    }

    private static boolean matches(Script s, String url) {
        for (String ex : s.excludes) {
            if (globMatch(ex, url)) return false;
        }
        if (s.includes.isEmpty()) return true;
        for (String inc : s.includes) {
            if (globMatch(inc, url)) return true;
        }
        return false;
    }

    private static boolean globMatch(String pat, String url) {
        try {
            Pattern p;
            if (pat.length() > 2 && pat.startsWith("/") && pat.endsWith("/")) {
                p = Pattern.compile(pat.substring(1, pat.length() - 1));
            } else {
                p = Pattern.compile(globToRegex(pat), Pattern.CASE_INSENSITIVE);
            }
            return p.matcher(url).matches();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String globToRegex(String pat) {
        if (pat.equals("*") || pat.equals("<all_urls>")) return ".*";
        StringBuilder sb = new StringBuilder();
        String rest = pat;
        if (rest.startsWith("*://")) {
            sb.append("https?://");
            rest = rest.substring(4);
            if (rest.startsWith("*.")) {
                sb.append("(?:[^/]*\\.)?");
                rest = rest.substring(2);
            }
        }
        for (int i = 0; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == '*') {
                sb.append(".*");
            } else {
                if ("\\.[]{}()+-^$|?".indexOf(c) >= 0) sb.append('\\');
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ lưu trữ

    private void load() {
        if (!file.exists()) return;
        try {
            String json = readAll(file);
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                Script s = parse(o.getString("code"), o.optString("name", "Script"));
                s.enabled = o.optBoolean("enabled", true);
                list.add(s);
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private void save() {
        try {
            JSONArray arr = new JSONArray();
            for (Script s : list) {
                JSONObject o = new JSONObject();
                o.put("name", s.name);
                o.put("enabled", s.enabled);
                o.put("code", s.code);
                arr.put(o);
            }
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(arr.toString().getBytes("UTF-8"));
            }
        } catch (IOException | JSONException ignored) {
        }
    }

    private static String readAll(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        }
    }
}

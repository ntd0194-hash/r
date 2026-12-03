package com.trinhduyet;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Iterator;

/** Lịch sử duyệt web lưu trong 1 file văn bản nhỏ, tối đa MAX mục, mới nhất ở đầu. */
final class History {

    static final class Entry {
        long time;
        String url;
        String title;
    }

    private static final int MAX = 300;

    private final File file;
    private final ArrayList<Entry> list = new ArrayList<>();

    History(File dir) {
        file = new File(dir, "history.txt");
        load();
    }

    void add(String url, String title) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) return;
        String t = title == null ? "" : title.replace('\t', ' ').replace('\n', ' ')
                .replace('\r', ' ').trim();
        // Mỗi địa chỉ chỉ giữ 1 mục (mới nhất)
        for (Iterator<Entry> it = list.iterator(); it.hasNext(); ) {
            if (it.next().url.equals(url)) it.remove();
        }
        Entry e = new Entry();
        e.time = System.currentTimeMillis();
        e.url = url;
        e.title = t;
        list.add(0, e);
        while (list.size() > MAX) list.remove(list.size() - 1);
        save();
    }

    ArrayList<Entry> snapshot() {
        return new ArrayList<>(list);
    }

    void clear() {
        list.clear();
        save();
    }

    private void load() {
        if (!file.exists()) return;
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", 3);
                if (p.length < 2) continue;
                Entry e = new Entry();
                try {
                    e.time = Long.parseLong(p[0]);
                } catch (NumberFormatException ex) {
                    continue;
                }
                e.url = p[1];
                e.title = p.length > 2 ? p[2] : "";
                list.add(e);
            }
        } catch (IOException ignored) {
        }
    }

    private void save() {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file), "UTF-8")) {
            for (Entry e : list) {
                w.write(e.time + "\t" + e.url + "\t" + e.title + "\n");
            }
        } catch (IOException ignored) {
        }
    }
}

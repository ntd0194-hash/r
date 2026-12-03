package com.trinhduyet;

import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Phát hiện video dài (>= 5 phút) của một tab. Hai nguồn thông tin:
 * 1) Bắt các yêu cầu mạng .m3u8/.mp4/... (kể cả bên trong iframe), rồi đo độ dài:
 *    HLS: cộng các dòng #EXTINF; file thường: MediaMetadataRetriever.
 * 2) Script trong trang báo về thẻ video có duration > 300 giây (hint).
 * Mỗi tab có một đối tượng riêng. Đối tượng được gọi từ nhiều luồng nên mọi hàm đều synchronized.
 */
final class VideoSniffer {

    static final long MIN_MS = 5 * 60 * 1000L;
    private static final int MAX_CANDIDATES = 8;
    private static final int MAX_PLAYLIST_BYTES = 1500000;

    /** Một nguồn video có thể đưa cho trình phát. */
    static final class Source {
        final String url;
        final String referer;
        final boolean hls;
        volatile long durationMs = -1; // -1: chưa biết / không đo được
        volatile long posMs;           // vị trí đang xem trong trang (nếu biết)

        Source(String url, String referer, boolean hls) {
            this.url = url;
            this.referer = referer;
            this.hls = hls;
        }
    }

    interface Listener {
        /** Gọi trên luồng giao diện khi kết quả phát hiện thay đổi. */
        void onChanged();
    }

    // Tối đa 1 luồng mỗi loại, tự tắt sau 10 giây rảnh để đỡ tốn RAM.
    private static final ThreadPoolExecutor HLS_EXEC = newExec();
    private static final ThreadPoolExecutor FILE_EXEC = newExec();

    private static ThreadPoolExecutor newExec() {
        ThreadPoolExecutor e = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(), new java.util.concurrent.ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "video-probe");
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY);
                return t;
            }
        });
        return e;
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Listener listener;
    private final ArrayList<Source> list = new ArrayList<>();
    private final HashSet<String> seen = new HashSet<>();
    private volatile int generation;
    private boolean hintLong;
    private long hintPosMs;

    VideoSniffer(Listener listener) {
        this.listener = listener;
    }

    /** Gọi khi tab bắt đầu mở trang mới. */
    synchronized void reset() {
        generation++;
        list.clear();
        seen.clear();
        hintLong = false;
        hintPosMs = 0;
    }

    // ----------------------------------------------------------------- bắt yêu cầu mạng

    /** Gọi từ luồng mạng của WebView (shouldInterceptRequest). Phải nhanh. */
    void onRequest(String url, String path, String referer, String ua) {
        if (url == null || path == null) return;
        String p = path.toLowerCase(Locale.ROOT);
        boolean hls = p.endsWith(".m3u8");
        if (!hls && !(p.endsWith(".mp4") || p.endsWith(".webm") || p.endsWith(".m4v")
                || p.endsWith(".mov") || p.endsWith(".mkv") || p.endsWith(".3gp"))) {
            return;
        }
        final Source s;
        final int gen;
        synchronized (this) {
            if (list.size() >= MAX_CANDIDATES || !seen.add(url)) return;
            s = new Source(url, referer == null ? "" : referer, hls);
            list.add(s);
            gen = generation;
        }
        probe(s, gen, ua);
    }

    private void probe(final Source s, final int gen, final String ua) {
        Runnable job = new Runnable() {
            @Override
            public void run() {
                if (gen != generation) return;
                long d;
                try {
                    d = s.hls ? probeHls(s, ua) : probeFile(s, ua);
                } catch (Throwable e) {
                    d = -1;
                }
                s.durationMs = d;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen == generation) listener.onChanged();
                    }
                });
            }
        };
        (s.hls ? HLS_EXEC : FILE_EXEC).execute(job);
    }

    // ----------------------------------------------------------------- hint từ trang

    /** Script trong trang báo có thẻ video dài. Gọi trên luồng giao diện. */
    void hint(double durSec, String src, double posSec, String pageUrl) {
        if (!(durSec * 1000 >= MIN_MS)) return;
        synchronized (this) {
            hintLong = true;
            hintPosMs = (long) (posSec * 1000);
            if (src != null && (src.startsWith("http://") || src.startsWith("https://"))) {
                Source found = null;
                for (Source s : list) {
                    if (s.url.equals(src)) {
                        found = s;
                        break;
                    }
                }
                if (found == null && list.size() < MAX_CANDIDATES + 4) {
                    found = new Source(src, pageUrl == null ? "" : pageUrl,
                            src.toLowerCase(Locale.ROOT).contains(".m3u8"));
                    list.add(found);
                    seen.add(src);
                }
                if (found != null) {
                    found.durationMs = (long) (durSec * 1000);
                    found.posMs = hintPosMs;
                }
            }
        }
        listener.onChanged();
    }

    // ----------------------------------------------------------------- kết quả

    /** Nguồn video dài tốt nhất, hoặc null nếu chưa phát hiện. */
    synchronized Source best() {
        Source b = null;
        for (Source s : list) {
            if (s.durationMs >= MIN_MS && (b == null || s.durationMs > b.durationMs)) b = s;
        }
        if (b == null && hintLong) {
            // Video dài chạy bằng blob (MSE): không phát trực tiếp được, dùng link mạng
            // mới nhất không đo được độ dài (thường là playlist HLS mà trang đang tải).
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).durationMs < 0) return list.get(i);
            }
        }
        return b;
    }

    /** Nguồn mới nhất bắt được, kể cả video ngắn (dùng cho mục menu mở thủ công). */
    synchronized Source latest() {
        Source b = best();
        if (b != null) return b;
        return list.isEmpty() ? null : list.get(list.size() - 1);
    }

    synchronized long hintPos() {
        return hintPosMs;
    }

    // ----------------------------------------------------------------- đo độ dài

    private static long probeHls(Source s, String ua) throws Exception {
        String text = httpGet(s.url, s.referer, ua);
        if (text == null) return -1;
        if (text.contains("#EXT-X-STREAM-INF")) {
            String variant = firstVariant(text);
            if (variant == null) return -1;
            String abs = new URL(new URL(s.url), variant).toString();
            text = httpGet(abs, s.referer, ua);
            if (text == null) return -1;
        }
        double total = 0;
        for (String line : text.split("\n")) {
            line = line.trim();
            if (!line.startsWith("#EXTINF:")) continue;
            String v = line.substring(8);
            int c = v.indexOf(',');
            if (c >= 0) v = v.substring(0, c);
            try {
                total += Double.parseDouble(v.trim());
            } catch (NumberFormatException ignored) {
                // bỏ qua dòng lỗi
            }
        }
        return total > 0 ? (long) (total * 1000) : -1;
    }

    private static String firstVariant(String master) {
        String[] lines = master.split("\n");
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().startsWith("#EXT-X-STREAM-INF")) {
                for (int j = i + 1; j < lines.length; j++) {
                    String l = lines[j].trim();
                    if (!l.isEmpty() && !l.startsWith("#")) return l;
                }
            }
        }
        return null;
    }

    private static long probeFile(Source s, String ua) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(s.url, headers(s.url, s.referer, ua));
            String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d == null ? -1 : Long.parseLong(d);
        } catch (Exception e) {
            return -1;
        } finally {
            try {
                r.release();
            } catch (Exception ignored) {
                // không cần xử lý
            }
        }
    }

    static HashMap<String, String> headers(String url, String referer, String ua) {
        HashMap<String, String> h = new HashMap<>();
        if (ua != null && !ua.isEmpty()) h.put("User-Agent", ua);
        if (referer != null && !referer.isEmpty()) h.put("Referer", referer);
        try {
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null && !cookie.isEmpty()) h.put("Cookie", cookie);
        } catch (Throwable ignored) {
            // CookieManager chưa sẵn sàng
        }
        return h;
    }

    /** Tải một playlist nhỏ, tự theo chuyển hướng (kể cả http -> https). */
    private static String httpGet(String url, String referer, String ua) throws Exception {
        String cur = url;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            try {
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setInstanceFollowRedirects(false);
                for (java.util.Map.Entry<String, String> e : headers(cur, referer, ua).entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
                int code = c.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null) return null;
                    cur = new URL(new URL(cur), loc).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                InputStream in = c.getInputStream();
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > MAX_PLAYLIST_BYTES) break;
                }
                in.close();
                return bo.toString("UTF-8");
            } finally {
                c.disconnect();
            }
        }
        return null;
    }
}

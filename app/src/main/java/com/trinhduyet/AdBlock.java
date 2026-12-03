package com.trinhduyet;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chặn quảng cáo theo tên miền: chặn cả tên miền con.
 * Danh sách có sẵn là bộ cơ bản; người dùng thêm tên miền riêng được (lưu vào file).
 */
final class AdBlock {

    private static final String[] BUILTIN = {
            // Google / DoubleClick
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adservice.google.com", "googletagservices.com", "2mdn.net",
            "google-analytics.com", "admob.com",
            // Sàn quảng cáo lớn
            "adnxs.com", "appnexus.com", "adsrvr.org", "advertising.com", "adform.net",
            "amazon-adsystem.com", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
            "revcontent.com", "mgid.com", "adskeeper.com", "rubiconproject.com",
            "pubmatic.com", "openx.net", "casalemedia.com", "smartadserver.com",
            "moatads.com", "adsafeprotected.com", "serving-sys.com", "yieldmo.com",
            "teads.tv", "33across.com", "sharethrough.com", "indexww.com",
            "contextweb.com", "lijit.com", "sovrn.com", "media.net", "bidswitch.net",
            "rlcdn.com", "demdex.net", "krxd.net", "everesttech.net", "adroll.com",
            "adblade.com", "adtelligent.com", "admixer.net", "adition.com",
            "ads.yahoo.com", "adtech.com", "bat.bing.com", "ads-twitter.com",
            "applovin.com", "adcolony.com", "unityads.unity3d.com",
            // Mạng popup / popunder / push hay gặp ở web phim
            "popads.net", "popcash.net", "propellerads.com", "propellerclick.com",
            "onclickads.net", "onclkds.com", "adsterra.com", "exoclick.com",
            "exosrv.com", "exdynsrv.com", "juicyads.com", "trafficjunky.net",
            "trafficfactory.biz", "clickadu.com", "hilltopads.net", "hilltopads.com",
            "adcash.com", "ad-maven.com", "admaven.com", "popunder.net", "richads.com",
            "monetag.com", "yllix.com", "bidvertiser.com", "ero-advertising.com",
            "tsyndicate.com", "adtng.com",
            // Theo dõi / thống kê
            "scorecardresearch.com", "quantserve.com", "hotjar.com", "mouseflow.com",
            "clarity.ms", "mc.yandex.ru", "an.yandex.ru", "histats.com"
    };

    private final Set<String> builtin = ConcurrentHashMap.newKeySet();
    private final Set<String> custom = ConcurrentHashMap.newKeySet();
    private final File file;

    AdBlock(File dir) {
        file = new File(dir, "blocklist.txt");
        builtin.addAll(Arrays.asList(BUILTIN));
        load();
    }

    /** Gọi được từ luồng nền (shouldInterceptRequest). */
    boolean isBlocked(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        while (true) {
            if (builtin.contains(h) || custom.contains(h)) return true;
            int dot = h.indexOf('.');
            if (dot < 0) return false;
            h = h.substring(dot + 1);
        }
    }

    /** Trả về true nếu thêm được. */
    boolean addCustom(String raw) {
        String h = normalize(raw);
        if (h == null) return false;
        custom.add(h);
        save();
        return true;
    }

    private static String normalize(String raw) {
        if (raw == null) return null;
        String h = raw.trim().toLowerCase(Locale.ROOT);
        int i = h.indexOf("://");
        if (i >= 0) h = h.substring(i + 3);
        int s = h.indexOf('/');
        if (s >= 0) h = h.substring(0, s);
        int c = h.indexOf(':');
        if (c >= 0) h = h.substring(0, c);
        if (h.startsWith("*.")) h = h.substring(2);
        if (h.startsWith("www.")) h = h.substring(4);
        if (h.isEmpty() || h.indexOf('.') < 0 || h.indexOf(' ') >= 0) return null;
        return h;
    }

    private void load() {
        if (!file.exists()) return;
        try (BufferedReader r = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), "UTF-8"))) {
            String line;
            while ((line = r.readLine()) != null) {
                String h = normalize(line);
                if (h != null) custom.add(h);
            }
        } catch (IOException ignored) {
        }
    }

    private void save() {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(file), "UTF-8")) {
            for (String h : custom) {
                w.write(h);
                w.write('\n');
            }
        } catch (IOException ignored) {
        }
    }
}

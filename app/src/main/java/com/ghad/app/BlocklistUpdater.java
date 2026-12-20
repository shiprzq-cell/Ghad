package com.ghad.app;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * One-tap / weekly blocklist refresh. Downloads the same reputable open
 * sources the app bundles (HaGeZi NSFW + StevenBlack porn hosts), merges and
 * normalizes them on-device, then swaps them in. Only the blocklist URLs are
 * fetched — no user data ever leaves the phone.
 */
public final class BlocklistUpdater {

    private static final String TAG = "GhadBlocklistUpdate";
    private static final String SRC_HAGEZI =
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard/nsfw-onlydomains.txt";
    private static final String SRC_STEVENBLACK =
            "https://raw.githubusercontent.com/StevenBlack/hosts/master/alternates/porn-only/hosts";
    private static final long WEEK_MS = 7L * 24 * 60 * 60 * 1000;

    public interface Callback {
        void onResult(boolean ok, String message);
    }

    private static final Executor EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ghad-blocklist-update");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean running;

    private BlocklistUpdater() {
    }

    public static boolean isRunning() {
        return running;
    }

    /** Refresh now (background). Callback fires on the worker thread. */
    public static void updateAsync(Context context, Callback callback) {
        Context app = context.getApplicationContext();
        if (running) {
            if (callback != null) {
                callback.onResult(false, "Update already running");
            }
            return;
        }
        running = true;
        EXEC.execute(() -> {
            boolean ok = false;
            String message = "Update failed";
            try {
                HashSet<String> set = new HashSet<>(1 << 17);
                int n1 = mergeFrom(SRC_HAGEZI, set, false);
                int n2 = mergeFrom(SRC_STEVENBLACK, set, true);
                if (n1 < 1000) {
                    throw new IllegalStateException("primary source too small: " + n1);
                }
                // Persist sorted, one domain per line.
                StringBuilder sb = new StringBuilder(set.size() * 20);
                java.util.List<String> sorted = new java.util.ArrayList<>(set);
                java.util.Collections.sort(sorted);
                for (String d : sorted) {
                    sb.append(d).append('\n');
                }
                try (FileOutputStream fos = new FileOutputStream(Blocklist.downloadedFile(app))) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                Prefs.setBlocklistUpdated(app, System.currentTimeMillis());
                Blocklist.reload(app);
                ok = true;
                message = "Updated: " + sorted.size() + " domains";
                Log.i(TAG, message + " (hagezi=" + n1 + ", stevenblack=" + n2 + ")");
            } catch (Exception e) {
                Log.w(TAG, "update failed", e);
                message = "Update failed: " + e.getMessage();
            } finally {
                running = false;
            }
            if (callback != null) {
                callback.onResult(ok, message);
            }
        });
    }

    /** Called when the filter starts: refresh at most once a week if enabled. */
    public static void autoWeeklyIfNeeded(Context context) {
        Context app = context.getApplicationContext();
        if (!Prefs.isAutoWeekly(app)) {
            return;
        }
        long last = Prefs.getBlocklistUpdated(app);
        if (System.currentTimeMillis() - last < WEEK_MS) {
            return;
        }
        updateAsync(app, null);
    }

    /** Downloads one source and merges normalized domains. Returns count added/seen. */
    private static int mergeFrom(String url, HashSet<String> out, boolean hostsFormat) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code != 200) {
            throw new IllegalStateException("HTTP " + code + " for " + url);
        }
        int count = 0;
        try (InputStream in = conn.getInputStream();
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String d = normalize(line, hostsFormat);
                if (d != null) {
                    out.add(d);
                    count++;
                }
            }
        } finally {
            conn.disconnect();
        }
        return count;
    }

    /** Port of the build-time normalizer: one plain domain or null. */
    static String normalize(String line, boolean hostsFormat) {
        if (line == null) {
            return null;
        }
        String s = line.trim();
        if (s.isEmpty() || s.charAt(0) == '#' || s.charAt(0) == '!') {
            return null;
        }
        if (s.charAt(0) == '@') {
            return null; // allowlist rule
        }
        if (hostsFormat) {
            String[] parts = s.split("\\s+");
            if (parts.length >= 2 && isIpv4(parts[0])) {
                s = parts[1];
            } else {
                return null;
            }
        }
        s = s.toLowerCase(Locale.US);
        if (s.startsWith("||")) {
            s = s.substring(2);
        }
        int cut = s.length();
        for (char c : new char[]{'^', '/', '$'}) {
            int i = s.indexOf(c);
            if (i >= 0 && i < cut) {
                cut = i;
            }
        }
        s = s.substring(0, cut);
        while (s.startsWith("*") || s.startsWith(".")) {
            s = s.substring(1);
        }
        if (s.isEmpty() || s.length() > 253 || s.indexOf(' ') >= 0) {
            return null;
        }
        if (s.indexOf('.') < 0) {
            return null;
        }
        if (isIpv4(s)) {
            return null;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.';
            if (!ok) {
                return null;
            }
        }
        if (s.startsWith(".") || s.endsWith(".") || s.contains("..")) {
            return null;
        }
        if (s.equals("localhost") || s.equals("local") || s.equals("broadcasthost")) {
            return null;
        }
        return s;
    }

    private static boolean isIpv4(String s) {
        String[] p = s.split("\\.");
        if (p.length != 4) {
            return false;
        }
        for (String x : p) {
            if (x.isEmpty() || x.length() > 3) {
                return false;
            }
            for (int i = 0; i < x.length(); i++) {
                if (x.charAt(i) < '0' || x.charAt(i) > '9') {
                    return false;
                }
            }
            int v = Integer.parseInt(x);
            if (v > 255) {
                return false;
            }
        }
        return true;
    }
}

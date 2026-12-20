package com.ghad.app;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;

/**
 * On-device adult-domain blocklist with three layers:
 *  1. allow list (user whitelist — always wins),
 *  2. custom block list (user-added domains),
 *  3. base list (bundled assets, replaced by a downloaded copy when newer).
 * Matching covers the exact domain and every subdomain of a listed domain.
 */
public final class Blocklist {

    private static final String TAG = "GhadBlocklist";
    private static volatile HashSet<String> base;
    private static volatile HashSet<String> customBlock;
    private static volatile HashSet<String> allow;

    private Blocklist() {
    }

    static File downloadedFile(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "blocklist.txt");
    }

    static File customBlockFile(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "custom_block.txt");
    }

    static File customAllowFile(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "custom_allow.txt");
    }

    /** (Re)loads all three layers from disk/assets. Cheap enough to call after edits. */
    public static void reload(Context context) {
        Context app = context.getApplicationContext();
        InputStream baseIn;
        try {
            baseIn = preferDownloaded(app) ? new FileInputStream(downloadedFile(app)) : openAsset(app);
        } catch (Exception e) {
            Log.w(TAG, "downloaded list unreadable, using bundled", e);
            baseIn = openAsset(app);
        }
        base = loadSet(baseIn);
        customBlock = loadSet(openFileIfExists(customBlockFile(app)));
        allow = loadSet(openFileIfExists(customAllowFile(app)));
        Log.i(TAG, "loaded base=" + size(base) + " custom=" + size(customBlock)
                + " allow=" + size(allow));
    }

    static void load(Context context) {
        if (base == null) {
            synchronized (Blocklist.class) {
                if (base == null) {
                    reload(context);
                }
            }
        }
    }

    private static boolean preferDownloaded(Context app) {
        File f = downloadedFile(app);
        return f.exists() && f.length() > 1000;
    }

    private static InputStream openAsset(Context app) {
        try {
            return app.getAssets().open("blocklist.txt");
        } catch (Exception e) {
            Log.e(TAG, "failed to open bundled blocklist", e);
            return new InputStream() {
                @Override
                public int read() {
                    return -1;
                }
            };
        }
    }

    private static InputStream openFileIfExists(File f) {
        try {
            if (f.exists()) {
                return new FileInputStream(f);
            }
        } catch (Exception ignored) {
        }
        return new InputStream() {
            @Override
            public int read() {
                return -1;
            }
        };
    }

    private static HashSet<String> loadSet(InputStream in) {
        HashSet<String> set = new HashSet<>(1 << 16);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                set.add(line.trim());
            }
        } catch (Exception e) {
            Log.e(TAG, "blocklist read failed", e);
        }
        return set;
    }

    private static int size(HashSet<String> s) {
        return s == null ? 0 : s.size();
    }

    public static boolean isBlocked(String host) {
        String h = normalizeHost(host);
        if (h == null) {
            return false;
        }
        HashSet<String> a = allow;
        if (a != null && matchSuffix(a, h)) {
            return false; // user whitelist wins
        }
        HashSet<String> cb = customBlock;
        if (cb != null && matchSuffix(cb, h)) {
            return true;
        }
        HashSet<String> b = base;
        return b != null && matchSuffix(b, h);
    }

    /** True when the host itself (or a parent domain) is in the set. */
    private static boolean matchSuffix(HashSet<String> set, String h) {
        if (set.isEmpty()) {
            return false;
        }
        int idx = 0;
        while (idx < h.length()) {
            if (set.contains(h.substring(idx))) {
                return true;
            }
            int dot = h.indexOf('.', idx);
            if (dot < 0) {
                break;
            }
            idx = dot + 1;
        }
        return false;
    }

    private static String normalizeHost(String host) {
        if (host == null || host.isEmpty()) {
            return null;
        }
        String h = host.toLowerCase(Locale.US);
        if (h.charAt(h.length() - 1) == '.') {
            h = h.substring(0, h.length() - 1);
        }
        return h.isEmpty() ? null : h;
    }

    public static int baseSize() {
        return size(base);
    }

    /** Reads a custom list file as lines (used by the editor screen). */
    public static String readCustom(Context c, boolean allowList) {
        File f = allowList ? customAllowFile(c) : customBlockFile(c);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    /** Writes a custom list file (one domain per line) and reloads. */
    public static void writeCustom(Context c, boolean allowList, String text) {
        File f = allowList ? customAllowFile(c) : customBlockFile(c);
        StringBuilder out = new StringBuilder();
        if (text != null) {
            for (String raw : text.split("\n")) {
                String line = raw.trim().toLowerCase(Locale.US);
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                // keep only plausible domain tokens
                line = line.replace("*.", "").replace("||", "").split("\\^")[0].split("/")[0];
                if (line.indexOf(' ') >= 0 || line.indexOf('\t') >= 0) {
                    continue;
                }
                out.append(line).append('\n');
            }
        }
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.e(TAG, "writing custom list failed", e);
        }
        reload(c);
    }
}

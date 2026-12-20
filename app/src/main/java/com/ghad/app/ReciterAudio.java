package com.ghad.app;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Optional extra reciters for Surah Al-Isra (17:32). The default reciter is
 * bundled (extracted from the reference video); alternatives are fetched once
 * from everyayah.com (a long-standing public recitation archive) and cached
 * on-device. If a download is unavailable, playback falls back to the default.
 */
final class ReciterAudio {

    private static final String TAG = "GhadReciter";
    private static final Executor EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ghad-reciter-dl");
        t.setDaemon(true);
        return t;
    });

    /** Ayah 17:32 global number = 2061 (2029 preceding ayahs + 32). */
    private static final String AYAH = "017032.mp3";

    private static final String[][] SOURCES = {
            {"alafasy", "https://everyayah.com/data/Alafasy_128kbps/" + AYAH},
            {"husary", "https://everyayah.com/data/Husary_128kbps/" + AYAH},
    };

    private ReciterAudio() {
    }

    static File file(Context c, String key) {
        File dir = new File(c.getApplicationContext().getFilesDir(), "audio");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, key + ".mp3");
    }

    static boolean isDownloaded(Context c, String key) {
        return !"default".equals(key) && file(c, key).exists();
    }

    /** Downloads the given reciter in the background (idempotent). */
    static void download(Context c, String key, Runnable onDone) {
        Context app = c.getApplicationContext();
        EXEC.execute(() -> {
            try {
                File f = file(app, key);
                if (f.exists() && f.length() > 1000) {
                    if (onDone != null) {
                        onDone.run();
                    }
                    return;
                }
                String url = null;
                for (String[] s : SOURCES) {
                    if (s[0].equals(key)) {
                        url = s[1];
                        break;
                    }
                }
                if (url == null) {
                    return;
                }
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                File tmp = new File(f.getParentFile(), key + ".tmp");
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                } finally {
                    conn.disconnect();
                }
                if (tmp.length() > 1000 && !tmp.renameTo(f)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
                Log.i(TAG, "downloaded reciter " + key + " -> " + f.length() + " bytes");
            } catch (Exception e) {
                Log.w(TAG, "reciter download failed: " + key, e);
            } finally {
                if (onDone != null) {
                    onDone.run();
                }
            }
        });
    }
}

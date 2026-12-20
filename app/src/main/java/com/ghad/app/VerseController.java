package com.ghad.app;

import android.animation.TimeInterpolator;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;

import java.io.File;

/**
 * Drives the reminder screen: plays the bundled Surah Al-Isra (17:32)
 * recitation (or runs silently in discreet mode) and animates the three
 * verse lines with slow, staggered rises — Arabic first, English following —
 * then a soft fade as the next line takes its place. One quiet "Return"
 * control fades in after a moment.
 */
final class VerseController {

    private static final int FADE_IN_MS = 1400;
    private static final int FADE_OUT_MS = 1150;
    private static final int EN_STAGGER_MS = 450;
    private static final long CLOSE_DELAY_MS = 1600;
    private static final float CLOSE_ALPHA = 0.4f;
    private static final long FALLBACK_DURATION_MS = 13500;
    private static final long PREPARE_SAFETY_MS = 4000;
    private static final long VOLUME_REASSERT_MS = 800;
    private static final TimeInterpolator DECELERATE = new DecelerateInterpolator(1.6f);
    private static final TimeInterpolator ACCELERATE = new AccelerateInterpolator(1.2f);

    private final View root;
    private final View[] arabic = new View[3];
    private final View[] english = new View[3];
    private final View closeBtn;
    private final Runnable onClose;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float risePx;
    private MediaPlayer player;
    private AudioManager audio;
    private int savedVolume = -1;
    private boolean released;
    private boolean scheduled;
    private boolean closing;

    /** Keeps music volume at maximum for as long as the reminder is on screen. */
    private final Runnable volumeTick = new Runnable() {
        @Override
        public void run() {
            if (released || audio == null) {
                return;
            }
            try {
                int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) != max) {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, max, 0);
                }
            } catch (Exception ignored) {
            }
            handler.postDelayed(this, VOLUME_REASSERT_MS);
        }
    };

    private VerseController(Context context, View root, Runnable onClose) {
        this.root = root;
        arabic[0] = root.findViewById(R.id.verse_ar_1);
        arabic[1] = root.findViewById(R.id.verse_ar_2);
        arabic[2] = root.findViewById(R.id.verse_ar_3);
        english[0] = root.findViewById(R.id.verse_en_1);
        english[1] = root.findViewById(R.id.verse_en_2);
        english[2] = root.findViewById(R.id.verse_en_3);
        closeBtn = root.findViewById(R.id.close_verse);
        this.onClose = onClose;
        risePx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 14f,
                context.getResources().getDisplayMetrics());

        for (int i = 0; i < 3; i++) {
            reset(arabic[i]);
            reset(english[i]);
        }
        if (closeBtn != null) {
            closeBtn.setAlpha(0f);
            closeBtn.setClickable(false);
            closeBtn.setOnClickListener(v -> close());
        }
        lockVolume(context);
        startPlayback(context);
    }

    /**
     * The reminder plays at full volume: remember the user's level, raise the
     * music stream to max, and re-assert it while the screen is visible so it
     * cannot be turned down or muted until the reminder is dismissed.
     */
    private void lockVolume(Context context) {
        if (!Prefs.isAudioOn(context)) {
            return; // discreet/silent mode: no sound, so leave volume alone
        }
        try {
            audio = (AudioManager) context.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) {
                return;
            }
            savedVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            audio.setStreamVolume(AudioManager.STREAM_MUSIC,
                    audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), 0);
            handler.postDelayed(volumeTick, VOLUME_REASSERT_MS);
        } catch (Exception e) {
            savedVolume = -1;
        }
    }

    private void reset(View v) {
        if (v == null) {
            return;
        }
        v.setAlpha(0f);
        v.setTranslationY(risePx);
        v.animate().cancel();
    }

    static VerseController attach(Context context, View root, Runnable onClose) {
        return new VerseController(context, root, onClose);
    }

    private void startPlayback(Context context) {
        // The quiet close control fades in after a short beat.
        handler.postDelayed(() -> {
            if (released || closeBtn == null) {
                return;
            }
            closeBtn.setClickable(true);
            closeBtn.animate().alpha(CLOSE_ALPHA).setDuration(700)
                    .setInterpolator(DECELERATE).start();
        }, CLOSE_DELAY_MS);

        if (!Prefs.isAudioOn(context)) {
            // Discreet / public mode: text only, no sound at all.
            schedule(FALLBACK_DURATION_MS);
            return;
        }

        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());

            File reciterFile = resolveReciterFile(context);
            if (reciterFile != null) {
                player.setDataSource(reciterFile.getAbsolutePath());
            } else {
                AssetFileDescriptor afd = context.getApplicationContext().getAssets()
                        .openFd("al_isra_audio.mp3");
                player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
                afd.close();
            }

            player.setOnPreparedListener(mp -> {
                if (released) {
                    mp.release();
                    return;
                }
                try {
                    mp.start();
                } catch (Exception ignored) {
                }
                schedule(mp.getDuration() > 0 ? mp.getDuration() : FALLBACK_DURATION_MS);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                schedule(FALLBACK_DURATION_MS);
                return true;
            });
            player.prepareAsync();
            // If preparation stalls, still show the sequence.
            handler.postDelayed(() -> schedule(FALLBACK_DURATION_MS), PREPARE_SAFETY_MS);
        } catch (Exception e) {
            schedule(FALLBACK_DURATION_MS);
        }
    }

    private File resolveReciterFile(Context context) {
        String reciter = Prefs.getReciter(context);
        if (reciter == null || reciter.equals("default")) {
            return null;
        }
        File f = ReciterAudio.file(context, reciter);
        return f.exists() && f.length() > 1000 ? f : null;
    }

    private void schedule(long durationMs) {
        if (scheduled || released) {
            return;
        }
        scheduled = true;
        long seg = Math.max(1800, durationMs / 3);
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            handler.postDelayed(() -> showVerse(idx), i * seg);
            if (i < 2) {
                handler.postDelayed(() -> hideVerse(idx), (i + 1) * seg);
            }
        }
        // When the recitation (or silent fallback) is over, leave gently.
        handler.postDelayed(this::close, Math.max(durationMs, 3 * seg));
    }

    /** Slow rise + fade for the Arabic line, with the translation trailing. */
    private void showVerse(int idx) {
        if (released) {
            return;
        }
        View ar = arabic[idx];
        View en = english[idx];
        if (ar != null) {
            ar.setTranslationY(risePx);
            ar.setAlpha(0f);
            ar.animate().alpha(1f).translationY(0f)
                    .setDuration(FADE_IN_MS)
                    .setInterpolator(DECELERATE)
                    .setStartDelay(0)
                    .setListener(null)
                    .start();
        }
        if (en != null) {
            en.setTranslationY(risePx * 0.6f);
            en.setAlpha(0f);
            en.animate().alpha(1f).translationY(0f)
                    .setDuration(FADE_IN_MS)
                    .setInterpolator(DECELERATE)
                    .setStartDelay(EN_STAGGER_MS)
                    .setListener(null)
                    .start();
        }
    }

    /** Soft fade away as the next verse takes its place. */
    private void hideVerse(int idx) {
        if (released) {
            return;
        }
        View ar = arabic[idx];
        View en = english[idx];
        if (ar != null) {
            ar.animate().alpha(0f).setDuration(FADE_OUT_MS)
                    .setInterpolator(ACCELERATE).setStartDelay(0).start();
        }
        if (en != null) {
            en.animate().alpha(0f).setDuration(FADE_OUT_MS)
                    .setInterpolator(ACCELERATE).setStartDelay(200).start();
        }
    }

    void close() {
        if (closing || released) {
            return;
        }
        closing = true;
        if (root != null) {
            // Whole-screen gentle fade before removing the reminder.
            root.animate().alpha(0f).setDuration(600)
                    .setInterpolator(ACCELERATE)
                    .withEndAction(this::finishClose)
                    .start();
        } else {
            finishClose();
        }
    }

    private void finishClose() {
        release();
        if (onClose != null) {
            onClose.run();
        }
    }

    void release() {
        if (released) {
            return;
        }
        released = true;
        handler.removeCallbacksAndMessages(null);
        // Hand the volume back exactly as the user had it.
        if (audio != null && savedVolume >= 0) {
            try {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, savedVolume, 0);
            } catch (Exception ignored) {
            }
            savedVolume = -1;
        }
        for (View v : arabic) {
            if (v != null) {
                v.animate().cancel();
            }
        }
        for (View v : english) {
            if (v != null) {
                v.animate().cancel();
            }
        }
        if (closeBtn != null) {
            closeBtn.animate().cancel();
        }
        if (player != null) {
            try {
                player.stop();
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }
}

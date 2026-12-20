package com.ghad.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;

/** Full-screen calm reminder: black screen, verse fades, bundled audio. */
public final class VerseActivity extends Activity {

    private VerseController controller;
    private boolean fromBlock;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        fromBlock = getIntent().getBooleanExtra(VerseGate.EXTRA_BLOCK, false);
        VerseGate.clearBlockNotification(this);
        if (VerseGate.isOverlayShowing()) {
            // The overlay already displays the same screen.
            finish();
            return;
        }
        VerseGate.setActivityShowing(true);
        View root = getLayoutInflater().inflate(R.layout.activity_verse, null);
        setContentView(root);
        controller = VerseController.attach(this, root, this::finishQuiet);
    }

    /** Close with a soft cross-fade instead of an instant pop. */
    private void finishQuiet() {
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        if (fromBlock) {
            // Real block: leave the browser and start the penalty lock.
            VerseGate.finishBlockFlow(this);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        fromBlock |= intent.getBooleanExtra(VerseGate.EXTRA_BLOCK, false);
        // Another blocked request while the reminder is already visible.
        VerseGate.clearBlockNotification(this);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // Volume is locked while the reminder is showing: the recitation
        // plays at maximum and the keys do nothing until the screen is left.
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP
                || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        VerseGate.setActivityShowing(false);
        if (controller != null) {
            controller.release();
            controller = null;
        }
        super.onDestroy();
    }
}

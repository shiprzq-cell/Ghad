package com.ghad.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Regression tests for the "screen shows but words never appear" bug: the
 * stacked verse groups must start VISIBLE (alpha 1) so the controller's
 * per-line animations are what the user actually sees.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33)
public class VerseLayoutTest {


    private View inflate() {
        Context app = RuntimeEnvironment.getApplication();
        return LayoutInflater.from(app).inflate(R.layout.activity_verse, null);
    }

    @Test
    public void verseGroups_startVisible() {
        View root = inflate();
        for (int i = 1; i <= 3; i++) {
            int id = i == 1 ? R.id.verse_group_1
                    : (i == 2 ? R.id.verse_group_2 : R.id.verse_group_3);
            View group = root.findViewById(id);
            assertNotNull("group " + i + " must exist", group);
            assertEquals("group " + i + " must start visible (the words bug)",
                    1f, group.getAlpha(), 0.01f);
        }
    }

    @Test
    public void controller_takesOverLineVisibility() {
        Context app = RuntimeEnvironment.getApplication();
        View root = inflate();
        VerseController controller = VerseController.attach(app, root, () -> { });

        // Controller hides every line, then animates them in one by one.
        for (int i = 1; i <= 3; i++) {
            int ar = i == 1 ? R.id.verse_ar_1 : (i == 2 ? R.id.verse_ar_2 : R.id.verse_ar_3);
            int en = i == 1 ? R.id.verse_en_1 : (i == 2 ? R.id.verse_en_2 : R.id.verse_en_3);
            assertEquals(0f, root.findViewById(ar).getAlpha(), 0.01f);
            assertEquals(0f, root.findViewById(en).getAlpha(), 0.01f);
        }
        // The quiet Return control starts hidden too.
        assertEquals(0f, root.findViewById(R.id.close_verse).getAlpha(), 0.01f);

        controller.release();
    }

    @Test
    public void penaltyLayout_hasCountdownAndUnlock() {
        Context app = RuntimeEnvironment.getApplication();
        View root = LayoutInflater.from(app).inflate(R.layout.activity_penalty, null);
        assertNotNull(root.findViewById(R.id.penalty_countdown));
        assertNotNull(root.findViewById(R.id.penalty_unlock));
    }
}

package com.termux.view.textselection;

import android.view.MotionEvent;
import com.termux.terminal.TerminalEmulator;
import com.termux.terminal.TerminalOutput;
import com.termux.view.TerminalView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class TextSelectionCursorControllerTest {
    @Test
    public void draggingEitherHandleAcrossTheOtherKeepsTheWideGlyphSelected() {
        TerminalView view = new TerminalView(RuntimeEnvironment.getApplication(), null);
        view.setTextSize(20);
        TerminalOutput output = new TerminalOutput() {
            @Override public void write(byte[] data, int offset, int count) {}
            @Override public void titleChanged(String oldTitle, String newTitle) {}
            @Override public void onCopyTextToClipboard(String text) {}
            @Override public void onPasteTextFromClipboard() {}
            @Override public void onBell() {}
            @Override public void onColorsChanged() {}
        };
        view.mEmulator = new TerminalEmulator(output, 6, 2, 1, 1, 4, null);
        byte[] text = "e\u0301中  Z".getBytes(StandardCharsets.UTF_8);
        view.mEmulator.append(text, text.length);
        TextSelectionCursorController controller = new TextSelectionCursorController(view);
        TextSelectionHandleView start = ReflectionHelpers.getField(controller, "mStartHandle");
        TextSelectionHandleView end = ReflectionHelpers.getField(controller, "mEndHandle");
        int[] selection = new int[4];

        float cellWidth = view.mRenderer.getFontWidth();
        int firstRowY = ReflectionHelpers.getField(view.mRenderer, "mFontLineSpacingAndAscent");
        // getCursorY accounts for the selection handle's 40-pixel touch offset.
        int dragY = view.getPointY(0) + 40;
        longPress(controller, 0, firstRowY);
        controller.updatePosition(start, (int) Math.ceil(2 * cellWidth), dragY);
        controller.getSelectors(selection);
        assertArrayEquals(new int[] { 0, 0, 2, 2 }, selection);
        assertEquals("中", controller.getSelectedText());
        controller.updatePosition(end, 0, dragY);
        controller.getSelectors(selection);
        assertArrayEquals(new int[] { 0, 0, 2, 2 }, selection);
        assertEquals("中", controller.getSelectedText());

        longPress(controller, 6.5f * cellWidth, firstRowY);
        assertEquals("Z", controller.getSelectedText());
    }

    private static void longPress(TextSelectionCursorController controller, float x, float y) {
        MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0);
        try {
            controller.setInitialTextSelectionPosition(event);
        } finally {
            event.recycle();
        }
    }
}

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
        // Use cell coordinates for touch events, independent of device font metrics.
        TerminalView view = new TerminalView(RuntimeEnvironment.getApplication(), null) {
            @Override public int[] getColumnAndRow(MotionEvent event, boolean relativeToScroll) {
                return new int[] { (int) event.getX(), (int) event.getY() };
            }
            @Override public int getCursorX(float x) { return (int) x; }
            @Override public int getCursorY(float y) { return (int) y; }
        };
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

        longPress(controller, 0);
        controller.updatePosition(start, 2, 0);
        controller.getSelectors(selection);
        assertArrayEquals(new int[] { 0, 0, 2, 2 }, selection);
        assertEquals("中", controller.getSelectedText());
        controller.updatePosition(end, 0, 0);
        controller.getSelectors(selection);
        assertArrayEquals(new int[] { 0, 0, 2, 2 }, selection);
        assertEquals("中", controller.getSelectedText());

        longPress(controller, 6);
        assertEquals("Z", controller.getSelectedText());
    }

    private static void longPress(TextSelectionCursorController controller, int column) {
        MotionEvent event = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, column, 0, 0);
        try {
            controller.setInitialTextSelectionPosition(event);
        } finally {
            event.recycle();
        }
    }
}

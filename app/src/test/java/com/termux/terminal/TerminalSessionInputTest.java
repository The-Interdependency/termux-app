package com.termux.terminal;

import android.app.Application;
import android.os.Looper;
import android.os.Message;
import com.termux.shared.termux.terminal.TermuxTerminalSessionClientBase;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(application = Application.class, manifest = Config.NONE, sdk = 28)
public class TerminalSessionInputTest {
    private final ExecutorService producer = Executors.newSingleThreadExecutor();
    private TerminalSession session;
    private ShadowLooper ui;
    private int screenUpdates;
    private Runnable onUpdate;

    @Before
    public void setUp() {
        ui = shadowOf(Looper.getMainLooper());
        ui.idle();
        TermuxTerminalSessionClientBase client = new TermuxTerminalSessionClientBase() {
            @Override public void onTextChanged(TerminalSession changed) {
                screenUpdates++;
                if (onUpdate != null) onUpdate.run();
            }
        };
        session = new TerminalSession("", "", new String[0], new String[0], 2000, client);
        session.mEmulator = new TerminalEmulator(session, 80, 3, 1, 1, 2000, client);
    }

    @After
    public void tearDown() {
        session.mProcessToTerminalIOQueue.close();
        producer.shutdownNow();
    }

    private Future<Void> write(byte[] bytes) {
        return producer.submit(() -> {
            session.readProcessOutput(new ByteArrayInputStream(bytes));
            return null;
        });
    }

    private static void await(Future<Void> work) {
        try {
            work.get(10, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            throw new AssertionError("PTY reader did not complete", e);
        }
    }

    private static byte[] letters(int count) {
        byte[] bytes = new byte[count];
        for (int i = 0; i < count; i++) bytes[i] = (byte) ('A' + i % 26);
        return bytes;
    }

    private String transcript() {
        return session.mEmulator.getScreen().getTranscriptText();
    }

    @Test
    public void burstPostsOneWakeupAheadOfTheNextUiEvent() {
        byte[] burst = letters(TerminalSession.PROCESS_INPUT_CAPACITY);
        await(write(burst));
        AtomicBoolean nextEvent = new AtomicBoolean();
        session.mMainThreadHandler.post(() -> nextEvent.set(true));

        ui.runOneTask();
        assertEquals(1, screenUpdates);
        assertEquals(new String(burst, StandardCharsets.US_ASCII), transcript());
        ui.runOneTask();
        assertTrue("redundant input messages delayed the next UI event", nextEvent.get());
        assertTrue(ui.isIdle());
    }

    @Test
    public void writeDuringScreenUpdateSchedulesAnotherWakeup() {
        onUpdate = () -> {
            onUpdate = null;
            await(write(new byte[] {'b'}));
        };
        await(write(new byte[] {'a'}));
        ui.runOneTask();
        assertEquals("a", transcript());
        ui.runOneTask();
        assertEquals("ab", transcript());
        assertEquals(2, screenUpdates);
        assertTrue(ui.isIdle());
    }

    @Test
    public void writeAcrossFullQueueDeliversTheTailWithoutAnotherProducerWrite() throws Exception {
        int capacity = TerminalSession.PROCESS_INPUT_CAPACITY;
        byte[] bytes = letters(capacity + 17);
        ByteArrayInputStream stream = new ByteArrayInputStream(bytes) {
            @Override public int read(byte[] dest, int offset, int length) {
                // Leave three bytes free when the final read reaches the queue.
                return super.read(dest, offset, pos == 0 ? length - 3 : length);
            }
        };
        CountDownLatch entered = new CountDownLatch(1);
        Future<Void> writer = producer.submit(() -> {
            synchronized (session.mProcessToTerminalIOQueue) {
                entered.countDown();
                session.readProcessOutput(stream);
            }
            return null;
        });
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        // The producer releases this monitor only when ByteQueue waits for space.
        synchronized (session.mProcessToTerminalIOQueue) {
            assertFalse(writer.isDone());
        }
        ui.runOneTask();
        assertEquals(new String(bytes, 0, capacity, StandardCharsets.US_ASCII), transcript());
        await(writer);
        ui.runOneTask();
        assertEquals(new String(bytes, StandardCharsets.US_ASCII), transcript());
        assertEquals(2, screenUpdates);
        assertTrue(ui.isIdle());
    }

    @Test
    @Config(shadows = ShadowJni.class)
    public void processExitDrainsInputBeforeClosingAndIgnoresTheOldWakeup() {
        await(write(new byte[] {'t', 'a', 'i', 'l'}));
        int exited = ReflectionHelpers.getStaticField(TerminalSession.class, "MSG_PROCESS_EXITED");
        Message exit = session.mMainThreadHandler.obtainMessage(exited, Integer.valueOf(0));
        session.mMainThreadHandler.sendMessageAtFrontOfQueue(exit);

        ui.runOneTask();
        assertFalse(session.isRunning());
        assertEquals("tail\n[Process completed - press Enter]", transcript());
        assertEquals(2, screenUpdates);
        ui.runOneTask();
        assertEquals(2, screenUpdates);
        assertTrue(ui.isIdle());
    }

    // This session has no native PTY descriptor. Exercise the real Java cleanup and exit dispatch.
    @Implements(value = JNI.class, isInAndroidSdk = false)
    public static class ShadowJni {
        @Implementation protected static void __staticInitializer__() {}
        @Implementation protected static void close(int fd) {}
    }
}

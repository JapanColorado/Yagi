package dev.russell.yagi.core.adskip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** The feeding and collecting of pieces, with a recogniser that hears one word per piece. */
@RunWith(RobolectricTestRunner.class)
public class OnDeviceTranscriberTest {

    private static class FakeRecognizer implements OnDeviceTranscriber.Recognizer {
        final AtomicInteger running = new AtomicInteger();
        final AtomicInteger mostRunning = new AtomicInteger();
        final AtomicInteger released = new AtomicInteger();
        final AtomicBoolean releasedWhileRunning = new AtomicBoolean();

        @NonNull
        @Override
        public RecognizedSpeech.Piece recognize(@NonNull float[] samples, long startSample) {
            int now = running.incrementAndGet();
            mostRunning.accumulateAndGet(now, Math::max);
            try {
                work(startSample);
                return RecognizedSpeech.Piece.of(startSample, new String[]{" WORD"}, new float[]{0});
            } finally {
                running.decrementAndGet();
            }
        }

        void work(long startSample) {
            pause(startSample == 0 ? 60 : 10); // the first piece is not the first to finish
        }

        @Override
        public void release() {
            released.incrementAndGet();
            releasedWhileRunning.compareAndSet(false, running.get() > 0);
        }
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void feed(OnDeviceTranscriber transcriber, int seconds) {
        float[] second = new float[SpeechPieces.RATE];
        for (int i = 0; i < seconds; i++) {
            transcriber.onPcm(second, 0, second.length);
        }
    }

    @Test
    public void hearsEveryPieceInOrderOnNoMoreThreadsThanAsked() {
        FakeRecognizer recognizer = new FakeRecognizer();
        OnDeviceTranscriber transcriber = new OnDeviceTranscriber(recognizer, 2);
        feed(transcriber, 200);
        RecognizedSpeech speech = transcriber.finish();
        assertNotNull(speech);
        // In silence every cut is at the first place searched, 22.15 s into the piece.
        assertEquals(9, speech.words.size());
        for (int i = 0; i < speech.words.size(); i++) {
            assertEquals(22_150L * i, speech.words.get(i).startMs);
        }
        assertEquals(2, recognizer.mostRunning.get());
        transcriber.close();
        assertEquals(1, recognizer.released.get());
        assertFalse(recognizer.releasedWhileRunning.get());
    }

    @Test
    public void aFailedPieceFailsTheTranscript() {
        FakeRecognizer recognizer = new FakeRecognizer() {
            @Override
            void work(long startSample) {
                if (startSample > 0) {
                    throw new IllegalStateException("broken");
                }
            }
        };
        OnDeviceTranscriber transcriber = new OnDeviceTranscriber(recognizer, 1);
        feed(transcriber, 60);
        assertNull(transcriber.finish());
        assertEquals(1, recognizer.released.get());
    }

    @Test
    public void closingWaitsForRunningRecognizersBeforeFreeingTheModel() {
        FakeRecognizer recognizer = new FakeRecognizer() {
            @Override
            void work(long startSample) {
                pause(100);
            }
        };
        OnDeviceTranscriber transcriber = new OnDeviceTranscriber(recognizer, 1);
        feed(transcriber, 30);
        // A stopped worker's thread is interrupted; that must not free the model any earlier.
        Thread.currentThread().interrupt();
        transcriber.close();
        assertTrue(Thread.interrupted());
        assertEquals(1, recognizer.released.get());
        assertFalse(recognizer.releasedWhileRunning.get());
        feed(transcriber, 30);
        assertNull(transcriber.finish());
        assertEquals(1, recognizer.released.get());
    }

    @Test
    public void smallPhonesGetFewerThreads() {
        assertEquals(1, OnDeviceTranscriber.threads(8, 1_900_000_000L));
        assertEquals(2, OnDeviceTranscriber.threads(8, 3_800_000_000L));
        assertEquals(3, OnDeviceTranscriber.threads(8, 7_600_000_000L));
        assertEquals(2, OnDeviceTranscriber.threads(4, 7_600_000_000L));
        assertEquals(1, OnDeviceTranscriber.threads(1, 0));
    }
}

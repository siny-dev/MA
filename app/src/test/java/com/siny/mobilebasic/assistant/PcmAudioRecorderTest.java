package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class PcmAudioRecorderTest {
    @Test public void failedHardwareStartIsReleasedAndTheNextPressCanRecord() throws Exception {
        AtomicInteger creates = new AtomicInteger();
        FakeCaptureDevice failed = new FakeCaptureDevice(new short[0], true);
        FakeCaptureDevice working = new FakeCaptureDevice(speechSamples(), false);
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) {
                return creates.getAndIncrement() == 0 ? failed : working;
            }
        });

        IOException startup = assertThrows(IOException.class, recorder::start);
        assertTrue(startup.getMessage().contains("마이크"));
        assertTrue(failed.released);

        recorder.start();
        waitForSignal(recorder);
        byte[] wav = recorder.stopAndGetWav();

        assertEquals('R', wav[0]);
        assertEquals('I', wav[1]);
        assertTrue(wav.length > 44 + 8000);
        assertTrue(recorder.hasCapturedSignal());
        assertTrue(working.released);
    }

    @Test public void silenceIsReturnedAsSilenceAndCanBeRejectedBeforeSendingToGemini() throws Exception {
        FakeCaptureDevice silent = new FakeCaptureDevice(new short[8192], false);
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) { return silent; }
        });

        recorder.start();
        waitForSamples(silent);
        byte[] wav = recorder.stopAndGetWav();

        assertTrue(wav.length >= 44 + 8000);
        assertFalse(recorder.hasCapturedSignal());
    }

    @Test public void shortSpokenConfirmationIsNotRejectedAsTooShort() throws Exception {
        FakeCaptureDevice quickReply = new FakeCaptureDevice(speechSamples(1920), false); // 120 ms
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) { return quickReply; }
        });

        recorder.start();
        waitForSignal(recorder);
        byte[] wav = recorder.stopAndGetWav();

        assertEquals("a brief spoken reply should remain available to the voice model", 44 + 1920 * 2, wav.length);
        assertTrue(recorder.hasCapturedSignal());
        assertTrue(quickReply.released);
    }

    @Test public void liveAudioChunksAreSentBeforeFingerUpWithoutBuildingWav() throws Exception {
        FakeCaptureDevice speech = new FakeCaptureDevice(speechSamples(4096), false);
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) { return speech; }
        });
        CountDownLatch firstChunk = new CountDownLatch(1);
        AtomicInteger sentBytes = new AtomicInteger();

        recorder.start(chunk -> {
            sentBytes.addAndGet(chunk.length);
            firstChunk.countDown();
        });

        assertTrue("microphone PCM should reach the live session while the press is still held",
                firstChunk.await(1, TimeUnit.SECONDS));
        assertTrue(recorder.hasCapturedSignal());
        assertTrue("streaming mode must not also retain an upload recording", recorder.stopStreaming());
        assertTrue("live stream should receive raw PCM instead of waiting for a completed recording",
                sentBytes.get() > 0);
        assertTrue("stream completion must release the microphone", speech.released);
    }

    @Test public void silentFirstAttemptDoesNotPreventTheNextSpokenAttempt() throws Exception {
        AtomicInteger creates = new AtomicInteger();
        FakeCaptureDevice silent = new FakeCaptureDevice(new short[8192], false);
        FakeCaptureDevice spoken = new FakeCaptureDevice(speechSamples(), false);
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) {
                return creates.getAndIncrement() == 0 ? silent : spoken;
            }
        });

        recorder.start();
        waitForSamples(silent);
        assertTrue(recorder.stopAndGetWav().length > 44);
        assertFalse("silence must be detected instead of being sent as a destination", recorder.hasCapturedSignal());
        assertTrue("the silent capture must release the microphone", silent.released);

        recorder.start();
        waitForSignal(recorder);
        byte[] nextUtterance = recorder.stopAndGetWav();
        assertTrue("a later spoken attempt must be captured after the silent one", nextUtterance.length > 44 + 8000);
        assertTrue(recorder.hasCapturedSignal());
        assertTrue(spoken.released);
    }

    @Test public void microphoneReadFailureIsShownAndASecondAttemptCanRecover() throws Exception {
        AtomicInteger creates = new AtomicInteger();
        CountDownLatch failedRead = new CountDownLatch(1);
        AtomicInteger releases = new AtomicInteger();
        PcmAudioRecorder.AudioCaptureDevice broken = new PcmAudioRecorder.AudioCaptureDevice() {
            @Override public boolean initialized() { return true; }
            @Override public void start() { }
            @Override public int read(short[] buffer, int offset, int count) {
                failedRead.countDown();
                return -1;
            }
            @Override public void stop() { }
            @Override public void release() { releases.incrementAndGet(); }
        };
        FakeCaptureDevice recovered = new FakeCaptureDevice(speechSamples(), false);
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) {
                return creates.getAndIncrement() == 0 ? broken : recovered;
            }
        });

        recorder.start();
        assertTrue("the simulated microphone driver should fail its first read", failedRead.await(1, TimeUnit.SECONDS));
        IOException failure = assertThrows(IOException.class, recorder::stopAndGetWav);
        assertTrue("a failed capture must explain that microphone input failed",
                failure.getMessage().contains("마이크 입력을 읽지 못했어요"));
        assertEquals(1, releases.get());

        recorder.start();
        waitForSignal(recorder);
        assertTrue("retry after a read failure should produce a valid voice payload",
                recorder.stopAndGetWav().length > 44 + 8000);
        assertTrue(recovered.released);
    }

    @Test public void fingerUpStopSignalDoesNotBlockCallerAndFinalizationStopsCaptureDevice() throws Exception {
        FakeCaptureDevice capture = new FakeCaptureDevice(speechSamples(), false);
        PcmAudioRecorder recorder = new PcmAudioRecorder(new PcmAudioRecorder.AudioCaptureFactory() {
            @Override public int minimumBufferSize() { return 4096; }
            @Override public PcmAudioRecorder.AudioCaptureDevice create(int size) { return capture; }
        });

        recorder.start();
        waitForSignal(recorder);
        long started = System.nanoTime();
        recorder.stopCapture();
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;

        assertTrue("finger-up must return immediately instead of blocking the UI", elapsedMillis < 100L);
        assertEquals("UI stop signal must not call AudioRecord.stop", 0, capture.stopCalls);

        byte[] wav = recorder.stopAndGetWav();
        assertTrue("captured speech must still be finalized into a WAV payload", wav.length > 44);
        assertEquals("background finalization must stop the hardware exactly once", 1, capture.stopCalls);
        assertTrue(capture.released);
    }

    private static short[] speechSamples() {
        return speechSamples(8192);
    }

    private static short[] speechSamples(int sampleCount) {
        short[] samples = new short[sampleCount];
        for (int i = 0; i < samples.length; i++) samples[i] = (short) ((i % 2 == 0) ? 700 : -700);
        return samples;
    }

    private static void waitForSignal(PcmAudioRecorder recorder) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 1500L;
        while (!recorder.hasCapturedSignal() && System.currentTimeMillis() < deadline) Thread.sleep(10L);
        assertTrue("capture reader should receive non-silent samples", recorder.hasCapturedSignal());
    }

    private static void waitForSamples(FakeCaptureDevice capture) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 1500L;
        while (!capture.deliveredSamples && System.currentTimeMillis() < deadline) Thread.sleep(10L);
        assertTrue("capture reader should receive samples", capture.deliveredSamples);
    }

    private static final class FakeCaptureDevice implements PcmAudioRecorder.AudioCaptureDevice {
        private final short[] samples;
        private final boolean failStart;
        private int offset;
        volatile boolean released;
        volatile boolean deliveredSamples;
        volatile int stopCalls;

        FakeCaptureDevice(short[] samples, boolean failStart) {
            this.samples = samples;
            this.failStart = failStart;
        }

        @Override public boolean initialized() { return true; }
        @Override public void start() {
            if (failStart) throw new IllegalStateException("simulated AudioRecord.startRecording failure");
        }
        @Override public synchronized int read(short[] buffer, int bufferOffset, int count) {
            if (offset >= samples.length) return 0;
            int copied = Math.min(count, samples.length - offset);
            System.arraycopy(samples, offset, buffer, bufferOffset, copied);
            offset += copied;
            deliveredSamples = true;
            return copied;
        }
        @Override public void stop() { stopCalls++; }
        @Override public void release() { released = true; }
    }
}

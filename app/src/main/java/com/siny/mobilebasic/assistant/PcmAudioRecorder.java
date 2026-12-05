package com.siny.mobilebasic.assistant;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded 16 kHz mono PCM recorder. The UI owns start/stop so it only records while held. */
public final class PcmAudioRecorder {
    public static final int SAMPLE_RATE = 16000;
    public static final int MAX_SECONDS = 30;
    // Keep short elderly confirmations such as “네” while still filtering taps/clicks
    // separately through AudioSignalMeter's sustained-signal threshold.
    private static final int MIN_AUDIO_BYTES = SAMPLE_RATE / 5;
    private static final int INITIAL_BUFFER_BYTES = SAMPLE_RATE * 2;
    private final AtomicBoolean recording = new AtomicBoolean(false);
    private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
    private final AudioSignalMeter signalMeter = new AudioSignalMeter();
    private final AudioCaptureFactory captureFactory;
    private volatile AudioCaptureDevice recorder;
    private Thread reader;
    private volatile IOException readFailure;
    private volatile PcmChunkListener pcmChunkListener;
    private int capturedPcmBytes;

    /** Receives small raw PCM frames while capture is active, without waiting for finger-up. */
    public interface PcmChunkListener { void onPcmChunk(byte[] pcm); }

    public PcmAudioRecorder() {
        this(new PlatformAudioCaptureFactory());
    }

    PcmAudioRecorder(AudioCaptureFactory captureFactory) {
        if (captureFactory == null) throw new IllegalArgumentException("Audio capture factory is required");
        this.captureFactory = captureFactory;
    }

    /** Package-private seam keeps capture startup and recovery testable without a physical microphone. */
    interface AudioCaptureFactory {
        int minimumBufferSize();
        AudioCaptureDevice create(int bufferSizeBytes);
    }

    interface AudioCaptureDevice {
        boolean initialized();
        void start();
        int read(short[] buffer, int offset, int count);
        void stop();
        void release();
    }

    public synchronized void start() throws IOException {
        start(null);
    }

    public synchronized void start(PcmChunkListener listener) throws IOException {
        if (recording.get()) throw new IOException("이미 음성을 듣고 있어요.");
        if (reader != null && reader.isAlive())
            throw new IOException("이전 음성 입력을 정리하고 있어요. 잠시 뒤 다시 눌러 주세요.");
        reader = null;
        AudioCaptureDevice candidate = null;
        try {
            int minimum = captureFactory.minimumBufferSize();
            if (minimum <= 0) throw new IOException("마이크를 시작하지 못했어요. 휴대폰의 마이크 상태를 확인해 주세요.");
            int bufferSize = Math.max(minimum, INITIAL_BUFFER_BYTES);
            candidate = captureFactory.create(bufferSize);
            if (candidate == null || !candidate.initialized())
                throw new IOException("마이크를 사용할 수 없어요. 다른 앱이 마이크를 사용 중인지 확인해 주세요.");

            synchronized (pcm) { pcm.reset(); }
            signalMeter.reset();
            readFailure = null;
            capturedPcmBytes = 0;
            pcmChunkListener = listener;
            candidate.start();

            // Publish a live, started device only after startRecording succeeded.
            recorder = candidate;
            recording.set(true);
            AudioCaptureDevice active = candidate;
            // Small blocking reads bound how much audio can continue after finger-up.
            Thread captureThread = new Thread(
                    () -> readLoop(active, Math.min(bufferSize / 2, SAMPLE_RATE / 10)), "ma-voice-capture");
            captureThread.setDaemon(true);
            reader = captureThread;
            captureThread.start();
        } catch (IOException e) {
            cleanupFailedStart(candidate);
            throw e;
        } catch (RuntimeException e) {
            cleanupFailedStart(candidate);
            throw new IOException("마이크를 켜지 못했어요. 권한과 다른 앱의 마이크 사용 여부를 확인해 주세요.", e);
        }
    }

    private void cleanupFailedStart(AudioCaptureDevice candidate) {
        recording.set(false);
        pcmChunkListener = null;
        reader = null;
        recorder = null;
        releaseQuietly(candidate);
    }

    private void readLoop(AudioCaptureDevice active, int shortBufferSize) {
        short[] buffer = new short[Math.max(shortBufferSize, 1024)];
        int maxBytes = SAMPLE_RATE * 2 * MAX_SECONDS;
        while (recording.get()) {
            int count;
            try {
                count = active.read(buffer, 0, buffer.length);
            } catch (RuntimeException e) {
                if (recording.get()) readFailure = new IOException("마이크 입력을 읽지 못했어요. 다시 눌러 말씀해 주세요.", e);
                break;
            }
            if (count < 0) {
                if (recording.get()) readFailure = new IOException("마이크 입력을 읽지 못했어요. 다시 눌러 말씀해 주세요.");
                break;
            }
            if (count == 0) {
                if (recording.get()) {
                    try { Thread.sleep(8L); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                }
                continue;
            }
            signalMeter.accept(buffer, count);
            byte[] frame;
            synchronized (pcm) {
                int remaining = maxBytes - capturedPcmBytes;
                int accepted = Math.min(count, Math.max(0, remaining / 2));
                frame = new byte[accepted * 2];
                for (int i = 0; i < accepted; i++) {
                    int sample = buffer[i];
                    frame[i * 2] = (byte) (sample & 0xff);
                    frame[i * 2 + 1] = (byte) ((sample >>> 8) & 0xff);
                }
                if (pcmChunkListener == null) pcm.write(frame, 0, frame.length);
                capturedPcmBytes += frame.length;
                if (accepted < count) break;
            }
            PcmChunkListener listener = pcmChunkListener;
            if (listener != null && frame.length > 0) {
                try { listener.onPcmChunk(frame); }
                catch (RuntimeException e) {
                    readFailure = new IOException("실시간 음성 전송을 시작하지 못했습니다.", e);
                    break;
                }
            }
        }
    }

    public synchronized byte[] stopAndGetWav() throws IOException {
        return wav(stopAndCollectPcm());
    }

    /** Stops a live stream and releases the microphone without building or retaining a WAV payload. */
    public synchronized boolean stopStreaming() throws IOException {
        stopAndCollectPcm();
        return signalMeter.hasSignal();
    }

    private byte[] stopAndCollectPcm() throws IOException {
        boolean streaming = pcmChunkListener != null;
        AudioCaptureDevice active = recorder;
        Thread activeReader = reader;
        if (active == null) throw new IOException("녹음이 시작되지 않았어요. 마이크를 다시 눌러 주세요.");
        boolean released = false;
        boolean stopped = false;
        try {
            stopCapture();
            if (activeReader != null) {
                joinReader(activeReader, 350L);
                if (activeReader.isAlive()) {
                    stopQuietly(active);
                    stopped = true;
                    joinReader(activeReader, 1200L);
                }
                if (activeReader.isAlive()) {
                    // A blocked AudioRecord.read must not race a subsequent recording session.
                    releaseQuietly(active);
                    released = true;
                    joinReader(activeReader, 500L);
                    if (activeReader.isAlive())
                        throw new IOException("마이크 입력을 마치지 못했어요. 잠시 뒤 다시 눌러 주세요.");
                }
            }
            if (readFailure != null) throw readFailure;
            byte[] audio;
            synchronized (pcm) { audio = pcm.toByteArray(); }
            if (!streaming && audio.length < MIN_AUDIO_BYTES)
                throw new IOException("말씀이 너무 짧거나 녹음되지 않았어요. 마이크를 누른 채 조금 더 길게 말씀해 주세요.");
            return audio;
        } finally {
            if (!stopped) stopQuietly(active);
            if (!released) releaseQuietly(active);
            if (recorder == active) recorder = null;
            if (reader == activeReader && (activeReader == null || !activeReader.isAlive())) reader = null;
            recording.set(false);
            pcmChunkListener = null;
        }
    }

    private static void joinReader(Thread thread, long timeoutMillis) throws IOException {
        try { thread.join(timeoutMillis); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("녹음을 마치지 못했어요. 다시 눌러 말씀해 주세요.", e);
        }
    }

    /** Signals the capture loop to stop without making a blocking AudioRecord call on the UI thread. */
    public void stopCapture() {
        recording.set(false);
    }

    /** Performs final stop/release on a daemon thread when the activity is being destroyed. */
    public void cancelAsync() {
        cancelAsync(null);
    }

    public void cancelAsync(Runnable onComplete) {
        stopCapture();
        Thread cleanup = new Thread(() -> {
            try { cancel(); }
            finally { if (onComplete != null) onComplete.run(); }
        }, "ma-voice-cleanup");
        cleanup.setDaemon(true);
        cleanup.start();
    }

    public int inputLevelRms() { return signalMeter.currentRms(); }

    public boolean hasCapturedSignal() { return signalMeter.hasSignal(); }

    public synchronized void cancel() {
        try { stopAndGetWav(); }
        catch (IOException ignored) {
            AudioCaptureDevice active = recorder;
            recorder = null;
            reader = null;
            recording.set(false);
            releaseQuietly(active);
        }
    }

    private static void releaseQuietly(AudioCaptureDevice device) {
        if (device == null) return;
        try { device.release(); } catch (RuntimeException ignored) { }
    }

    private static void stopQuietly(AudioCaptureDevice device) {
        if (device == null) return;
        try { device.stop(); } catch (RuntimeException ignored) { }
    }

    private static byte[] wav(byte[] pcm) {
        byte[] header = new byte[44];
        ByteBuffer out = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.putInt(36 + pcm.length);
        out.put("WAVE".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.put("fmt ".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.putInt(16).putShort((short) 1).putShort((short) 1).putInt(SAMPLE_RATE);
        out.putInt(SAMPLE_RATE * 2).putShort((short) 2).putShort((short) 16);
        out.put("data".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.putInt(pcm.length);
        ByteArrayOutputStream result = new ByteArrayOutputStream(header.length + pcm.length);
        try { result.write(header); result.write(pcm); }
        catch (IOException impossible) { throw new IllegalStateException(impossible); }
        return result.toByteArray();
    }

    private static final class PlatformAudioCaptureFactory implements AudioCaptureFactory {
        @Override public int minimumBufferSize() {
            return AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
        }

        @Override public AudioCaptureDevice create(int bufferSizeBytes) {
            AudioRecord audioRecord = new AudioRecord(MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSizeBytes);
            return new AudioCaptureDevice() {
                @Override public boolean initialized() { return audioRecord.getState() == AudioRecord.STATE_INITIALIZED; }
                @Override public void start() { audioRecord.startRecording(); }
                @Override public int read(short[] buffer, int offset, int count) {
                    return audioRecord.read(buffer, offset, count, AudioRecord.READ_BLOCKING);
                }
                @Override public void stop() { audioRecord.stop(); }
                @Override public void release() { audioRecord.release(); }
            };
        }
    }
}

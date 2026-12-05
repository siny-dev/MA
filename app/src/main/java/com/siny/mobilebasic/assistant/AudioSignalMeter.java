package com.siny.mobilebasic.assistant;

/** Measures captured PCM energy so the UI can distinguish an active mic from digital silence. */
final class AudioSignalMeter {
    private static final int MIN_PEAK_AMPLITUDE = 160;
    private static final int MIN_RMS_AMPLITUDE = 32;
    private static final int MIN_ACTIVE_SIGNAL_MILLIS = 80;
    private volatile int currentRms;
    private int maxRms;
    private int maxPeak;
    private long sampleCount;
    private long activeSampleCount;

    synchronized void reset() {
        currentRms = 0;
        maxRms = 0;
        maxPeak = 0;
        sampleCount = 0;
        activeSampleCount = 0;
    }

    synchronized void accept(short[] samples, int count) {
        if (samples == null || count <= 0) return;
        int length = Math.min(count, samples.length);
        long sumSquares = 0L;
        int peak = 0;
        for (int i = 0; i < length; i++) {
            int value = samples[i];
            int magnitude = Math.abs(value);
            peak = Math.max(peak, magnitude);
            if (magnitude >= MIN_RMS_AMPLITUDE) activeSampleCount++;
            sumSquares += (long) value * value;
        }
        int rms = (int) Math.sqrt((double) sumSquares / length);
        currentRms = rms;
        maxRms = Math.max(maxRms, rms);
        maxPeak = Math.max(maxPeak, peak);
        sampleCount += length;
    }

    int currentRms() { return currentRms; }

    synchronized boolean hasSignal() {
        // Button/phone handling bursts can have a high peak but are not a spoken utterance.
        // Require sustained activity while retaining the quiet-speech amplitude threshold.
        long minimumActiveSamples = (long) PcmAudioRecorder.SAMPLE_RATE * MIN_ACTIVE_SIGNAL_MILLIS / 1000L;
        return sampleCount > 0 && activeSampleCount >= minimumActiveSamples
                && (maxRms >= MIN_RMS_AMPLITUDE || maxPeak >= MIN_PEAK_AMPLITUDE);
    }
}

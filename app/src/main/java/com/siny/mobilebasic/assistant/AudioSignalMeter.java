package com.siny.mobilebasic.assistant;

/** Measures captured PCM energy so the UI can distinguish an active mic from digital silence. */
final class AudioSignalMeter {
    private static final int MIN_PEAK_AMPLITUDE = 160;
    private static final int MIN_RMS_AMPLITUDE = 32;
    private volatile int currentRms;
    private int maxRms;
    private int maxPeak;
    private long sampleCount;

    synchronized void reset() {
        currentRms = 0;
        maxRms = 0;
        maxPeak = 0;
        sampleCount = 0;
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
        return sampleCount > 0 && (maxRms >= MIN_RMS_AMPLITUDE || maxPeak >= MIN_PEAK_AMPLITUDE);
    }
}

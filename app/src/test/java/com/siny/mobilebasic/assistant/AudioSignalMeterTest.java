package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class AudioSignalMeterTest {
    @Test public void digitalSilenceIsNotReportedAsCapturedSpeech() {
        AudioSignalMeter meter = new AudioSignalMeter();
        meter.accept(new short[4096], 4096);

        assertEquals(0, meter.currentRms());
        assertFalse(meter.hasSignal());
    }

    @Test public void quietButNonzeroSpeechLevelIsDetected() {
        AudioSignalMeter meter = new AudioSignalMeter();
        short[] quietVoice = new short[4096];
        for (int i = 0; i < quietVoice.length; i++) quietVoice[i] = (short) ((i % 2 == 0) ? 180 : -180);

        meter.accept(quietVoice, quietVoice.length);

        assertTrue(meter.currentRms() >= 160);
        assertTrue(meter.hasSignal());
    }

    @Test public void resetDoesNotCarryAFormerRecordingIntoTheNextPress() {
        AudioSignalMeter meter = new AudioSignalMeter();
        short[] voice = new short[512];
        voice[0] = 1200;
        meter.accept(voice, voice.length);
        assertTrue(meter.hasSignal());

        meter.reset();

        assertEquals(0, meter.currentRms());
        assertFalse(meter.hasSignal());
    }
}

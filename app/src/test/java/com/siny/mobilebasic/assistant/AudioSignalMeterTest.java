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

    @Test public void isolatedTouchOrHandlingClickIsNotMistakenForASpokenRequest() {
        AudioSignalMeter meter = new AudioSignalMeter();
        short[] silenceWithOneClick = new short[4096];
        silenceWithOneClick[120] = 4000;

        meter.accept(silenceWithOneClick, silenceWithOneClick.length);

        assertFalse("a single handling click should not be sent to Gemini as speech", meter.hasSignal());
    }

    @Test public void shortPhoneHandlingBurstIsNotMistakenForAnUtterance() {
        AudioSignalMeter meter = new AudioSignalMeter();
        short[] silenceWithHandlingBurst = new short[4096];
        // A 40 ms burst models brushing/tapping the phone while pressing the large mic button.
        for (int i = 0; i < PcmAudioRecorder.SAMPLE_RATE * 40 / 1000; i++)
            silenceWithHandlingBurst[i] = (short) ((i % 2 == 0) ? 4000 : -4000);

        meter.accept(silenceWithHandlingBurst, silenceWithHandlingBurst.length);

        assertFalse("brief handling noise should not trigger an AI request", meter.hasSignal());
    }

    @Test public void sustainedLowVoiceLevelStillCountsAsSpeech() {
        AudioSignalMeter meter = new AudioSignalMeter();
        short[] lowVoice = new short[4096];
        for (int i = 0; i < lowVoice.length; i++) lowVoice[i] = (short) ((i % 2 == 0) ? 40 : -40);

        meter.accept(lowVoice, lowVoice.length);

        assertTrue("quiet speech must remain detectable", meter.hasSignal());
    }

    @Test public void resetDoesNotCarryAFormerRecordingIntoTheNextPress() {
        AudioSignalMeter meter = new AudioSignalMeter();
        short[] voice = new short[2048];
        for (int i = 0; i < voice.length; i++) voice[i] = (short) ((i % 2 == 0) ? 1200 : -1200);
        meter.accept(voice, voice.length);
        assertTrue(meter.hasSignal());

        meter.reset();

        assertEquals(0, meter.currentRms());
        assertFalse(meter.hasSignal());
    }
}

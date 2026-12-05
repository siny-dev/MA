package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.Manifest;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class AndroidAudioCaptureInstrumentationTest {
    @Test public void androidMicrophoneCanCaptureStopAndStartAgainWithoutAStuckSession() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        String packageName = instrumentation.getTargetContext().getPackageName();
        instrumentation.getUiAutomation().grantRuntimePermission(packageName, Manifest.permission.RECORD_AUDIO);

        PcmAudioRecorder recorder = new PcmAudioRecorder();
        try {
            byte[] firstCapture = captureHalfSecond(recorder);
            assertWav(firstCapture);

            byte[] secondCapture = captureHalfSecond(recorder);
            assertWav(secondCapture);

            for (int attempt = 3; attempt <= 8; attempt++) {
                byte[] repeatedCapture = captureHalfSecond(recorder);
                assertWav(repeatedCapture);
            }
        } finally {
            recorder.cancel();
        }
    }

    private static byte[] captureHalfSecond(PcmAudioRecorder recorder) throws Exception {
        recorder.start();
        SystemClock.sleep(650L);
        return recorder.stopAndGetWav();
    }

    private static void assertWav(byte[] audio) {
        assertTrue("a released microphone press should produce a WAV payload", audio.length > 44);
        assertEquals('R', audio[0]);
        assertEquals('I', audio[1]);
        assertEquals('F', audio[2]);
        assertEquals('F', audio[3]);
        assertEquals('W', audio[8]);
        assertEquals('A', audio[9]);
        assertEquals('V', audio[10]);
        assertEquals('E', audio[11]);
    }
}

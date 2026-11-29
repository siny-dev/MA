package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public final class ClovaSpeechClientTest {
    @Test public void usesCurrentNaverCsrShortSpeechEndpoint() {
        assertEquals("https://naveropenapi.apigw.ntruss.com/recog/v1/stt?lang=Kor",
                ClovaSpeechClient.ENDPOINT);
    }
}

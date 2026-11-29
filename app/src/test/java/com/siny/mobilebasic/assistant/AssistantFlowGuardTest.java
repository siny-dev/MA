package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicReference;

public final class AssistantFlowGuardTest {
    @Test public void newerDestinationInvalidatesSlowOldResponseWithoutChangingNewState() {
        AssistantFlowGuard guard = new AssistantFlowGuard();
        AtomicReference<String> state = new AtomicReference<>("idle");
        long oldRequest = guard.begin(() -> state.set("searching-old"));

        assertTrue(guard.invalidateIf(() -> "searching-old".equals(state.get()),
                () -> state.set("idle")));
        long currentRequest = guard.begin(() -> state.set("searching-new"));

        assertFalse(guard.applyIfCurrent(oldRequest, () -> state.set("old-candidate")));
        assertTrue(guard.applyIfCurrent(currentRequest, () -> state.set("new-candidate")));
        assertEquals("new-candidate", state.get());
    }

    @Test public void conditionThatDoesNotMatchKeepsCurrentRequestValid() {
        AssistantFlowGuard guard = new AssistantFlowGuard();
        long request = guard.begin(null);
        assertFalse(guard.invalidateIf(() -> false, () -> { throw new AssertionError("must not invalidate"); }));
        assertTrue(guard.isCurrent(request));
    }
}

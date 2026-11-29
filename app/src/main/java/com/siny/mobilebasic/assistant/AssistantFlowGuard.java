package com.siny.mobilebasic.assistant;

import java.util.function.BooleanSupplier;

/** Prevents a slow assistant response from replacing a newer destination request. */
public final class AssistantFlowGuard {
    private long generation;

    public synchronized long begin(Runnable initialize) {
        generation++;
        if (initialize != null) initialize.run();
        return generation;
    }

    public synchronized boolean invalidateIf(BooleanSupplier condition, Runnable invalidate) {
        if (condition == null || !condition.getAsBoolean()) return false;
        generation++;
        if (invalidate != null) invalidate.run();
        return true;
    }

    public synchronized boolean isCurrent(long request) {
        return request == generation;
    }

    public synchronized boolean applyIfCurrent(long request, Runnable action) {
        if (request != generation) return false;
        if (action != null) action.run();
        return true;
    }
}

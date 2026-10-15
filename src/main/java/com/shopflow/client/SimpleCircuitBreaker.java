/*
package com.shopflow.client;

public class SimpleCircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final long openMillis;

    private State state = State.CLOSED;
    private int consecutiveFailures = 0;
    private long openedAt = 0;

    public SimpleCircuitBreaker(int failureThreshold, long openMillis) {
        this.failureThreshold = failureThreshold;
        this.openMillis = openMillis;
    }

    // Should this call be allowed to go out at all?
    public synchronized boolean allowRequest() {
        if (state == State.CLOSED) {
            return true;
        }
        if (state == State.OPEN) {
            if (System.currentTimeMillis() - openedAt >= openMillis) {
                state = State.HALF_OPEN;     // waited long enough: allow ONE trial call
                return true;
            }
            return false;                    // still cooling down: fail fast
        }
        return false;                        // HALF_OPEN: a trial is already in flight
    }

    public synchronized void recordSuccess() {
        consecutiveFailures = 0;
        state = State.CLOSED;
    }

    public synchronized void recordFailure() {
        if (state == State.HALF_OPEN) {      // the trial failed: back to OPEN
            open();
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) {
            open();
        }
    }

    private void open() {
        state = State.OPEN;
        openedAt = System.currentTimeMillis();
    }

    public synchronized State getState() {
        return state;
    }
}*/

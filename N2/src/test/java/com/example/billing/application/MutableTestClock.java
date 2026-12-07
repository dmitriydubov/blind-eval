package com.example.billing.application;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * UTC clock whose instant a unit test sets explicitly.
 */
public final class MutableTestClock extends Clock {

    private Instant now;

    public MutableTestClock(Instant now) {
        this.now = now;
    }

    public void set(Instant next) {
        this.now = next;
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return now;
    }
}

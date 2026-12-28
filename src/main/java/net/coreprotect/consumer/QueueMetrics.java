package net.coreprotect.consumer;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

import net.coreprotect.language.Phrase;

public final class QueueMetrics {

    private long sampleTime;
    private long sampleCount;
    private long lookupStarted;
    private long lookupNanos;
    private volatile long lastCommit;

    synchronized void reset() {
        sampleTime = 0;
        sampleCount = 0;
        lookupStarted = 0;
        lookupNanos = 0;
        lastCommit = 0;
    }

    void committed() {
        lastCommit = System.nanoTime();
    }

    synchronized void beginLookup() {
        lookupStarted = System.nanoTime();
    }

    synchronized void endLookup() {
        if (lookupStarted != 0) {
            lookupNanos += System.nanoTime() - lookupStarted;
            lookupStarted = 0;
        }
    }

    synchronized Snapshot sample(long events, long updates, Phrase state) {
        long committed = lastCommit;
        long now = System.nanoTime();
        long elapsed = now - sampleTime;
        double rate = Double.NaN;
        if (sampleTime == 0 || elapsed >= TimeUnit.SECONDS.toNanos(1)) {
            if (sampleTime != 0) {
                rate = (events + updates - sampleCount) * 1_000_000_000.0 / elapsed;
            }
            sampleTime = now;
            sampleCount = events + updates;
        }
        long paused = lookupNanos + (lookupStarted == 0 ? 0 : now - lookupStarted);
        return new Snapshot(events, updates, rate, committed == 0 ? -1 : TimeUnit.NANOSECONDS.toSeconds(now - committed),
                TimeUnit.NANOSECONDS.toMillis(paused), state);
    }

    public static final class Snapshot {
        public final long events;
        public final long updates;
        public final double netRate;
        public final long commitAgeSeconds;
        public final long lookupPauseMillis;
        public final Phrase state;

        private Snapshot(long events, long updates, double netRate, long commitAgeSeconds, long lookupPauseMillis, Phrase state) {
            this.events = events;
            this.updates = updates;
            this.netRate = netRate;
            this.commitAgeSeconds = commitAgeSeconds;
            this.lookupPauseMillis = lookupPauseMillis;
            this.state = state;
        }

        public long total() {
            return events + updates;
        }

        public String counts() {
            String change = Double.isNaN(netRate) ? "—" : String.format(Locale.ROOT, "%+.1f", netRate);
            return Phrase.build(Phrase.STATUS_QUEUE_COUNTS, String.format(Locale.ROOT, "%,d", events),
                    String.format(Locale.ROOT, "%,d", updates), change);
        }

        public String timing() {
            String age = commitAgeSeconds < 0 ? "—" : Phrase.build(Phrase.STATUS_QUEUE_AGO, Long.toString(commitAgeSeconds));
            return Phrase.build(Phrase.STATUS_QUEUE_TIMING, Phrase.build(state), age, String.format(Locale.ROOT, "%,d", lookupPauseMillis));
        }
    }
}

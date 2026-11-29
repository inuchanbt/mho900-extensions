package mho984.pd;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/** Tracks the most recent packet-bearing view on one input, on the decode worker. */
public final class WaveformReplay {
    private static final long REPLAY_WINDOW_MS = 2000;
    private final MessageDigest sha256;
    private byte[] lastDigest;
    private int lastSamples;
    private double lastOrigin, lastInterval;
    private long lastSeen, runStarted;
    private boolean running, lastSeenRunning;
    private String lastNativeId, historyId;

    public WaveformReplay() {
        try {
            sha256 = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public void observeRunState(boolean isRunning, long now) {
        if (isRunning && !running) runStarted = now;
        running = isRunning;
    }

    /** Indicates when the unchanged native view is still published between decodes. */
    public void stillDisplayed(String nativeId, long now) {
        if (nativeId.equals(lastNativeId)) {
            lastSeen = now;
            lastSeenRunning = running;
        }
    }

    public static final class Match {
        public final String recordId;
        public final boolean newAlias;

        private Match(String recordId, boolean newAlias) {
            this.recordId = recordId;
            this.newAlias = newAlias;
        }
    }

    /** Same samples and trigger-relative axis are required. A new crop of an alias
     * keeps its canonical record ID so PacketHistory can merge packets by position.
     */
    public Match identify(String nativeId, int samples, double origin, double interval,
                          byte[] packedSamples, long now) {
        byte[] digest = sha256.digest(packedSamples);
        boolean newId = !nativeId.equals(lastNativeId);
        boolean matchingView = samples == lastSamples && origin == lastOrigin
                && interval == lastInterval && Arrays.equals(digest, lastDigest);
        // STOP may last minutes. Only the first seconds of RUN get that exception.
        boolean resumed = running && !lastSeenRunning && now - runStarted <= REPLAY_WINDOW_MS;
        boolean alias = newId && matchingView && (now - lastSeen <= REPLAY_WINDOW_MS || resumed);
        if (newId && !alias) historyId = nativeId;
        lastNativeId = nativeId;
        lastSamples = samples;
        lastOrigin = origin;
        lastInterval = interval;
        lastDigest = digest;
        stillDisplayed(nativeId, now);
        return new Match(historyId, alias);
    }
}

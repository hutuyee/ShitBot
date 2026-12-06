package haaa.shitbot.core.database;

import haaa.shitbot.core.util.HashUtil;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived cross-platform verification cache so one bind code can bind a sibling bot in dual-platform mode. */
public final class CrossPlatformBindCache {
    public static final long DEFAULT_GRACE_MILLIS = 15_000L;
    private static final int MAX_WRONG_ATTEMPTS = 3;

    public enum MatchStatus {
        ABSENT,
        INVALID_CODE,
        VALID
    }

    private static final class Entry {
        private final String salt;
        private final String hash;
        private final String consumedPlatform;
        private final long expiresAt;
        private int wrongAttempts;

        private Entry(String salt, String hash, String consumedPlatform, long expiresAt) {
            this.salt = salt;
            this.hash = hash;
            this.consumedPlatform = consumedPlatform;
            this.expiresAt = expiresAt;
        }
    }

    private final long graceMillis;
    private final Map<String, Entry> entries = new ConcurrentHashMap<String, Entry>();

    public CrossPlatformBindCache() {
        this(DEFAULT_GRACE_MILLIS);
    }

    public CrossPlatformBindCache(long graceMillis) {
        this.graceMillis = graceMillis;
    }

    public synchronized void record(String playerName,
                                    String salt,
                                    String hash,
                                    String consumedPlatform,
                                    long codeExpiresAt,
                                    long now) {
        purgeExpired(now);
        if (playerName == null || salt == null || hash == null || consumedPlatform == null) {
            return;
        }
        long deadline = Math.min(codeExpiresAt, now + graceMillis);
        if (deadline > now) {
            entries.put(playerName, new Entry(salt, hash, consumedPlatform, deadline));
        }
    }

    public synchronized MatchStatus inspect(String playerName, String platform, String submittedCode, long now) {
        purgeExpired(now);
        Entry entry = entries.get(playerName);
        if (entry == null || platform == null || platform.equals(entry.consumedPlatform)) {
            return MatchStatus.ABSENT;
        }
        String submittedHash = HashUtil.sha256Hex(entry.salt, submittedCode);
        if (!HashUtil.constantTimeEquals(entry.hash, submittedHash)) {
            entry.wrongAttempts++;
            if (entry.wrongAttempts >= MAX_WRONG_ATTEMPTS) {
                entries.remove(playerName);
            }
            return MatchStatus.INVALID_CODE;
        }
        return MatchStatus.VALID;
    }

    public synchronized void consume(String playerName) {
        entries.remove(playerName);
    }

    public synchronized void invalidate(String playerName) {
        if (playerName != null) {
            entries.remove(playerName);
        }
    }

    private void purgeExpired(long now) {
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            if (iterator.next().getValue().expiresAt <= now) {
                iterator.remove();
            }
        }
    }
}

package haaa.shitbot.core.database;

import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.util.HashUtil;
import org.junit.Test;

import static org.junit.Assert.*;

public class CrossPlatformBindCacheTest {
    @Test
    public void grantsSingleUseSiblingGraceAcrossPlatformsOnly() {
        CrossPlatformBindCache cache = new CrossPlatformBindCache(15_000L);
        String salt = "0123456789abcdef";
        String hash = HashUtil.sha256Hex(salt, "ABCD");
        long now = 1_000_000L;

        cache.record("Steve", salt, hash, BotIdentity.ONEBOT, now + 60_000L, now);
        assertEquals(CrossPlatformBindCache.MatchStatus.ABSENT,
                cache.inspect("Steve", BotIdentity.ONEBOT, "ABCD", now + 100L));
        assertEquals(CrossPlatformBindCache.MatchStatus.VALID,
                cache.inspect("Steve", BotIdentity.QQ_OFFICIAL, "ABCD", now + 100L));

        cache.consume("Steve");
        assertEquals(CrossPlatformBindCache.MatchStatus.ABSENT,
                cache.inspect("Steve", BotIdentity.QQ_OFFICIAL, "ABCD", now + 200L));
    }

    @Test
    public void dropsGraceOnExpiryWrongAttemptsOrInvalidation() {
        CrossPlatformBindCache cache = new CrossPlatformBindCache(5_000L);
        String salt = "fedcba9876543210";
        String hash = HashUtil.sha256Hex(salt, "WXYZ");
        long now = 2_000_000L;

        cache.record("Alex", salt, hash, BotIdentity.QQ_OFFICIAL, now + 60_000L, now);
        assertEquals(CrossPlatformBindCache.MatchStatus.INVALID_CODE,
                cache.inspect("Alex", BotIdentity.ONEBOT, "0001", now + 10L));
        assertEquals(CrossPlatformBindCache.MatchStatus.INVALID_CODE,
                cache.inspect("Alex", BotIdentity.ONEBOT, "0002", now + 20L));
        assertEquals(CrossPlatformBindCache.MatchStatus.INVALID_CODE,
                cache.inspect("Alex", BotIdentity.ONEBOT, "0003", now + 30L));
        // Fourth attempt sees ABSENT after lockout drops the grace entry.
        assertEquals(CrossPlatformBindCache.MatchStatus.ABSENT,
                cache.inspect("Alex", BotIdentity.ONEBOT, "WXYZ", now + 40L));

        cache.record("Alex", salt, hash, BotIdentity.QQ_OFFICIAL, now + 60_000L, now + 100L);
        cache.invalidate("Alex");
        assertEquals(CrossPlatformBindCache.MatchStatus.ABSENT,
                cache.inspect("Alex", BotIdentity.ONEBOT, "WXYZ", now + 110L));

        cache.record("Alex", salt, hash, BotIdentity.QQ_OFFICIAL, now + 2_000L, now + 1_000L);
        assertEquals(CrossPlatformBindCache.MatchStatus.ABSENT,
                cache.inspect("Alex", BotIdentity.ONEBOT, "WXYZ", now + 2_000L));
    }
}

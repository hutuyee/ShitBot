package haaa.shitbot.core.bot;

import org.junit.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static haaa.shitbot.core.bot.CommandBindingArbiter.Route.PRIMARY;
import static haaa.shitbot.core.bot.CommandBindingArbiter.Route.SECONDARY;
import static org.junit.Assert.*;

public class CommandBindingArbiterTest {
    private static final String ONEBOT = BotIdentity.ONEBOT;
    private static final String OFFICIAL = BotIdentity.QQ_OFFICIAL;

    private static boolean await(CompletableFuture<Boolean> future) throws Exception {
        return future.get(5, TimeUnit.SECONDS).booleanValue();
    }

    @Test
    public void boundPrimaryRepliesImmediatelyAndSilencesBoundSecondary() throws Exception {
        CommandBindingArbiter arbiter = new CommandBindingArbiter(60_000L);
        CompletableFuture<Boolean> primary = arbiter.decide(PRIMARY, ONEBOT, "inventory", true);
        assertTrue(primary.isDone());
        assertTrue(await(primary));
        assertFalse(await(arbiter.decide(SECONDARY, OFFICIAL, "inventory", true)));
    }

    @Test
    public void unboundPrimaryDefersToBoundSecondary() throws Exception {
        CommandBindingArbiter arbiter = new CommandBindingArbiter(60_000L);
        CompletableFuture<Boolean> primary = arbiter.decide(PRIMARY, ONEBOT, "inventory", false);
        assertFalse(primary.isDone());
        assertTrue(await(arbiter.decide(SECONDARY, OFFICIAL, "inventory", true)));
        assertFalse(await(primary));
    }

    @Test
    public void boundSecondaryArrivingFirstStillWaitsForPrimary() throws Exception {
        CommandBindingArbiter arbiter = new CommandBindingArbiter(60_000L);
        CompletableFuture<Boolean> secondary = arbiter.decide(SECONDARY, OFFICIAL, "profile", true);
        assertFalse(secondary.isDone());
        assertFalse(await(arbiter.decide(PRIMARY, ONEBOT, "profile", false)));
        assertTrue(await(secondary));

        CompletableFuture<Boolean> secondaryAgain = arbiter.decide(SECONDARY, OFFICIAL, "profile", true);
        assertTrue(await(arbiter.decide(PRIMARY, ONEBOT, "profile", true)));
        assertFalse(await(secondaryAgain));
    }

    @Test
    public void primaryRepliesNotBoundWhenBothUnbound() throws Exception {
        CommandBindingArbiter arbiter = new CommandBindingArbiter(60_000L);
        CompletableFuture<Boolean> primary = arbiter.decide(PRIMARY, ONEBOT, "inventory", false);
        assertFalse(await(arbiter.decide(SECONDARY, OFFICIAL, "inventory", false)));
        assertTrue(await(primary));
    }

    @Test
    public void waitingPlatformRepliesAfterTimeoutWhenSiblingNeverSawMessage() throws Exception {
        CommandBindingArbiter arbiter = new CommandBindingArbiter(100L);
        assertTrue(await(arbiter.decide(PRIMARY, ONEBOT, "inventory", false)));
        assertTrue(await(arbiter.decide(SECONDARY, OFFICIAL, "profile", true)));
    }

    @Test
    public void differentCommandsDoNotPair() throws Exception {
        CommandBindingArbiter arbiter = new CommandBindingArbiter(150L);
        CompletableFuture<Boolean> primary = arbiter.decide(PRIMARY, ONEBOT, "inventory\u0000A", false);
        assertFalse(await(arbiter.decide(SECONDARY, OFFICIAL, "inventory\u0000B", false)));
        assertTrue(await(primary));
    }
}

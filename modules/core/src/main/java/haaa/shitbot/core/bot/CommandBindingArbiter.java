package haaa.shitbot.core.bot;

import haaa.shitbot.core.config.BotSettings;
import haaa.shitbot.core.database.BindingRecord;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.util.NamedThreadFactory;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Binding-aware fallback for {@code bot.coordination.commands: priority} in dual-platform mode.
 *
 * <p>When both adapters receive the same plain-text command, each platform looks up the sender's binding
 * with its own identity (QQ number vs. official openid) and publishes the result here:</p>
 * <ul>
 *     <li>primary bound: replies immediately;</li>
 *     <li>primary unbound: waits briefly for the secondary; stays silent if the secondary is bound,
 *     otherwise replies the "not bound" message itself;</li>
 *     <li>secondary unbound: always silent;</li>
 *     <li>secondary bound: replies only when the primary reported "unbound" (or never saw the message).</li>
 * </ul>
 * <p>The two platforms share no group or user identifiers, so results are paired by command text within a
 * short window.</p>
 */
public final class CommandBindingArbiter {
    public static final long DEFAULT_WINDOW_MILLIS = 3_000L;

    public enum Route {
        /** Platform must not answer this command. */
        SKIP,
        /** Classic behavior: answer without consulting the sibling platform. */
        NORMAL,
        /** Highest-priority platform taking part in binding fallback. */
        PRIMARY,
        /** Lower-priority platform taking part in binding fallback. */
        SECONDARY;

        /** Whether usage/format errors (which are not binding dependent) may be replied on this route. */
        public boolean mayReplyDirectly() {
            return this == NORMAL || this == PRIMARY;
        }
    }

    private static final class Slot {
        private final String key;
        private final long createdAt;
        private final Map<String, Boolean> results = new LinkedHashMap<String, Boolean>();
        private final Map<String, CompletableFuture<Boolean>> waiters =
                new LinkedHashMap<String, CompletableFuture<Boolean>>();

        private Slot(String key, long createdAt) {
            this.key = key;
            this.createdAt = createdAt;
        }
    }

    private static final class SchedulerHolder {
        private static final ScheduledExecutorService SCHEDULER = create();

        private static ScheduledExecutorService create() {
            ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(
                    1, new NamedThreadFactory("shitbot-command-arbiter", true));
            executor.setRemoveOnCancelPolicy(true);
            return executor;
        }
    }

    private final long windowMillis;
    private final List<Slot> slots = new ArrayList<Slot>();

    public CommandBindingArbiter() {
        this(DEFAULT_WINDOW_MILLIS);
    }

    public CommandBindingArbiter(long windowMillis) {
        this.windowMillis = Math.max(1L, windowMillis);
    }

    /** Resolves how the receiving platform should treat a binding-dependent command. */
    public static Route route(BotSettings settings, BotClient client, GroupMessage message) {
        String platform = message.getPlatform();
        boolean allowed = BotCoordination.allows(settings, client, BotSettings.Capability.COMMANDS, platform);
        if (!message.isDirectMessage() && BotCoordination.usesBindingFallback(settings, platform)) {
            return allowed ? Route.PRIMARY : Route.SECONDARY;
        }
        return allowed ? Route.NORMAL : Route.SKIP;
    }

    /** Route for commands that do not depend on the sender's binding: only the classic gate applies. */
    public static Route routeWithoutBinding(Route route) {
        if (route == Route.PRIMARY) return Route.NORMAL;
        if (route == Route.SECONDARY) return Route.SKIP;
        return route;
    }

    /**
     * Looks up bindings when required and completes with {@code true} when this platform should run the command.
     * Lookup failures let the primary continue (so it reports the error) and silence the secondary.
     */
    public CompletableFuture<Boolean> decideAfterLookup(final Route route,
                                                        final String platform,
                                                        final String key,
                                                        Supplier<CompletableFuture<List<BindingRecord>>> lookup,
                                                        final Predicate<List<BindingRecord>> bound) {
        if (route == Route.NORMAL) return CompletableFuture.completedFuture(Boolean.TRUE);
        if (route == Route.SKIP) return CompletableFuture.completedFuture(Boolean.FALSE);
        CompletableFuture<List<BindingRecord>> bindings;
        try {
            bindings = lookup.get();
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(Boolean.valueOf(route == Route.PRIMARY));
        }
        final CompletableFuture<Boolean> result = new CompletableFuture<Boolean>();
        bindings.whenComplete((records, throwable) -> {
            if (throwable != null) {
                result.complete(Boolean.valueOf(route == Route.PRIMARY));
                return;
            }
            boolean isBound = records != null && !records.isEmpty() && bound.test(records);
            decide(route, platform, key, isBound).whenComplete((reply, failure) ->
                    result.complete(Boolean.valueOf(failure == null ? reply.booleanValue() : route == Route.PRIMARY)));
        });
        return result;
    }

    /** Publishes this platform's binding result and completes with whether it should reply. */
    public CompletableFuture<Boolean> decide(Route route, String platform, String key, boolean bound) {
        if (route == Route.NORMAL) return CompletableFuture.completedFuture(Boolean.TRUE);
        if (route == Route.SKIP) return CompletableFuture.completedFuture(Boolean.FALSE);
        boolean primary = route == Route.PRIMARY;
        List<CompletableFuture<Boolean>> siblingsToResolve = new ArrayList<CompletableFuture<Boolean>>();
        List<CompletableFuture<Boolean>> expired = new ArrayList<CompletableFuture<Boolean>>();
        CompletableFuture<Boolean> own;
        synchronized (this) {
            long now = System.currentTimeMillis();
            purgeExpired(now, expired);
            Slot slot = findOpenSlot(key, platform);
            if (slot == null) {
                slot = new Slot(key, now);
                slots.add(slot);
            }
            slot.results.put(platform, Boolean.valueOf(bound));
            // A waiting sibling replies only if this platform is unbound.
            for (CompletableFuture<Boolean> waiter : slot.waiters.values()) {
                siblingsToResolve.add(waiter);
            }
            slot.waiters.clear();
            Boolean sibling = siblingResult(slot, platform);
            if (primary && bound) {
                own = CompletableFuture.completedFuture(Boolean.TRUE);
            } else if (!primary && !bound) {
                own = CompletableFuture.completedFuture(Boolean.FALSE);
            } else if (sibling != null) {
                own = CompletableFuture.completedFuture(Boolean.valueOf(!sibling.booleanValue()));
            } else {
                final CompletableFuture<Boolean> waiter = new CompletableFuture<Boolean>();
                slot.waiters.put(platform, waiter);
                SchedulerHolder.SCHEDULER.schedule(() -> timeout(waiter), windowMillis, TimeUnit.MILLISECONDS);
                own = waiter;
            }
            if (slot.results.size() >= 2 && slot.waiters.isEmpty()) {
                slots.remove(slot);
            }
        }
        for (CompletableFuture<Boolean> waiter : expired) {
            waiter.complete(Boolean.TRUE);
        }
        Boolean siblingReply = Boolean.valueOf(!bound);
        for (CompletableFuture<Boolean> waiter : siblingsToResolve) {
            waiter.complete(siblingReply);
        }
        return own;
    }

    private void timeout(CompletableFuture<Boolean> waiter) {
        synchronized (this) {
            Iterator<Slot> iterator = slots.iterator();
            while (iterator.hasNext()) {
                Slot slot = iterator.next();
                if (slot.waiters.values().remove(waiter) && slot.waiters.isEmpty()) {
                    iterator.remove();
                }
            }
        }
        // No sibling answered in time: the waiting platform is the only one able to reply.
        waiter.complete(Boolean.TRUE);
    }

    private Slot findOpenSlot(String key, String platform) {
        for (Slot slot : slots) {
            if (slot.key.equals(key) && !slot.results.containsKey(platform)) {
                return slot;
            }
        }
        return null;
    }

    private static Boolean siblingResult(Slot slot, String platform) {
        for (Map.Entry<String, Boolean> entry : slot.results.entrySet()) {
            if (!entry.getKey().equals(platform)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private void purgeExpired(long now, List<CompletableFuture<Boolean>> timedOut) {
        Iterator<Slot> iterator = slots.iterator();
        while (iterator.hasNext()) {
            Slot slot = iterator.next();
            if (now - slot.createdAt >= windowMillis) {
                timedOut.addAll(slot.waiters.values());
                iterator.remove();
            }
        }
    }
}

package haaa.shitbot.core.config;

import haaa.shitbot.core.bot.AllowGroupCommand;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.NamedThreadFactory;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Persisted group enrollment, separate from immutable runtime settings. */
public final class GroupAllowlist implements AutoCloseable {
    private static final ConcurrentMap<Path, FileState> FILES = new ConcurrentHashMap<Path, FileState>();
    private final FileState state;
    private final ConfigResources resources;
    private final String officialAppId;
    private final boolean allowAllOneBot;
    private final boolean allowAllOfficial;
    private final Set<String> oneBotGroups = new CopyOnWriteArraySet<String>();
    private final Set<String> officialGroups = new CopyOnWriteArraySet<String>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<CompletableFuture<Boolean>> pending = Collections.newSetFromMap(
            new ConcurrentHashMap<CompletableFuture<Boolean>, Boolean>());
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(16), new NamedThreadFactory("shitbot-group-allowlist", true),
            new ThreadPoolExecutor.AbortPolicy());

    public GroupAllowlist(Settings settings, PlatformBridge platform) {
        Path directory = platform.getDataDirectory().toAbsolutePath().normalize();
        Path file = directory.resolve("config.yml");
        state = FILES.computeIfAbsent(file, ignored -> new FileState());
        resources = new ConfigResources(directory, name -> null, platform::info, platform.getPluginVersion());
        allowAllOneBot = settings.getOneBot().isAllowAllGroups();
        QqOfficialSettings official = settings.getBot().usesOfficial() ? settings.getBot().getOfficial() : null;
        officialAppId = official == null ? "" : official.getAppId();
        allowAllOfficial = official != null && official.isAllowAllGroups();
        for (Long id : settings.getOneBot().getAllowedGroupIds()) {
            if (id != null && id.longValue() > 0) oneBotGroups.add(id.toString());
        }
        if (official != null) officialGroups.addAll(official.getAllowedGroupOpenIds());
        writer.allowCoreThreadTimeOut(true);
        synchronized (state) {
            try {
                if (Files.exists(file)) {
                    oneBotGroups.clear();
                    oneBotGroups.addAll(resources.readAllowedGroupIds(BotIdentity.ONEBOT, null));
                    if (official != null) {
                        officialGroups.clear();
                        officialGroups.addAll(resources.readAllowedGroupIds(BotIdentity.QQ_OFFICIAL, officialAppId));
                    }
                }
            } catch (IOException failure) {
                throw new IllegalStateException("Unable to load the current group allowlist", failure);
            }
            cleanSubscribers();
            state.subscribers.add(new WeakReference<GroupAllowlist>(this));
        }
    }

    public boolean isAllowed(String platform, String group) {
        if (BotIdentity.ONEBOT.equals(platform)) return allowAllOneBot || oneBotGroups.contains(group);
        if (BotIdentity.QQ_OFFICIAL.equals(platform)) return allowAllOfficial || officialGroups.contains(group);
        return false;
    }

    public List<String> targets(String platform) {
        Set<String> groups = BotIdentity.ONEBOT.equals(platform) ? oneBotGroups
                : BotIdentity.QQ_OFFICIAL.equals(platform) ? officialGroups : Collections.<String>emptySet();
        return Collections.unmodifiableList(new ArrayList<String>(groups));
    }

    public boolean canEnroll(GroupMessage message) {
        if (closed.get() || !message.isGroupOwner()) return false;
        if (BotIdentity.ONEBOT.equals(message.getPlatform())) {
            return message.getUserKey().equals(message.getBindingId());
        }
        return BotIdentity.QQ_OFFICIAL.equals(message.getPlatform())
                && message.getBindingId().equals("qqbot:" + officialAppId + ":g:"
                        + message.getGroupKey() + ':' + message.getUserKey());
    }

    public CompletableFuture<Boolean> allow(GroupMessage message) {
        if (message.isDirectMessage() || !AllowGroupCommand.isRequest(message.getRawMessage())) {
            return FutureUtil.failedFuture(new UnauthorizedEnrollmentException());
        }
        if (closed.get()) return FutureUtil.failedFuture(new IllegalStateException("Group allowlist is closed"));
        String platform = message.getPlatform();
        if (BotIdentity.QQ_OFFICIAL.equals(platform) && !message.getBindingId().startsWith(
                "qqbot:" + officialAppId + ":g:" + message.getGroupKey() + ':')) {
            return FutureUtil.failedFuture(new IllegalArgumentException("Official group identity does not match this application"));
        }
        CompletableFuture<Boolean> result = new CompletableFuture<Boolean>();
        pending.add(result);
        result.whenComplete((value, failure) -> pending.remove(result));
        try {
            writer.execute(() -> {
                try {
                    boolean changed;
                    synchronized (state) {
                        if (closed.get()) throw new IOException("Group allowlist was closed");
                        if (!canEnroll(message)) throw new UnauthorizedEnrollmentException();
                        changed = resources.addAllowedGroup(platform, message.getGroupKey(), officialAppId);
                        // Cover both the active runtime and any replacement already loading.
                        cleanSubscribers();
                        for (WeakReference<GroupAllowlist> reference : state.subscribers) {
                            GroupAllowlist target = reference.get();
                            if (target == null) continue;
                            if (BotIdentity.ONEBOT.equals(platform)) target.oneBotGroups.add(message.getGroupKey());
                            else if (officialAppId.equals(target.officialAppId)) target.officialGroups.add(message.getGroupKey());
                        }
                    }
                    result.complete(changed);
                } catch (Exception failure) { result.completeExceptionally(failure); }
            });
        } catch (RejectedExecutionException rejected) { result.completeExceptionally(rejected); }
        return result;
    }

    private void cleanSubscribers() {
        Iterator<WeakReference<GroupAllowlist>> iterator = state.subscribers.iterator();
        while (iterator.hasNext()) {
            GroupAllowlist value = iterator.next().get();
            if (value == null || value.closed.get()) iterator.remove();
        }
    }

    public boolean isClosed() { return closed.get(); }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        writer.shutdownNow();
        for (CompletableFuture<Boolean> request : pending) {
            request.completeExceptionally(new IllegalStateException("Group allowlist closed"));
        }
        synchronized (state) { cleanSubscribers(); }
    }

    private static final class FileState {
        final List<WeakReference<GroupAllowlist>> subscribers = new ArrayList<WeakReference<GroupAllowlist>>();
    }

    public static final class UnauthorizedEnrollmentException extends IllegalArgumentException {
        private UnauthorizedEnrollmentException() { super("This account is not authorized to enroll plugin groups"); }
    }
}

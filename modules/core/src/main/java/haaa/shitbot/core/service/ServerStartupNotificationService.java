package haaa.shitbot.core.service;

import haaa.shitbot.core.config.BotSettings;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotCoordination;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Sends one configured startup notice after OneBot becomes available. */
public final class ServerStartupNotificationService {
    private final Settings.ServerStartupNotice noticeSettings;
    private final BotSettings botSettings;
    private final PlatformBridge platform;
    private final BotClient client;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final State state;

    /** Kept by the platform plugin so an unconfirmed notice survives runtime replacement. */
    public static final class State {
        private final AtomicBoolean flushing = new AtomicBoolean();
        private final AtomicBoolean reconnectWhileFlushing = new AtomicBoolean();
        private final Set<String> deliveredGroups = Collections.synchronizedSet(new HashSet<String>());
        private volatile String pendingServerName;
        private final java.util.concurrent.atomic.AtomicReference<ServerStartupNotificationService> activeService =
                new java.util.concurrent.atomic.AtomicReference<ServerStartupNotificationService>();
    }

    public ServerStartupNotificationService(Settings settings,
                                            PlatformBridge platform,
                                            BotClient client) {
        this(settings, platform, client, new State());
    }

    public ServerStartupNotificationService(Settings settings, PlatformBridge platform,
                                            BotClient client, State state) {
        this.noticeSettings = settings.getOneBot().getServerStartupNotice();
        this.botSettings = settings.getBot();
        this.platform = platform;
        this.client = client;
        this.state = state;
    }

    public void request(String serverName) {
        if (!noticeSettings.isEnabled() || closed.get()) {
            return;
        }
        state.activeService.set(this);
        state.pendingServerName = cleanServerName(serverName);
        state.deliveredGroups.clear();
        List<String> groups = client.getProactiveTargetGroupIds();
        if (groups.isEmpty()) {
            platform.warn("Server startup notice is enabled, but no active bot has a proactive target group "
                    + "(onebot.allowed-group-ids, or qq-official.allowed-group-openids with "
                    + "qq-official.allow-proactive-messages=true); there is no explicit group to notify.");
            return;
        }
        flushIfConnected();
    }

    public void onConnected() {
        if (closed.get() || !noticeSettings.isEnabled()) return;
        state.activeService.set(this);
        state.reconnectWhileFlushing.set(true);
        flushIfConnected();
    }

    public void close() {
        closed.set(true);
        state.activeService.compareAndSet(this, null);
    }

    private void flushIfConnected() {
        final String serverName = state.pendingServerName;
        if (closed.get() || !noticeSettings.isEnabled() || serverName == null || !client.isConnected()
                || !state.flushing.compareAndSet(false, true)) {
            return;
        }
        state.reconnectWhileFlushing.set(false);
        final List<String> remaining = new ArrayList<String>();
        final List<String> targetGroups = targetGroups();
        if (targetGroups.isEmpty()) {
            state.flushing.set(false);
            return;
        }
        for (String groupId : targetGroups) {
            if (!state.deliveredGroups.contains(groupId)) {
                remaining.add(groupId);
            }
        }
        if (remaining.isEmpty()) {
            state.pendingServerName = null;
            state.flushing.set(false);
            state.reconnectWhileFlushing.set(false);
            return;
        }

        final String message = formatMessage(serverName);
        List<CompletableFuture<?>> sends = new ArrayList<CompletableFuture<?>>(remaining.size());
        for (final String groupId : remaining) {
            CompletableFuture<?> send = client.sendGroupText(groupId, message, null)
                    .thenRun(new Runnable() {
                        @Override
                        public void run() {
                            state.deliveredGroups.add(groupId);
                        }
                    });
            sends.add(send);
        }
        CompletableFuture.allOf(sends.toArray(new CompletableFuture<?>[sends.size()]))
                .whenComplete(new java.util.function.BiConsumer<Void, Throwable>() {
                    @Override
                    public void accept(Void ignored, Throwable throwable) {
                        if (throwable != null && !closed.get()) {
                            platform.warn("Unable to send server startup notice to every configured group: "
                                    + errorMessage(throwable));
                        }
                        if (state.deliveredGroups.containsAll(remaining)
                                && state.deliveredGroups.containsAll(targetGroups)) {
                            state.pendingServerName = null;
                            platform.info("Server startup notice sent for " + serverName + '.');
                        }
                        state.flushing.set(false);
                        if (state.reconnectWhileFlushing.getAndSet(false)) {
                            ServerStartupNotificationService active = state.activeService.get();
                            if (active != null) active.flushIfConnected();
                        }
                    }
                });
    }

    private String formatMessage(String serverName) {
        return noticeSettings.getMessage()
                .replace("%server%", serverName)
                .replace("%platform%", platform.getPlatformName());
    }

    private List<String> targetGroups() {
        // Passive-only platforms cannot deliver a notice that was not triggered by a group message.
        return BotCoordination.filterProactiveTargets(
                botSettings, client, client.getProactiveTargetGroupIds(), BotSettings.Capability.SERVER_STARTUP);
    }

    private String cleanServerName(String serverName) {
        if (serverName == null || serverName.trim().isEmpty()) {
            return platform.getPlatformName();
        }
        return serverName.trim();
    }

    private String errorMessage(Throwable throwable) {
        Throwable cause = FutureUtil.unwrap(throwable);
        String message = cause.getMessage();
        return message == null || message.trim().isEmpty()
                ? cause.getClass().getSimpleName()
                : message;
    }
}

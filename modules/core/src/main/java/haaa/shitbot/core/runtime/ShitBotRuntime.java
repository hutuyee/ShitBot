package haaa.shitbot.core.runtime;

import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.bot.MultiBotClient;
import haaa.shitbot.core.qq.QqBotClient;
import haaa.shitbot.core.console.ConsoleSettings;
import haaa.shitbot.core.database.BindingRepository;
import haaa.shitbot.core.database.DatabaseManager;
import haaa.shitbot.core.database.InventorySnapshotRepository;
import haaa.shitbot.core.database.PlayerStatsRepository;
import haaa.shitbot.core.image.CustomImageService;
import haaa.shitbot.core.onebot.OneBotClient;
import haaa.shitbot.core.onebot.OneBotCommandHandler;
import haaa.shitbot.core.onebot.OneBotNoticeHandler;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.service.BindingService;
import haaa.shitbot.core.service.EasyBotMigrationService;
import haaa.shitbot.core.service.EasyConsoleService;
import haaa.shitbot.core.service.InventoryService;
import haaa.shitbot.core.service.LoginDecision;
import haaa.shitbot.core.service.MessageForwardingService;
import haaa.shitbot.core.service.OnlineImageService;
import haaa.shitbot.core.service.PlayerProfileImageService;
import haaa.shitbot.core.service.PlayerProfileService;
import haaa.shitbot.core.service.ServerStartupNotificationService;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.NamedThreadFactory;
import haaa.shitbot.core.util.TextUtil;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** A complete, independently reloadable ShitBot runtime. */
public final class ShitBotRuntime implements AutoCloseable {
    private final Settings settings;
    private final PlatformBridge platform;
    private final DatabaseManager database;
    private final BindingRepository repository;
    private final InventorySnapshotRepository inventorySnapshotRepository;
    private final PlayerStatsRepository playerStatsRepository;
    private final BindingService bindingService;
    private final EasyBotMigrationService easyBotMigrationService;
    private final CustomImageService customImageService;
    private final RuntimeApi api;
    private final OnlineImageService imageService;
    private final PlayerProfileService profileService;
    private final PlayerProfileImageService profileImageService;
    private final InventoryService inventoryService;
    private final OneBotClient oneBotClient;
    private final BotClient botClient;
    private final QqBotClient officialClient;
    private final haaa.shitbot.core.config.GroupAllowlist groupAllowlist;
    private final haaa.shitbot.core.bot.AllowGroupCommand allowGroupCommand;
    private final OneBotCommandHandler commandHandler;
    private final EasyConsoleService easyConsoleService;
    private final OneBotNoticeHandler noticeHandler;
    private final MessageForwardingService forwardingService;
    private final ServerStartupNotificationService startupNotificationService;
    private final ScheduledExecutorService maintenanceExecutor = Executors.newSingleThreadScheduledExecutor(
            new NamedThreadFactory("shitbot-maintenance", true));
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean activated = new AtomicBoolean();
    private volatile CompletableFuture<Void> startFuture;

    public ShitBotRuntime(Settings settings, PlatformBridge platform) {
        this(settings, new ConsoleSettings(false, 15, 5, "", "", "", "", "",
                null, null, null, null), platform);
    }

    public ShitBotRuntime(Settings settings, ConsoleSettings consoleSettings, PlatformBridge platform) {
        this(settings, consoleSettings, platform, new ServerStartupNotificationService.State());
    }

    public ShitBotRuntime(Settings settings, ConsoleSettings consoleSettings, PlatformBridge platform,
                         ServerStartupNotificationService.State startupNoticeState) {
        this.settings = settings;
        this.platform = platform;
        this.database = new DatabaseManager(settings.getDatabase(), platform);
        this.repository = new BindingRepository(database, settings.getBinding(), settings.getTranslations());
        this.inventorySnapshotRepository = new InventorySnapshotRepository(database);
        this.playerStatsRepository = new PlayerStatsRepository(database);
        this.bindingService = new BindingService(settings, repository, platform);
        this.easyBotMigrationService = new EasyBotMigrationService(
                platform, repository, settings.getTranslations());
        this.profileService = new PlayerProfileService(settings, platform, playerStatsRepository);
        this.inventoryService = new InventoryService(
                settings.getInventory(), settings.getTranslations(), platform,
                repository, inventorySnapshotRepository);
        this.customImageService = new CustomImageService(settings, platform, profileService, inventoryService);
        this.imageService = new OnlineImageService(
                settings.getImage(), settings.getTranslations(), platform, customImageService);
        this.profileImageService = new PlayerProfileImageService(
                settings.getProfile(), settings.getTranslations(), platform);
        this.api = new RuntimeApi(this, customImageService);
        this.oneBotClient = new OneBotClient(
                settings.getOneBot(), settings.getForwarding().getGroupToGameMediaMode(),
                settings.getTranslations(), settings.isDebug(), platform);
        java.util.Map<String, BotClient> clients = new java.util.LinkedHashMap<String, BotClient>();
        if (settings.getBot().usesOneBot() && settings.getOneBot().isEnabled()) {
            clients.put(BotIdentity.ONEBOT, oneBotClient);
        }
        this.officialClient = settings.getBot().usesOfficial()
                ? new QqBotClient(settings.getBot().getOfficial(), settings.isDebug(), platform) : null;
        if (officialClient != null) clients.put(BotIdentity.QQ_OFFICIAL, officialClient);
        this.botClient = new MultiBotClient(clients);
        this.groupAllowlist = new haaa.shitbot.core.config.GroupAllowlist(settings, platform);
        this.oneBotClient.setGroupAllowlist(groupAllowlist);
        if (officialClient != null) officialClient.setGroupAllowlist(groupAllowlist);
        this.allowGroupCommand = new haaa.shitbot.core.bot.AllowGroupCommand(
                groupAllowlist, botClient, settings.getTranslations(), platform);
        this.commandHandler = new OneBotCommandHandler(
                settings, platform, bindingService, imageService, inventoryService,
                profileService, profileImageService, botClient);
        this.easyConsoleService = new EasyConsoleService(
                consoleSettings, settings.getBot(), settings.getImage(), settings.getTranslations(), platform,
                repository, customImageService, botClient);
        this.noticeHandler = new OneBotNoticeHandler(
                settings, platform, bindingService, oneBotClient);
        this.forwardingService = new MessageForwardingService(settings, platform, botClient);
        this.startupNotificationService = new ServerStartupNotificationService(
                settings, platform, botClient, startupNoticeState);
        this.botClient.setGroupMessageConsumer(new java.util.function.Consumer<haaa.shitbot.core.onebot.GroupMessage>() {
            @Override
            public void accept(haaa.shitbot.core.onebot.GroupMessage message) {
                if (!allowGroupCommand.handle(message) && !commandHandler.handle(message) && !easyConsoleService.handle(message)) {
                    forwardingService.handleGroupMessage(message);
                }
            }
        });
        this.botClient.setGroupNoticeConsumer(new java.util.function.Consumer<haaa.shitbot.core.onebot.GroupNotice>() {
            @Override
            public void accept(haaa.shitbot.core.onebot.GroupNotice notice) {
                noticeHandler.handle(notice);
            }
        });
        this.botClient.setConnectedListener(new Runnable() {
            @Override
            public void run() {
                startupNotificationService.onConnected();
            }
        });
    }

    public synchronized CompletableFuture<Void> startAsync() {
        if (startFuture != null) {
            return startFuture;
        }
        if (closed.get()) {
            return FutureUtil.failedFuture(new IllegalStateException("Runtime is closed"));
        }
        startFuture = CompletableFuture.allOf(
                database.initializeAsync(), customImageService.startAsync(),
                imageService.prepareBaseAsync().exceptionally(error -> {
                    platform.warn("Unable to prepare online image base: " + FutureUtil.unwrap(error).getMessage());
                    return null;
                }), inventoryService.prepareBaseAsync().exceptionally(error -> {
                    platform.warn("Unable to prepare inventory image base: " + FutureUtil.unwrap(error).getMessage());
                    return null;
                })).thenRun(new Runnable() {
            @Override
            public void run() {
                if (closed.get()) {
                    return;
                }
                inventoryService.start(maintenanceExecutor);
                maintenanceExecutor.scheduleAtFixedRate(new Runnable() {
                    @Override
                    public void run() {
                        repository.cleanupExpiredCodes().exceptionally(
                                new java.util.function.Function<Throwable, Integer>() {
                                    @Override
                                    public Integer apply(Throwable throwable) {
                                        platform.warn("Failed to clean expired bind codes: "
                                                + FutureUtil.unwrap(throwable).getMessage());
                                        return Integer.valueOf(0);
                                    }
                                });
                    }
                }, 10L, 10L, TimeUnit.MINUTES);
            }
        });
        return startFuture;
    }

    public CompletableFuture<LoginDecision> checkLogin(String playerName, String playerUuid) {
        CompletableFuture<Void> currentStart = startFuture;
        if (closed.get() || currentStart == null || !database.isReady()) {
            return CompletableFuture.completedFuture(LoginDecision.deny(
                    TextUtil.color(settings.getMessages().getKickDatabaseUnavailable())));
        }
        final CompletableFuture<LoginDecision> result = new CompletableFuture<LoginDecision>();
        final java.util.concurrent.ScheduledFuture<?> timeoutTask;
        try {
            timeoutTask = maintenanceExecutor.schedule(new Runnable() {
                @Override
                public void run() {
                    result.complete(LoginDecision.deny(
                            TextUtil.color(settings.getMessages().getKickDatabaseUnavailable())));
                }
            }, settings.getBinding().getLoginDatabaseTimeoutSeconds(), TimeUnit.SECONDS);
        } catch (java.util.concurrent.RejectedExecutionException exception) {
            return CompletableFuture.completedFuture(LoginDecision.deny(
                    TextUtil.color(settings.getMessages().getKickDatabaseUnavailable())));
        }
        bindingService.checkLogin(playerName, playerUuid).whenComplete(
                new java.util.function.BiConsumer<LoginDecision, Throwable>() {
                    @Override
                    public void accept(LoginDecision decision, Throwable throwable) {
                        timeoutTask.cancel(false);
                        if (throwable != null || decision == null) {
                            result.complete(LoginDecision.deny(
                                    TextUtil.color(settings.getMessages().getKickDatabaseUnavailable())));
                        } else {
                            result.complete(decision);
                        }
                    }
                });
        return result;
    }

    /** Starts external communication after this runtime has become the active instance. */
    public void activate() {
        if (!closed.get() && isReady() && activated.compareAndSet(false, true)) {
            botClient.start();
        }
    }

    public Settings getSettings() {
        return settings;
    }

    public BindingService getBindingService() {
        return bindingService;
    }

    public EasyBotMigrationService getEasyBotMigrationService() {
        return easyBotMigrationService;
    }

    public OnlineImageService getImageService() {
        return imageService;
    }

    public haaa.shitbot.api.ShitBotApi getApi() {
        return api;
    }

    public InventoryService getInventoryService() {
        return inventoryService;
    }

    public PlayerProfileService getProfileService() {
        return profileService;
    }

    PlayerProfileImageService getProfileImageService() {
        return profileImageService;
    }

    public void playerJoin(String playerName, String playerUuid) {
        if (!closed.get() && isReady()) {
            profileService.startSession(playerName, playerUuid).exceptionally(throwable -> {
                platform.warn("Failed to record player session start: "
                        + FutureUtil.unwrap(throwable).getMessage());
                return null;
            });
        }
    }

    public void playerQuit(String playerName, String playerUuid) {
        if (!closed.get() && isReady()) {
            profileService.endSession(playerName, playerUuid).exceptionally(throwable -> {
                platform.warn("Failed to record player session end: "
                        + FutureUtil.unwrap(throwable).getMessage());
                return null;
            });
        }
    }

    public haaa.shitbot.core.bot.BotClient getBotClient() {
        return botClient;
    }

    public boolean isOfficialBotConnected() { return officialClient != null && officialClient.isConnected(); }

    public OneBotClient getOneBotClient() {
        return oneBotClient;
    }

    public void forwardGameMessage(String playerName, String message) {
        if (!closed.get() && isReady()) {
            forwardingService.handleGameMessage(playerName, message);
        }
    }

    public void notifyServerStarted(String serverName) {
        if (!closed.get() && isReady()) {
            startupNotificationService.request(serverName);
        }
    }

    public boolean isReady() {
        CompletableFuture<Void> current = startFuture;
        return current != null && current.isDone() && !current.isCompletedExceptionally()
                && database.isReady() && !closed.get();
    }

    public String describeStatus() {
        return settings.getTranslations().format("status.template",
                "%ready%", settings.getTranslations().get(isReady()
                        ? "status.ready"
                        : "status.not-ready"),
                "%database%", settings.getDatabase().getType().name().toLowerCase(java.util.Locale.ROOT),
                "%active_workers%", String.valueOf(database.getActiveTaskCount()),
                "%workers%", String.valueOf(database.getWorkerCount()),
                "%queued%", String.valueOf(database.getQueuedTaskCount()),
                "%queue_limit%", String.valueOf(database.getMaximumQueuedTaskCount()),
                "%onebot%", settings.getTranslations().get(!settings.getBot().usesOneBot() || !settings.getOneBot().isEnabled()
                        ? "status.disabled"
                        : oneBotClient.isConnected() ? "status.connected" : "status.disconnected"),
                "%qq_official%", settings.getTranslations().get(officialClient == null ? "status.disabled"
                        : officialClient.isConnected() ? "status.connected" : "status.disconnected"));
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        maintenanceExecutor.shutdownNow();
        api.close();
        startupNotificationService.close();
        groupAllowlist.close();
        botClient.close();
        oneBotClient.close();
        inventoryService.close();
        profileImageService.close();
        imageService.close();
        customImageService.close();
        database.close();
    }
}

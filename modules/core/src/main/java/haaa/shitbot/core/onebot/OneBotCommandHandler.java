package haaa.shitbot.core.onebot;

import com.google.gson.JsonElement;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotCoordination;
import haaa.shitbot.core.bot.CommandBindingArbiter;
import haaa.shitbot.core.config.BotSettings;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.database.BindResult;
import haaa.shitbot.core.database.BindingRecord;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.service.BindingService;
import haaa.shitbot.core.service.InventoryQueryResult;
import haaa.shitbot.core.service.InventoryService;
import haaa.shitbot.core.service.OnlineImageService;
import haaa.shitbot.core.service.PlayerProfile;
import haaa.shitbot.core.service.PlayerProfileImageService;
import haaa.shitbot.core.service.PlayerProfileService;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.TextUtil;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** Dispatches customizable QQ group commands. */
public final class OneBotCommandHandler {
    private final Settings settings;
    private final PlatformBridge platform;
    private final BindingService bindingService;
    private final OnlineImageService imageService;
    private final InventoryService inventoryService;
    private final PlayerProfileService profileService;
    private final PlayerProfileImageService profileImageService;
    private final BotClient client;
    private final ConcurrentHashMap<String, Long> cooldowns = new ConcurrentHashMap<String, Long>();
    private final CommandBindingArbiter bindingArbiter = new CommandBindingArbiter();

    public OneBotCommandHandler(Settings settings,
                                PlatformBridge platform,
                                BindingService bindingService,
                                OnlineImageService imageService,
                                InventoryService inventoryService,
                                PlayerProfileService profileService,
                                PlayerProfileImageService profileImageService,
                                BotClient client) {
        this.settings = settings;
        this.platform = platform;
        this.bindingService = bindingService;
        this.imageService = imageService;
        this.inventoryService = inventoryService;
        this.profileService = profileService;
        this.profileImageService = profileImageService;
        this.client = client;
    }

    public boolean handle(GroupMessage message) {
        String raw = message.getRawMessage().trim();
        if (raw.isEmpty()) {
            return false;
        }
        if (dispatch(message, raw)) {
            return true;
        }
        // QQ official slash-command menus prepend '/' to command text even when aliases omit it.
        if (raw.startsWith("/")) {
            String withoutSlash = raw.substring(1).trim();
            if (!withoutSlash.isEmpty() && !withoutSlash.startsWith("/")) {
                return dispatch(message, withoutSlash);
            }
        }
        return false;
    }

    private boolean dispatch(GroupMessage message, String raw) {
        if (settings.getOneBot().getBindCommand().isEnabled()) {
            Match bindMatch = matchPrefix(raw, settings.getOneBot().getBindCommand().getAliases());
            if (bindMatch != null) {
                if (!BotCoordination.allowsBind(settings.getBot(), client, message.getPlatform())) {
                    return true;
                }
                if (!isCoolingDown(message, "bind")) {
                    handleBind(message, bindMatch.remaining,
                            BotCoordination.shouldReplyBind(settings.getBot(), client, message.getPlatform()));
                }
                return true;
            }
        }

        if (settings.getOneBot().getOnlineImageCommand().isEnabled()
                && matchesExact(raw, settings.getOneBot().getOnlineImageCommand().getAliases())) {
            if (!BotCoordination.allows(settings.getBot(), client,
                    BotSettings.Capability.COMMANDS, message.getPlatform())) {
                return true;
            }
            if (!isCoolingDown(message, "online")) {
                handleOnlineImage(message);
            }
            return true;
        }
        if (settings.getOneBot().getInventoryCommand().isEnabled()) {
            Match inventoryMatch = matchPrefix(raw, settings.getOneBot().getInventoryCommand().getAliases());
            if (inventoryMatch != null) {
                CommandBindingArbiter.Route route = CommandBindingArbiter.route(settings.getBot(), client, message);
                if (route == CommandBindingArbiter.Route.SKIP) {
                    return true;
                }
                String requestedPlayer = inventoryMatch.remaining.trim();
                if (!requestedPlayer.isEmpty() && !TextUtil.isValidPlayerName(requestedPlayer)) {
                    if (route.mayReplyDirectly()) {
                        reply(message, settings.getOneBot().getInventoryCommand().getUsage(), null, null);
                    }
                } else if (!isCoolingDown(message, "inventory")) {
                    final String player = requestedPlayer.isEmpty() ? null : requestedPlayer;
                    whenArbitrated(message, route, "inventory", player,
                            () -> handleInventory(message, player));
                }
                return true;
            }
        }

        if (settings.getOneBot().getProfileCommand().isEnabled()) {
            Match profileMatch = matchPrefix(raw, settings.getOneBot().getProfileCommand().getAliases());
            if (profileMatch != null) {
                CommandBindingArbiter.Route route = CommandBindingArbiter.route(settings.getBot(), client, message);
                if (route == CommandBindingArbiter.Route.SKIP) {
                    return true;
                }
                String requestedPlayer = profileMatch.remaining.trim();
                if (!requestedPlayer.isEmpty() && !TextUtil.isValidPlayerName(requestedPlayer)) {
                    if (route.mayReplyDirectly()) {
                        reply(message, settings.getOneBot().getProfileCommand().getUsage(), null, null);
                    }
                } else if (!isCoolingDown(message, "profile")) {
                    final String player = requestedPlayer.isEmpty() ? null : requestedPlayer;
                    whenArbitrated(message, route, "profile", player,
                            () -> handleProfile(message, player));
                }
                return true;
            }
        }

        return false;
    }

    /**
     * Runs a binding-dependent command once cross-platform arbitration decides this platform should answer
     * (see {@link CommandBindingArbiter}); classic routes run immediately.
     */
    private void whenArbitrated(final GroupMessage message,
                                CommandBindingArbiter.Route route,
                                String commandKey,
                                final String requestedPlayer,
                                final Runnable action) {
        if (route == CommandBindingArbiter.Route.NORMAL) {
            action.run();
            return;
        }
        String key = commandKey + '\u0000' + (requestedPlayer == null ? "" : requestedPlayer);
        bindingArbiter.decideAfterLookup(route, message.getPlatform(), key,
                () -> bindingService.findAllByQqId(message.getBindingId()),
                bindings -> ownsRequestedPlayer(bindings, requestedPlayer))
                .thenAccept(shouldRun -> {
                    if (shouldRun.booleanValue()) {
                        action.run();
                    }
                }).exceptionally(throwable -> {
                    platform.error("Failed to coordinate cross-platform command reply", FutureUtil.unwrap(throwable));
                    return null;
                });
    }

    private static boolean ownsRequestedPlayer(List<BindingRecord> bindings, String requestedPlayer) {
        if (requestedPlayer == null) {
            return true;
        }
        for (BindingRecord binding : bindings) {
            if (binding != null && requestedPlayer.equals(binding.getPlayerName())) {
                return true;
            }
        }
        return false;
    }

    private void handleBind(final GroupMessage message, String arguments, final boolean shouldReply) {
        String cleanArguments = arguments == null ? "" : arguments.trim();
        int separator = lastWhitespace(cleanArguments);
        String playerNameArgument = separator < 0 ? "" : cleanArguments.substring(0, separator).trim();
        String codeArgument = separator < 0 ? "" : cleanArguments.substring(separator + 1).trim();
        if (!TextUtil.isValidPlayerName(playerNameArgument) || codeArgument.isEmpty()) {
            if (shouldReply) {
                reply(message, settings.getMessages().getBindUsage(), null, null);
            }
            return;
        }
        final String playerName = playerNameArgument;
        final String code = codeArgument;
        final String qqId = message.getBindingId();

        bindingService.bind(playerName, qqId, code, settings.getBot().sharesBindCodeAcrossPlatforms()).whenComplete(
                new java.util.function.BiConsumer<BindResult, Throwable>() {
                    @Override
                    public void accept(BindResult result, Throwable throwable) {
                        if (throwable != null) {
                            platform.error("QQ binding database operation failed", FutureUtil.unwrap(throwable));
                            if (shouldReply) {
                                reply(message, settings.getMessages().getBindDatabaseError(), playerName, qqId);
                            }
                            return;
                        }
                        if (!shouldReply) {
                            return;
                        }
                        String template;
                        switch (result.getStatus()) {
                            case SUCCESS:
                            case ALREADY_BOUND_SAME:
                                template = settings.getMessages().getBindSuccess();
                                break;
                            case INVALID_CODE:
                                template = settings.getMessages().getBindInvalid();
                                break;
                            case QQ_ALREADY_BOUND:
                                template = settings.getMessages().getBindQqAlreadyUsed();
                                break;
                            case QQ_BINDING_LIMIT_REACHED:
                                template = settings.getMessages().getBindQqLimitReached();
                                break;
                            case PLAYER_ALREADY_BOUND:
                                template = settings.getMessages().getBindPlayerAlreadyUsed();
                                break;
                            case EXPIRED_OR_MISSING:
                            case TOO_MANY_ATTEMPTS:
                                template = settings.getMessages().getBindExpired();
                                break;
                            case INVALID_INPUT:
                            default:
                                template = settings.getMessages().getBindUsage();
                                break;
                        }
                        reply(message, template, playerName, qqId);
                    }
                });
    }

    private void handleOnlineImage(final GroupMessage message) {
        imageService.renderOnlineImageAsync().thenCompose(
                new java.util.function.Function<byte[], java.util.concurrent.CompletableFuture<JsonElement>>() {
                    @Override
                    public java.util.concurrent.CompletableFuture<JsonElement> apply(byte[] bytes) {
                        return client.replyImage(message, bytes, settings.getImage().getOutputFile());
                    }
                }).exceptionally(new java.util.function.Function<Throwable, JsonElement>() {
                    @Override
                    public JsonElement apply(Throwable throwable) {
                        platform.error("Failed to render/send online image", FutureUtil.unwrap(throwable));
                        reply(message, settings.getMessages().getOnlineFailed(), null, null);
                        return null;
                    }
                });
    }

    private void handleInventory(final GroupMessage message, final String requestedPlayer) {
        final String qqId = message.getBindingId();
        inventoryService.queryForQq(qqId, requestedPlayer).thenCompose(
                new java.util.function.Function<InventoryQueryResult,
                        java.util.concurrent.CompletableFuture<JsonElement>>() {
                    @Override
                    public java.util.concurrent.CompletableFuture<JsonElement> apply(
                            InventoryQueryResult result) {
                        switch (result.getStatus()) {
                            case SUCCESS:
                                return client.replyImage(message, result.getImage(),
                                        settings.getInventory().getOutputFile());
                            case NOT_BOUND:
                                reply(message, settings.getMessages().getInventoryNotBound(), null, qqId);
                                break;
                            case PLAYER_NOT_BOUND:
                                reply(message, settings.getMessages().getInventoryPlayerNotBound(),
                                        requestedPlayer, qqId);
                                break;
                            case NO_SNAPSHOT:
                                reply(message, settings.getMessages().getInventoryUnavailable(),
                                        requestedPlayer, qqId);
                                break;
                            case DISABLED:
                            default:
                                reply(message, settings.getMessages().getInventoryDisabled(), null, qqId);
                                break;
                        }
                        return java.util.concurrent.CompletableFuture.completedFuture(null);
                    }
                }).exceptionally(new java.util.function.Function<Throwable, JsonElement>() {
                    @Override
                    public JsonElement apply(Throwable throwable) {
                        platform.error("Failed to query/render/send inventory image", FutureUtil.unwrap(throwable));
                        reply(message, settings.getMessages().getInventoryFailed(), null, qqId);
                        return null;
                    }
                });
    }

    private void handleProfile(final GroupMessage message, final String requestedPlayer) {
        final String qqId = message.getBindingId();
        bindingService.findAllByQqId(qqId).thenCompose(bindings -> {
            if (bindings == null || bindings.isEmpty()) {
                reply(message, settings.getMessages().getProfileNotBound(), null, qqId);
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
            String player = requestedPlayer;
            if (player == null || player.trim().isEmpty()) {
                player = bindings.get(0).getPlayerName();
            } else {
                boolean owned = false;
                for (haaa.shitbot.core.database.BindingRecord binding : bindings) {
                    if (binding != null && player.equals(binding.getPlayerName())) {
                        owned = true;
                        break;
                    }
                }
                if (!owned) {
                    reply(message, settings.getMessages().getProfilePlayerNotBound(), player, qqId);
                    return java.util.concurrent.CompletableFuture.completedFuture(null);
                }
            }
            final String target = player;
            return profileService.find(target).thenCompose(profile ->
                    profileImageService.renderAsync(profile).thenCompose(bytes ->
                            client.replyImage(message, bytes,
                                    settings.getProfile().getOutputFile())));
        }).exceptionally(throwable -> {
            platform.error("Failed to render/send player profile image", FutureUtil.unwrap(throwable));
            reply(message, settings.getMessages().getProfileFailed(), requestedPlayer, qqId);
            return null;
        });
    }

    private void reply(GroupMessage message, String template, String playerName, String qqId) {
        String text = template == null ? "" : template;
        boolean templateRequestsAt = text.contains("%at%") || text.contains("%艾特%");
        text = text.replace("%at%", "").replace("%艾特%", "");
        text = TextUtil.replace(text, "%player%", playerName == null ? "" : playerName);
        text = TextUtil.replace(text, "%qq%", qqId == null ? message.getBindingId() : qqId);
        text = TextUtil.replace(text, "%expire_minutes%", Integer.valueOf(settings.getBinding().getExpireMinutes()));
        text = TextUtil.replace(text, "%maximum_ids%", Integer.valueOf(settings.getBinding().getMaximumIdsPerQq()));
        boolean at = templateRequestsAt || settings.getOneBot().isReplyAtSender();
        client.replyText(message, text, at).exceptionally(
                new java.util.function.Function<Throwable, JsonElement>() {
                    @Override
                    public JsonElement apply(Throwable throwable) {
                        platform.warn("Failed to send OneBot group reply: " + FutureUtil.unwrap(throwable).getMessage());
                        return null;
                    }
                });
    }

    private boolean isCoolingDown(GroupMessage message, String commandKey) {
        int seconds = settings.getOneBot().getCommandCooldownSeconds();
        if (seconds <= 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        long ttl = seconds * 1000L;
        String key = message.getConversationKey() + ":" + message.getBindingId() + ':' + commandKey;
        if (cooldowns.size() > 4096) {
            cleanupCooldowns(now, ttl);
        }
        Long current = Long.valueOf(now);
        while (true) {
            Long previous = cooldowns.putIfAbsent(key, current);
            if (previous == null) {
                return false;
            }
            if (now - previous.longValue() < ttl) {
                return true;
            }
            if (cooldowns.replace(key, previous, current)) {
                return false;
            }
        }
    }

    private void cleanupCooldowns(long now, long ttl) {
        for (java.util.Map.Entry<String, Long> entry : cooldowns.entrySet()) {
            if (now - entry.getValue().longValue() > ttl * 2L) {
                cooldowns.remove(entry.getKey(), entry.getValue());
            }
        }
    }

    private Match matchPrefix(String raw, List<String> aliases) {
        if (aliases == null) {
            return null;
        }
        String lowerRaw = raw.toLowerCase(Locale.ROOT);
        for (String alias : aliases) {
            if (alias == null || alias.trim().isEmpty()) {
                continue;
            }
            String cleanAlias = alias.trim();
            String lowerAlias = cleanAlias.toLowerCase(Locale.ROOT);
            if (lowerRaw.equals(lowerAlias)) {
                return new Match("");
            }
            if (lowerRaw.startsWith(lowerAlias)) {
                int length = cleanAlias.length();
                if (raw.length() > length && Character.isWhitespace(raw.charAt(length))) {
                    return new Match(raw.substring(length).trim());
                }
            }
        }
        return null;
    }

    private boolean matchesExact(String raw, List<String> aliases) {
        if (aliases == null) {
            return false;
        }
        for (String alias : aliases) {
            if (alias != null && raw.equalsIgnoreCase(alias.trim())) {
                return true;
            }
        }
        return false;
    }

    private static int lastWhitespace(String value) {
        for (int index = value.length() - 1; index >= 0; index--) {
            if (Character.isWhitespace(value.charAt(index))) {
                return index;
            }
        }
        return -1;
    }

    private static final class Match {
        private final String remaining;

        private Match(String remaining) {
            this.remaining = remaining;
        }
    }
}

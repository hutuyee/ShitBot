package haaa.shitbot.core.service;

import com.google.gson.JsonElement;
import haaa.shitbot.api.ImageRenderRequest;
import haaa.shitbot.api.ImageRenderResult;
import haaa.shitbot.core.console.ConsoleRequest;
import haaa.shitbot.core.console.ConsoleResult;
import haaa.shitbot.core.console.ConsoleSettings;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.database.BindingRecord;
import haaa.shitbot.core.database.BindingRepository;
import haaa.shitbot.core.image.CustomImageService;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.CommandBindingArbiter;
import haaa.shitbot.core.config.BotSettings;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.TextUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public final class EasyConsoleService {
    private final ConsoleSettings settings;
    private final BotSettings botSettings;
    private final Settings.Image imageSettings;
    private final Translations translations;
    private final PlatformBridge platform;
    private final BindingRepository repository;
    private final CustomImageService customImageService;
    private final BotClient client;
    private final ConcurrentHashMap<String, Long> cooldowns = new ConcurrentHashMap<String, Long>();
    private final CommandBindingArbiter bindingArbiter = new CommandBindingArbiter();

    public EasyConsoleService(ConsoleSettings settings,
                              Settings.Image imageSettings,
                              Translations translations,
                              PlatformBridge platform,
                              BindingRepository repository,
                              CustomImageService customImageService,
                              BotClient client) {
        this(settings, null, imageSettings, translations, platform, repository, customImageService, client);
    }

    public EasyConsoleService(ConsoleSettings settings,
                              BotSettings botSettings,
                              Settings.Image imageSettings,
                              Translations translations,
                              PlatformBridge platform,
                              BindingRepository repository,
                              CustomImageService customImageService,
                              BotClient client) {
        this.settings = settings;
        this.botSettings = botSettings;
        this.imageSettings = imageSettings;
        this.translations = translations;
        this.platform = platform;
        this.repository = repository;
        this.customImageService = customImageService;
        this.client = client;
        warnAboutUnboundShortcuts();
    }

    public boolean handle(final GroupMessage message) {
        if (!settings.isEnabled()) {
            return false;
        }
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

    private boolean dispatch(final GroupMessage message, String raw) {
        if (settings.getTps().isEnabled()) {
            TargetMatch tpsMatch = matchTarget(raw, settings.getTps().getAliases());
            if (tpsMatch != null) {
                CommandBindingArbiter.Route route = routeFor(message,
                        requiresBinding(settings.getTps().getPermission(), true));
                if (route == CommandBindingArbiter.Route.SKIP) {
                    return true;
                }
                if (!tpsMatch.isValid()) {
                    if (route.mayReplyDirectly()) {
                        reply(message, settings.getInvalidTargetMessage(), "", platform.getPlatformName(),
                                firstAlias(settings.getTps().getAliases()), "");
                    }
                    return true;
                }
                if (!isCoolingDown(message, "tps")) {
                    final String target = tpsMatch.targetServer;
                    whenArbitrated(message, route, "tps\u0000" + target, null,
                            () -> executeTps(message, target));
                }
                return true;
            }
        }
        for (ConsoleSettings.Shortcut shortcut : settings.getShortcuts()) {
            if (!shortcut.isEnabled()) {
                continue;
            }
            TargetMatch shortcutMatch = matchTarget(raw, shortcut.getAliases());
            if (shortcutMatch != null) {
                CommandBindingArbiter.Route route = routeFor(message,
                        requiresBinding(shortcut.getPermission(), shortcut.isAllowUnbound()));
                if (route == CommandBindingArbiter.Route.SKIP) {
                    return true;
                }
                if (!shortcutMatch.isValid()) {
                    if (route.mayReplyDirectly()) {
                        reply(message, settings.getInvalidTargetMessage(), "", platform.getPlatformName(),
                                firstAlias(shortcut.getAliases()), "");
                    }
                    return true;
                }
                if (!isCoolingDown(message, "shortcut:" + shortcut.getName())) {
                    final ConsoleSettings.Shortcut selected = shortcut;
                    final String target = shortcutMatch.targetServer;
                    whenArbitrated(message, route, "shortcut:" + shortcut.getName() + '\u0000' + target, null,
                            () -> executeShortcut(message, selected, target));
                }
                return true;
            }
        }
        for (ConsoleSettings.ImageTemplateCommand command : settings.getImageTemplateCommands()) {
            if (!command.isEnabled()) {
                continue;
            }
            CommandMatch match = matchCommand(raw, command.getAliases());
            if (match != null) {
                CommandBindingArbiter.Route route = routeFor(message,
                        command.getPlayerSource() != ConsoleSettings.PlayerSource.NONE);
                if (route == CommandBindingArbiter.Route.SKIP) {
                    return true;
                }
                if (command.getPlayerSource() == ConsoleSettings.PlayerSource.ARGUMENT
                        && !TextUtil.isValidPlayerName(match.arguments)) {
                    if (route.mayReplyDirectly()) {
                        reply(message, command.getUsageMessage(), "", platform.getPlatformName(),
                                firstAlias(command.getAliases()), command.getTargetServer());
                    }
                } else if (!isCoolingDown(message, "image-template:" + command.getName(),
                        command.getCooldownSeconds())) {
                    final ConsoleSettings.ImageTemplateCommand selected = command;
                    final String arguments = match.arguments;
                    String requiredPlayer = command.getPlayerSource() == ConsoleSettings.PlayerSource.ARGUMENT
                            ? arguments : null;
                    whenArbitrated(message, route,
                            "image-template:" + command.getName() + '\u0000' + (arguments == null ? "" : arguments),
                            requiredPlayer, () -> executeImageTemplate(message, selected, arguments));
                }
                return true;
            }
        }
        return false;
    }

    private CommandBindingArbiter.Route routeFor(GroupMessage message, boolean bindingDependent) {
        CommandBindingArbiter.Route route = CommandBindingArbiter.route(botSettings, client, message);
        return bindingDependent ? route : CommandBindingArbiter.routeWithoutBinding(route);
    }

    private static boolean requiresBinding(String permission, boolean allowUnbound) {
        return !allowUnbound || (permission != null && !permission.trim().isEmpty());
    }

    /**
     * Runs a binding-dependent command once cross-platform arbitration decides this platform should answer
     * (see {@link CommandBindingArbiter}); classic routes run immediately.
     */
    private void whenArbitrated(final GroupMessage message,
                                CommandBindingArbiter.Route route,
                                String key,
                                final String requiredPlayer,
                                final Runnable action) {
        if (route == CommandBindingArbiter.Route.NORMAL) {
            action.run();
            return;
        }
        bindingArbiter.decideAfterLookup(route, message.getPlatform(), key,
                () -> repository.findAllByQqId(message.getBindingId()),
                bindings -> {
                    if (requiredPlayer == null) return true;
                    for (BindingRecord binding : bindings) {
                        if (binding != null && requiredPlayer.equals(binding.getPlayerName())) return true;
                    }
                    return false;
                })
                .thenAccept(shouldRun -> {
                    if (shouldRun.booleanValue()) {
                        action.run();
                    }
                }).exceptionally(throwable -> {
                    platform.error("Failed to coordinate cross-platform command reply", FutureUtil.unwrap(throwable));
                    return null;
                });
    }

    private void executeImageTemplate(final GroupMessage message,
                                      final ConsoleSettings.ImageTemplateCommand command,
                                      final String arguments) {
        resolveImagePlayers(message, command, arguments).thenCompose(
                new java.util.function.Function<PlayerSelection, CompletableFuture<Void>>() {
                    @Override
                    public CompletableFuture<Void> apply(final PlayerSelection selection) {
                        if (selection == null) {
                            return CompletableFuture.completedFuture(null);
                        }
                        return authorizeImageCommand(command, selection).thenCompose(
                                new java.util.function.Function<ConsoleResult, CompletableFuture<Void>>() {
                                    @Override
                                    public CompletableFuture<Void> apply(ConsoleResult permissionResult) {
                                        if (permissionResult == null) {
                                            reply(message, settings.getUnavailableMessage(), "",
                                                    platform.getPlatformName(),
                                                    firstAlias(command.getAliases()), command.getTargetServer());
                                            return CompletableFuture.completedFuture(null);
                                        }
                                        if (permissionResult.getStatus() == ConsoleResult.Status.NO_PERMISSION) {
                                            reply(message, settings.getNoPermissionMessage(),
                                                    permissionResult.getOutput(), permissionResult.getSource(),
                                                    firstAlias(command.getAliases()), command.getTargetServer());
                                            return CompletableFuture.completedFuture(null);
                                        }
                                        if (!permissionResult.isSuccess()) {
                                            reply(message, settings.getUnavailableMessage(),
                                                    permissionResult.getOutput(), permissionResult.getSource(),
                                                    firstAlias(command.getAliases()), command.getTargetServer());
                                            return CompletableFuture.completedFuture(null);
                                        }
                                        Map<String, Object> context = new LinkedHashMap<String, Object>();
                                        context.put("title", imageSettings.getTitle());
                                        context.put("server-name", imageSettings.getServerName());
                                        context.put("qq", message.getBindingId());
                                        context.put("group", message.getGroupKey());
                                        context.put("sender", message.getSenderName());
                                        context.put("player", selection.playerName);
                                        context.put("players", selection.playerNames);
                                        context.put("server", command.getTargetServer());
                                        context.put("arguments", arguments == null ? "" : arguments);
                                        context.put("command", command.getName());
                                        context.put("platform", platform.getPlatformName());
                                        return customImageService.renderImage(
                                                command.getTemplateId(), ImageRenderRequest.of(context))
                                                .thenCompose(new java.util.function.Function<ImageRenderResult,
                                                        CompletableFuture<JsonElement>>() {
                                                    @Override
                                                    public CompletableFuture<JsonElement> apply(
                                                            ImageRenderResult result) {
                                                        return client.replyImage(message,
                                                                result.getBytes(),
                                                                result.getSuggestedFileName());
                                                    }
                                                }).thenApply(new java.util.function.Function<JsonElement, Void>() {
                                                    @Override
                                                    public Void apply(JsonElement ignored) {
                                                        return null;
                                                    }
                                                });
                                    }
                                });
                    }
                }).whenComplete(new java.util.function.BiConsumer<Void, Throwable>() {
                    @Override
                    public void accept(Void ignored, Throwable throwable) {
                        if (throwable == null) return;
                        Throwable cause = FutureUtil.unwrap(throwable);
                        platform.error("Custom image command failed: " + command.getName(), cause);
                        reply(message, command.getFailedMessage(), safeMessage(cause),
                                platform.getPlatformName(), firstAlias(command.getAliases()),
                                command.getTargetServer());
                    }
                });
    }

    private CompletableFuture<PlayerSelection> resolveImagePlayers(
            final GroupMessage message,
            final ConsoleSettings.ImageTemplateCommand command,
            final String arguments) {
        if (command.getPlayerSource() == ConsoleSettings.PlayerSource.NONE) {
            return CompletableFuture.completedFuture(new PlayerSelection(
                    "", Collections.<String>emptyList()));
        }
        return repository.findAllByQqId(message.getBindingId()).thenApply(
                new java.util.function.Function<List<BindingRecord>, PlayerSelection>() {
                    @Override
                    public PlayerSelection apply(List<BindingRecord> bindings) {
                        if (bindings == null || bindings.isEmpty()) {
                            reply(message, settings.getNotBoundMessage(), "", platform.getPlatformName(),
                                    firstAlias(command.getAliases()), command.getTargetServer());
                            return null;
                        }
                        BindingRecord selected = bindings.get(0);
                        if (command.getPlayerSource() == ConsoleSettings.PlayerSource.ARGUMENT) {
                            selected = null;
                            for (BindingRecord binding : bindings) {
                                if (binding != null && binding.getPlayerName() != null
                                        && binding.getPlayerName().equals(arguments)) {
                                    selected = binding;
                                    break;
                                }
                            }
                            if (selected == null) {
                                reply(message, command.getUsageMessage(), "", platform.getPlatformName(),
                                        firstAlias(command.getAliases()), command.getTargetServer());
                                return null;
                            }
                        }
                        String playerName = selected == null || selected.getPlayerName() == null
                                ? "" : selected.getPlayerName();
                        return new PlayerSelection(playerName,
                                playerName.isEmpty() ? Collections.<String>emptyList()
                                        : Collections.singletonList(playerName));
                    }
                });
    }

    private CompletableFuture<ConsoleResult> authorizeImageCommand(
            ConsoleSettings.ImageTemplateCommand command,
            PlayerSelection selection) {
        if (command.getPermission().isEmpty()) {
            return CompletableFuture.completedFuture(new ConsoleResult(
                    "", ConsoleResult.Status.SUCCESS, "", platform.getPlatformName()));
        }
        return platform.executeConsoleRequest(ConsoleRequest.permission(
                command.getPermission(), selection.playerNames,
                command.getTargetServer(), settings.getRequestTimeoutSeconds()));
    }

    private void executeShortcut(final GroupMessage message,
                                 final ConsoleSettings.Shortcut shortcut,
                                 final String targetServer) {
        resolvePlayers(message, shortcut.getPermission(), shortcut.isAllowUnbound()).thenCompose(
                new java.util.function.Function<List<String>, CompletableFuture<ConsoleResult>>() {
                    @Override
                    public CompletableFuture<ConsoleResult> apply(List<String> players) {
                        if (players == null) {
                            return CompletableFuture.completedFuture(null);
                        }
                        return platform.executeConsoleRequest(ConsoleRequest.command(
                                shortcut, players, settings.getRequestTimeoutSeconds(), targetServer));
                    }
                }).whenComplete(new java.util.function.BiConsumer<ConsoleResult, Throwable>() {
                    @Override
                    public void accept(ConsoleResult result, Throwable throwable) {
                        if (throwable != null) {
                            platform.error("Console shortcut failed: " + shortcut.getName(),
                                    FutureUtil.unwrap(throwable));
                            reply(message, settings.getUnavailableMessage(), "", platform.getPlatformName(),
                                    firstAlias(shortcut.getAliases()), targetServer);
                            return;
                        }
                        if (result == null) {
                            return;
                        }
                        if (result.getStatus() == ConsoleResult.Status.NO_PERMISSION) {
                            reply(message, settings.getNoPermissionMessage(), result.getOutput(), result.getSource(),
                                    firstAlias(shortcut.getAliases()), targetServer);
                        } else if (result.getStatus() == ConsoleResult.Status.UNAVAILABLE) {
                            reply(message, settings.getUnavailableMessage(), result.getOutput(), result.getSource(),
                                    firstAlias(shortcut.getAliases()), targetServer);
                        } else if (result.getStatus() == ConsoleResult.Status.RESULT_TIMEOUT) {
                            reply(message, settings.getResultTimeoutMessage(), result.getOutput(), result.getSource(),
                                    firstAlias(shortcut.getAliases()), targetServer);
                        } else {
                            reply(message, result.isSuccess() ? shortcut.getSuccessMessage() : shortcut.getFailedMessage(),
                                    result.getOutput(), result.getSource(),
                                    firstAlias(shortcut.getAliases()), targetServer);
                        }
                    }
                });
    }

    private void executeTps(final GroupMessage message, final String targetServer) {
        final ConsoleSettings.Tps tps = settings.getTps();
        resolvePlayers(message, tps.getPermission(), true).thenCompose(
                new java.util.function.Function<List<String>, CompletableFuture<ConsoleResult>>() {
                    @Override
                    public CompletableFuture<ConsoleResult> apply(List<String> players) {
                        if (players == null) {
                            return CompletableFuture.completedFuture(null);
                        }
                        return platform.executeConsoleRequest(ConsoleRequest.tps(
                                tps, players, settings.getRequestTimeoutSeconds(), targetServer));
                    }
                }).whenComplete(new java.util.function.BiConsumer<ConsoleResult, Throwable>() {
                    @Override
                    public void accept(ConsoleResult result, Throwable throwable) {
                        if (throwable != null) {
                            platform.warn("TPS request failed: " + FutureUtil.unwrap(throwable).getMessage());
                            reply(message, tps.getFailedMessage(),
                                    translations.get("console.messages.request-failed"),
                                    platform.getPlatformName(),
                                    firstAlias(tps.getAliases()), targetServer);
                            return;
                        }
                        if (result == null) {
                            return;
                        }
                        if (result.getStatus() == ConsoleResult.Status.NO_PERMISSION) {
                            reply(message, settings.getNoPermissionMessage(), result.getOutput(), result.getSource(),
                                    firstAlias(tps.getAliases()), targetServer);
                        } else if (result.getStatus() == ConsoleResult.Status.UNAVAILABLE) {
                            reply(message, settings.getUnavailableMessage(), result.getOutput(), result.getSource(),
                                    firstAlias(tps.getAliases()), targetServer);
                        } else if (result.getStatus() == ConsoleResult.Status.RESULT_TIMEOUT) {
                            reply(message, settings.getResultTimeoutMessage(), result.getOutput(), result.getSource(),
                                    firstAlias(tps.getAliases()), targetServer);
                        } else {
                            reply(message, result.isSuccess() ? tps.getSuccessMessage() : tps.getFailedMessage(),
                                    result.getOutput(), result.getSource(),
                                    firstAlias(tps.getAliases()), targetServer);
                        }
                    }
                });
    }

    private CompletableFuture<List<String>> resolvePlayers(final GroupMessage message,
                                                            String permission,
                                                            boolean allowUnbound) {
        if (allowUnbound && (permission == null || permission.trim().isEmpty())) {
            return CompletableFuture.completedFuture(new ArrayList<String>());
        }
        return repository.findAllByQqId(message.getBindingId()).thenApply(
                new java.util.function.Function<List<BindingRecord>, List<String>>() {
                    @Override
                    public List<String> apply(List<BindingRecord> bindings) {
                        if (bindings == null || bindings.isEmpty()) {
                            reply(message, settings.getNotBoundMessage(), "", platform.getPlatformName(), "", "");
                            return null;
                        }
                        List<String> players = new ArrayList<String>(bindings.size());
                        for (BindingRecord binding : bindings) {
                            if (binding != null && binding.getPlayerName() != null) {
                                players.add(binding.getPlayerName());
                            }
                        }
                        return players;
                    }
                });
    }

    private void warnAboutUnboundShortcuts() {
        for (ConsoleSettings.Shortcut shortcut : settings.getShortcuts()) {
            if (shortcut.isEnabled()
                    && shortcut.isAllowUnbound()
                    && shortcut.getPermission().isEmpty()) {
                platform.warn("Console shortcut '" + shortcut.getName()
                        + "' allows unbound QQ group members to execute a console command");
            }
        }
    }

    private void reply(final GroupMessage message,
                       String template,
                       String result,
                       String source,
                       String command,
                       String server) {
        String text = template == null ? "" : template;
        boolean atSender = text.contains("%at%") || text.contains("%艾特%");
        text = text.replace("%at%", "").replace("%艾特%", "");
        text = TextUtil.replace(text, "%result%", cleanResult(result));
        text = TextUtil.replace(text, "{result}", cleanResult(result));
        text = TextUtil.replace(text, "%source%", source == null || source.isEmpty()
                ? translations.get("console.messages.unknown-source")
                : source);
        text = TextUtil.replace(text, "%command%", command == null ? "" : command);
        text = TextUtil.replace(text, "%server%", server == null ? "" : server);
        client.replyText(message, text, atSender).exceptionally(
                new java.util.function.Function<Throwable, JsonElement>() {
                    @Override
                    public JsonElement apply(Throwable throwable) {
                        platform.warn("Failed to send console command reply: "
                                + FutureUtil.unwrap(throwable).getMessage());
                        return null;
                    }
                });
    }

    private String cleanResult(String result) {
        String clean = result == null ? "" : result.trim();
        return clean.isEmpty() ? translations.get("console.messages.empty-result") : clean;
    }

    private TargetMatch matchTarget(String raw, List<String> aliases) {
        String matchedAlias = longestMatchingPrefix(raw, aliases);
        if (matchedAlias == null) {
            return null;
        }
        String remaining = raw.trim().substring(matchedAlias.length()).trim();
        if (remaining.isEmpty()) {
            return new TargetMatch("");
        }
        if (remaining.length() > 64) {
            return TargetMatch.invalid();
        }
        for (int i = 0; i < remaining.length(); i++) {
            if (Character.isWhitespace(remaining.charAt(i))) {
                return TargetMatch.invalid();
            }
        }
        return new TargetMatch(remaining);
    }

    private String firstAlias(List<String> aliases) {
        return aliases == null || aliases.isEmpty() ? "" : aliases.get(0);
    }

    private boolean isCoolingDown(GroupMessage message, String commandKey) {
        return isCoolingDown(message, commandKey, settings.getCommandCooldownSeconds());
    }

    private boolean isCoolingDown(GroupMessage message, String commandKey, int seconds) {
        if (seconds <= 0) {
            return false;
        }
        long now = System.currentTimeMillis();
        long ttl = seconds * 1000L;
        String key = message.getConversationKey() + ":" + message.getBindingId() + ':' + commandKey;
        if (cooldowns.size() > 4096) {
            for (java.util.Map.Entry<String, Long> entry : cooldowns.entrySet()) {
                if (now - entry.getValue().longValue() > ttl * 2L) {
                    cooldowns.remove(entry.getKey(), entry.getValue());
                }
            }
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

    private CommandMatch matchCommand(String raw, List<String> aliases) {
        String selected = longestMatchingPrefix(raw, aliases);
        return selected == null ? null : new CommandMatch(raw.trim().substring(selected.length()).trim());
    }

    private String longestMatchingPrefix(String raw, List<String> aliases) {
        if (raw == null || aliases == null) {
            return null;
        }
        String cleanRaw = raw.trim();
        String selected = null;
        for (String alias : aliases) {
            if (alias == null || alias.trim().isEmpty()) {
                continue;
            }
            String clean = alias.trim();
            int len = clean.length();
            boolean exact = cleanRaw.length() == len && cleanRaw.equalsIgnoreCase(clean);
            boolean prefix = cleanRaw.length() > len
                    && cleanRaw.regionMatches(true, 0, clean, 0, len)
                    && Character.isWhitespace(cleanRaw.charAt(len));
            if ((exact || prefix) && (selected == null || len > selected.length())) {
                selected = clean;
            }
        }
        return selected;
    }

    private String safeMessage(Throwable throwable) {
        if (throwable == null) return "";
        String message = throwable.getMessage();
        return message == null || message.trim().isEmpty()
                ? throwable.getClass().getSimpleName() : message.trim();
    }

    private static final class TargetMatch {
        private final String targetServer;
        private final boolean valid;

        private TargetMatch(String targetServer) {
            this(targetServer, true);
        }

        private TargetMatch(String targetServer, boolean valid) {
            this.targetServer = targetServer;
            this.valid = valid;
        }

        private static TargetMatch invalid() {
            return new TargetMatch("", false);
        }

        private boolean isValid() {
            return valid;
        }
    }

    private static final class CommandMatch {
        private final String arguments;

        private CommandMatch(String arguments) {
            this.arguments = arguments == null ? "" : arguments;
        }
    }

    private static final class PlayerSelection {
        private final String playerName;
        private final List<String> playerNames;

        private PlayerSelection(String playerName, List<String> playerNames) {
            this.playerName = playerName == null ? "" : playerName;
            this.playerNames = playerNames == null
                    ? Collections.<String>emptyList() : playerNames;
        }
    }
}

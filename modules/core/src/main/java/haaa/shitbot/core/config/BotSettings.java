package haaa.shitbot.core.config;

import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.database.BindingRecord;
import haaa.shitbot.core.util.TextUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Adapter selection, multi-platform priority and login admission settings. */
public final class BotSettings {
    public enum Mode { ONEBOT, QQ_OFFICIAL, BOTH }
    public enum Policy { ACTIVE, ONEBOT, QQ_OFFICIAL, EITHER }
    public enum Capability { GAME_TO_GROUP, GROUP_TO_GAME, SERVER_STARTUP, COMMANDS }
    public enum CoordinationMode { PRIORITY, ONEBOT, QQ_OFFICIAL, BOTH }
    public enum BindCoordinationMode { SILENT_SECONDARY, PRIORITY, ONEBOT, QQ_OFFICIAL, BOTH }

    private static final List<String> DEFAULT_PRIORITY = Collections.unmodifiableList(
            Arrays.asList(BotIdentity.ONEBOT, BotIdentity.QQ_OFFICIAL));

    private final Mode mode;
    private final Policy policy;
    private final Map<String, Policy> playerPolicies;
    private final List<String> priority;
    private final Map<Capability, CoordinationMode> coordination;
    private final BindCoordinationMode bindCoordination;
    private final QqOfficialSettings official;

    public BotSettings() {
        this(Mode.ONEBOT, Policy.ACTIVE, Collections.<String, Policy>emptyMap());
    }

    public BotSettings(Mode mode, Policy policy, Map<String, Policy> playerPolicies) {
        this(mode, policy, playerPolicies, DEFAULT_PRIORITY, defaultCoordination(), BindCoordinationMode.SILENT_SECONDARY, null);
    }

    public BotSettings(Mode mode,
                       Policy policy,
                       Map<String, Policy> playerPolicies,
                       List<String> priority,
                       Map<Capability, CoordinationMode> coordination,
                       BindCoordinationMode bindCoordination) {
        this(mode, policy, playerPolicies, priority, coordination, bindCoordination, null);
    }

    private BotSettings(Mode mode,
                        Policy policy,
                        Map<String, Policy> playerPolicies,
                        List<String> priority,
                        Map<Capability, CoordinationMode> coordination,
                        BindCoordinationMode bindCoordination,
                        QqOfficialSettings official) {
        if (mode == null || policy == null || playerPolicies == null
                || priority == null || coordination == null || bindCoordination == null) {
            throw new IllegalArgumentException("Bot mode, priority, coordination and login policy are required");
        }
        this.mode = mode;
        this.policy = policy;
        this.playerPolicies = Collections.unmodifiableMap(new LinkedHashMap<String, Policy>(playerPolicies));
        this.priority = normalizePriority(priority);
        EnumMap<Capability, CoordinationMode> merged = defaultCoordination();
        merged.putAll(coordination);
        this.coordination = Collections.unmodifiableMap(merged);
        this.bindCoordination = bindCoordination;
        this.official = official;
    }

    public static BotSettings from(ConfigSource source) {
        Mode mode;
        try {
            mode = Mode.valueOf(normalize(source.getString("bot.platform", "onebot")));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("bot.platform must be onebot, qq-official or both");
        }
        List<String> priority = normalizePriority(source.getStringList("bot.priority"));
        Map<Capability, CoordinationMode> coordination = defaultCoordination();
        coordination.put(Capability.GAME_TO_GROUP,
                coordinationMode(source, "bot.coordination.game-to-group", "priority"));
        coordination.put(Capability.GROUP_TO_GAME,
                coordinationMode(source, "bot.coordination.group-to-game", "priority"));
        coordination.put(Capability.SERVER_STARTUP,
                coordinationMode(source, "bot.coordination.server-startup", "priority"));
        coordination.put(Capability.COMMANDS,
                coordinationMode(source, "bot.coordination.commands", "both"));
        BindCoordinationMode bindCoordination = bindCoordinationMode(
                source.getString("bot.coordination.bind", "silent-secondary"));
        Policy policy = policy(source.getString("binding.login-platform", "active"));
        Map<String, Policy> overrides = new LinkedHashMap<String, Policy>();
        for (String player : source.getSectionKeys("binding.player-platforms")) {
            if (!TextUtil.isValidPlayerName(player) || !player.equals(player.trim())) {
                throw new IllegalArgumentException("Invalid player in binding.player-platforms: " + player);
            }
            overrides.put(player, policy(source.getString("binding.player-platforms." + player, "active")));
        }
        return new BotSettings(mode, policy, overrides, priority, coordination, bindCoordination,
                QqOfficialSettings.from(source, mode != Mode.ONEBOT));
    }

    private static EnumMap<Capability, CoordinationMode> defaultCoordination() {
        EnumMap<Capability, CoordinationMode> defaults = new EnumMap<Capability, CoordinationMode>(Capability.class);
        defaults.put(Capability.GAME_TO_GROUP, CoordinationMode.PRIORITY);
        defaults.put(Capability.GROUP_TO_GAME, CoordinationMode.PRIORITY);
        defaults.put(Capability.SERVER_STARTUP, CoordinationMode.PRIORITY);
        defaults.put(Capability.COMMANDS, CoordinationMode.BOTH);
        return defaults;
    }

    private static List<String> normalizePriority(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return DEFAULT_PRIORITY;
        }
        Set<String> ordered = new LinkedHashSet<String>();
        for (String raw : configured) {
            String platform = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (!BotIdentity.ONEBOT.equals(platform) && !BotIdentity.QQ_OFFICIAL.equals(platform)) {
                throw new IllegalArgumentException("bot.priority entries must be onebot or qq-official");
            }
            ordered.add(platform);
        }
        ordered.addAll(DEFAULT_PRIORITY);
        return Collections.unmodifiableList(new ArrayList<String>(ordered));
    }

    private static CoordinationMode coordinationMode(ConfigSource source, String path, String fallback) {
        try {
            return CoordinationMode.valueOf(normalize(source.getString(path, fallback)));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(path + " must be priority, onebot, qq-official or both");
        }
    }

    private static BindCoordinationMode bindCoordinationMode(String value) {
        try {
            return BindCoordinationMode.valueOf(normalize(value));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(
                    "bot.coordination.bind must be silent-secondary, priority, onebot, qq-official or both");
        }
    }

    private static Policy policy(String value) {
        try {
            return Policy.valueOf(normalize(value));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(
                    "binding login platform must be active, onebot, qq-official or either");
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
    }

    public Mode getMode() { return mode; }
    public List<String> getPriority() { return priority; }
    public CoordinationMode getCoordination(Capability capability) { return coordination.get(capability); }
    public BindCoordinationMode getBindCoordination() { return bindCoordination; }
    public QqOfficialSettings getOfficial() {
        if (official == null) throw new IllegalStateException("Official bot configuration was not loaded");
        return official;
    }
    public boolean receivesAllOfficialGroupMessages() {
        return official != null && usesOfficial() && official.isReceiveAllGroupMessages();
    }
    public boolean usesOneBot() { return mode != Mode.QQ_OFFICIAL; }
    public boolean usesOfficial() { return mode != Mode.ONEBOT; }

    public boolean isPlatformEnabled(String platform) {
        if (BotIdentity.ONEBOT.equals(platform)) {
            return usesOneBot();
        }
        if (BotIdentity.QQ_OFFICIAL.equals(platform)) {
            return usesOfficial();
        }
        return false;
    }

    public String selectPrimaryPlatform(Predicate<String> availablePredicate) {
        for (String candidate : priority) {
            if (isPlatformEnabled(candidate)
                    && (availablePredicate == null || availablePredicate.test(candidate))) {
                return candidate;
            }
        }
        return null;
    }

    public boolean allowsPlatform(Capability capability, String platform, Predicate<String> availablePredicate) {
        if (mode != Mode.BOTH) {
            return true;
        }
        if (!isPlatformEnabled(platform)) {
            return false;
        }
        return matchesMode(coordination.get(capability), platform, availablePredicate);
    }

    public boolean allowsBind(String platform, Predicate<String> availablePredicate) {
        if (mode != Mode.BOTH) {
            return true;
        }
        if (!isPlatformEnabled(platform)) {
            return false;
        }
        switch (bindCoordination) {
            case SILENT_SECONDARY:
            case BOTH:
                return true;
            case ONEBOT:
                return BotIdentity.ONEBOT.equals(platform);
            case QQ_OFFICIAL:
                return BotIdentity.QQ_OFFICIAL.equals(platform);
            case PRIORITY:
                return platform.equals(selectPrimaryPlatform(availablePredicate));
            default:
                return false;
        }
    }

    public boolean shouldReplyBind(String platform, Predicate<String> availablePredicate) {
        if (!allowsBind(platform, availablePredicate)) {
            return false;
        }
        if (mode != Mode.BOTH) {
            return true;
        }
        if (bindCoordination == BindCoordinationMode.SILENT_SECONDARY) {
            return platform.equals(selectPrimaryPlatform(availablePredicate));
        }
        return true;
    }

    public boolean sharesBindCodeAcrossPlatforms() {
        return mode == Mode.BOTH
                && (bindCoordination == BindCoordinationMode.SILENT_SECONDARY
                || bindCoordination == BindCoordinationMode.BOTH);
    }

    private boolean matchesMode(CoordinationMode selected, String platform, Predicate<String> availablePredicate) {
        switch (selected) {
            case BOTH:
                return true;
            case ONEBOT:
                return BotIdentity.ONEBOT.equals(platform);
            case QQ_OFFICIAL:
                return BotIdentity.QQ_OFFICIAL.equals(platform);
            case PRIORITY:
                return platform.equals(selectPrimaryPlatform(availablePredicate));
            default:
                return false;
        }
    }

    public Policy getPolicy(String playerName) {
        Policy selected = playerPolicies.containsKey(playerName) ? playerPolicies.get(playerName) : policy;
        if (selected != Policy.ACTIVE) return selected;
        return mode == Mode.BOTH ? Policy.EITHER
                : mode == Mode.QQ_OFFICIAL ? Policy.QQ_OFFICIAL : Policy.ONEBOT;
    }

    public boolean permits(String playerName, List<BindingRecord> bindings) {
        Policy selected = getPolicy(playerName);
        for (BindingRecord binding : bindings) {
            if (binding == null) continue;
            String owner = binding.getQqId();
            // An ownerless entry is an explicit administrator whitelist grant.
            if (owner == null || owner.isEmpty()) return true;
            if (selected == Policy.EITHER
                    || (selected == Policy.QQ_OFFICIAL && BotIdentity.isOfficial(owner))
                    || (selected == Policy.ONEBOT && TextUtil.isValidQqId(owner))) return true;
        }
        return false;
    }
}

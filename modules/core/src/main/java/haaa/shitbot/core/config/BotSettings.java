package haaa.shitbot.core.config;

import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.database.BindingRecord;
import haaa.shitbot.core.util.TextUtil;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Adapter selection and login admission are independent settings. */
public final class BotSettings {
    public enum Mode { ONEBOT, QQ_OFFICIAL, BOTH }
    public enum Policy { ACTIVE, ONEBOT, QQ_OFFICIAL, EITHER }

    private final Mode mode;
    private final Policy policy;
    private final Map<String, Policy> playerPolicies;
    private final QqOfficialSettings official;

    public BotSettings() {
        this(Mode.ONEBOT, Policy.ACTIVE, Collections.<String, Policy>emptyMap());
    }

    public BotSettings(Mode mode, Policy policy, Map<String, Policy> playerPolicies) {
        this(mode, policy, playerPolicies, null);
    }

    private BotSettings(Mode mode, Policy policy, Map<String, Policy> playerPolicies, QqOfficialSettings official) {
        if (mode == null || policy == null || playerPolicies == null) {
            throw new IllegalArgumentException("Bot mode and login policy are required");
        }
        this.mode = mode;
        this.policy = policy;
        this.playerPolicies = Collections.unmodifiableMap(new LinkedHashMap<String, Policy>(playerPolicies));
        this.official = official;
    }

    public static BotSettings from(ConfigSource source) {
        Mode mode;
        try {
            mode = Mode.valueOf(normalize(source.getString("bot.platform", "onebot")));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("bot.platform must be onebot, qq-official or both");
        }
        Policy policy = policy(source.getString("binding.login-platform", "active"));
        Map<String, Policy> overrides = new LinkedHashMap<String, Policy>();
        for (String player : source.getSectionKeys("binding.player-platforms")) {
            if (!TextUtil.isValidPlayerName(player) || !player.equals(player.trim())) {
                throw new IllegalArgumentException("Invalid player in binding.player-platforms: " + player);
            }
            overrides.put(player, policy(source.getString("binding.player-platforms." + player, "active")));
        }
        return new BotSettings(mode, policy, overrides, QqOfficialSettings.from(source, mode != Mode.ONEBOT));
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
        return value.trim().toUpperCase(Locale.ROOT).replace('-', '_');
    }

    public Mode getMode() { return mode; }
    public QqOfficialSettings getOfficial() {
        if (official == null) throw new IllegalStateException("Official bot configuration was not loaded");
        return official;
    }
    public boolean usesOneBot() { return mode != Mode.QQ_OFFICIAL; }
    public boolean usesOfficial() { return mode != Mode.ONEBOT; }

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

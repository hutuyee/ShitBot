package haaa.shitbot.core.bot;

import haaa.shitbot.core.config.BotSettings;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/** Coordinates platform priority and capability routing across multi-platform clients. */
public final class BotCoordination {
    private BotCoordination() {
    }

    public static boolean allows(BotSettings settings,
                                 BotClient client,
                                 BotSettings.Capability capability,
                                 String platform) {
        if (settings == null) {
            return true;
        }
        return settings.allowsPlatform(capability, platform, availability(client, capability));
    }

    public static boolean allowsBind(BotSettings settings, BotClient client, String platform) {
        if (settings == null) {
            return true;
        }
        return settings.allowsBind(platform, connectedPredicate(client));
    }

    public static boolean shouldReplyBind(BotSettings settings, BotClient client, String platform) {
        if (settings == null) {
            return true;
        }
        return settings.shouldReplyBind(platform, connectedPredicate(client));
    }

    /**
     * Whether binding-dependent commands use the cross-platform binding fallback: with
     * {@code commands: priority} in {@code both} mode, an unbound sender on the primary platform is handed
     * to the secondary platform when the secondary has a binding for the same message. Both adapters only see
     * the same plain-text command when the official bot receives all group messages.
     */
    public static boolean usesBindingFallback(BotSettings settings, String platform) {
        return settings != null
                && settings.getMode() == BotSettings.Mode.BOTH
                && settings.getCoordination(BotSettings.Capability.COMMANDS) == BotSettings.CoordinationMode.PRIORITY
                && settings.isPlatformEnabled(platform)
                && settings.receivesAllOfficialGroupMessages();
    }

    public static List<String> filterProactiveTargets(BotSettings settings,
                                                      BotClient client,
                                                      List<String> targetGroups,
                                                      BotSettings.Capability capability) {
        if (targetGroups == null || targetGroups.isEmpty()) {
            return Collections.emptyList();
        }
        if (settings == null || settings.getMode() != BotSettings.Mode.BOTH) {
            return targetGroups;
        }
        List<String> filtered = new ArrayList<String>(targetGroups.size());
        for (String target : targetGroups) {
            String platform = resolveTargetPlatform(target, settings);
            if (allows(settings, client, capability, platform)) {
                filtered.add(target);
            }
        }
        return filtered;
    }

    public static String resolveTargetPlatform(String target, BotSettings settings) {
        if (target != null) {
            if (target.startsWith(BotIdentity.ONEBOT + ':')) {
                return BotIdentity.ONEBOT;
            }
            if (target.startsWith(BotIdentity.QQ_OFFICIAL + ':')) {
                return BotIdentity.QQ_OFFICIAL;
            }
        }
        if (settings != null && settings.usesOfficial() && !settings.usesOneBot()) {
            return BotIdentity.QQ_OFFICIAL;
        }
        return BotIdentity.ONEBOT;
    }

    private static Predicate<String> availability(BotClient client, BotSettings.Capability capability) {
        if (!(client instanceof MultiBotClient)) {
            return null;
        }
        MultiBotClient multi = (MultiBotClient) client;
        switch (capability) {
            case GAME_TO_GROUP:
            case SERVER_STARTUP:
                return multi::hasProactiveTargetGroups;
            case GROUP_TO_GAME:
                return multi::hasTargetGroups;
            case COMMANDS:
            default:
                return multi::isPlatformConnected;
        }
    }

    private static Predicate<String> connectedPredicate(BotClient client) {
        if (!(client instanceof MultiBotClient)) {
            return null;
        }
        MultiBotClient multi = (MultiBotClient) client;
        return multi::isPlatformConnected;
    }
}

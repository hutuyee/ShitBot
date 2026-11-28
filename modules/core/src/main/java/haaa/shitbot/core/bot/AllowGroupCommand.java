package haaa.shitbot.core.bot;

import haaa.shitbot.core.config.GroupAllowlist;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;

/** Only the sender reported as the current group owner may enroll this conversation. */
public final class AllowGroupCommand {
    private final GroupAllowlist groups;
    private final BotClient client;
    private final Translations translations;
    private final PlatformBridge platform;
    private final java.util.LinkedHashMap<String, Long> denials = new java.util.LinkedHashMap<String, Long>();

    public AllowGroupCommand(GroupAllowlist groups, BotClient client, Translations translations,
                             PlatformBridge platform) {
        this.groups = groups;
        this.client = client;
        this.translations = translations;
        this.platform = platform;
    }

    public static boolean isRequest(String text) {
        if (text == null) return false;
        String command = text.trim();
        if (command.startsWith("/")) command = command.substring(1).trim();
        return "allowshitbot".equalsIgnoreCase(command);
    }

    public boolean handle(GroupMessage message) {
        if (!isRequest(message.getRawMessage())) return false;
        if (groups.isClosed()) return true;
        if (!acceptRequest(message)) return true;
        if (message.isDirectMessage()) {
            reply(message, "group-allowlist.private-unsupported");
            return true;
        }
        groups.allow(message).whenComplete((changed, failure) -> {
            if (groups.isClosed()) return;
            Throwable cause = failure == null ? null : FutureUtil.unwrap(failure);
            if (cause instanceof GroupAllowlist.UnauthorizedEnrollmentException) {
                platform.info(translations.format("group-allowlist.owner-console",
                        "%account%", message.getBindingId(), "%group%", message.getGroupKey(),
                        "%role%", message.getSenderRole().isEmpty() ? "<missing>" : message.getSenderRole()));
                reply(message, "group-allowlist.owner-required");
            } else if (cause != null) {
                platform.warn("Unable to save group allowlist: " + cause.getMessage());
                reply(message, "group-allowlist.failed");
            } else {
                reply(message, changed ? "group-allowlist.added" : "group-allowlist.already-allowed");
            }
        });
        return true;
    }

    private boolean acceptRequest(GroupMessage message) {
        synchronized (denials) {
            String key = message.getConversationKey() + ':' + message.getBindingId();
            long now = System.currentTimeMillis();
            Long previous = denials.get(key);
            if (previous != null && now - previous.longValue() < 5000L) return false;
            denials.put(key, now);
            while (denials.size() > 256) denials.remove(denials.keySet().iterator().next());
            return true;
        }
    }

    private void reply(GroupMessage message, String key) {
        client.replyText(message, translations.get(key), false).exceptionally(failure -> {
            if (!groups.isClosed()) platform.warn("Unable to reply to group registration command");
            return null;
        });
    }
}

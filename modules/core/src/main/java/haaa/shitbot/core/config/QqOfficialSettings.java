package haaa.shitbot.core.config;

import haaa.shitbot.core.bot.BotIdentity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/** Configuration for QQ OpenAPI v2. Secrets are never included in diagnostics. */
public final class QqOfficialSettings {
    private final String appId;
    private final String clientSecret;
    private final boolean sandbox;
    private final boolean allowAllGroups;
    private final List<String> allowedGroupOpenIds;
    private final boolean directMessages;
    private final boolean receiveAllGroupMessages;
    private final boolean proactiveMessages;
    private final int connectTimeoutSeconds;
    private final int readTimeoutSeconds;
    private final int requestTimeoutSeconds;
    private final int maximumPendingActions;
    private final int maximumImageBytes;
    private final int groupReplyLimit;

    private QqOfficialSettings(ConfigSource source, boolean required) {
        appId = source.getString("qq-official.app-id", "").trim();
        clientSecret = source.getString("qq-official.client-secret", "").trim();
        if (required && (!BotIdentity.isAppId(appId) || clientSecret.isEmpty())) {
            throw new IllegalArgumentException("qq-official requires a valid app-id and a non-empty client-secret");
        }
        sandbox = source.getBoolean("qq-official.sandbox", false);
        allowAllGroups = source.getBoolean("qq-official.allow-all-groups", false);
        LinkedHashSet<String> groups = new LinkedHashSet<String>();
        for (String value : source.getStringList("qq-official.allowed-group-openids")) {
            if (value == null || !BotIdentity.isOpenId(value.trim())) {
                throw new IllegalArgumentException("qq-official.allowed-group-openids contains an invalid OpenID");
            }
            groups.add(value.trim());
        }
        allowedGroupOpenIds = Collections.unmodifiableList(new ArrayList<String>(groups));
        directMessages = source.getBoolean("qq-official.direct-messages", false);
        receiveAllGroupMessages = source.getBoolean("qq-official.receive-all-group-messages", false);
        proactiveMessages = source.getBoolean("qq-official.allow-proactive-messages", false);
        connectTimeoutSeconds = limit(source.getInt("qq-official.connect-timeout-seconds", 10), 1, 60);
        readTimeoutSeconds = limit(source.getInt("qq-official.read-timeout-seconds", 15), 1, 120);
        requestTimeoutSeconds = limit(source.getInt("qq-official.request-timeout-seconds", 60), 5, 300);
        maximumPendingActions = limit(source.getInt("qq-official.maximum-pending-actions", 32), 4, 256);
        maximumImageBytes = limit(source.getInt("qq-official.maximum-image-bytes", 4 * 1024 * 1024), 1024, 20 * 1024 * 1024);
        groupReplyLimit = limit(source.getInt("qq-official.group-reply-limit", 5), 1, 50);
    }

    public static QqOfficialSettings from(ConfigSource source, boolean required) {
        return new QqOfficialSettings(source, required);
    }
    private static int limit(int value, int minimum, int maximum) { return Math.max(minimum, Math.min(maximum, value)); }
    public String getAppId() { return appId; }
    public String getClientSecret() { return clientSecret; }
    public String getApiBase() { return sandbox ? "https://sandbox.api.sgroup.qq.com" : "https://api.bot.qq.com"; }
    public List<String> getAllowedGroupOpenIds() { return allowedGroupOpenIds; }
    public boolean isAllowAllGroups() { return allowAllGroups; }
    public boolean isGroupAllowed(String group) { return allowAllGroups || allowedGroupOpenIds.contains(group); }
    public boolean isDirectMessages() { return directMessages; }
    public boolean isReceiveAllGroupMessages() { return receiveAllGroupMessages; }
    public boolean isProactiveMessages() { return proactiveMessages; }
    public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
    public int getReadTimeoutSeconds() { return readTimeoutSeconds; }
    public int getRequestTimeoutSeconds() { return requestTimeoutSeconds; }
    public int getMaximumPendingActions() { return maximumPendingActions; }
    public int getMaximumImageBytes() { return maximumImageBytes; }
    public int getGroupReplyLimit() { return groupReplyLimit; }
}

package haaa.shitbot.core.bot;

import java.util.regex.Pattern;

/** QQ numbers and official OpenIDs occupy different, non-interchangeable namespaces. */
public final class BotIdentity {
    public static final String ONEBOT = "onebot";
    public static final String QQ_OFFICIAL = "qq-official";
    private static final Pattern OPEN_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern APP_ID = Pattern.compile("[1-9][0-9]{0,19}");
    private static final Pattern OFFICIAL_ID = Pattern.compile(
            "qqbot:[1-9][0-9]{0,19}:(?:g:[A-Za-z0-9_-]{1,64}:[A-Za-z0-9_-]{1,64}|c:[A-Za-z0-9_-]{1,64})");

    private BotIdentity() { }

    public static boolean isOpenId(String value) {
        return value != null && OPEN_ID.matcher(value).matches();
    }

    public static boolean isAppId(String value) {
        return value != null && APP_ID.matcher(value).matches();
    }

    public static boolean isOfficial(String value) {
        return value != null && OFFICIAL_ID.matcher(value).matches();
    }

    public static String platform(String identity) {
        return isOfficial(identity) ? QQ_OFFICIAL : ONEBOT;
    }

    public static String official(String appId, String groupId, String userId) {
        if (!isAppId(appId) || !isOpenId(userId) || (groupId != null && !isOpenId(groupId))) {
            throw new IllegalArgumentException("Invalid official bot identity");
        }
        // Keep application and conversation boundaries even when author.id values match.
        return "qqbot:" + appId + (groupId == null ? ":c:" : ":g:" + groupId + ':') + userId;
    }
}

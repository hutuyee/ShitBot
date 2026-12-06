package haaa.shitbot.core.qq;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.chat.ChatPart;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.util.JsonUtil;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/** Only the actual message body is executable; quoted messages and attachments are display data. */
public final class QqMessageCodec {
    public static final int INTENTS = 1 << 25;
    private QqMessageCodec() { }

    public static GroupMessage decode(String type, JsonElement data, String selfId, QqOfficialSettings settings) {
        return decode(type, data, selfId, settings, settings::isGroupAllowed);
    }

    public static GroupMessage decode(String type, JsonElement data, String selfId, QqOfficialSettings settings,
                                      java.util.function.Predicate<String> groupAllowed) {
        return decode(type, data, selfId, settings, groupAllowed, null);
    }

    static GroupMessage decode(String type, JsonElement data, String selfId, QqOfficialSettings settings,
                               java.util.function.Predicate<String> groupAllowed,
                               java.util.function.Consumer<String> diagnostic) {
        boolean direct = "C2C_MESSAGE_CREATE".equals(type);
        boolean allGroupEvent = "GROUP_MESSAGE_CREATE".equals(type);
        if (!direct && !"GROUP_AT_MESSAGE_CREATE".equals(type) && !allGroupEvent) {
            return ignored(diagnostic, "unsupported message event");
        }
        if (direct && !settings.isDirectMessages()) return ignored(diagnostic, "direct-messages is disabled");
        JsonElement author = JsonUtil.get(data, "author");
        if (JsonUtil.booleanValue(author, "bot", false)) return ignored(diagnostic, "author.bot is true");
        // Use only the sender's unique ID; other OpenID fields never substitute for it.
        String user = JsonUtil.string(author, "id", "");
        String group = direct ? user : JsonUtil.string(data, "group_openid", "");
        String id = JsonUtil.string(data, "id", "");
        if (!BotIdentity.isOpenId(user)) return ignored(diagnostic, "missing or invalid author.id");
        if (!BotIdentity.isOpenId(group)) return ignored(diagnostic, "missing or invalid group_openid");
        if (id.isEmpty() || id.length() > 512) return ignored(diagnostic, "missing or invalid message id");
        String content = commandText(data, selfId, settings.getAppId());
        boolean enrollment = haaa.shitbot.core.bot.AllowGroupCommand.isRequest(content);
        if (allGroupEvent && !settings.isReceiveAllGroupMessages() && !enrollment
                && !mentionsThisBot(data, selfId, settings.getAppId())) {
            return ignored(diagnostic, "receive-all-group-messages is disabled and this bot was not mentioned");
        }
        String role = JsonUtil.string(author, "member_role", "");
        // Only enrollment requests reach sender-role verification before this group's allowlist.
        if (!direct && !groupAllowed.test(group) && !enrollment) {
            return ignored(diagnostic, "group_openid is not allowed and message is not an allowshitbot request");
        }
        String name = firstNonBlank(author, "member_nickname", "username");
        if (name.isEmpty()) name = user;
        List<ChatPart> parts = new ArrayList<ChatPart>();
        if (!content.isEmpty()) parts.add(ChatPart.text(content));
        JsonElement attachments = JsonUtil.get(data, "attachments");
        if (attachments != null && attachments.isJsonArray()) {
            int count = 0;
            for (JsonElement attachment : attachments.getAsJsonArray()) {
                if (++count > 32) break;
                String mime = JsonUtil.string(attachment, "content_type", "");
                String label = mime.startsWith("image/") ? "[图片]" : mime.startsWith("video/") ? "[视频]"
                        : mime.startsWith("audio/") || "voice".equals(mime) ? "[语音]" : "[文件]";
                if (!parts.isEmpty()) parts.add(ChatPart.text(" "));
                parts.add(ChatPart.link(label, JsonUtil.string(attachment, "url", ""),
                        JsonUtil.string(attachment, "filename", label)));
            }
        }
        if (JsonUtil.get(data, "ark_data") != null) {
            if (!parts.isEmpty()) parts.add(ChatPart.text(" "));
            parts.add(ChatPart.text("[卡片]"));
        }
        long createdAt = System.currentTimeMillis();
        try {
            String timestamp = JsonUtil.string(data, "timestamp", "");
            if (!timestamp.isEmpty()) createdAt = Math.min(createdAt, OffsetDateTime.parse(timestamp).toInstant().toEpochMilli());
        } catch (DateTimeParseException invalidTimestamp) {
            return ignored(diagnostic, "invalid message timestamp");
        }
        return new GroupMessage(group, user, selfId,
                BotIdentity.official(settings.getAppId(), direct ? null : group, user),
                id, createdAt, direct, content, name, parts, role);
    }

    private static String firstNonBlank(JsonElement parent, String... keys) {
        if (parent == null) return "";
        for (String key : keys) {
            String value = JsonUtil.string(parent, key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static GroupMessage ignored(java.util.function.Consumer<String> diagnostic, String reason) {
        if (diagnostic != null) diagnostic.accept(reason);
        return null;
    }

    public static String commandText(JsonElement data, String selfId, String appId) {
        return stripOwnMention(JsonUtil.string(data, "content", ""), data, selfId, appId);
    }

    private static boolean mentionsThisBot(JsonElement data, String selfId, String appId) {
        String original = JsonUtil.string(data, "content", "").trim();
        if (!original.equals(stripOwnMention(original, data, selfId, appId))) return true;
        JsonElement mentions = JsonUtil.get(data, "mentions");
        if (mentions != null && mentions.isJsonArray()) {
            for (JsonElement mention : mentions.getAsJsonArray()) {
                if (JsonUtil.booleanValue(mention, "is_you", false)) return true;
            }
        }
        return false;
    }

    private static String stripOwnMention(String content, JsonElement data, String selfId, String appId) {
        String text = content.trim();
        if (!text.startsWith("<@")) return text;
        int end = text.indexOf('>');
        if (end < 3 || end > 100) return text;
        String mentioned = text.substring(text.startsWith("<@!") ? 3 : 2, end);
        if (!BotIdentity.isOpenId(mentioned)) return text;
        boolean own = mentioned.equals(selfId) || mentioned.equals(appId);
        JsonElement mentions = JsonUtil.get(data, "mentions");
        if (!own && mentions != null && mentions.isJsonArray()) {
            for (JsonElement mention : mentions.getAsJsonArray()) {
                if (JsonUtil.booleanValue(mention, "is_you", false)
                        && mentioned.equals(JsonUtil.string(mention, "id", ""))) {
                    own = true;
                    break;
                }
            }
        }
        return own ? text.substring(end + 1).trim() : text;
    }

    public static String deduplicationKey(GroupMessage message, JsonElement data) {
        String index = JsonUtil.string(data, "msg_seq", "");
        JsonElement ext = JsonUtil.get(JsonUtil.get(data, "message_scene"), "ext");
        if (ext != null && ext.isJsonArray()) {
            for (JsonElement item : ext.getAsJsonArray()) {
                String value = JsonUtil.string(item, "");
                if (value.startsWith("msg_idx=") && value.length() <= 256) {
                    index = value.substring(8);
                    break;
                }
            }
        }
        return message.getConversationKey() + ':' + message.getMessageId() + ':' + index;
    }

    /** Shared across asynchronous replies to one received message. */
    public static final class ReplyContext {
        private final String messageId;
        private final long createdAt;
        private final int limit;
        private final AtomicInteger sequence = new AtomicInteger();

        public ReplyContext(GroupMessage message, int groupLimit) {
            messageId = message.getMessageId();
            createdAt = message.getCreatedAt();
            limit = message.isDirectMessage() ? 4 : groupLimit;
        }

        public boolean isExpired(long now) { return now - createdAt >= 60L * 60L * 1000L - 5000L; }

        public JsonObject nextPayload(long now) {
            if (isExpired(now)) throw new IllegalStateException("QQ official passive reply has expired");
            int next;
            do {
                next = sequence.get();
                if (next >= limit) throw new IllegalStateException("QQ official passive reply quota exhausted");
            } while (!sequence.compareAndSet(next, next + 1));
            JsonObject payload = new JsonObject();
            payload.addProperty("msg_id", messageId);
            payload.addProperty("msg_seq", next + 1);
            return payload;
        }
    }
}

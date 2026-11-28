package haaa.shitbot.core.onebot;

import haaa.shitbot.core.chat.ChatPart;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class GroupMessage {
    private final String groupKey;
    private final String userKey;
    private final String selfKey;
    private final String bindingId;
    private final String messageId;
    private final long createdAt;
    private final boolean directMessage;
    private final String senderRole;
    private final String rawMessage;
    private final String senderName;
    private final List<ChatPart> forwardingParts;

    public GroupMessage(long groupId,
                        long userId,
                        long selfId,
                        String rawMessage,
                        String senderName,
                        List<ChatPart> forwardingParts) {
        this(String.valueOf(groupId), String.valueOf(userId), String.valueOf(selfId),
                String.valueOf(userId), "", System.currentTimeMillis(), false,
                rawMessage, senderName, forwardingParts);
    }

    public GroupMessage(String groupKey, String userKey, String selfKey, String bindingId,
                        String messageId, long createdAt, boolean directMessage,
                        String rawMessage, String senderName, List<ChatPart> forwardingParts) {
        this(groupKey, userKey, selfKey, bindingId, messageId, createdAt, directMessage,
                rawMessage, senderName, forwardingParts, "");
    }

    public GroupMessage(long groupId, long userId, long selfId, String rawMessage,
                        String senderName, List<ChatPart> forwardingParts, String senderRole) {
        this(String.valueOf(groupId), String.valueOf(userId), String.valueOf(selfId),
                String.valueOf(userId), "", System.currentTimeMillis(), false,
                rawMessage, senderName, forwardingParts, senderRole);
    }

    public GroupMessage(String groupKey, String userKey, String selfKey, String bindingId,
                        String messageId, long createdAt, boolean directMessage,
                        String rawMessage, String senderName, List<ChatPart> forwardingParts, String senderRole) {
        this.groupKey = groupKey;
        this.userKey = userKey;
        this.selfKey = selfKey;
        this.bindingId = bindingId;
        this.messageId = messageId;
        this.createdAt = createdAt;
        this.directMessage = directMessage;
        this.senderRole = senderRole == null ? "" : senderRole;
        this.rawMessage = rawMessage == null ? "" : rawMessage;
        this.senderName = senderName == null || senderName.trim().isEmpty()
                ? userKey
                : senderName.trim();
        if (forwardingParts == null || forwardingParts.isEmpty()) {
            this.forwardingParts = this.rawMessage.isEmpty()
                    ? Collections.<ChatPart>emptyList()
                    : Collections.singletonList(ChatPart.text(this.rawMessage));
        } else {
            this.forwardingParts = Collections.unmodifiableList(new ArrayList<ChatPart>(forwardingParts));
        }
    }

    public GroupMessage(long groupId, long userId, long selfId, String rawMessage, String senderName) {
        this(groupId, userId, selfId, rawMessage, senderName, null);
    }

    /** Legacy numeric accessors are only valid for OneBot messages. */
    public long getGroupId() { return Long.parseLong(groupKey); }
    public long getUserId() { return Long.parseLong(userKey); }
    public long getSelfId() { return Long.parseLong(selfKey); }
    public String getGroupKey() { return groupKey; }
    public String getUserKey() { return userKey; }
    public String getSelfKey() { return selfKey; }
    public String getBindingId() { return bindingId; }
    public String getMessageId() { return messageId; }
    public long getCreatedAt() { return createdAt; }
    public boolean isDirectMessage() { return directMessage; }
    public String getSenderRole() { return senderRole; }
    public boolean isGroupOwner() {
        return !directMessage && "owner".equalsIgnoreCase(senderRole.trim());
    }
    public String getPlatform() { return haaa.shitbot.core.bot.BotIdentity.platform(bindingId); }
    public String getConversationKey() { return getPlatform() + ':' + (directMessage ? "c:" : "g:") + groupKey; }
    public String getRawMessage() { return rawMessage; }
    public String getSenderName() { return senderName; }
    public List<ChatPart> getForwardingParts() { return forwardingParts; }

    public String getForwardingText() {
        StringBuilder builder = new StringBuilder();
        for (ChatPart part : forwardingParts) {
            if (part != null) {
                builder.append(part.getText());
            }
        }
        return builder.toString();
    }
}

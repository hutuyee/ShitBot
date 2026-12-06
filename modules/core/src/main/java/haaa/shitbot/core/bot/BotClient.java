package haaa.shitbot.core.bot;

import com.google.gson.JsonElement;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.onebot.GroupNotice;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Shared messaging operations. A reply retains the original platform and message context. */
public interface BotClient extends AutoCloseable {
    void start();
    boolean isConnected();
    List<String> getTargetGroupIds();

    /**
     * Groups that may receive messages not triggered by a group message, such as game chat and startup notices.
     * Platforms that only permit passive replies return fewer targets than {@link #getTargetGroupIds()}.
     */
    default List<String> getProactiveTargetGroupIds() { return getTargetGroupIds(); }
    void setGroupMessageConsumer(Consumer<GroupMessage> consumer);
    void setConnectedListener(Runnable listener);
    default void setGroupNoticeConsumer(Consumer<GroupNotice> consumer) { }

    CompletableFuture<JsonElement> sendGroupText(String groupId, String text, String atUserId);
    CompletableFuture<JsonElement> sendGroupImage(String groupId, byte[] image, String fileName);

    default CompletableFuture<JsonElement> sendGroupText(long groupId, String text, Long atUserId) {
        return sendGroupText(String.valueOf(groupId), text, atUserId == null ? null : atUserId.toString());
    }

    default CompletableFuture<JsonElement> replyText(GroupMessage message, String text, boolean atSender) {
        return sendGroupText(message.getGroupKey(), text, atSender ? message.getUserKey() : null);
    }

    default CompletableFuture<JsonElement> replyImage(GroupMessage message, byte[] image, String fileName) {
        return sendGroupImage(message.getGroupKey(), image, fileName);
    }

    default boolean isForwardingTarget(GroupMessage message) {
        return !message.isDirectMessage() && getTargetGroupIds().contains(message.getGroupKey());
    }

    @Override void close();
}

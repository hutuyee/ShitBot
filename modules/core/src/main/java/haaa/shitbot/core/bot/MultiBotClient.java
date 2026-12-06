package haaa.shitbot.core.bot;

import com.google.gson.JsonElement;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.onebot.GroupNotice;
import haaa.shitbot.core.util.FutureUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Routes outgoing traffic explicitly when both adapters are enabled. */
public final class MultiBotClient implements BotClient {
    private final Map<String, BotClient> clients;

    public MultiBotClient(Map<String, BotClient> clients) {
        this.clients = Collections.unmodifiableMap(new LinkedHashMap<String, BotClient>(clients));
    }

    public BotClient getClient(String platform) {
        return clients.get(platform);
    }

    public boolean isPlatformConnected(String platform) {
        BotClient client = clients.get(platform);
        return client != null && client.isConnected();
    }

    public boolean hasTargetGroups(String platform) {
        BotClient client = clients.get(platform);
        return client != null && client.isConnected() && !client.getTargetGroupIds().isEmpty();
    }

    public boolean hasProactiveTargetGroups(String platform) {
        BotClient client = clients.get(platform);
        return client != null && client.isConnected() && !client.getProactiveTargetGroupIds().isEmpty();
    }

    @Override public void start() { for (BotClient client : clients.values()) client.start(); }
    @Override public void close() { for (BotClient client : clients.values()) client.close(); }
    @Override public boolean isConnected() {
        for (BotClient client : clients.values()) if (client.isConnected()) return true;
        return false;
    }

    @Override public List<String> getTargetGroupIds() {
        List<String> targets = new ArrayList<String>();
        for (Map.Entry<String, BotClient> entry : clients.entrySet()) {
            for (String group : entry.getValue().getTargetGroupIds()) targets.add(entry.getKey() + ':' + group);
        }
        return Collections.unmodifiableList(targets);
    }

    @Override public List<String> getProactiveTargetGroupIds() {
        List<String> targets = new ArrayList<String>();
        for (Map.Entry<String, BotClient> entry : clients.entrySet()) {
            for (String group : entry.getValue().getProactiveTargetGroupIds()) targets.add(entry.getKey() + ':' + group);
        }
        return Collections.unmodifiableList(targets);
    }

    @Override public boolean isForwardingTarget(GroupMessage message) {
        BotClient client = clients.get(message.getPlatform());
        return client != null && client.isForwardingTarget(message);
    }

    @Override public void setGroupMessageConsumer(Consumer<GroupMessage> consumer) {
        for (BotClient client : clients.values()) client.setGroupMessageConsumer(consumer);
    }
    @Override public void setGroupNoticeConsumer(Consumer<GroupNotice> consumer) {
        for (BotClient client : clients.values()) client.setGroupNoticeConsumer(consumer);
    }
    @Override public void setConnectedListener(Runnable listener) {
        for (BotClient client : clients.values()) client.setConnectedListener(listener);
    }

    @Override public CompletableFuture<JsonElement> replyText(GroupMessage message, String text, boolean atSender) {
        BotClient client = clients.get(message.getPlatform());
        return client == null ? unavailable() : client.replyText(message, text, atSender);
    }
    @Override public CompletableFuture<JsonElement> replyImage(GroupMessage message, byte[] image, String fileName) {
        BotClient client = clients.get(message.getPlatform());
        return client == null ? unavailable() : client.replyImage(message, image, fileName);
    }

    @Override public CompletableFuture<JsonElement> sendGroupText(String groupId, String text, String atUserId) {
        String[] route = route(groupId);
        BotClient client = clients.get(route[0]);
        return client == null ? unavailable() : client.sendGroupText(route[1], text, atUserId);
    }
    @Override public CompletableFuture<JsonElement> sendGroupImage(String groupId, byte[] image, String fileName) {
        String[] route = route(groupId);
        BotClient client = clients.get(route[0]);
        return client == null ? unavailable() : client.sendGroupImage(route[1], image, fileName);
    }

    private String[] route(String group) {
        int colon = group == null ? -1 : group.indexOf(':');
        return colon < 0 ? new String[]{BotIdentity.ONEBOT, group}
                : new String[]{group.substring(0, colon), group.substring(colon + 1)};
    }

    private CompletableFuture<JsonElement> unavailable() {
        return FutureUtil.failedFuture(new IllegalStateException("Requested bot platform is not enabled"));
    }
}

package haaa.shitbot.core.bot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.config.BotSettings;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.support.MapConfigSource;
import org.junit.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class MultiBotClientTest {
    @Test public void activeTargetsAndRepliesAreRoutedToTheirOriginalPlatform() {
        FakeClient onebot = new FakeClient("123456");
        FakeClient official = new FakeClient("group");
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient client = new MultiBotClient(clients);
        assertEquals(Arrays.asList("onebot:123456", "qq-official:group"), client.getTargetGroupIds());
        client.sendGroupText("qq-official:group", "official", null).join();
        assertEquals("group", official.lastTarget);
        assertNull(onebot.lastTarget);

        GroupMessage message = new GroupMessage("group", "member", "123",
                BotIdentity.official("123", "group", "member"), "original-id", 1, false, "online", "name", null);
        client.replyText(message, "reply", false).join();
        assertSame(message, official.lastReply);
        assertNull(onebot.lastReply);
        assertTrue(client.isForwardingTarget(message));

        client.replyText(new GroupMessage(123456, 1234567, 7654321, "online", "name"), "reply", true).join();
        assertNotNull(onebot.lastReply);
        client.sendGroupText("123456", "legacy", null).join();
        assertEquals("123456", onebot.lastTarget);
    }

    @Test public void directMessagesNeverEnterGroupForwarding() {
        FakeClient official = new FakeClient("user");
        GroupMessage direct = new GroupMessage("user", "user", "123",
                BotIdentity.official("123", null, "user"), "id", 1, true, "text", "name", null);
        assertFalse(official.isForwardingTarget(direct));
    }

    @Test public void passiveOnlyTargetsAreExcludedFromProactiveSends() {
        FakeClient onebot = new FakeClient("123456");
        FakeClient official = new FakeClient("group");
        official.proactive = false;
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient client = new MultiBotClient(clients);
        assertEquals(Arrays.asList("onebot:123456", "qq-official:group"), client.getTargetGroupIds());
        assertEquals(Arrays.asList("onebot:123456"), client.getProactiveTargetGroupIds());
    }

    @Test public void coordinationHelpersTrackConnectedStateAndTargetFiltering() {
        FakeClient onebot = new FakeClient("123456");
        FakeClient official = new FakeClient("group");
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);
        BotSettings settings = BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "secret"));

        assertTrue(multi.hasProactiveTargetGroups(BotIdentity.ONEBOT));
        assertTrue(multi.hasProactiveTargetGroups(BotIdentity.QQ_OFFICIAL));
        assertEquals(Arrays.asList("onebot:123456"),
                BotCoordination.filterProactiveTargets(settings, multi, multi.getProactiveTargetGroupIds(),
                        BotSettings.Capability.GAME_TO_GROUP));

        onebot.connected = false;
        assertFalse(multi.isPlatformConnected(BotIdentity.ONEBOT));
        assertEquals(Arrays.asList("qq-official:group"),
                BotCoordination.filterProactiveTargets(settings, multi, multi.getProactiveTargetGroupIds(),
                        BotSettings.Capability.GAME_TO_GROUP));
    }

    private static final class FakeClient implements BotClient {
        private final String group;
        private boolean connected = true;
        private boolean proactive = true;
        private String lastTarget;
        private GroupMessage lastReply;
        FakeClient(String group) { this.group = group; }
        @Override public void start() { }
        @Override public void close() { }
        @Override public boolean isConnected() { return connected; }
        @Override public List<String> getTargetGroupIds() { return Arrays.asList(group); }
        @Override public List<String> getProactiveTargetGroupIds() {
            return proactive ? getTargetGroupIds() : java.util.Collections.<String>emptyList();
        }
        @Override public void setGroupMessageConsumer(Consumer<GroupMessage> consumer) { }
        @Override public void setConnectedListener(Runnable listener) { }
        @Override public CompletableFuture<JsonElement> sendGroupText(String group, String text, String at) {
            lastTarget = group;
            return CompletableFuture.<JsonElement>completedFuture(new JsonObject());
        }
        @Override public CompletableFuture<JsonElement> sendGroupImage(String group, byte[] image, String name) {
            return sendGroupText(group, "", null);
        }
        @Override public CompletableFuture<JsonElement> replyText(GroupMessage message, String text, boolean at) {
            lastReply = message;
            return sendGroupText(message.getGroupKey(), text, null);
        }
    }
}

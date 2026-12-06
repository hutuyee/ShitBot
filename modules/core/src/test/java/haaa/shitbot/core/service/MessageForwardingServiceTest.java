package haaa.shitbot.core.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.bot.MultiBotClient;
import haaa.shitbot.core.chat.ChatPart;
import haaa.shitbot.core.config.ImageTemplate;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.config.SettingsFactory;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.support.MapConfigSource;
import org.junit.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class MessageForwardingServiceTest {
    private Settings settings(String... extraPairs) {
        MapConfigSource source = new MapConfigSource()
                .put("forwarding.game-to-group.enabled", true)
                .put("forwarding.game-to-group.require-prefix", false)
                .put("forwarding.group-to-game.enabled", true)
                .put("forwarding.group-to-game.require-prefix", false)
                .put("forwarding.game-to-group", "[MC] %player%: %message%")
                .put("forwarding.group-to-game", "[QQ] %sender%: ");
        for (int i = 0; i + 1 < extraPairs.length; i += 2) {
            source.put(extraPairs[i], extraPairs[i + 1]);
        }
        Translations translations = new Translations("en_US", source, source);
        ImageTemplate template = new ImageTemplate("default", source, source);
        return SettingsFactory.create(source, translations, template, template);
    }

    @Test
    public void passiveOfficialGroupsForwardInboundWithoutReceivingProactiveGameChat() {
        List<String> broadcasts = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(broadcasts, warnings);
        RecordingClient onebot = new RecordingClient("123456", true);
        RecordingClient official = new RecordingClient("official-group", false);
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);
        MessageForwardingService service = new MessageForwardingService(settings(), platform, multi);

        service.handleGameMessage("Alex", "hello world");
        assertEquals(Collections.singletonList("123456:[MC] Alex: hello world"), onebot.sent);
        assertTrue(official.sent.isEmpty());
        assertTrue(warnings.isEmpty());

        GroupMessage inboundOfficial = new GroupMessage("official-group", "member", "bot",
                BotIdentity.official("123", "official-group", "member"),
                "msg-1", System.currentTimeMillis(), false, "hi mc", "PlayerA",
                Collections.singletonList(ChatPart.text("hi mc")));
        service.handleGroupMessage(inboundOfficial);
        assertEquals(Collections.singletonList("[QQ] PlayerA: hi mc"), broadcasts);
    }

    @Test
    public void warnsOnceWhenOnlyPassiveGroupsExist() {
        List<String> broadcasts = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(broadcasts, warnings);
        RecordingClient official = new RecordingClient("official-group", false);
        MessageForwardingService service = new MessageForwardingService(settings(), platform, official);

        service.handleGameMessage("Alex", "first");
        service.handleGameMessage("Alex", "second");
        assertTrue(official.sent.isEmpty());
        assertEquals(1, warnings.size());
    }

    @Test
    public void priorityPreventsDuplicateForwardingAndFailsOverOnDisconnect() {
        List<String> broadcasts = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(broadcasts, warnings);
        RecordingClient onebot = new RecordingClient("123456", true);
        RecordingClient official = new RecordingClient("official-group", true);
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);

        Settings bothPriority = settings(
                "bot.platform", "both",
                "qq-official.app-id", "123",
                "qq-official.client-secret", "secret");
        MessageForwardingService service = new MessageForwardingService(bothPriority, platform, multi);

        service.handleGameMessage("Alex", "hello");
        assertEquals(1, onebot.sent.size());
        assertTrue(official.sent.isEmpty());

        GroupMessage onebotMsg = new GroupMessage(123456L, 234567L, 345678L, "from onebot", "Alice");
        GroupMessage officialMsg = new GroupMessage("official-group", "member", "bot",
                BotIdentity.official("123", "official-group", "member"),
                "msg-2", System.currentTimeMillis(), false, "from official", "Alice",
                Collections.singletonList(ChatPart.text("from official")));
        service.handleGroupMessage(onebotMsg);
        service.handleGroupMessage(officialMsg);
        assertEquals(Collections.singletonList("[QQ] Alice: from onebot"), broadcasts);

        // When OneBot disconnects, forwarding falls back to QQ Official automatically.
        onebot.connected = false;
        service.handleGameMessage("Alex", "failover");
        assertEquals(Collections.singletonList("official-group:[MC] Alex: failover"), official.sent);
        service.handleGroupMessage(officialMsg);
        assertEquals(2, broadcasts.size());
        assertEquals("[QQ] Alice: from official", broadcasts.get(1));
    }

    @Test
    public void pinnedAndBothForwardingModesHonored() {
        List<String> broadcasts = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(broadcasts, new ArrayList<String>());
        RecordingClient onebot = new RecordingClient("123456", true);
        RecordingClient official = new RecordingClient("official-group", true);
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);

        Settings pinnedAndBoth = settings(
                "bot.platform", "both",
                "bot.coordination.game-to-group", "both",
                "bot.coordination.group-to-game", "qq-official",
                "qq-official.app-id", "123",
                "qq-official.client-secret", "secret");
        MessageForwardingService service = new MessageForwardingService(pinnedAndBoth, platform, multi);

        service.handleGameMessage("Alex", "all");
        assertEquals(1, onebot.sent.size());
        assertEquals(1, official.sent.size());

        service.handleGroupMessage(new GroupMessage(123456L, 234567L, 345678L, "ignored", "Alice"));
        service.handleGroupMessage(new GroupMessage("official-group", "member", "bot",
                BotIdentity.official("123", "official-group", "member"),
                "msg-3", System.currentTimeMillis(), false, "accepted", "Bob",
                Collections.singletonList(ChatPart.text("accepted"))));
        assertEquals(Collections.singletonList("[QQ] Bob: accepted"), broadcasts);
    }

    private static final class RecordingClient implements BotClient {
        private final String group;
        private final boolean proactive;
        private boolean connected = true;
        private final List<String> sent = new ArrayList<String>();

        RecordingClient(String group, boolean proactive) {
            this.group = group;
            this.proactive = proactive;
        }

        @Override public void start() { }
        @Override public void close() { }
        @Override public boolean isConnected() { return connected; }
        @Override public List<String> getTargetGroupIds() { return Collections.singletonList(group); }
        @Override public List<String> getProactiveTargetGroupIds() {
            return proactive ? getTargetGroupIds() : Collections.<String>emptyList();
        }
        @Override public void setGroupMessageConsumer(Consumer<GroupMessage> consumer) { }
        @Override public void setConnectedListener(Runnable listener) { }
        @Override public CompletableFuture<JsonElement> sendGroupText(String groupId, String text, String atUserId) {
            sent.add(groupId + ':' + text);
            return CompletableFuture.<JsonElement>completedFuture(new JsonObject());
        }
        @Override public CompletableFuture<JsonElement> sendGroupImage(String groupId, byte[] image, String fileName) {
            return CompletableFuture.<JsonElement>completedFuture(new JsonObject());
        }
    }

    private static final class RecordingPlatform implements PlatformBridge {
        private final List<String> broadcasts;
        private final List<String> warnings;

        RecordingPlatform(List<String> broadcasts, List<String> warnings) {
            this.broadcasts = broadcasts;
            this.warnings = warnings;
        }

        @Override public Path getDataDirectory() { return Paths.get("."); }
        @Override public String getPlatformName() { return "test"; }
        @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
            return CompletableFuture.completedFuture(Collections.<String, List<String>>emptyMap());
        }
        @Override public void executeOnPlatformThread(Runnable runnable) { runnable.run(); }
        @Override public void broadcastMessage(String message) { broadcasts.add(message); }
        @Override public void disconnectPlayers(List<String> playerNames, String reason) { }
        @Override public void info(String message) { }
        @Override public void warn(String message) { warnings.add(message); }
        @Override public void error(String message, Throwable failure) { }
    }
}

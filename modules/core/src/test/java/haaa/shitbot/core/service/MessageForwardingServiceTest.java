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
    private Settings settings() {
        MapConfigSource source = new MapConfigSource()
                .put("forwarding.game-to-group.enabled", true)
                .put("forwarding.game-to-group.require-prefix", false)
                .put("forwarding.group-to-game.enabled", true)
                .put("forwarding.group-to-game.require-prefix", false)
                .put("forwarding.game-to-group", "[MC] %player%: %message%")
                .put("forwarding.group-to-game", "[QQ] %sender%: ");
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

    private static final class RecordingClient implements BotClient {
        private final String group;
        private final boolean proactive;
        private final List<String> sent = new ArrayList<String>();

        RecordingClient(String group, boolean proactive) {
            this.group = group;
            this.proactive = proactive;
        }

        @Override public void start() { }
        @Override public void close() { }
        @Override public boolean isConnected() { return true; }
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

package haaa.shitbot.core.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.bot.MultiBotClient;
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

public class ServerStartupNotificationServiceTest {
    private Settings settings(String... extraPairs) {
        MapConfigSource source = new MapConfigSource()
                .put("onebot.notices.server-startup.enabled", true)
                .put("notices.server-startup", "Server %server% ready on %platform%.");
        for (int i = 0; i + 1 < extraPairs.length; i += 2) {
            source.put(extraPairs[i], extraPairs[i + 1]);
        }
        Translations translations = new Translations("en_US", source, source);
        ImageTemplate template = new ImageTemplate("default", source, source);
        return SettingsFactory.create(source, translations, template, template);
    }

    @Test
    public void skipsPassiveOfficialGroupsWhenSendingStartupNotice() {
        List<String> infos = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(infos, warnings);
        RecordingClient onebot = new RecordingClient("123456", true);
        RecordingClient official = new RecordingClient("official-group", false);
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);
        ServerStartupNotificationService.State state = new ServerStartupNotificationService.State();
        ServerStartupNotificationService service =
                new ServerStartupNotificationService(settings(), platform, multi, state);

        service.request("survival");
        assertEquals(Collections.singletonList("123456:Server survival ready on test."), onebot.sent);
        assertTrue(official.sent.isEmpty());
        assertTrue(warnings.isEmpty());
        assertEquals(Collections.singletonList("Server startup notice sent for survival."), infos);

        // Subsequent reconnects do not repeat a completed notice or retry passive official groups.
        service.onConnected();
        assertEquals(1, onebot.sent.size());
        assertTrue(official.sent.isEmpty());
    }

    @Test
    public void warnsWithoutLoopingWhenNoProactiveTargetsExist() {
        List<String> infos = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(infos, warnings);
        RecordingClient official = new RecordingClient("official-group", false);
        ServerStartupNotificationService service =
                new ServerStartupNotificationService(settings(), platform, official);

        service.request("proxy");
        service.onConnected();
        assertTrue(official.sent.isEmpty());
        assertEquals(1, warnings.size());
        assertTrue(infos.isEmpty());
    }

    @Test
    public void priorityRoutesStartupNoticeOnceWithFailoverAndRespectsBothMode() {
        List<String> infos = new ArrayList<String>();
        List<String> warnings = new ArrayList<String>();
        RecordingPlatform platform = new RecordingPlatform(infos, warnings);
        RecordingClient onebot = new RecordingClient("123456", true);
        RecordingClient official = new RecordingClient("official-group", true);
        Map<String, BotClient> clients = new LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);

        Settings prioritySettings = settings(
                "bot.platform", "both",
                "qq-official.app-id", "123",
                "qq-official.client-secret", "secret");
        ServerStartupNotificationService service =
                new ServerStartupNotificationService(prioritySettings, platform, multi);

        service.request("survival");
        assertEquals(1, onebot.sent.size());
        assertTrue(official.sent.isEmpty());

        // Failover when primary is disconnected at connect time.
        onebot.connected = false;
        onebot.sent.clear();
        ServerStartupNotificationService failoverService =
                new ServerStartupNotificationService(prioritySettings, platform, multi);
        failoverService.request("lobby");
        assertTrue(onebot.sent.isEmpty());
        assertEquals(Collections.singletonList("official-group:Server lobby ready on test."), official.sent);

        // Explicit 'both' mode notifies both platforms.
        onebot.connected = true;
        onebot.sent.clear();
        official.sent.clear();
        Settings bothSettings = settings(
                "bot.platform", "both",
                "bot.coordination.server-startup", "both",
                "qq-official.app-id", "123",
                "qq-official.client-secret", "secret");
        ServerStartupNotificationService bothService =
                new ServerStartupNotificationService(bothSettings, platform, multi);
        bothService.request("hub");
        assertEquals(1, onebot.sent.size());
        assertEquals(1, official.sent.size());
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
        private final List<String> infos;
        private final List<String> warnings;

        RecordingPlatform(List<String> infos, List<String> warnings) {
            this.infos = infos;
            this.warnings = warnings;
        }

        @Override public Path getDataDirectory() { return Paths.get("."); }
        @Override public String getPlatformName() { return "test"; }
        @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
            return CompletableFuture.completedFuture(Collections.<String, List<String>>emptyMap());
        }
        @Override public void executeOnPlatformThread(Runnable runnable) { runnable.run(); }
        @Override public void broadcastMessage(String message) { }
        @Override public void disconnectPlayers(List<String> playerNames, String reason) { }
        @Override public void info(String message) { infos.add(message); }
        @Override public void warn(String message) { warnings.add(message); }
        @Override public void error(String message, Throwable failure) { }
    }
}

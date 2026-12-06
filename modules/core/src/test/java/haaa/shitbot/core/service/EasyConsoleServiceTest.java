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
import haaa.shitbot.core.console.ConsoleRequest;
import haaa.shitbot.core.console.ConsoleResult;
import haaa.shitbot.core.console.ConsoleSettings;
import haaa.shitbot.core.console.ConsoleSettingsFactory;
import haaa.shitbot.core.database.BindingRepository;
import haaa.shitbot.core.database.DatabaseManager;
import haaa.shitbot.core.database.InventorySnapshotRepository;
import haaa.shitbot.core.database.PlayerStatsRepository;
import haaa.shitbot.core.image.CustomImageService;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.support.MapConfigSource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class EasyConsoleServiceTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private GroupMessage officialMessage(String text) {
        return new GroupMessage("group", "author", "bot",
                BotIdentity.official("123", "group", "author"),
                "msg-1", System.currentTimeMillis(), false, text, "Tester", null);
    }

    private GroupMessage oneBotMessage(String text) {
        return new GroupMessage(123456L, 234567L, 345678L, text, "OneBotTester");
    }

    @Test
    public void supportsLeadingSlashForTpsShortcutsAndImageCommandsWhileKeepingExplicitSlashPriority()
            throws Exception {
        MapConfigSource mainSource = new MapConfigSource();
        MapConfigSource consoleSource = new MapConfigSource()
                .put("enabled", true)
                .put("command-cooldown-seconds", 0)
                .put("tps.enabled", true)
                .put("tps.aliases", Arrays.asList("TPS", "服务器TPS"))
                .put("tps.message", "TPS:%result%")
                .put("shortcuts.plain.enabled", true)
                .put("shortcuts.plain.aliases", Collections.singletonList("lp编辑"))
                .put("shortcuts.plain.command", "lp editor")
                .put("shortcuts.plain.permission", "")
                .put("shortcuts.plain.allow-unbound", true)
                .put("shortcuts.plain.message", "PLAIN:%command%:%result%")
                .put("shortcuts.explicit.enabled", true)
                .put("shortcuts.explicit.aliases", Collections.singletonList("/lp编辑"))
                .put("shortcuts.explicit.command", "lp editor explicit")
                .put("shortcuts.explicit.permission", "")
                .put("shortcuts.explicit.allow-unbound", true)
                .put("shortcuts.explicit.message", "EXPLICIT:%command%:%result%")
                .put("shortcuts.other.enabled", true)
                .put("shortcuts.other.aliases", Collections.singletonList("pingcmd"))
                .put("shortcuts.other.command", "ping")
                .put("shortcuts.other.permission", "")
                .put("shortcuts.other.allow-unbound", true)
                .put("shortcuts.other.message", "OTHER:%result%")
                .put("image-templates.commands.status.enabled", true)
                .put("image-templates.commands.status.aliases", Collections.singletonList("自定义在线"))
                .put("image-templates.commands.status.template", "online-status")
                .put("image-templates.commands.status.player-source", "argument")
                .put("image-templates.commands.status.cooldown-seconds", 0)
                .put("image-templates.commands.status.usage", "IMG_USAGE");

        Translations translations = new Translations("zh_CN", mainSource, mainSource);
        ImageTemplate template = new ImageTemplate("default", mainSource, mainSource);
        Settings settings = SettingsFactory.create(mainSource, translations, template, template);
        ConsoleSettings consoleSettings = ConsoleSettingsFactory.create(consoleSource, translations);

        RecordingPlatform platform = new RecordingPlatform(temporary.getRoot().toPath());
        RecordingBotClient bot = new RecordingBotClient();
        DatabaseManager database = new DatabaseManager(settings.getDatabase(), platform);
        BindingRepository bindings = new BindingRepository(database, settings.getBinding(), translations);
        InventorySnapshotRepository inventoryRepo = new InventorySnapshotRepository(database);
        PlayerStatsRepository statsRepo = new PlayerStatsRepository(database);
        PlayerProfileService profileService = new PlayerProfileService(settings, platform, statsRepo);
        InventoryService inventoryService = new InventoryService(
                settings.getInventory(), translations, platform, bindings, inventoryRepo);
        CustomImageService customImages = new CustomImageService(settings, platform, profileService, inventoryService);

        try {
            EasyConsoleService service = new EasyConsoleService(
                    consoleSettings, settings.getImage(), translations, platform, bindings, customImages, bot);

            assertTrue(service.handle(officialMessage("/tps survival")));
            assertEquals("TPS:20.0@survival", bot.awaitText(1));

            assertTrue(service.handle(officialMessage("/pingcmd")));
            assertEquals("OTHER:pong:ping", bot.awaitText(2));

            // Explicit '/lp编辑' alias wins over unslashed 'lp编辑'.
            assertTrue(service.handle(officialMessage("/lp编辑")));
            assertEquals("EXPLICIT:/lp编辑:pong:lp editor explicit", bot.awaitText(3));

            assertTrue(service.handle(officialMessage("lp编辑")));
            assertEquals("PLAIN:lp编辑:pong:lp editor", bot.awaitText(4));

            assertTrue(service.handle(officialMessage("/自定义在线 invalid!player")));
            assertEquals("IMG_USAGE", bot.awaitText(5));

            assertFalse(service.handle(officialMessage("//tps")));
            assertFalse(service.handle(officialMessage("//pingcmd")));
            assertFalse(service.handle(officialMessage("/mc hello")));
            assertFalse(service.handle(officialMessage("/")));
        } finally {
            inventoryService.close();
            customImages.close();
            database.close();
        }
    }

    @Test
    public void consoleCommandsFollowPlatformPriorityAndFailOverOnDisconnect() throws Exception {
        MapConfigSource mainSource = new MapConfigSource()
                .put("bot.platform", "both")
                .put("bot.coordination.commands", "priority")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "secret");
        MapConfigSource consoleSource = new MapConfigSource()
                .put("enabled", true)
                .put("command-cooldown-seconds", 0)
                .put("tps.enabled", true)
                .put("tps.aliases", Arrays.asList("TPS"))
                .put("tps.message", "TPS:%result%")
                .put("shortcuts.other.enabled", true)
                .put("shortcuts.other.aliases", Collections.singletonList("pingcmd"))
                .put("shortcuts.other.command", "ping")
                .put("shortcuts.other.permission", "")
                .put("shortcuts.other.allow-unbound", true)
                .put("shortcuts.other.message", "OTHER:%result%");

        Translations translations = new Translations("zh_CN", mainSource, mainSource);
        ImageTemplate template = new ImageTemplate("default", mainSource, mainSource);
        Settings settings = SettingsFactory.create(mainSource, translations, template, template);
        ConsoleSettings consoleSettings = ConsoleSettingsFactory.create(consoleSource, translations);

        RecordingPlatform platform = new RecordingPlatform(temporary.getRoot().toPath());
        RecordingBotClient onebot = new RecordingBotClient();
        RecordingBotClient official = new RecordingBotClient();
        java.util.Map<String, BotClient> clients = new java.util.LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);

        DatabaseManager database = new DatabaseManager(settings.getDatabase(), platform);
        BindingRepository bindings = new BindingRepository(database, settings.getBinding(), translations);
        InventorySnapshotRepository inventoryRepo = new InventorySnapshotRepository(database);
        PlayerStatsRepository statsRepo = new PlayerStatsRepository(database);
        PlayerProfileService profileService = new PlayerProfileService(settings, platform, statsRepo);
        InventoryService inventoryService = new InventoryService(
                settings.getInventory(), translations, platform, bindings, inventoryRepo);
        CustomImageService customImages = new CustomImageService(settings, platform, profileService, inventoryService);

        try {
            EasyConsoleService service = new EasyConsoleService(
                    consoleSettings, settings.getBot(), settings.getImage(), translations,
                    platform, bindings, customImages, multi);

            assertTrue(service.handle(officialMessage("/tps survival")));
            assertTrue(official.texts.isEmpty());
            assertTrue(service.handle(oneBotMessage("tps survival")));
            assertEquals("TPS:20.0@survival", onebot.awaitText(1));

            onebot.connected = false;
            assertTrue(service.handle(officialMessage("/pingcmd")));
            assertEquals("OTHER:pong:ping", official.awaitText(1));
        } finally {
            inventoryService.close();
            customImages.close();
            database.close();
        }
    }

    private static final class RecordingBotClient implements BotClient {
        private final List<String> texts = Collections.synchronizedList(new ArrayList<String>());
        private boolean connected = true;

        @Override public void start() { }
        @Override public void close() { }
        @Override public boolean isConnected() { return connected; }
        @Override public List<String> getTargetGroupIds() { return Collections.emptyList(); }
        @Override public void setGroupMessageConsumer(Consumer<GroupMessage> consumer) { }
        @Override public void setConnectedListener(Runnable listener) { }
        @Override public CompletableFuture<JsonElement> sendGroupText(String groupId, String text, String atUserId) {
            texts.add(text);
            return CompletableFuture.<JsonElement>completedFuture(new JsonObject());
        }
        @Override public CompletableFuture<JsonElement> sendGroupImage(String groupId, byte[] image, String fileName) {
            return CompletableFuture.<JsonElement>completedFuture(new JsonObject());
        }

        String awaitText(int expectedCount) throws InterruptedException {
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
            while (texts.size() < expectedCount && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("Expected at least " + expectedCount + " replies", texts.size() >= expectedCount);
            return texts.get(expectedCount - 1);
        }
    }

    private static final class RecordingPlatform implements PlatformBridge {
        private final Path directory;

        RecordingPlatform(Path directory) {
            this.directory = directory;
        }

        @Override public Path getDataDirectory() { return directory; }
        @Override public String getPlatformName() { return "test"; }
        @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
            return CompletableFuture.completedFuture(Collections.<String, List<String>>emptyMap());
        }
        @Override public CompletableFuture<ConsoleResult> executeConsoleRequest(ConsoleRequest request) {
            String output = request.getOperation() == ConsoleRequest.Operation.TPS
                    ? "20.0@" + request.getServer()
                    : "pong:" + request.getCommand();
            return CompletableFuture.completedFuture(
                    new ConsoleResult(request.getRequestId(), ConsoleResult.Status.SUCCESS, output, "test"));
        }
        @Override public void executeOnPlatformThread(Runnable runnable) { runnable.run(); }
        @Override public void broadcastMessage(String message) { }
        @Override public void disconnectPlayers(List<String> playerNames, String reason) { }
        @Override public void info(String message) { }
        @Override public void warn(String message) { }
        @Override public void error(String message, Throwable failure) { }
    }
}

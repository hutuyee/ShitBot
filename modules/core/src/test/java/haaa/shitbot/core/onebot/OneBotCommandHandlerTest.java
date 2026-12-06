package haaa.shitbot.core.onebot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.bot.MultiBotClient;
import haaa.shitbot.core.config.ImageTemplate;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.config.SettingsFactory;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.database.BindingRepository;
import haaa.shitbot.core.database.DatabaseManager;
import haaa.shitbot.core.database.InventorySnapshotRepository;
import haaa.shitbot.core.database.PlayerStatsRepository;
import haaa.shitbot.core.image.CustomImageService;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.service.BindingService;
import haaa.shitbot.core.service.InventoryService;
import haaa.shitbot.core.service.OnlineImageService;
import haaa.shitbot.core.service.PlayerProfileImageService;
import haaa.shitbot.core.service.PlayerProfileService;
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

public class OneBotCommandHandlerTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Settings settings(String... extraPairs) {
        MapConfigSource source = new MapConfigSource()
                .put("onebot.command-cooldown-seconds", 0)
                .put("commands.bind.aliases", Arrays.asList("绑定", "/bind"))
                .put("commands.online-image.aliases", Arrays.asList("服务器状态", "在线人数"))
                .put("commands.inventory.aliases", Arrays.asList("背包", "我的背包"))
                .put("commands.profile.aliases", Arrays.asList("个人资料", "profile"))
                .put("messages.bind-usage", "USAGE")
                .put("messages.bind-database-error", "DBERR:%player%:%qq%")
                .put("commands.inventory.usage", "INV_USAGE")
                .put("commands.profile.usage", "PROFILE_USAGE");
        for (int i = 0; i + 1 < extraPairs.length; i += 2) {
            source.put(extraPairs[i], extraPairs[i + 1]);
        }
        Translations translations = new Translations("zh_CN", source, source);
        ImageTemplate template = new ImageTemplate("default", source, source);
        return SettingsFactory.create(source, translations, template, template);
    }

    private GroupMessage oneBotMessage(String text) {
        return new GroupMessage(123456L, 234567L, 345678L, text, "OneBotTester");
    }

    private GroupMessage officialMessage(String text) {
        return new GroupMessage("group", "author", "bot",
                BotIdentity.official("123", "group", "author"),
                "msg-1", System.currentTimeMillis(), false, text, "Tester", null);
    }

    @Test
    public void acceptsSingleLeadingSlashForAllBuiltInCommandsWithoutBreakingForwarding() throws Exception {
        Settings settings = settings();
        RecordingPlatform platform = new RecordingPlatform(temporary.getRoot().toPath());
        RecordingBotClient bot = new RecordingBotClient();
        DatabaseManager database = new DatabaseManager(settings.getDatabase(), platform);
        BindingRepository bindings = new BindingRepository(database, settings.getBinding(), settings.getTranslations());
        BindingService bindingService = new BindingService(settings, bindings, platform);
        InventorySnapshotRepository inventoryRepo = new InventorySnapshotRepository(database);
        PlayerStatsRepository statsRepo = new PlayerStatsRepository(database);
        PlayerProfileService profileService = new PlayerProfileService(settings, platform, statsRepo);
        InventoryService inventoryService = new InventoryService(
                settings.getInventory(), settings.getTranslations(), platform, bindings, inventoryRepo);
        CustomImageService customImages = new CustomImageService(settings, platform, profileService, inventoryService);
        OnlineImageService onlineImages = new OnlineImageService(
                settings.getImage(), settings.getTranslations(), platform, customImages);
        PlayerProfileImageService profileImages = new PlayerProfileImageService(
                settings.getProfile(), settings.getTranslations(), platform);

        try {
            OneBotCommandHandler handler = new OneBotCommandHandler(
                    settings, platform, bindingService, onlineImages,
                    inventoryService, profileService, profileImages, bot);

            assertTrue(handler.handle(officialMessage("/绑定 H_aaa CODE12")));
            assertTrue(bot.awaitText(1).contains("DBERR:H_aaa:qqbot:123:g:group:author"));

            assertTrue(handler.handle(officialMessage("/bind H_bbb CODE34")));
            assertTrue(bot.awaitText(2).contains("DBERR:H_bbb:qqbot:123:g:group:author"));

            assertTrue(handler.handle(officialMessage("/服务器状态")));
            assertTrue(bot.awaitImage(1).length > 0);

            assertTrue(handler.handle(officialMessage("/背包 invalid!name")));
            assertEquals("INV_USAGE", bot.awaitText(3));

            assertTrue(handler.handle(officialMessage("/个人资料 invalid!name")));
            assertEquals("PROFILE_USAGE", bot.awaitText(4));

            // Double slashes and unrelated slash-prefixed forwarding prefixes must not match.
            assertFalse(handler.handle(officialMessage("//绑定 H_aaa CODE12")));
            assertFalse(handler.handle(officialMessage("//bind H_aaa CODE12")));
            assertFalse(handler.handle(officialMessage("/mc hello")));
            assertFalse(handler.handle(officialMessage("/")));
        } finally {
            onlineImages.close();
            profileImages.close();
            inventoryService.close();
            customImages.close();
            database.close();
        }
    }

    @Test
    public void silentSecondaryBindSuppressesSecondaryReplyAndCommandsPriorityFailsOver() throws Exception {
        Settings settings = settings(
                "bot.platform", "both",
                "bot.coordination.commands", "priority",
                "qq-official.app-id", "123",
                "qq-official.client-secret", "secret");
        RecordingPlatform platform = new RecordingPlatform(temporary.getRoot().toPath());
        RecordingBotClient onebot = new RecordingBotClient();
        RecordingBotClient official = new RecordingBotClient();
        java.util.Map<String, BotClient> clients = new java.util.LinkedHashMap<String, BotClient>();
        clients.put(BotIdentity.ONEBOT, onebot);
        clients.put(BotIdentity.QQ_OFFICIAL, official);
        MultiBotClient multi = new MultiBotClient(clients);

        DatabaseManager database = new DatabaseManager(settings.getDatabase(), platform);
        BindingRepository bindings = new BindingRepository(database, settings.getBinding(), settings.getTranslations());
        BindingService bindingService = new BindingService(settings, bindings, platform);
        InventorySnapshotRepository inventoryRepo = new InventorySnapshotRepository(database);
        PlayerStatsRepository statsRepo = new PlayerStatsRepository(database);
        PlayerProfileService profileService = new PlayerProfileService(settings, platform, statsRepo);
        InventoryService inventoryService = new InventoryService(
                settings.getInventory(), settings.getTranslations(), platform, bindings, inventoryRepo);
        CustomImageService customImages = new CustomImageService(settings, platform, profileService, inventoryService);
        OnlineImageService onlineImages = new OnlineImageService(
                settings.getImage(), settings.getTranslations(), platform, customImages);
        PlayerProfileImageService profileImages = new PlayerProfileImageService(
                settings.getProfile(), settings.getTranslations(), platform);

        try {
            OneBotCommandHandler handler = new OneBotCommandHandler(
                    settings, platform, bindingService, onlineImages,
                    inventoryService, profileService, profileImages, multi);

            // Primary binds and replies; secondary attempts bind silently without replying.
            assertTrue(handler.handle(oneBotMessage("绑定 H_aaa CODE12")));
            assertTrue(onebot.awaitText(1).contains("DBERR:H_aaa:234567"));
            assertTrue(handler.handle(officialMessage("绑定")));
            assertTrue(handler.handle(officialMessage("绑定 H_aaa CODE12")));
            platform.awaitErrorCount(2);
            assertTrue(official.texts.isEmpty());

            // Commands pinned to priority do not answer on secondary while primary is online.
            assertTrue(handler.handle(officialMessage("服务器状态")));
            assertTrue(official.images.isEmpty());
            assertTrue(handler.handle(officialMessage("背包 invalid!name")));
            assertTrue(official.texts.isEmpty());

            // When OneBot disconnects, QQ Official promotes to active responder for both bind and commands.
            onebot.connected = false;
            assertTrue(handler.handle(officialMessage("绑定 H_bbb CODE34")));
            assertTrue(official.awaitText(1).contains("DBERR:H_bbb:"));
            assertTrue(handler.handle(officialMessage("服务器状态")));
            assertTrue(official.awaitImage(1).length > 0);
        } finally {
            onlineImages.close();
            profileImages.close();
            inventoryService.close();
            customImages.close();
            database.close();
        }
    }

    private static final class RecordingBotClient implements BotClient {
        private final List<String> texts = Collections.synchronizedList(new ArrayList<String>());
        private final List<byte[]> images = Collections.synchronizedList(new ArrayList<byte[]>());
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
            images.add(image);
            return CompletableFuture.<JsonElement>completedFuture(new JsonObject());
        }

        String awaitText(int expectedCount) throws InterruptedException {
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
            while (texts.size() < expectedCount && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("Expected at least " + expectedCount + " text replies", texts.size() >= expectedCount);
            return texts.get(expectedCount - 1);
        }

        byte[] awaitImage(int expectedCount) throws InterruptedException {
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(10);
            while (images.size() < expectedCount && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("Expected at least " + expectedCount + " image replies", images.size() >= expectedCount);
            return images.get(expectedCount - 1);
        }
    }

    private static final class RecordingPlatform implements PlatformBridge {
        private final Path directory;
        private final List<String> errors = Collections.synchronizedList(new ArrayList<String>());

        RecordingPlatform(Path directory) {
            this.directory = directory;
        }

        @Override public Path getDataDirectory() { return directory; }
        @Override public String getPlatformName() { return "test"; }
        @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
            return CompletableFuture.completedFuture(Collections.singletonMap("lobby", Collections.singletonList("Alex")));
        }
        @Override public void executeOnPlatformThread(Runnable runnable) { runnable.run(); }
        @Override public void broadcastMessage(String message) { }
        @Override public void disconnectPlayers(List<String> playerNames, String reason) { }
        @Override public void info(String message) { }
        @Override public void warn(String message) { }
        @Override public void error(String message, Throwable failure) { errors.add(message); }

        void awaitErrorCount(int expectedCount) throws InterruptedException {
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
            while (errors.size() < expectedCount && System.currentTimeMillis() < deadline) {
                Thread.sleep(10L);
            }
            assertTrue("Expected at least " + expectedCount + " recorded errors", errors.size() >= expectedCount);
        }
    }
}

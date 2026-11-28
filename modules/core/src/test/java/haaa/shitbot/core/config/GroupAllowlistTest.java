package haaa.shitbot.core.config;

import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.onebot.OneBotClient;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.JsonUtil;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class GroupAllowlistTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path config() { return temporary.getRoot().toPath().resolve("config.yml"); }
    private void write(String text) throws Exception { Files.write(config(), text.getBytes(StandardCharsets.UTF_8)); }
    private String read() throws Exception { return new String(Files.readAllBytes(config()), StandardCharsets.UTF_8); }
    private Settings settings() {
        return settings(new MapConfigSource());
    }
    private Settings settings(MapConfigSource source) {
        source.put("bot.platform", "both").put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret");
        Translations translations = new Translations("en_US", source, source);
        ImageTemplate template = new ImageTemplate("default", source, source);
        return SettingsFactory.create(source, translations, template, template);
    }
    private GroupMessage onebot(String role) {
        return new GroupMessage(123456, 234567, 345678, "allowshitbot", "name", null, role);
    }
    private GroupMessage official(String role) {
        return official("123", "group", "member", role);
    }
    private GroupMessage official(String app, String group, String member, String role) {
        return new GroupMessage(group, member, "bot", BotIdentity.official(app, group, member),
                "message", System.currentTimeMillis(), false, "allowshitbot", "name", null, role);
    }
    private void basicConfig() throws Exception {
        write("# keep this comment\r\nonebot:\r\n  allowed-group-ids: []\r\nqq-official:\r\n"
                + "  app-id: \"123\"\r\n  client-secret: \"test-secret\"\r\n  allowed-group-openids: []\r\n");
    }

    @Test public void savesOnceAndUpdatesActiveAndReplacementRuntimes() throws Exception {
        basicConfig();
        Settings stale = settings();
        try (GroupAllowlist first = new GroupAllowlist(stale, platform());
             GroupAllowlist replacement = new GroupAllowlist(stale, platform())) {
            assertFalse(first.isAllowed(BotIdentity.ONEBOT, "123456"));
            assertTrue(first.allow(onebot("owner")).get(5, TimeUnit.SECONDS));
            assertTrue(first.isAllowed(BotIdentity.ONEBOT, "123456"));
            assertTrue(replacement.isAllowed(BotIdentity.ONEBOT, "123456"));
            assertEquals(Arrays.asList("123456"), replacement.targets(BotIdentity.ONEBOT));
            String saved = read();
            assertTrue(saved.contains("# keep this comment"));
            assertTrue(saved.contains("\r\n"));
            assertTrue(saved.contains("test-secret"));
            assertFalse(first.allow(onebot("owner")).get(5, TimeUnit.SECONDS));
            assertEquals(saved, read());
            // A replacement constructed from a stale Settings snapshot rereads the saved list.
            try (GroupAllowlist later = new GroupAllowlist(stale, platform())) {
                assertTrue(later.isAllowed(BotIdentity.ONEBOT, "123456"));
            }
        }
    }

    @Test public void officialApprovalNeverAddsAnOpenIdToTheOneBotList() throws Exception {
        basicConfig();
        try (GroupAllowlist groups = new GroupAllowlist(settings(), platform())) {
            assertTrue(groups.allow(official("owner")).get(5, TimeUnit.SECONDS));
            assertEquals(Arrays.asList("group"), groups.targets(BotIdentity.QQ_OFFICIAL));
            assertTrue(groups.targets(BotIdentity.ONEBOT).isEmpty());
            ConfigResources resources = new ConfigResources(temporary.getRoot().toPath(), name -> null);
            assertEquals(Arrays.asList("group"), resources.readAllowedGroupIds(BotIdentity.QQ_OFFICIAL, "123"));
            assertTrue(resources.readAllowedGroupIds(BotIdentity.ONEBOT, null).isEmpty());
        }
    }

    @Test public void rejectsMembersAndDirectMessagesWithoutChangingConfiguration() throws Exception {
        basicConfig();
        String before = read();
        try (GroupAllowlist groups = new GroupAllowlist(settings(), platform())) {
            List<GroupMessage> denied = Arrays.asList(onebot("member"), onebot("admin"), onebot(""),
                    official("member"), official("admin"), official(""), official("unknown"),
                    new GroupMessage("member", "member", "bot", BotIdentity.official("123", null, "member"),
                            "message", System.currentTimeMillis(), true, "allowshitbot", "name", null, "owner"));
            for (GroupMessage message : denied) {
                try { groups.allow(message).get(5, TimeUnit.SECONDS); fail("Must reject enrollment"); }
                catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof IllegalArgumentException); }
            }
            assertEquals(before, read());
            assertTrue(groups.targets(BotIdentity.ONEBOT).isEmpty());
        }
    }

    @Test public void malformedConfigurationDoesNotGrantInMemoryAccess() throws Exception {
        basicConfig();
        try (GroupAllowlist groups = new GroupAllowlist(settings(), platform())) {
            write("onebot:\n  allowed-group-ids: wrong-type\n");
            String before = read();
            try { groups.allow(onebot("owner")).get(5, TimeUnit.SECONDS); fail("Must fail to save"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof java.io.IOException); }
            assertFalse(groups.isAllowed(BotIdentity.ONEBOT, "123456"));
            assertEquals(before, read());
        }
    }

    @Test public void configurationWritesCopyAnchorsInsteadOfChangingOtherSections() throws Exception {
        write("defaults: &shared\n  allowed-group-ids: [111111]\nonebot: *shared\n");
        ConfigResources resources = new ConfigResources(temporary.getRoot().toPath(), name -> null);
        assertTrue(resources.addAllowedGroup(BotIdentity.ONEBOT, "123456", null));
        Map<?, ?> values = new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(
                new org.yaml.snakeyaml.LoaderOptions())).load(read());
        assertEquals(Arrays.asList(111111), ((Map<?, ?>) values.get("defaults")).get("allowed-group-ids"));
        assertEquals(Arrays.asList("111111", "123456"), resources.readAllowedGroupIds(BotIdentity.ONEBOT, null));
    }

    @Test public void rejectsAnApprovalFromAnApplicationWhoseConfigurationChanged() throws Exception {
        basicConfig();
        try (GroupAllowlist groups = new GroupAllowlist(settings(), platform())) {
            write(read().replace("\"123\"", "\"456\""));
            String before = read();
            try { groups.allow(official("owner")).get(5, TimeUnit.SECONDS); fail("Must reject an old application's OpenID"); }
            catch (ExecutionException expected) { assertTrue(expected.getCause() instanceof java.io.IOException); }
            assertFalse(groups.isAllowed(BotIdentity.QQ_OFFICIAL, "group"));
            assertEquals(before, read());
        }
    }

    @Test public void oneBotRoutesEnrollmentForOwnerVerificationButStillFiltersOtherUnlistedMessages() throws Exception {
        basicConfig();
        Settings settings = settings();
        List<GroupMessage> delivered = new ArrayList<GroupMessage>();
        try (GroupAllowlist groups = new GroupAllowlist(settings, platform());
             OneBotClient client = new OneBotClient(settings.getOneBot(), settings.getTranslations(), platform())) {
            client.setGroupAllowlist(groups);
            client.setGroupMessageConsumer(delivered::add);
            Method event = OneBotClient.class.getDeclaredMethod("handleGroupMessageEvent", com.google.gson.JsonElement.class);
            event.setAccessible(true);
            for (String[] sample : new String[][]{{"owner", "online"}, {"owner", "allowshitbot 999999"}}) {
                event.invoke(client, JsonUtil.parse(oneBotEvent(sample[0], sample[1])));
            }
            assertTrue(delivered.isEmpty());
            event.invoke(client, JsonUtil.parse(oneBotEvent("member", "allowshitbot")));
            assertEquals(1, delivered.size());
            assertFalse(groups.canEnroll(delivered.get(0)));
            delivered.clear();
            event.invoke(client, JsonUtil.parse(oneBotEvent("owner", "allowshitbot")));
            assertEquals(1, delivered.size());
            assertTrue(delivered.get(0).isGroupOwner());
            groups.allow(delivered.get(0)).get(5, TimeUnit.SECONDS);
            event.invoke(client, JsonUtil.parse(oneBotEvent("member", "online")));
            assertEquals(2, delivered.size());
            assertEquals(Arrays.asList("123456"), client.getTargetGroupIds());
        }
    }

    @Test public void onlyTheCurrentOwnerRoleCanEnrollOnEitherPlatform() throws Exception {
        basicConfig();
        try (GroupAllowlist groups = new GroupAllowlist(settings(), platform())) {
            for (String role : Arrays.asList("admin", "member", "", "unknown")) {
                assertFalse(groups.canEnroll(onebot(role)));
                assertFalse(groups.canEnroll(official(role)));
            }
            assertTrue(groups.canEnroll(onebot("owner")));
            assertTrue(groups.canEnroll(official("owner")));
            assertFalse(groups.canEnroll(official("456", "group", "member", "owner")));
            assertTrue(groups.allow(official("owner")).get(5, TimeUnit.SECONDS));
            // Authority follows this message's role after an ownership transfer.
            assertFalse(groups.canEnroll(official("member")));
            assertTrue(groups.canEnroll(official("123", "group", "new-owner", "owner")));
        }
        try (GroupAllowlist reloaded = new GroupAllowlist(settings(), platform())) {
            assertTrue(reloaded.canEnroll(official("owner")));
            assertFalse(reloaded.canEnroll(official("admin")));
            assertFalse(reloaded.allow(official("owner")).get(5, TimeUnit.SECONDS));
        }
    }

    @Test public void legacyLocalGrantsAndInviterFilesCannotOverrideSenderRole() throws Exception {
        basicConfig();
        write(read() + "group-allowlist:\r\n  administrators: [\"qq-official:123:member\"]\r\n"
                + "  allow-reported-group-admins: false\r\n");
        Settings config = settings(new MapConfigSource()
                .put("group-allowlist.administrators", Arrays.asList("qq-official:123:member"))
                .put("group-allowlist.allow-reported-group-admins", false));
        Path oldEvidence = temporary.getRoot().toPath().resolve("qq-official-group-inviters.yml");
        byte[] evidence = "app-id: \"123\"\ngroups:\n  group:\n    member-openid: member\n    timestamp: 100\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(oldEvidence, evidence);
        try (GroupAllowlist groups = new GroupAllowlist(config, platform())) {
            assertFalse(groups.canEnroll(official("")));
            assertFalse(groups.canEnroll(official("member")));
            assertFalse(groups.canEnroll(official("admin")));
            assertTrue(groups.allow(official("owner")).get(5, TimeUnit.SECONDS));
            assertArrayEquals(evidence, Files.readAllBytes(oldEvidence));
        }
    }

    private String oneBotEvent(String role, String content) {
        return "{\"message_type\":\"group\",\"group_id\":123456,\"user_id\":234567,\"self_id\":345678,"
                + "\"message\":\"" + content + "\",\"sender\":{\"role\":\"" + role + "\"}}";
    }

    private PlatformBridge platform() {
        return new PlatformBridge() {
            @Override public Path getDataDirectory() { return temporary.getRoot().toPath(); }
            @Override public String getPlatformName() { return "test"; }
            @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
                return CompletableFuture.completedFuture(Collections.<String, List<String>>emptyMap());
            }
            @Override public void executeOnPlatformThread(Runnable task) { task.run(); }
            @Override public void broadcastMessage(String message) { }
            @Override public void disconnectPlayers(List<String> names, String reason) { }
            @Override public void info(String message) { }
            @Override public void warn(String message) { }
            @Override public void error(String message, Throwable failure) { }
        };
    }
}

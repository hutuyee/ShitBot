package haaa.shitbot.core.qq;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.config.GroupAllowlist;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.config.SettingsFactory;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.config.ImageTemplate;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.onebot.transport.WebSocketTransport;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.JsonUtil;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class QqBotClientTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private QqOfficialSettings settings() {
        return settings(true);
    }
    private QqOfficialSettings settings(boolean allowAll) {
        return QqOfficialSettings.from(new MapConfigSource().put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret").put("qq-official.allow-all-groups", allowAll), true);
    }
    private QqBotApi api(QqOfficialSettings settings, List<JsonObject> sends) {
        return new QqBotApi(settings, (request, method, url, headers, body) -> {
            String response;
            if (url.getPath().equals("/app/getAppAccessToken")) response = "{\"access_token\":\"token\",\"expires_in\":7200}";
            else if (url.getPath().equals("/gateway")) response = "{\"url\":\"wss://api.bot.qq.com/websocket\"}";
            else { sends.add(JsonUtil.parse(body).getAsJsonObject()); response = "{\"id\":\"sent-id\"}"; }
            return new QqBotApi.Response(200, response.getBytes(StandardCharsets.UTF_8));
        });
    }

    @Test public void identifiesDeduplicatesAndPreservesPassiveReplyContext() throws Exception {
        QqOfficialSettings settings = settings();
        List<JsonObject> sends = new CopyOnWriteArrayList<JsonObject>();
        List<Socket> sockets = new CopyOnWriteArrayList<Socket>();
        CompletableFuture<Void> ready = new CompletableFuture<Void>();
        CompletableFuture<Void> twoMessages = new CompletableFuture<Void>();
        AtomicInteger delivered = new AtomicInteger();
        AtomicReference<GroupMessage> first = new AtomicReference<GroupMessage>();
        try (QqBotClient client = new QqBotClient(settings, platform(), api(settings, sends), factory(sockets))) {
            client.setConnectedListener(() -> ready.complete(null));
            client.setGroupMessageConsumer(message -> {
                first.compareAndSet(null, message);
                if (delivered.incrementAndGet() == 2) twoMessages.complete(null);
            });
            client.start();
            ready.get(5, TimeUnit.SECONDS);
            assertTrue(client.isConnected());
            assertEquals(2, JsonUtil.integer(sockets.get(0).auth, "op", 0));
            JsonElement auth = JsonUtil.get(sockets.get(0).auth, "d");
            assertEquals("QQBot token", JsonUtil.string(auth, "token", ""));
            assertEquals(1 << 25, JsonUtil.integer(auth, "intents", 0));
            sockets.get(0).message(2, "first");
            sockets.get(0).message(3, "first");
            sockets.get(0).message(4, "second");
            twoMessages.get(5, TimeUnit.SECONDS);
            assertEquals(2, delivered.get());
            client.replyText(first.get(), "hello", true).get(5, TimeUnit.SECONDS);
            client.replyText(first.get(), "again", false).get(5, TimeUnit.SECONDS);
            assertEquals("hello", JsonUtil.string(sends.get(0), "content", ""));
            assertEquals("again", JsonUtil.string(sends.get(1), "content", ""));
            assertEquals("first", JsonUtil.string(sends.get(0), "msg_id", ""));
            assertEquals(1, JsonUtil.integer(sends.get(0), "msg_seq", 0));
            assertEquals(2, JsonUtil.integer(sends.get(1), "msg_seq", 0));
        }
    }

    @Test public void resumesWithCommittedCursorEvenWhenResumedSequenceIsUnchanged() throws Exception {
        QqOfficialSettings settings = settings();
        List<Socket> sockets = new CopyOnWriteArrayList<Socket>();
        CompletableFuture<Void> first = new CompletableFuture<Void>();
        CompletableFuture<Void> resumed = new CompletableFuture<Void>();
        AtomicInteger connections = new AtomicInteger();
        try (QqBotClient client = new QqBotClient(settings, platform(), api(settings, new CopyOnWriteArrayList<JsonObject>()), factory(sockets))) {
            client.setConnectedListener(() -> {
                if (connections.incrementAndGet() == 1) first.complete(null); else resumed.complete(null);
            });
            client.start();
            first.get(5, TimeUnit.SECONDS);
            sockets.get(0).emit("{\"op\":0,\"s\":7,\"t\":\"IGNORED_EVENT\",\"d\":{}}");
            sockets.get(0).emit("{\"op\":7}");
            resumed.get(12, TimeUnit.SECONDS);
            assertEquals(2, sockets.size());
            assertEquals(6, JsonUtil.integer(sockets.get(1).auth, "op", 0));
            JsonElement auth = JsonUtil.get(sockets.get(1).auth, "d");
            assertEquals("session", JsonUtil.string(auth, "session_id", ""));
            assertEquals(7, JsonUtil.integer(auth, "seq", 0));
            assertTrue(client.isConnected());
        }
    }

    @Test public void deliversUnlistedEnrollmentToOwnerVerificationWithoutQueryingPlatformMembers() throws Exception {
        QqOfficialSettings settings = settings(false);
        AtomicInteger lookups = new AtomicInteger();
        List<JsonObject> sends = new CopyOnWriteArrayList<JsonObject>();
        List<Socket> sockets = new CopyOnWriteArrayList<Socket>();
        CompletableFuture<Void> ready = new CompletableFuture<Void>();
        CompletableFuture<GroupMessage> accepted = new CompletableFuture<GroupMessage>();
        QqBotApi api = new QqBotApi(settings, (request, method, url, headers, body) -> {
            String response;
            if (url.getPath().equals("/app/getAppAccessToken")) response = "{\"access_token\":\"token\",\"expires_in\":7200}";
            else if (url.getPath().equals("/gateway")) response = "{\"url\":\"wss://api.bot.qq.com/websocket\"}";
            else if (url.getPath().equals("/v2/groups/group/members/member")) {
                lookups.incrementAndGet();
                response = "{\"member_openid\":\"member\",\"member_role\":\"owner\"}";
            } else {
                sends.add(JsonUtil.parse(body).getAsJsonObject());
                response = "{\"id\":\"sent-id\"}";
            }
            return new QqBotApi.Response(200, response.getBytes(StandardCharsets.UTF_8));
        });
        try (QqBotClient client = new QqBotClient(settings, platform(), api, factory(sockets))) {
            client.setConnectedListener(() -> ready.complete(null));
            client.setGroupMessageConsumer(accepted::complete);
            client.start();
            ready.get(5, TimeUnit.SECONDS);
            sockets.get(0).emit("{\"op\":0,\"s\":2,\"t\":\"GROUP_MESSAGE_CREATE\",\"d\":{"
                    + "\"id\":\"enrollment-id\",\"content\":\"<@!bot> /allowshitbot\",\"group_openid\":\"group\","
                    + "\"author\":{\"id\":\"member\"}}}");
            GroupMessage message = accepted.get(5, TimeUnit.SECONDS);
            assertFalse(message.isGroupOwner());
            assertEquals("/allowshitbot", message.getRawMessage());
            assertEquals(0, lookups.get());
            client.replyText(message, "only the group owner may enroll", false).get(5, TimeUnit.SECONDS);
            assertEquals("enrollment-id", JsonUtil.string(sends.get(0), "msg_id", ""));
            assertEquals(1, JsonUtil.integer(sends.get(0), "msg_seq", 0));
        }
    }

    @Test public void currentOwnerCanEnrollWithoutAnyAddEventAndInvitersCannotEnroll() throws Exception {
        Path directory = temporary.getRoot().toPath();
        Files.write(directory.resolve("config.yml"), ("onebot:\n  allowed-group-ids: []\nqq-official:\n"
                + "  app-id: \"123\"\n  allowed-group-openids: []\n").getBytes(StandardCharsets.UTF_8));
        MapConfigSource source = new MapConfigSource().put("bot.platform", "qq-official")
                .put("qq-official.app-id", "123").put("qq-official.client-secret", "test-secret");
        Translations language = new Translations("en_US", source, source);
        ImageTemplate template = new ImageTemplate("default", source, source);
        Settings config = SettingsFactory.create(source, language, template, template);
        QqOfficialSettings settings = config.getBot().getOfficial();
        List<JsonObject> sends = new CopyOnWriteArrayList<JsonObject>();
        List<Socket> sockets = new CopyOnWriteArrayList<Socket>();
        CompletableFuture<Void> ready = new CompletableFuture<Void>();
        CompletableFuture<GroupMessage> enrolled = new CompletableFuture<GroupMessage>();
        CompletableFuture<Throwable> denied = new CompletableFuture<Throwable>();
        AtomicInteger delivered = new AtomicInteger();
        try (GroupAllowlist groups = new GroupAllowlist(config, platform(directory));
             QqBotClient client = new QqBotClient(settings, platform(directory), api(settings, sends), factory(sockets))) {
            client.setGroupAllowlist(groups);
            client.setConnectedListener(() -> ready.complete(null));
            client.setGroupMessageConsumer(message -> {
                delivered.incrementAndGet();
                groups.allow(message).whenComplete((changed, failure) -> {
                    if (failure == null) enrolled.complete(message); else denied.complete(failure);
                });
            });
            client.start();
            ready.get(5, TimeUnit.SECONDS);
            // No GROUP_ADD_ROBOT event is needed for the current owner.
            sockets.get(0).emit("{\"op\":0,\"s\":2,\"t\":\"GROUP_AT_MESSAGE_CREATE\",\"d\":{"
                    + "\"id\":\"first-allow\",\"content\":\"allowshitbot\",\"group_openid\":\"group\","
                    + "\"author\":{\"id\":\"owner-account\",\"member_role\":\"owner\"}}}");
            GroupMessage incoming = enrolled.get(5, TimeUnit.SECONDS);
            assertTrue(incoming.isGroupOwner());
            assertEquals(Collections.singletonList("group"), groups.targets(BotIdentity.QQ_OFFICIAL));
            client.replyText(incoming, "registered", true).get(5, TimeUnit.SECONDS);
            assertEquals("first-allow", JsonUtil.string(sends.get(0), "msg_id", ""));
            assertEquals("registered", JsonUtil.string(sends.get(0), "content", ""));
            // Even a fresh invite event cannot authorize a non-owner sender.
            sockets.get(0).emit("{\"op\":0,\"s\":3,\"t\":\"GROUP_ADD_ROBOT\",\"d\":{"
                    + "\"group_openid\":\"group\",\"op_member_openid\":\"member\",\"timestamp\":100}}");
            sockets.get(0).emit("{\"op\":0,\"s\":4,\"t\":\"GROUP_AT_MESSAGE_CREATE\",\"d\":{"
                    + "\"id\":\"second-allow\",\"content\":\"allowshitbot\",\"group_openid\":\"group\","
                    + "\"author\":{\"id\":\"member\",\"member_role\":\"member\"}}}");
            assertTrue(denied.get(5, TimeUnit.SECONDS) instanceof GroupAllowlist.UnauthorizedEnrollmentException);
            assertEquals(2, delivered.get());
            assertFalse(Files.exists(directory.resolve("qq-official-group-inviters.yml")));
        }
    }

    @Test public void allowedGroupsAreProactiveTargetsOnlyWhenExplicitlyEnabled() {
        MapConfigSource source = new MapConfigSource().put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret")
                .put("qq-official.allowed-group-openids", Collections.singletonList("group"));
        QqOfficialSettings passive = QqOfficialSettings.from(source, true);
        try (QqBotClient client = new QqBotClient(passive, platform(),
                api(passive, new CopyOnWriteArrayList<JsonObject>()), factory(new CopyOnWriteArrayList<Socket>()))) {
            assertEquals(Collections.singletonList("group"), client.getTargetGroupIds());
            assertTrue(client.getProactiveTargetGroupIds().isEmpty());
        }
        QqOfficialSettings proactive = QqOfficialSettings.from(
                source.put("qq-official.allow-proactive-messages", true), true);
        try (QqBotClient client = new QqBotClient(proactive, platform(),
                api(proactive, new CopyOnWriteArrayList<JsonObject>()), factory(new CopyOnWriteArrayList<Socket>()))) {
            assertEquals(Collections.singletonList("group"), client.getProactiveTargetGroupIds());
        }
    }

    @Test public void immediateHeartbeatRequestDoesNotTriggerFalseScheduledTimeout() throws Exception {
        QqOfficialSettings settings = settings();
        List<Socket> sockets = new CopyOnWriteArrayList<Socket>();
        CompletableFuture<Void> ready = new CompletableFuture<Void>();
        CompletableFuture<Void> twoHeartbeats = new CompletableFuture<Void>();
        AtomicInteger heartbeats = new AtomicInteger();
        WebSocketTransport.Factory fastHeartbeatFactory = (uri, headers, timeout, lostTimeout, maxBytes, listener) -> {
            Socket socket = new Socket(listener, 1000L, () -> {
                if (heartbeats.incrementAndGet() >= 2) twoHeartbeats.complete(null);
            });
            sockets.add(socket);
            return socket;
        };
        try (QqBotClient client = new QqBotClient(settings, platform(),
                api(settings, new CopyOnWriteArrayList<JsonObject>()), fastHeartbeatFactory)) {
            client.setConnectedListener(() -> ready.complete(null));
            client.start();
            ready.get(5, TimeUnit.SECONDS);
            sockets.get(0).emit("{\"op\":0,\"s\":5,\"t\":\"IGNORED_EVENT\",\"d\":{}}");
            sockets.get(0).emit("{\"op\":1}");
            twoHeartbeats.get(5, TimeUnit.SECONDS);
            assertEquals(1, sockets.size());
            assertTrue(client.isConnected());
        }
    }

    @Test public void logsOfficialLifecycleEventsWithoutGrantingAccessOrEmittingOneBotNotices() throws Exception {
        QqOfficialSettings settings = settings(false);
        List<String> infos = new CopyOnWriteArrayList<String>();
        List<Socket> sockets = new CopyOnWriteArrayList<Socket>();
        CompletableFuture<Void> ready = new CompletableFuture<Void>();
        AtomicInteger messages = new AtomicInteger();
        AtomicInteger notices = new AtomicInteger();
        PlatformBridge recordingPlatform = new PlatformBridge() {
            @Override public Path getDataDirectory() { return temporary.getRoot().toPath(); }
            @Override public String getPlatformName() { return "test"; }
            @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
                return CompletableFuture.completedFuture(Collections.<String, List<String>>emptyMap());
            }
            @Override public void executeOnPlatformThread(Runnable task) { task.run(); }
            @Override public void broadcastMessage(String message) { }
            @Override public void disconnectPlayers(List<String> names, String reason) { }
            @Override public void info(String message) { infos.add(message); }
            @Override public void warn(String message) { }
            @Override public void error(String message, Throwable failure) { }
        };
        try (QqBotClient client = new QqBotClient(settings, recordingPlatform,
                api(settings, new CopyOnWriteArrayList<JsonObject>()), factory(sockets))) {
            client.setConnectedListener(() -> ready.complete(null));
            client.setGroupMessageConsumer(msg -> messages.incrementAndGet());
            client.setGroupNoticeConsumer(notice -> notices.incrementAndGet());
            client.start();
            ready.get(5, TimeUnit.SECONDS);

            sockets.get(0).emit("{\"op\":0,\"s\":2,\"t\":\"GROUP_ADD_ROBOT\",\"d\":{\"group_openid\":\"GROUP_X\"}}");
            sockets.get(0).emit("{\"op\":0,\"s\":3,\"t\":\"GROUP_MSG_REJECT\",\"d\":{\"group_openid\":\"GROUP_X\"}}");
            sockets.get(0).emit("{\"op\":0,\"s\":4,\"t\":\"GROUP_MSG_RECEIVE\",\"d\":{\"group_openid\":\"GROUP_X\"}}");
            sockets.get(0).emit("{\"op\":0,\"s\":5,\"t\":\"GROUP_DEL_ROBOT\",\"d\":{\"group_openid\":\"GROUP_X\"}}");
            sockets.get(0).emit("{\"op\":0,\"s\":6,\"t\":\"GROUP_ADD_ROBOT\",\"d\":{\"group_openid\":\"bad\\nid\"}}");
            sockets.get(0).emit("{\"op\":0,\"s\":7,\"t\":\"FRIEND_ADD\",\"d\":{\"openid\":\"USER_1\"}}");
            sockets.get(0).emit("{\"op\":0,\"s\":8,\"t\":\"GROUP_AT_MESSAGE_CREATE\",\"d\":{"
                    + "\"id\":\"msg-after\",\"content\":\"allowshitbot\",\"group_openid\":\"GROUP_X\","
                    + "\"author\":{\"id\":\"owner\",\"member_role\":\"owner\"}}}");

            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
            while (messages.get() < 1 && System.currentTimeMillis() < deadline) Thread.sleep(10L);

            assertEquals(1, messages.get());
            assertEquals(0, notices.get());
            assertTrue(client.getTargetGroupIds().isEmpty());
            String joined = String.join("\n", infos);
            assertTrue(joined.contains("added to group (group_openid=GROUP_X)"));
            assertTrue(joined.contains("proactive messages were disabled for group (group_openid=GROUP_X)"));
            assertTrue(joined.contains("proactive messages were enabled for group (group_openid=GROUP_X)"));
            assertTrue(joined.contains("removed from group (group_openid=GROUP_X)"));
            assertTrue(joined.contains("group_openid=<unknown>"));
            assertFalse(joined.contains("bad\nid"));
            assertFalse(joined.contains("USER_1"));
        }
    }

    private WebSocketTransport.Factory factory(List<Socket> sockets) {
        return (uri, headers, timeout, lostTimeout, maxBytes, listener) -> {
            Socket socket = new Socket(listener);
            sockets.add(socket);
            return socket;
        };
    }
    private static final class Socket implements WebSocketTransport {
        final WebSocketTransport.Listener listener;
        final long heartbeatIntervalMs;
        final Runnable onHeartbeat;
        volatile boolean open;
        volatile JsonObject auth;
        Socket(WebSocketTransport.Listener listener) { this(listener, 45000L, null); }
        Socket(WebSocketTransport.Listener listener, long heartbeatIntervalMs, Runnable onHeartbeat) {
            this.listener = listener;
            this.heartbeatIntervalMs = heartbeatIntervalMs;
            this.onHeartbeat = onHeartbeat;
        }
        void emit(String json) { listener.onText(json); }
        void message(int sequence, String id) {
            emit("{\"op\":0,\"s\":" + sequence + ",\"t\":\"GROUP_AT_MESSAGE_CREATE\",\"d\":{"
                    + "\"id\":\"" + id + "\",\"content\":\"online\",\"group_openid\":\"group\","
                    + "\"author\":{\"id\":\"member\"}}}");
        }
        @Override public boolean connectBlocking(long timeout, TimeUnit unit) {
            open = true;
            listener.onOpen();
            emit("{\"op\":10,\"d\":{\"heartbeat_interval\":" + heartbeatIntervalMs + "}}");
            return true;
        }
        @Override public boolean isOpen() { return open; }
        @Override public boolean isClosed() { return !open; }
        @Override public CompletableFuture<Void> sendText(String json) {
            try {
                JsonObject frame = JsonUtil.parse(json).getAsJsonObject();
                int op = JsonUtil.integer(frame, "op", 0);
                if (op == 1 && onHeartbeat != null) {
                    onHeartbeat.run();
                } else if (op == 2) {
                    auth = frame;
                    emit("{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"session\",\"user\":{\"id\":\"bot\"}}}");
                } else if (op == 6) {
                    auth = frame;
                    emit("{\"op\":0,\"s\":7,\"t\":\"RESUMED\",\"d\":\"\"}");
                }
                return CompletableFuture.completedFuture(null);
            } catch (Exception failure) { throw new IllegalStateException(failure); }
        }
        @Override public void close(int code, String reason) { abort(code, reason); }
        @Override public void abort(int code, String reason) { open = false; listener.onClose(code, reason, false); }
    }
    private PlatformBridge platform() {
        return platform(Paths.get("."));
    }
    private PlatformBridge platform(Path directory) {
        return new PlatformBridge() {
            @Override public Path getDataDirectory() { return directory; }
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

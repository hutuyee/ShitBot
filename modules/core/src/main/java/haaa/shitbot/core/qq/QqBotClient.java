package haaa.shitbot.core.qq;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import haaa.shitbot.core.bot.BotClient;
import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.config.GroupAllowlist;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.onebot.transport.WebSocketTransport;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.JsonUtil;
import haaa.shitbot.core.util.NamedThreadFactory;

import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** QQ OpenAPI v2 gateway, independent of OneBot and compatible with Java 8. */
public final class QqBotClient implements BotClient {
    private static final int MAX_FRAME_BYTES = 2 * 1024 * 1024;
    private static final int MAX_CACHED_MESSAGES = 8192;
    private final QqOfficialSettings settings;
    private final PlatformBridge platform;
    private final QqBotApi api;
    private final QqDebugLog debug;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            new NamedThreadFactory("shitbot-qq-gateway", true));
    private final ExecutorService connector = Executors.newSingleThreadExecutor(
            new NamedThreadFactory("shitbot-qq-connect", true));
    private final Semaphore inboundCapacity = new Semaphore(256);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private final Object contextLock = new Object();
    private final LinkedHashMap<String, Long> seenMessages = new LinkedHashMap<String, Long>();
    private final LinkedHashMap<String, QqMessageCodec.ReplyContext> replyContexts =
            new LinkedHashMap<String, QqMessageCodec.ReplyContext>();
    private final LinkedHashMap<String, Boolean> ignoredGroups = new LinkedHashMap<String, Boolean>();
    private volatile Connection connection;
    private volatile Consumer<GroupMessage> consumer;
    private volatile Runnable connectedListener;
    private WebSocketTransport.Factory transportFactory;
    // Session state below is owned by the gateway scheduler.
    private String sessionId;
    private String selfId;
    private long sequence = -1;
    private long generation;
    private boolean connecting;
    private boolean stopped;
    private int reconnectSeconds = 3;
    private ScheduledFuture<?> reconnectTask;
    private volatile haaa.shitbot.core.config.GroupAllowlist groupAllowlist;

    public void setGroupAllowlist(haaa.shitbot.core.config.GroupAllowlist groups) { groupAllowlist = groups; }

    public QqBotClient(QqOfficialSettings settings, PlatformBridge platform) {
        this(settings, false, platform);
    }

    public QqBotClient(QqOfficialSettings settings, boolean debug, PlatformBridge platform) {
        this(settings, platform, new QqDebugLog(debug, settings, platform));
    }

    private QqBotClient(QqOfficialSettings settings, PlatformBridge platform, QqDebugLog debug) {
        this(settings, platform, new QqBotApi(settings, debug), null, debug);
    }

    QqBotClient(QqOfficialSettings settings, PlatformBridge platform, QqBotApi api,
                WebSocketTransport.Factory transportFactory) {
        this(settings, platform, api, transportFactory, QqDebugLog.DISABLED);
    }

    QqBotClient(QqOfficialSettings settings, PlatformBridge platform, QqBotApi api,
                WebSocketTransport.Factory transportFactory, QqDebugLog debug) {
        this.settings = settings;
        this.platform = platform;
        this.api = api;
        this.debug = debug;
        this.transportFactory = transportFactory;
        selfId = settings.getAppId();
    }

    @Override public void setGroupMessageConsumer(Consumer<GroupMessage> consumer) { this.consumer = consumer; }
    @Override public void setConnectedListener(Runnable listener) { connectedListener = listener; }
    @Override public List<String> getTargetGroupIds() {
        haaa.shitbot.core.config.GroupAllowlist groups = groupAllowlist;
        return groups == null ? settings.getAllowedGroupOpenIds() : groups.targets(BotIdentity.QQ_OFFICIAL);
    }
    /** Without proactive permission, allowed groups still receive passive replies but never unsolicited sends. */
    @Override public List<String> getProactiveTargetGroupIds() {
        return settings.isProactiveMessages() ? getTargetGroupIds() : Collections.<String>emptyList();
    }
    private boolean isGroupAllowed(String group) {
        haaa.shitbot.core.config.GroupAllowlist groups = groupAllowlist;
        return groups == null ? settings.isGroupAllowed(group) : groups.isAllowed(BotIdentity.QQ_OFFICIAL, group);
    }
    @Override public boolean isConnected() {
        Connection current = connection;
        return !closed.get() && current != null && current.ready && current.transport.isOpen();
    }

    @Override public void start() {
        if (closed.get() || !started.compareAndSet(false, true)) return;
        platform.info("Starting QQ official bot (AppID=" + settings.getAppId() + ").");
        debug.message("Debug enabled (api=" + settings.getApiBase()
                + ", direct-messages=" + settings.isDirectMessages()
                + ", receive-all-group-messages=" + settings.isReceiveAllGroupMessages()
                + ", allow-all-groups=" + settings.isAllowAllGroups()
                + ", allowed-groups=" + getTargetGroupIds().size()
                + ", proactive-messages=" + settings.isProactiveMessages() + ").");
        execute(this::connect);
    }

    private void connect() {
        if (closed.get() || stopped || connecting || connection != null) return;
        connecting = true;
        final long attempt = ++generation;
        debug.message("Discovering gateway (attempt=" + attempt + ", resume=" + (sessionId != null) + ").");
        api.submit(request -> {
            JsonObject response = request.json("GET", "/gateway", null);
            return new Gateway(URI.create(JsonUtil.string(response, "url", "")), request.accessToken());
        }).whenComplete((gateway, error) -> execute(() -> {
            if (closed.get() || attempt != generation) return;
            connecting = false;
            if (error != null) {
                platform.warn("QQ official gateway discovery failed: " + safeFailure(error));
                Throwable cause = FutureUtil.unwrap(error);
                if (cause instanceof QqBotApi.ApiFailure) {
                    long code = ((QqBotApi.ApiFailure) cause).code;
                    if (code == 100016 || code == 100007 || code == 10004) {
                        stopped = true;
                        platform.warn("QQ official credentials or app status were rejected; correct the configuration and reload.");
                    }
                }
                scheduleReconnect();
                return;
            }
            open(gateway, attempt);
        }));
    }

    private void open(Gateway gateway, long attempt) {
        if (closed.get() || stopped || attempt != generation) return;
        Connection next = new Connection(gateway.token);
        try {
            validateGateway(gateway.uri);
            debug.message("Connecting WebSocket (host=" + gateway.uri.getHost() + ").");
            next.transport = transportFactory().create(gateway.uri,
                    Collections.singletonMap("User-Agent", "ShitBot-QQOfficial/1.0"),
                    settings.getConnectTimeoutSeconds() * 1000, 0, MAX_FRAME_BYTES, next);
            connection = next;
            if (closed.get()) { next.abort(); return; }
            next.handshakeDeadline = scheduler.schedule(() -> {
                if (connection == next && !next.ready) reconnect(next, false, "gateway handshake timed out");
            }, settings.getConnectTimeoutSeconds() + 15L, TimeUnit.SECONDS);
            connector.execute(() -> {
                try {
                    if (!next.transport.connectBlocking(settings.getConnectTimeoutSeconds(), TimeUnit.SECONDS)) {
                        execute(() -> reconnect(next, false, "gateway connection did not open"));
                    }
                } catch (Exception error) {
                    debug.failure("WebSocket connection failed: ", error);
                    execute(() -> reconnect(next, false, "gateway connection failed"));
                } finally {
                    if (closed.get() || connection != next) next.abort();
                }
            });
        } catch (Exception failure) {
            if (connection == next) connection = null;
            next.abort();
            platform.warn("QQ official gateway initialization failed: " + safeFailure(failure));
            scheduleReconnect();
        }
    }

    private WebSocketTransport.Factory transportFactory() {
        if (transportFactory != null) return transportFactory;
        Iterator<WebSocketTransport.Factory> providers = ServiceLoader.load(
                WebSocketTransport.Factory.class, QqBotClient.class.getClassLoader()).iterator();
        if (!providers.hasNext()) throw new IllegalStateException("No WebSocket transport is bundled");
        WebSocketTransport.Factory selected = providers.next();
        if (providers.hasNext()) throw new IllegalStateException("Multiple WebSocket transports are bundled");
        transportFactory = selected;
        return selected;
    }

    private void validateGateway(URI uri) throws IOException {
        String host = uri.getHost();
        boolean official = host != null && ("api.bot.qq.com".equalsIgnoreCase(host)
                || host.toLowerCase(java.util.Locale.ROOT).endsWith(".bot.qq.com")
                || "api.sgroup.qq.com".equalsIgnoreCase(host) || "sandbox.api.sgroup.qq.com".equalsIgnoreCase(host));
        if (!"wss".equalsIgnoreCase(uri.getScheme()) || !official || uri.getUserInfo() != null
                || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new IOException("QQ official gateway must use an official WSS endpoint");
        }
    }

    private void received(Connection source, String text) {
        if (closed.get() || source.aborted.get() || connection != source) return;
        try {
            JsonElement frame = JsonUtil.parse(text);
            debug.json("WS <- ", frame);
            int op = JsonUtil.integer(frame, "op", -1);
            if (op == 10) {
                if (source.hello) throw new IOException("Duplicate gateway Hello");
                long interval = JsonUtil.longValue(JsonUtil.get(frame, "d"), "heartbeat_interval", 0);
                if (interval < 1000 || interval > 600000) throw new IOException("Invalid gateway heartbeat interval");
                source.hello = true;
                JsonObject auth = new JsonObject();
                auth.addProperty("token", "QQBot " + source.token);
                if (sessionId != null && sequence >= 0) {
                    auth.addProperty("session_id", sessionId);
                    auth.addProperty("seq", sequence);
                    source.send(6, auth);
                } else {
                    auth.addProperty("intents", QqMessageCodec.INTENTS);
                    JsonArray shard = new JsonArray();
                    shard.add(new com.google.gson.JsonPrimitive(0));
                    shard.add(new com.google.gson.JsonPrimitive(1));
                    auth.add("shard", shard);
                    source.send(2, auth);
                }
                if (connection != source || source.aborted.get()) return;
                source.heartbeat = scheduler.scheduleAtFixedRate(() -> {
                    if (connection != source || closed.get()) return;
                    if (source.awaitingAck) reconnect(source, false, "heartbeat ACK timed out");
                    else source.scheduledHeartbeat();
                }, interval, interval, TimeUnit.MILLISECONDS);
            } else if (op == 11) {
                source.awaitingAck = false;
            } else if (op == 1) {
                source.sendHeartbeat();
            } else if (op == 7) {
                reconnect(source, false, "server requested reconnect");
            } else if (op == 9) {
                reconnect(source, true, "session invalidated; identifying again");
            } else if (op == 0) {
                dispatch(source, frame);
            } else {
                debug.message("Ignored gateway opcode " + op + '.');
            }
        } catch (Exception error) {
            debug.failure("Gateway payload or handler failed: ", error);
            reconnect(source, false, "invalid gateway payload or message handler failure");
        }
    }

    private void dispatch(Connection source, JsonElement frame) throws IOException {
        String type = JsonUtil.string(frame, "t", "");
        JsonElement data = JsonUtil.get(frame, "d");
        long nextSequence = JsonUtil.longValue(frame, "s", -1);
        if (!source.hello) throw new IOException("Dispatch before gateway Hello");
        if ("READY".equals(type)) {
            if (source.ready) return;
            String session = JsonUtil.string(data, "session_id", "");
            if (session.isEmpty() || session.length() > 512 || nextSequence < 0) throw new IOException("Invalid gateway Ready");
            sessionId = session;
            selfId = JsonUtil.string(JsonUtil.get(data, "user"), "id", settings.getAppId());
            sequence = nextSequence;
            ready(source);
            return;
        }
        if ("RESUMED".equals(type)) {
            if (sessionId == null) throw new IOException("Resume without a session");
            ready(source);
        } else {
            if (nextSequence >= 0 && nextSequence <= sequence) {
                debug.message("Event ignored (event=" + type + "): sequence=" + nextSequence
                        + " was already processed (last=" + sequence + ").");
                return;
            }
            if (!source.hello || sessionId == null) throw new IOException("Dispatch before authentication");
            if (!handleLifecycleEvent(type, data)) {
                String group = JsonUtil.string(data, "group_openid", "");
                GroupMessage message = QqMessageCodec.decode(type, data, selfId, settings, this::isGroupAllowed,
                        reason -> debug.message("Event ignored (event=" + type + "): " + reason));
                boolean groupMessageEvent = "GROUP_AT_MESSAGE_CREATE".equals(type) || "GROUP_MESSAGE_CREATE".equals(type);
                boolean enrollmentText = haaa.shitbot.core.bot.AllowGroupCommand.isRequest(
                        QqMessageCodec.commandText(data, selfId, settings.getAppId()));
                if (message == null && groupMessageEvent && enrollmentText && !ignoredGroups.containsKey(group + ":enrollment")) {
                    ignoredGroups.put(group + ":enrollment", Boolean.TRUE);
                    trim(ignoredGroups, 256);
                    platform.warn("QQ official allowshitbot message rejected before plugin authorization (event=" + type
                            + ", valid_group_openid=" + BotIdentity.isOpenId(group)
                            + "); check author.id, message ID, sender bot flag and timestamp. No group access was granted.");
                }
                if (message == null && groupMessageEvent && !enrollmentText && BotIdentity.isOpenId(group) && !isGroupAllowed(group) && !ignoredGroups.containsKey(group)) {
                    ignoredGroups.put(group, Boolean.TRUE);
                    trim(ignoredGroups, 256);
                    platform.info("Ignored QQ official group message (group_openid=" + group + ", event=" + type
                            + "); message is not an accepted allowshitbot request. Use @bot allowshitbot or @bot /allowshitbot.");
                }
                Consumer<GroupMessage> target = consumer;
                if (message != null && target == null) debug.message("Event ignored: no group message handler is registered.");
                if (message != null && target != null && register(message, data)) {
                    debug.message("Dispatching message (event=" + type + ", target=" + message.getGroupKey()
                            + ", message-id=" + message.getMessageId() + ").");
                    try {
                        target.accept(message);
                    } catch (RuntimeException failedHandler) {
                        synchronized (contextLock) { seenMessages.remove(QqMessageCodec.deduplicationKey(message, data)); }
                        throw failedHandler;
                    }
                }
            }
        }
        // Commit the resume cursor only after the event has been accepted by the handler.
        if (nextSequence >= 0) sequence = Math.max(sequence, nextSequence);
    }

    private boolean handleLifecycleEvent(String type, JsonElement data) {
        if ("GROUP_ADD_ROBOT".equals(type)) {
            String group = JsonUtil.string(data, "group_openid", "");
            String safeGroup = BotIdentity.isOpenId(group) ? group : "<unknown>";
            if (BotIdentity.isOpenId(group) && !isGroupAllowed(group)) {
                platform.info("QQ official bot was added to group (group_openid=" + safeGroup
                        + "); have the current group owner send @bot allowshitbot or @bot /allowshitbot to authorize this group.");
            } else {
                platform.info("QQ official bot was added to group (group_openid=" + safeGroup + ").");
            }
            return true;
        }
        if ("GROUP_DEL_ROBOT".equals(type)) {
            String group = JsonUtil.string(data, "group_openid", "");
            String safeGroup = BotIdentity.isOpenId(group) ? group : "<unknown>";
            // Removing the bot is not an ordinary member leave; never unbind players or edit allowlists.
            platform.info("QQ official bot was removed from group (group_openid=" + safeGroup
                    + "); existing player bindings and allowlist entries were not modified.");
            return true;
        }
        if ("GROUP_MSG_REJECT".equals(type)) {
            String group = JsonUtil.string(data, "group_openid", "");
            String safeGroup = BotIdentity.isOpenId(group) ? group : "<unknown>";
            platform.info("QQ official proactive messages were disabled for group (group_openid=" + safeGroup
                    + "); passive command replies remain unaffected.");
            return true;
        }
        if ("GROUP_MSG_RECEIVE".equals(type)) {
            String group = JsonUtil.string(data, "group_openid", "");
            String safeGroup = BotIdentity.isOpenId(group) ? group : "<unknown>";
            platform.info("QQ official proactive messages were enabled for group (group_openid=" + safeGroup + ").");
            return true;
        }
        if ("FRIEND_ADD".equals(type) || "FRIEND_DEL".equals(type)
                || "C2C_MSG_REJECT".equals(type) || "C2C_MSG_RECEIVE".equals(type)) {
            debug.message("Received QQ official C2C lifecycle event (event=" + type
                    + "); no binding or allowlist state was changed.");
            return true;
        }
        return false;
    }

    private boolean register(GroupMessage message, JsonElement data) {
        long now = System.currentTimeMillis();
        QqMessageCodec.ReplyContext context = new QqMessageCodec.ReplyContext(message, settings.getGroupReplyLimit());
        if (context.isExpired(now)) {
            debug.message("Message ignored: passive reply context has expired.");
            return false;
        }
        synchronized (contextLock) {
            String key = QqMessageCodec.deduplicationKey(message, data);
            if (seenMessages.containsKey(key)) {
                debug.message("Message ignored: duplicate message ID and index.");
                return false;
            }
            seenMessages.put(key, now);
            trim(seenMessages, MAX_CACHED_MESSAGES);
            String replyKey = replyKey(message);
            if (!replyContexts.containsKey(replyKey)) replyContexts.put(replyKey, context);
            trim(replyContexts, MAX_CACHED_MESSAGES);
            return true;
        }
    }

    private QqMessageCodec.ReplyContext context(GroupMessage message) {
        synchronized (contextLock) {
            QqMessageCodec.ReplyContext context = replyContexts.get(replyKey(message));
            if (context == null) throw new IllegalStateException("QQ official reply context is unavailable");
            return context;
        }
    }
    private String replyKey(GroupMessage message) { return message.getConversationKey() + ':' + message.getMessageId(); }
    private static <V> void trim(LinkedHashMap<String, V> map, int maximum) {
        while (map.size() > maximum) map.remove(map.keySet().iterator().next());
    }

    private void ready(Connection source) {
        if (source.ready) return;
        source.ready = true;
        reconnectSeconds = 3;
        if (source.handshakeDeadline != null) source.handshakeDeadline.cancel(false);
        platform.info("QQ official WebSocket authenticated (AppID=" + settings.getAppId() + ").");
        Runnable listener = connectedListener;
        if (listener != null) {
            try { listener.run(); } catch (RuntimeException failure) { platform.warn("QQ official connected listener failed"); }
        }
    }

    private void reconnect(Connection source, boolean clearSession, String reason) {
        if (connection != source || closed.get()) return;
        connection = null;
        source.abort();
        if (clearSession) { sessionId = null; sequence = -1; }
        platform.warn("QQ official " + reason + '.');
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        if (closed.get() || stopped || (reconnectTask != null && !reconnectTask.isDone())) return;
        int delay = reconnectSeconds;
        reconnectSeconds = Math.min(60, reconnectSeconds * 2);
        debug.message("Reconnect scheduled in " + delay + "s plus jitter (resume=" + (sessionId != null) + ").");
        reconnectTask = scheduler.schedule(() -> {
            reconnectTask = null;
            connect();
        }, delay * 1000L + ThreadLocalRandom.current().nextInt(1000), TimeUnit.MILLISECONDS);
    }

    @Override public CompletableFuture<JsonElement> sendGroupText(String group, String text, String at) {
        if (!settings.isProactiveMessages()) return unavailable("QQ official proactive messages are disabled");
        if (!isConnected()) return unavailable("QQ official gateway is not authenticated");
        return sendText(group, false, text, at, null);
    }
    @Override public CompletableFuture<JsonElement> replyText(GroupMessage message, String text, boolean atSender) {
        try {
            // Official passive replies mention the sender automatically via msg_id.
            return sendText(message.getGroupKey(), message.isDirectMessage(), text, null, context(message));
        } catch (RuntimeException invalid) {
            debug.failure("Text reply rejected: ", invalid);
            return FutureUtil.failedFuture(invalid);
        }
    }
    private CompletableFuture<JsonElement> sendText(String target, boolean direct, String text,
                                                    String at, QqMessageCodec.ReplyContext context) {
        if (!BotIdentity.isOpenId(target) || (at != null && !BotIdentity.isOpenId(at))) return unavailable("Invalid QQ OpenID");
        return api.<JsonElement>submit(request -> {
            JsonObject payload = context == null ? new JsonObject() : context.nextPayload(System.currentTimeMillis());
            payload.addProperty("msg_type", 0);
            payload.addProperty("content", (at == null ? "" : "<@" + at + "> ") + (text == null ? "" : text));
            return request.json("POST", targetPath(target, direct) + "/messages", payload);
        });
    }

    @Override public CompletableFuture<JsonElement> sendGroupImage(String group, byte[] image, String fileName) {
        if (!settings.isProactiveMessages()) return unavailable("QQ official proactive messages are disabled");
        if (!isConnected()) return unavailable("QQ official gateway is not authenticated");
        return sendImage(group, false, image, fileName, null);
    }
    @Override public CompletableFuture<JsonElement> replyImage(GroupMessage message, byte[] image, String fileName) {
        try {
            return sendImage(message.getGroupKey(), message.isDirectMessage(), image, fileName, context(message));
        } catch (RuntimeException invalid) {
            debug.failure("Image reply rejected: ", invalid);
            return FutureUtil.failedFuture(invalid);
        }
    }
    private CompletableFuture<JsonElement> sendImage(String target, boolean direct, byte[] image,
                                                     String fileName, QqMessageCodec.ReplyContext context) {
        if (!BotIdentity.isOpenId(target)) return unavailable("Invalid QQ OpenID");
        if (image == null || image.length == 0 || image.length > settings.getMaximumImageBytes()) {
            return unavailable("QQ official image is empty or exceeds qq-official.maximum-image-bytes");
        }
        final byte[] bytes = image.clone();
        return api.<JsonElement>submit(request -> {
            if (context != null && context.isExpired(System.currentTimeMillis())) {
                throw new IllegalStateException("QQ official passive reply has expired");
            }
            String path = targetPath(target, direct);
            String info = QqMediaUpload.upload(request, path, bytes, fileName);
            JsonObject payload = context == null ? new JsonObject() : context.nextPayload(System.currentTimeMillis());
            payload.addProperty("msg_type", 7);
            JsonObject media = new JsonObject();
            media.addProperty("file_info", info);
            payload.add("media", media);
            return request.json("POST", path + "/messages", payload);
        });
    }
    private String targetPath(String target, boolean direct) { return "/v2/" + (direct ? "users/" : "groups/") + target; }
    private CompletableFuture<JsonElement> unavailable(String reason) {
        debug.message("Send rejected: " + reason);
        return FutureUtil.failedFuture(new IllegalStateException(reason));
    }

    private void execute(Runnable action) {
        if (closed.get()) return;
        try { scheduler.execute(action); } catch (RejectedExecutionException ignored) { }
    }
    private String safeFailure(Throwable failure) {
        Throwable cause = FutureUtil.unwrap(failure);
        return cause instanceof IOException ? cause.getMessage() : cause.getClass().getSimpleName();
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        debug.message("Stopping QQ official bot.");
        Connection current = connection;
        if (current != null) current.abort();
        scheduler.shutdownNow();
        connector.shutdownNow();
        api.close();
        synchronized (contextLock) { seenMessages.clear(); replyContexts.clear(); }
    }

    private static final class Gateway {
        final URI uri;
        final String token;
        Gateway(URI uri, String token) { this.uri = uri; this.token = token; }
    }
    private final class Connection implements WebSocketTransport.Listener {
        final String token;
        final AtomicBoolean aborted = new AtomicBoolean();
        volatile WebSocketTransport transport;
        volatile boolean ready;
        boolean hello;
        boolean awaitingAck;
        ScheduledFuture<?> heartbeat;
        ScheduledFuture<?> handshakeDeadline;
        Connection(String token) { this.token = token; }

        @Override public void onOpen() {
            if (!closed.get() && !aborted.get()) debug.message("WebSocket opened; waiting for Hello and authentication.");
        }
        @Override public void onText(String text) {
            if (closed.get() || aborted.get()) return;
            if (text == null || text.length() > MAX_FRAME_BYTES || !inboundCapacity.tryAcquire()) {
                debug.message("Gateway input rejected: null/oversized frame or inbound queue is full.");
                execute(() -> reconnect(this, false, "inbound gateway limit reached"));
                abort();
                return;
            }
            try {
                scheduler.execute(() -> {
                    try { received(this, text); } finally { inboundCapacity.release(); }
                });
            } catch (RejectedExecutionException ignored) { inboundCapacity.release(); }
        }
        @Override public void onClose(int code, String reason, boolean remote) {
            execute(() -> {
                if (connection != this) return;
                debug.message("WebSocket closed (code=" + code + ", remote=" + remote + ").");
                if (code == 4001 || code == 4002 || code == 4004 || code == 4010 || code == 4011
                        || code == 4012 || code == 4013 || code == 4014 || code == 4914 || code == 4915) {
                    stopped = true;
                    connection = null;
                    abort();
                    platform.warn("QQ official gateway stopped after non-retryable close code " + code
                            + "; check app status, WebSocket/intents permissions and environment before reloading.");
                    return;
                }
                boolean clear = code == 4006 || code == 4007 || (code >= 4900 && code <= 4913);
                reconnect(this, clear, "gateway closed (code=" + code + ")");
            });
        }
        @Override public void onError(Throwable error) {
            debug.failure("WebSocket transport error: ", error);
            execute(() -> reconnect(this, false, "gateway transport error"));
        }
        void scheduledHeartbeat() {
            if (connection != this || closed.get()) return;
            awaitingAck = true;
            sendHeartbeat();
        }
        void sendHeartbeat() {
            if (connection != this || closed.get()) return;
            send(1, sequence < 0 ? new JsonNull() : new com.google.gson.JsonPrimitive(sequence));
        }
        void send(int op, JsonElement data) {
            if (connection != this || closed.get() || aborted.get()) return;
            JsonObject frame = new JsonObject();
            frame.addProperty("op", op);
            frame.add("d", data);
            debug.json("WS -> ", frame);
            try {
                transport.sendText(JsonUtil.toJson(frame)).whenComplete((ignored, error) -> {
                    if (error != null) {
                        debug.failure("WebSocket send failed: ", error);
                        execute(() -> reconnect(this, false, "gateway send failed"));
                    }
                });
            } catch (RuntimeException failure) {
                debug.failure("WebSocket send failed: ", failure);
                reconnect(this, false, "gateway send failed");
            }
        }
        void abort() {
            if (!aborted.compareAndSet(false, true)) return;
            ready = false;
            if (heartbeat != null) heartbeat.cancel(false);
            if (handshakeDeadline != null) handshakeDeadline.cancel(false);
            WebSocketTransport current = transport;
            if (current != null) current.abort(1001, "connection replaced");
        }
    }
}

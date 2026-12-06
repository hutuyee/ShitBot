package haaa.shitbot.core.onebot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import haaa.shitbot.core.chat.ChatPart;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.onebot.transport.WebSocketTransport;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.JsonUtil;
import haaa.shitbot.core.util.NamedThreadFactory;
import haaa.shitbot.core.util.NetworkUtil;

import java.net.URI;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * OneBot v11 forward WebSocket client.
 * Authentication is sent as the standard Authorization: Bearer &lt;token&gt; header.
 */
public final class OneBotClient implements haaa.shitbot.core.bot.BotClient {
    private static final int MAX_INBOUND_MESSAGE_LENGTH = 2 * 1024 * 1024;

    private final Settings.OneBot settings;
    private final Settings.MediaMode mediaMode;
    private final Translations translations;
    private final boolean debug;
    private final PlatformBridge platform;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            new NamedThreadFactory("shitbot-onebot", true));
    private final ConcurrentHashMap<String, PendingAction> pendingActions = new ConcurrentHashMap<String, PendingAction>();
    private final Semaphore pendingCapacity;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean reconnectScheduled = new AtomicBoolean();
    private final AtomicInteger reconnectDelaySeconds;
    private final AtomicLong lastReceivedAt = new AtomicLong();
    private volatile Consumer<GroupMessage> groupMessageConsumer;
    private volatile Consumer<GroupNotice> groupNoticeConsumer;
    private volatile Runnable connectedListener;
    private volatile Client client;
    private WebSocketTransport.Factory transportFactory;
    private volatile haaa.shitbot.core.config.GroupAllowlist groupAllowlist;

    public void setGroupAllowlist(haaa.shitbot.core.config.GroupAllowlist groups) { groupAllowlist = groups; }

    public OneBotClient(Settings.OneBot settings, Translations translations, PlatformBridge platform) {
        this(settings, Settings.MediaMode.BROWSER, translations, false, platform);
    }

    public OneBotClient(Settings.OneBot settings,
                        Settings.MediaMode mediaMode,
                        Translations translations,
                        boolean debug,
                        PlatformBridge platform) {
        this.settings = settings;
        this.mediaMode = mediaMode == null ? Settings.MediaMode.BROWSER : mediaMode;
        this.translations = translations;
        this.debug = debug;
        this.platform = platform;
        this.pendingCapacity = new Semaphore(settings.getMaximumPendingActions());
        this.reconnectDelaySeconds = new AtomicInteger(settings.getReconnectInitialSeconds());
    }

    public void setGroupMessageConsumer(Consumer<GroupMessage> consumer) {
        this.groupMessageConsumer = consumer;
    }

    public void setGroupNoticeConsumer(Consumer<GroupNotice> consumer) {
        this.groupNoticeConsumer = consumer;
    }

    public void setConnectedListener(Runnable listener) {
        this.connectedListener = listener;
    }

    public void start() {
        debug("OneBot access token configured: " + !settings.getAccessToken().isEmpty());
        if (!settings.isEnabled() || closed.get()) {
            return;
        }
        if (!allowConfiguredTransport()) {
            return;
        }
        scheduler.execute(new Runnable() {
            @Override
            public void run() {
                connectNow();
            }
        });
        scheduler.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                checkHeartbeat();
            }
        }, 10L, 10L, TimeUnit.SECONDS);
    }

    private boolean allowConfiguredTransport() {
        try {
            URI uri = URI.create(settings.getWebsocketUrl());
            if (!"ws".equalsIgnoreCase(uri.getScheme()) || NetworkUtil.isLoopbackHost(uri.getHost())) {
                return true;
            }
            if (!settings.isAllowInsecureRemoteWebsocket()) {
                platform.warn("Refused remote unencrypted OneBot ws:// connection; use wss:// or explicitly set "
                        + "onebot.allow-insecure-remote-websocket=true: " + safeEndpoint());
                return false;
            }
            platform.warn("Remote OneBot plaintext was explicitly allowed; messages"
                    + (settings.getAccessToken().isEmpty() ? "" : " and the Bearer token")
                    + " are exposed in transit: " + safeEndpoint());
            return true;
        } catch (IllegalArgumentException ignored) {
            // connectNow reports malformed URLs through the normal connection error path.
            return true;
        }
    }

    private void connectNow() {
        if (closed.get() || !settings.isEnabled()) {
            return;
        }
        reconnectScheduled.set(false);
        Client previous = client;
        if (previous != null && !previous.transport.isClosed()) {
            return;
        }
        Client created = null;
        try {
            URI uri = URI.create(settings.getWebsocketUrl());
            Map<String, String> headers = new HashMap<String, String>();
            if (!settings.getAccessToken().isEmpty()) {
                headers.put("Authorization", "Bearer " + settings.getAccessToken());
            }
            headers.put("User-Agent", "ShitBot-OneBot11/1.0");
            created = new Client(uri, headers, settings.getConnectTimeoutSeconds() * 1000);
            client = created;
            if (closed.get()) {
                abortConnection(created, 1001, "ShitBot shutdown");
                return;
            }
            boolean connected = created.transport.connectBlocking(settings.getConnectTimeoutSeconds(), TimeUnit.SECONDS);
            if (!connected && !closed.get()) {
                abortConnection(created, 1001, "connection did not open");
                platform.warn("OneBot WebSocket connection did not open: " + safeEndpoint());
                scheduleReconnect();
            }
        } catch (InterruptedException exception) {
            abortConnection(created, 1001, "connection interrupted");
            Thread.currentThread().interrupt();
        } catch (Throwable throwable) {
            abortConnection(created, 1001, "connection failed");
            if (!closed.get()) {
                platform.warn("OneBot WebSocket connection failed: "
                        + redactSecrets(FutureUtil.unwrap(throwable).getMessage()));
                scheduleReconnect();
            }
        }
    }

    private WebSocketTransport.Factory transportFactory() {
        if (transportFactory == null) {
            Iterator<WebSocketTransport.Factory> providers = ServiceLoader.load(
                    WebSocketTransport.Factory.class, OneBotClient.class.getClassLoader()).iterator();
            if (!providers.hasNext()) {
                throw new IllegalStateException("No OneBot WebSocket transport is bundled with this platform");
            }
            WebSocketTransport.Factory selected = providers.next();
            if (providers.hasNext()) {
                throw new IllegalStateException("Multiple OneBot WebSocket transports are bundled with this platform");
            }
            transportFactory = selected;
        }
        return transportFactory;
    }

    private void abortConnection(Client connection, int code, String reason) {
        if (connection != null) {
            try {
                connection.transport.abort(code, reason);
            } catch (Throwable ignored) {
            }
        }
    }

    private void scheduleReconnect() {
        if (closed.get() || !settings.isEnabled() || !reconnectScheduled.compareAndSet(false, true)) {
            return;
        }
        int delay = reconnectDelaySeconds.get();
        int next = Math.min(settings.getReconnectMaximumSeconds(), Math.max(delay + 1, delay * 2));
        reconnectDelaySeconds.set(next);
        try {
            scheduler.schedule(new Runnable() {
                @Override
                public void run() {
                    connectNow();
                }
            }, delay, TimeUnit.SECONDS);
        } catch (RejectedExecutionException exception) {
            reconnectScheduled.set(false);
            if (!closed.get()) {
                throw exception;
            }
        }
    }

    private void checkHeartbeat() {
        if (closed.get()) {
            return;
        }
        Client current = client;
        if (current == null || !current.transport.isOpen()) {
            scheduleReconnect();
            return;
        }
        long last = lastReceivedAt.get();
        if (last > 0L && System.currentTimeMillis() - last > settings.getHeartbeatTimeoutSeconds() * 1000L) {
            platform.warn("OneBot heartbeat timeout, reconnecting.");
            // A stale peer may never answer a close handshake; release it before reconnecting.
            abortConnection(current, 1001, "heartbeat timeout");
            scheduleReconnect();
        }
    }

    public CompletableFuture<JsonElement> callAction(String action, JsonObject parameters) {
        if (action == null || action.trim().isEmpty()) {
            return FutureUtil.failedFuture(new IllegalArgumentException("action cannot be empty"));
        }
        Client current = client;
        if (closed.get() || current == null || !current.transport.isOpen()) {
            return FutureUtil.failedFuture(new IllegalStateException("OneBot WebSocket is not connected"));
        }
        if (!pendingCapacity.tryAcquire()) {
            return FutureUtil.failedFuture(new IllegalStateException(
                    "OneBot pending action limit reached: " + settings.getMaximumPendingActions()));
        }

        final String echo = UUID.randomUUID().toString();
        JsonObject request = new JsonObject();
        request.addProperty("action", action);
        request.add("params", parameters == null ? new JsonObject() : parameters);
        request.addProperty("echo", echo);

        CompletableFuture<JsonElement> future = new CompletableFuture<JsonElement>();
        final PendingAction pending = new PendingAction(future);
        pendingActions.put(echo, pending);
        try {
            pending.setTimeoutTask(scheduler.schedule(new Runnable() {
                @Override
                public void run() {
                    if (pendingActions.remove(echo, pending)) {
                        pending.releaseCapacity(pendingCapacity);
                        pending.future.completeExceptionally(new TimeoutException("OneBot action timed out"));
                    }
                }
            }, settings.getActionTimeoutSeconds(), TimeUnit.SECONDS));
            String serialized = JsonUtil.toJson(request);
            debug("OneBot -> QQ: " + serialized);
            current.transport.sendText(serialized).whenComplete((ignored, error) -> {
                if (error != null) {
                    failPending(echo, pending, FutureUtil.unwrap(error));
                }
            });
        } catch (Throwable throwable) {
            failPending(echo, pending, throwable);
        }
        return future;
    }

    private void failPending(String echo, PendingAction pending, Throwable throwable) {
        if (pendingActions.remove(echo, pending)) {
            pending.cancelTimeout();
            pending.releaseCapacity(pendingCapacity);
            pending.future.completeExceptionally(throwable);
        }
    }

    @Override public java.util.List<String> getTargetGroupIds() {
        haaa.shitbot.core.config.GroupAllowlist groups = groupAllowlist;
        if (groups != null) return groups.targets(haaa.shitbot.core.bot.BotIdentity.ONEBOT);
        java.util.Set<String> targets = new java.util.LinkedHashSet<String>();
        for (Long id : settings.getAllowedGroupIds()) {
            if (id != null && id.longValue() > 0L) targets.add(id.toString());
        }
        return java.util.Collections.unmodifiableList(new java.util.ArrayList<String>(targets));
    }

    @Override public CompletableFuture<JsonElement> sendGroupText(String groupId, String text, String atUserId) {
        try {
            return sendGroupText(Long.parseLong(groupId), text,
                    atUserId == null ? null : Long.valueOf(atUserId));
        } catch (RuntimeException invalid) {
            return FutureUtil.failedFuture(new IllegalArgumentException("OneBot requires numeric IDs"));
        }
    }

    @Override public CompletableFuture<JsonElement> sendGroupImage(String groupId, byte[] image, String fileName) {
        try {
            return sendGroupImage(Long.parseLong(groupId), image, fileName);
        } catch (RuntimeException invalid) {
            return FutureUtil.failedFuture(new IllegalArgumentException("OneBot requires a numeric group ID"));
        }
    }

    public CompletableFuture<JsonElement> sendGroupText(long groupId, String text, Long atUserId) {
        JsonArray message = new JsonArray();
        if (atUserId != null && atUserId.longValue() > 0L) {
            JsonObject at = new JsonObject();
            at.addProperty("type", "at");
            JsonObject data = new JsonObject();
            data.addProperty("qq", String.valueOf(atUserId.longValue()));
            at.add("data", data);
            message.add(at);
        }
        JsonObject textSegment = new JsonObject();
        textSegment.addProperty("type", "text");
        JsonObject textData = new JsonObject();
        textData.addProperty("text", text == null ? "" : text);
        textSegment.add("data", textData);
        message.add(textSegment);

        JsonObject parameters = new JsonObject();
        parameters.addProperty("group_id", groupId);
        parameters.add("message", message);
        parameters.addProperty("auto_escape", false);
        return callAction("send_group_msg", parameters);
    }

    public CompletableFuture<JsonElement> sendGroupImage(long groupId, byte[] pngBytes, String fileName) {
        if (pngBytes == null || pngBytes.length == 0) {
            return FutureUtil.failedFuture(new IllegalArgumentException("Image is empty"));
        }
        String encoded = Base64.getEncoder().encodeToString(pngBytes);
        JsonArray message = new JsonArray();
        JsonObject imageSegment = new JsonObject();
        imageSegment.addProperty("type", "image");
        JsonObject imageData = new JsonObject();
        imageData.addProperty("file", "base64://" + encoded);
        if (fileName != null && !fileName.trim().isEmpty()) {
            imageData.addProperty("name", fileName.trim());
        }
        imageSegment.add("data", imageData);
        message.add(imageSegment);

        JsonObject parameters = new JsonObject();
        parameters.addProperty("group_id", groupId);
        parameters.add("message", message);
        parameters.addProperty("auto_escape", false);
        return callAction("send_group_msg", parameters);
    }

    public boolean isConnected() {
        Client current = client;
        return current != null && current.transport.isOpen() && !closed.get();
    }

    private void handleMessage(String message) {
        lastReceivedAt.set(System.currentTimeMillis());
        if (message == null || message.isEmpty() || message.length() > MAX_INBOUND_MESSAGE_LENGTH) {
            if (message != null && message.length() > MAX_INBOUND_MESSAGE_LENGTH) {
                platform.warn("Ignored oversized OneBot WebSocket message: " + message.length() + " chars");
            }
            return;
        }
        try {
            debug("QQ -> OneBot: " + message);
            JsonElement root = JsonUtil.parse(message);
            JsonElement echoNode = JsonUtil.get(root, "echo");
            if (echoNode != null) {
                handleActionResponse(root, JsonUtil.string(echoNode, ""));
                return;
            }
            handleEvent(root);
        } catch (Throwable throwable) {
            platform.warn("Failed to parse OneBot message: "
                    + redactSecrets(FutureUtil.unwrap(throwable).getMessage()));
        }
    }

    private void debug(String message) {
        if (debug) {
            platform.info("[debug] " + redactSecrets(message));
        }
    }

    private String safeEndpoint() {
        try {
            URI uri = URI.create(settings.getWebsocketUrl());
            if (uri.getHost() == null || uri.getScheme() == null) return "<invalid URL>";
            // Paths, user info and query strings may contain connection credentials.
            return uri.getScheme() + "://" + uri.getHost()
                    + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
        } catch (IllegalArgumentException ignored) {
            return "<invalid URL>";
        }
    }

    private String redactSecrets(String message) {
        if (message == null) return "unknown";
        String clean = message.replace(settings.getWebsocketUrl(), safeEndpoint());
        String token = settings.getAccessToken();
        if (token.isEmpty()) return clean;
        String encoded = JsonUtil.toJson(new JsonPrimitive(token));
        clean = clean.replace(encoded.substring(1, encoded.length() - 1), "[redacted]");
        return clean.replace(token, "[redacted]");
    }

    private void handleActionResponse(JsonElement root, String echo) {
        PendingAction pending = pendingActions.remove(echo);
        if (pending == null) {
            return;
        }
        pending.cancelTimeout();
        pending.releaseCapacity(pendingCapacity);
        String status = JsonUtil.string(root, "status", "");
        int retCode = JsonUtil.integer(root, "retcode", 0);
        if ("ok".equalsIgnoreCase(status) && retCode == 0) {
            JsonElement data = JsonUtil.get(root, "data");
            pending.future.complete(data == null ? JsonNull.INSTANCE : data);
        } else {
            String message = JsonUtil.string(root, "message",
                    JsonUtil.string(root, "wording", "OneBot action failed"));
            pending.future.completeExceptionally(new IllegalStateException(
                    message + " (retcode=" + retCode + ")"));
        }
    }

    private void handleEvent(JsonElement root) {
        String postType = JsonUtil.string(root, "post_type", "");
        if ("message".equalsIgnoreCase(postType)) {
            handleGroupMessageEvent(root);
            return;
        }
        if ("notice".equalsIgnoreCase(postType)) {
            handleGroupNoticeEvent(root);
        }
    }

    private void handleGroupMessageEvent(JsonElement root) {
        if (!"group".equalsIgnoreCase(JsonUtil.string(root, "message_type", ""))) {
            return;
        }
        long groupId = JsonUtil.longValue(root, "group_id", 0L);
        long userId = JsonUtil.longValue(root, "user_id", 0L);
        long selfId = JsonUtil.longValue(root, "self_id", 0L);
        if (groupId <= 0L || userId <= 0L || userId == selfId) return;
        ParsedMessage parsedMessage = extractMessage(root, selfId);
        String role = JsonUtil.string(JsonUtil.get(root, "sender"), "role", "");
        if (!isGroupAllowed(groupId) && !haaa.shitbot.core.bot.AllowGroupCommand.isRequest(parsedMessage.commandText)) return;
        if (parsedMessage.commandText.trim().isEmpty() && parsedMessage.parts.isEmpty()) {
            return;
        }
        String senderName = extractSenderName(root, userId);
        Consumer<GroupMessage> consumer = groupMessageConsumer;
        if (consumer != null) {
            try {
                consumer.accept(new GroupMessage(
                        groupId, userId, selfId, parsedMessage.commandText, senderName, parsedMessage.parts, role));
            } catch (Throwable throwable) {
                platform.error("Unhandled OneBot group message error", throwable);
            }
        }
    }

    private void handleGroupNoticeEvent(JsonElement root) {
        String noticeType = JsonUtil.string(root, "notice_type", "");
        GroupNotice.Type type;
        if ("group_increase".equalsIgnoreCase(noticeType)) {
            type = GroupNotice.Type.INCREASE;
        } else if ("group_decrease".equalsIgnoreCase(noticeType)) {
            type = GroupNotice.Type.DECREASE;
        } else {
            return;
        }

        long groupId = JsonUtil.longValue(root, "group_id", 0L);
        long userId = JsonUtil.longValue(root, "user_id", 0L);
        long selfId = JsonUtil.longValue(root, "self_id", 0L);
        if (!isAcceptedGroupUser(groupId, userId, selfId)) {
            return;
        }

        Consumer<GroupNotice> consumer = groupNoticeConsumer;
        if (consumer != null) {
            try {
                consumer.accept(new GroupNotice(
                        type,
                        groupId,
                        userId,
                        selfId,
                        JsonUtil.longValue(root, "operator_id", 0L),
                        JsonUtil.string(root, "sub_type", "")));
            } catch (Throwable throwable) {
                platform.error("Unhandled OneBot group notice error", throwable);
            }
        }
    }

    private boolean isAcceptedGroupUser(long groupId, long userId, long selfId) {
        return groupId > 0L
                && userId > 0L
                && userId != selfId
                && isGroupAllowed(groupId);
    }

    private boolean isGroupAllowed(long groupId) {
        haaa.shitbot.core.config.GroupAllowlist groups = groupAllowlist;
        return groups == null ? settings.isGroupAllowed(groupId)
                : groups.isAllowed(haaa.shitbot.core.bot.BotIdentity.ONEBOT, String.valueOf(groupId));
    }

    private String extractSenderName(JsonElement root, long userId) {
        JsonElement sender = JsonUtil.get(root, "sender");
        if (sender != null && sender.isJsonObject()) {
            String card = JsonUtil.string(sender, "card", "").trim();
            if (!card.isEmpty()) {
                return card;
            }
            String nickname = JsonUtil.string(sender, "nickname", "").trim();
            if (!nickname.isEmpty()) {
                return nickname;
            }
        }
        return String.valueOf(userId);
    }

    private ParsedMessage extractMessage(JsonElement root, long selfId) {
        JsonElement message = JsonUtil.get(root, "message");
        if (message != null && message.isJsonArray()) {
            return extractArrayMessage(message, selfId);
        }
        String encoded = "";
        if (JsonUtil.isString(message)) {
            encoded = JsonUtil.string(message, "");
        } else {
            JsonElement raw = JsonUtil.get(root, "raw_message");
            if (JsonUtil.isString(raw)) {
                encoded = JsonUtil.string(raw, "");
            }
        }
        return extractCqMessage(encoded, selfId);
    }

    private ParsedMessage extractArrayMessage(JsonElement message, long selfId) {
        StringBuilder commandText = new StringBuilder();
        List<ChatPart> parts = new ArrayList<ChatPart>();
        for (JsonElement segment : message.getAsJsonArray()) {
            String type = JsonUtil.string(segment, "type", "");
            JsonElement data = JsonUtil.get(segment, "data");
            appendSegment(parts, commandText, type, data, selfId);
        }
        return new ParsedMessage(commandText.toString(), trimParts(parts));
    }

    private ParsedMessage extractCqMessage(String encoded, long selfId) {
        String text = encoded == null ? "" : encoded;
        StringBuilder commandText = new StringBuilder();
        List<ChatPart> parts = new ArrayList<ChatPart>();
        int cursor = 0;
        while (cursor < text.length()) {
            int start = text.indexOf("[CQ:", cursor);
            if (start < 0) {
                appendText(parts, commandText, decodeCq(text.substring(cursor)));
                break;
            }
            if (start > cursor) {
                appendText(parts, commandText, decodeCq(text.substring(cursor, start)));
            }
            int close = text.indexOf(']', start + 4);
            if (close < 0) {
                appendText(parts, commandText, decodeCq(text.substring(start)));
                break;
            }
            String body = text.substring(start + 4, close);
            String[] values = body.split(",");
            String type = values.length == 0 ? "" : values[0];
            JsonObject data = new JsonObject();
            for (int i = 1; i < values.length; i++) {
                int equals = values[i].indexOf('=');
                if (equals > 0) {
                    data.addProperty(values[i].substring(0, equals),
                            decodeCq(values[i].substring(equals + 1)));
                }
            }
            appendSegment(parts, commandText, type, data, selfId);
            cursor = close + 1;
        }
        if (text.isEmpty()) {
            return new ParsedMessage("", Collections.<ChatPart>emptyList());
        }
        return new ParsedMessage(commandText.toString(), trimParts(parts));
    }

    private void appendSegment(List<ChatPart> parts,
                               StringBuilder commandText,
                               String rawType,
                               JsonElement data,
                               long selfId) {
        String type = rawType == null ? "" : rawType.toLowerCase(Locale.ROOT);
        if ("text".equals(type)) {
            appendText(parts, commandText, JsonUtil.string(data, "text", ""));
            return;
        }
        if ("at".equals(type)) {
            String qq = JsonUtil.string(data, "qq", "").trim();
            if (isLeadingWhitespaceOnly(parts) && qq.equals(String.valueOf(selfId))) {
                return;
            }
            String name = firstNonBlank(data, "name", "text");
            if ("all".equalsIgnoreCase(qq)) {
                name = translations.get("media.all-members");
            }
            String display = name.isEmpty() ? qq : name;
            String mention = display.isEmpty() ? "" : "@" + display;
            if (!mention.isEmpty()) {
                // Keep mentions of other users/bots in commandText so OneBot ignores commands directed at @official-bot.
                commandText.append(mention);
                appendToken(parts, mention, null, null);
            }
            return;
        }
        if ("image".equals(type)) {
            String summary = cleanSummary(firstNonBlank(data, "summary", "text"));
            String label = mediaMode == Settings.MediaMode.BROWSER
                    ? translations.get("media.image")
                    : (summary.isEmpty() ? translations.get("media.image") : summary);
            appendToken(parts, label, firstUrl(data, "url", "file"),
                    mediaHover(translations.get("media.image-kind")));
            return;
        }
        if ("face".equals(type)) {
            String summary = cleanSummary(firstNonBlank(data, "summary", "text", "name"));
            String id = JsonUtil.string(data, "id", "").trim();
            String url = firstUrl(data, "url", "file");
            if ((url == null || url.isEmpty()) && id.matches("\\d{1,5}")) {
                url = "https://koishi.js.org/QFace/gif/s" + id + ".gif";
            }
            appendToken(parts, summary.isEmpty()
                            ? translations.format("media.emoji", "%id%", id.isEmpty() ? "" : ":" + id)
                            : summary,
                    url, url == null || url.isEmpty()
                            ? null
                            : mediaHover(translations.get("media.emoji-kind")));
            return;
        }
        if ("mface".equals(type)) {
            String summary = cleanSummary(firstNonBlank(data, "summary", "text", "name"));
            appendToken(parts, summary.isEmpty() ? translations.get("media.animated-emoji") : summary,
                    firstUrl(data, "url"), mediaHover(translations.get("media.emoji-kind")));
            return;
        }
        if ("record".equals(type)) {
            appendToken(parts, translations.get("media.voice"), firstUrl(data, "url", "file"),
                    translations.get("media.voice-hover"));
            return;
        }
        if ("video".equals(type)) {
            appendToken(parts, translations.get("media.video"), firstUrl(data, "url", "file"),
                    translations.get("media.video-hover"));
            return;
        }
        if ("file".equals(type)) {
            String name = firstNonBlank(data, "name", "file");
            appendToken(parts, name.isEmpty()
                            ? translations.get("media.file")
                            : translations.format("media.named-file", "%name%", singleLine(name, 48)),
                    firstUrl(data, "url"), translations.get("media.file-hover"));
            return;
        }
        if ("share".equals(type)) {
            String title = firstNonBlank(data, "title", "content");
            appendToken(parts, title.isEmpty()
                            ? translations.get("media.share")
                            : translations.format("media.named-share", "%title%", singleLine(title, 48)),
                    firstUrl(data, "url"), translations.get("media.share-hover"));
            return;
        }
        if ("location".equals(type)) {
            String title = firstNonBlank(data, "title", "content");
            appendToken(parts, title.isEmpty()
                            ? translations.get("media.location")
                            : translations.format("media.named-location", "%title%", singleLine(title, 48)),
                    null, null);
            return;
        }
        if ("music".equals(type)) {
            String title = firstNonBlank(data, "title", "content");
            appendToken(parts, title.isEmpty()
                            ? translations.get("media.music")
                            : translations.format("media.named-music", "%title%", singleLine(title, 48)),
                    firstUrl(data, "url", "jumpUrl"), translations.get("media.music-hover"));
            return;
        }
        if ("reply".equals(type)) {
            appendToken(parts, translations.get("media.reply"), null, null);
            return;
        }
        if ("forward".equals(type) || "node".equals(type)) {
            appendToken(parts, translations.get("media.forward"), null, null);
            return;
        }
        if ("json".equals(type) || "xml".equals(type)) {
            appendToken(parts, translations.get("media.card"), null, null);
            return;
        }
        if ("dice".equals(type)) {
            appendToken(parts, translations.format("media.dice", "%result%",
                    JsonUtil.string(data, "result", JsonUtil.string(data, "id", "?"))), null, null);
            return;
        }
        if ("rps".equals(type)) {
            appendToken(parts, translations.format("media.rock-paper-scissors", "%result%",
                    JsonUtil.string(data, "result", JsonUtil.string(data, "id", "?"))), null, null);
            return;
        }
        if ("poke".equals(type) || "shake".equals(type)) {
            appendToken(parts, translations.get("media.poke"), null, null);
            return;
        }
        if (!type.isEmpty()) {
            appendToken(parts, "[" + singleLine(type, 24) + "]", null, null);
        }
    }

    private void appendText(List<ChatPart> parts, StringBuilder commandText, String value) {
        if (value == null || value.isEmpty()) {
            return;
        }
        commandText.append(value);
        parts.add(ChatPart.text(value));
    }

    private void appendToken(List<ChatPart> parts, String text, String url, String hover) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        if (!parts.isEmpty()) {
            ChatPart previous = parts.get(parts.size() - 1);
            String previousText = previous.getText();
            if (!previousText.isEmpty() && !Character.isWhitespace(previousText.charAt(previousText.length() - 1))) {
                parts.add(ChatPart.text(" "));
            }
        }
        parts.add(url == null || url.trim().isEmpty()
                ? ChatPart.text(text.trim())
                : ChatPart.link(text.trim(), url, hover));
        parts.add(ChatPart.text(" "));
    }

    private boolean isLeadingWhitespaceOnly(List<ChatPart> parts) {
        for (ChatPart part : parts) {
            if (part != null && !part.getText().trim().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private List<ChatPart> trimParts(List<ChatPart> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyList();
        }
        StringBuilder full = new StringBuilder();
        for (ChatPart part : source) {
            full.append(part == null ? "" : part.getText());
        }
        int start = 0;
        int end = full.length();
        while (start < end && Character.isWhitespace(full.charAt(start))) {
            start++;
        }
        while (end > start && Character.isWhitespace(full.charAt(end - 1))) {
            end--;
        }
        if (start >= end) {
            return Collections.emptyList();
        }
        List<ChatPart> result = new ArrayList<ChatPart>();
        int offset = 0;
        for (ChatPart part : source) {
            if (part == null) {
                continue;
            }
            String value = part.getText();
            int partStart = offset;
            int partEnd = offset + value.length();
            int from = Math.max(start, partStart);
            int to = Math.min(end, partEnd);
            if (from < to) {
                result.add(new ChatPart(value.substring(from - partStart, to - partStart),
                        part.getClickUrl(), part.getHoverText()));
            }
            offset = partEnd;
        }
        return Collections.unmodifiableList(result);
    }

    private String firstNonBlank(JsonElement data, String... keys) {
        if (data == null || keys == null) {
            return "";
        }
        for (String key : keys) {
            String value = JsonUtil.string(data, key, "").trim();
            if (!value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private String firstUrl(JsonElement data, String... keys) {
        if (data == null || keys == null) {
            return null;
        }
        for (String key : keys) {
            String value = JsonUtil.string(data, key, "").trim();
            if (value.regionMatches(true, 0, "https://", 0, 8)
                    || value.regionMatches(true, 0, "http://", 0, 7)) {
                return value;
            }
        }
        return null;
    }

    private String cleanSummary(String value) {
        String clean = singleLine(value, 48);
        if (clean.equalsIgnoreCase("[CQ:image]") || clean.equalsIgnoreCase("[CQ:face]")) {
            return "";
        }
        return clean;
    }

    private String mediaHover(String kind) {
        if (mediaMode == Settings.MediaMode.PICTUREBRIDGE) {
            return "PictureBridge · QQ " + kind;
        }
        return translations.format("media.browser-hover", "%kind%", kind);
    }

    private String singleLine(String value, int maximumLength) {
        String clean = value == null ? "" : value.replace('\r', ' ').replace('\n', ' ').trim();
        return clean.length() <= maximumLength ? clean : clean.substring(0, maximumLength - 1) + "…";
    }

    private String decodeCq(String value) {
        return value == null ? "" : value
                .replace("&#91;", "[")
                .replace("&#93;", "]")
                .replace("&#44;", ",")
                .replace("&amp;", "&");
    }

    private static final class ParsedMessage {
        private final String commandText;
        private final List<ChatPart> parts;

        private ParsedMessage(String commandText, List<ChatPart> parts) {
            this.commandText = commandText == null ? "" : commandText;
            this.parts = parts == null ? Collections.<ChatPart>emptyList() : parts;
        }
    }

    private void failAllPending(Throwable throwable) {
        for (Map.Entry<String, PendingAction> entry : pendingActions.entrySet()) {
            PendingAction pending = entry.getValue();
            if (pendingActions.remove(entry.getKey(), pending)) {
                pending.cancelTimeout();
                pending.releaseCapacity(pendingCapacity);
                pending.future.completeExceptionally(throwable);
            }
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        reconnectScheduled.set(false);
        Client current = client;
        client = null;
        if (current != null) {
            try {
                current.transport.close(1000, "");
            } catch (Throwable ignored) {
            }
        }
        failAllPending(new IllegalStateException("OneBot client closed"));
        if (current == null) {
            scheduler.shutdownNow();
            return;
        }
        final Client closing = current;
        try {
            scheduler.schedule(new Runnable() {
                @Override
                public void run() {
                    if (!closing.transport.isClosed()) {
                        abortConnection(closing, 1001, "ShitBot shutdown timeout");
                    }
                }
            }, 5L, TimeUnit.SECONDS);
            scheduler.shutdown();
        } catch (RejectedExecutionException exception) {
            if (!closing.transport.isClosed()) {
                abortConnection(closing, 1001, "ShitBot shutdown");
            }
            scheduler.shutdownNow();
        }
    }

    private final class Client implements WebSocketTransport.Listener {
        private final WebSocketTransport transport;
        private volatile boolean opened;

        private Client(URI serverUri, Map<String, String> headers, int connectTimeoutMs) {
            transport = transportFactory().create(serverUri, headers, connectTimeoutMs,
                    Math.max(15, settings.getHeartbeatTimeoutSeconds() / 2), MAX_INBOUND_MESSAGE_LENGTH, this);
        }

        @Override
        public void onOpen() {
            if (!isCurrent()) {
                abortConnection(this, 1001, "connection superseded");
                return;
            }
            opened = true;
            reconnectDelaySeconds.set(settings.getReconnectInitialSeconds());
            reconnectScheduled.set(false);
            lastReceivedAt.set(System.currentTimeMillis());
            platform.info("OneBot WebSocket connected: " + safeEndpoint());
            Runnable listener = connectedListener;
            if (listener != null) {
                try {
                    listener.run();
                } catch (Throwable throwable) {
                    platform.warn("OneBot connected listener failed: "
                            + redactSecrets(FutureUtil.unwrap(throwable).getMessage()));
                }
            }
        }

        @Override
        public void onText(String message) {
            if (isCurrent()) {
                handleMessage(message);
            }
        }

        @Override
        public void onClose(int code, String reason, boolean remote) {
            if (isCurrent()) {
                if (opened) {
                    platform.warn("OneBot WebSocket closed (code=" + code + ", remote=" + remote + "): "
                            + redactSecrets(reason == null ? "" : reason));
                }
                failAllPending(new IllegalStateException("OneBot WebSocket disconnected"));
                scheduleReconnect();
            }
        }

        @Override
        public void onError(Throwable exception) {
            if (isCurrent()) {
                platform.warn("OneBot WebSocket error: "
                        + redactSecrets(exception == null ? "unknown" : exception.getMessage()));
            }
        }

        private boolean isCurrent() {
            return !closed.get() && client == this;
        }
    }

    private static final class PendingAction {
        private final CompletableFuture<JsonElement> future;
        private final AtomicBoolean capacityReleased = new AtomicBoolean();
        private ScheduledFuture<?> timeoutTask;

        private PendingAction(CompletableFuture<JsonElement> future) {
            this.future = future;
        }

        private synchronized void setTimeoutTask(ScheduledFuture<?> timeoutTask) {
            if (future.isDone()) {
                timeoutTask.cancel(false);
                return;
            }
            this.timeoutTask = timeoutTask;
        }

        private synchronized void cancelTimeout() {
            if (timeoutTask != null) {
                timeoutTask.cancel(false);
                timeoutTask = null;
            }
        }

        private void releaseCapacity(Semaphore capacity) {
            if (capacityReleased.compareAndSet(false, true)) {
                capacity.release();
            }
        }
    }
}

package haaa.shitbot.core.qq;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.JsonUtil;
import haaa.shitbot.core.util.NamedThreadFactory;

import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Bounded Java 8 HTTPS client with shared token refresh and per-operation deadlines. */
public final class QqBotApi implements AutoCloseable {
    private static final String TOKEN_URL = "https://api.bot.qq.com/app/getAppAccessToken";
    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private final QqOfficialSettings settings;
    private final ThreadPoolExecutor workers;
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor(
            new NamedThreadFactory("shitbot-qq-deadlines", true));
    private final Semaphore capacity;
    private final Set<Request> pending = Collections.newSetFromMap(new ConcurrentHashMap<Request, Boolean>());
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object tokenLock = new Object();
    private final Exchange exchange;
    private final QqDebugLog debug;
    private volatile Token token;

    public QqBotApi(QqOfficialSettings settings) { this(settings, new HttpsExchange(settings)); }

    QqBotApi(QqOfficialSettings settings, QqDebugLog debug) {
        this(settings, new HttpsExchange(settings), debug);
    }

    QqBotApi(QqOfficialSettings settings, Exchange exchange) {
        this(settings, exchange, QqDebugLog.DISABLED);
    }

    QqBotApi(QqOfficialSettings settings, Exchange exchange, QqDebugLog debug) {
        this.settings = settings;
        this.exchange = exchange;
        this.debug = debug;
        capacity = new Semaphore(settings.getMaximumPendingActions());
        workers = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
                new ArrayBlockingQueue<Runnable>(settings.getMaximumPendingActions()),
                new NamedThreadFactory("shitbot-qq-http", true), new ThreadPoolExecutor.AbortPolicy());
        workers.allowCoreThreadTimeOut(true);
    }

    public CompletableFuture<JsonObject> request(String method, String path, JsonObject body) {
        return submit(request -> request.json(method, path, body));
    }

    public <T> CompletableFuture<T> submit(Action<T> action) {
        if (closed.get()) {
            debug.message("API action rejected: client is closed.");
            return FutureUtil.failedFuture(new IllegalStateException("QQ official API is closed"));
        }
        if (!capacity.tryAcquire()) {
            debug.message("API action rejected: pending-action limit reached.");
            return FutureUtil.failedFuture(new RejectedExecutionException("QQ official pending-action limit reached"));
        }
        CompletableFuture<T> result = new CompletableFuture<T>();
        Request request = new Request(result);
        pending.add(request);
        result.whenComplete((value, failure) -> {
            if (failure != null) debug.failure("API action failed: ", failure);
            pending.remove(request);
            capacity.release();
            if (result.isCancelled()) request.disconnect();
            ScheduledFuture<?> timeout = request.timeout;
            if (timeout != null) timeout.cancel(false);
        });
        try {
            request.timeout = deadlines.schedule(() -> {
                if (result.completeExceptionally(new TimeoutException("QQ official request deadline exceeded"))) {
                    request.disconnect();
                }
            }, settings.getRequestTimeoutSeconds(), TimeUnit.SECONDS);
            workers.execute(() -> {
                try {
                    request.ensureActive();
                    result.complete(action.run(request));
                } catch (Exception failure) {
                    result.completeExceptionally(failure);
                } finally {
                    request.disconnect();
                }
            });
        } catch (RejectedExecutionException rejected) {
            result.completeExceptionally(rejected);
        }
        return result;
    }

    public interface Action<T> { T run(Request request) throws Exception; }

    public final class Request {
        private final CompletableFuture<?> result;
        private final AtomicReference<HttpsURLConnection> connection = new AtomicReference<HttpsURLConnection>();
        private volatile ScheduledFuture<?> timeout;
        private Request(CompletableFuture<?> result) { this.result = result; }

        void ensureActive() throws IOException {
            if (closed.get() || result.isDone() || Thread.currentThread().isInterrupted()) {
                throw new IOException("QQ official request was cancelled");
            }
        }
        void disconnect() {
            HttpsURLConnection current = connection.getAndSet(null);
            if (current != null) current.disconnect();
        }

        public String accessToken() throws IOException { return getToken(this).value; }

        public JsonObject json(String method, String path, JsonObject body) throws IOException {
            if (path == null || !path.startsWith("/") || path.startsWith("//")
                    || path.contains("?") || path.contains("#") || path.contains("..")) {
                throw new IOException("Invalid QQ official API path");
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                ensureActive();
                Token current = getToken(this);
                Map<String, String> headers = new LinkedHashMap<String, String>();
                headers.put("Authorization", "QQBot " + current.value);
                headers.put("X-Union-Appid", settings.getAppId());
                String operation = method + " " + path;
                debug.json("HTTP -> " + operation + " (attempt=" + (attempt + 1) + ") ", body, current.value);
                Response response = exchange.execute(this, method, new URL(settings.getApiBase() + path),
                        headers, body == null ? null : JsonUtil.toBytes(body));
                debug.response("HTTP <- " + operation + " (status=" + response.status + ") ", response.body, current.value);
                // An explicit authentication rejection has not accepted the message. Retry it once.
                if (response.status == 401 && attempt == 0) {
                    debug.message("HTTP authentication rejected (401); refreshing access token and retrying once.");
                    synchronized (tokenLock) { if (token == current) token = null; }
                    continue;
                }
                try {
                    return checkedJson(response);
                } catch (ApiFailure failure) {
                    if (attempt == 0 && failure.code == 11243) {
                        debug.message("HTTP authentication rejected (11243); refreshing access token and retrying once.");
                        synchronized (tokenLock) { if (token == current) token = null; }
                        continue;
                    }
                    throw failure;
                }
            }
            throw new IOException("QQ official authentication failed");
        }

        public void putPart(String address, byte[] bytes) throws IOException {
            ensureActive();
            URL url = new URL(address);
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null
                    || url.getRef() != null || (url.getPort() != -1 && url.getPort() != 443)) {
                throw new IOException("Invalid QQ upload destination");
            }
            // Presigned uploads never receive the bot's authentication headers.
            debug.message("HTTP -> PUT <presigned upload URL omitted> (bytes=" + bytes.length + ").");
            Response response = exchange.execute(this, "PUT", url, Collections.<String, String>emptyMap(), bytes);
            debug.message("HTTP <- PUT <presigned upload URL omitted> (status=" + response.status + ").");
            if (response.status < 200 || response.status >= 300) throw failure(response.status, null);
        }
    }

    private Token getToken(Request request) throws IOException {
        Token current = token;
        if (current != null && System.nanoTime() < current.refreshAt) return current;
        synchronized (tokenLock) {
            request.ensureActive();
            current = token;
            if (current != null && System.nanoTime() < current.refreshAt) return current;
            JsonObject body = new JsonObject();
            body.addProperty("appId", settings.getAppId());
            body.addProperty("clientSecret", settings.getClientSecret());
            debug.message("HTTP -> POST /app/getAppAccessToken (credentials omitted).");
            Response tokenResponse = exchange.execute(request, "POST", new URL(TOKEN_URL),
                    Collections.<String, String>emptyMap(), JsonUtil.toBytes(body));
            debug.message("HTTP <- POST /app/getAppAccessToken (status=" + tokenResponse.status + ").");
            JsonObject response = checkedJson(tokenResponse);
            String value = JsonUtil.string(response, "access_token", "");
            long expires = JsonUtil.longValue(response, "expires_in", 0);
            if (value.isEmpty() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0
                    || expires <= 0 || expires > 86400) throw new IOException("Invalid QQ official token response");
            long refreshAfter = Math.max(1, expires - Math.min(55, Math.max(1, expires / 10)));
            current = new Token(value, System.nanoTime() + TimeUnit.SECONDS.toNanos(refreshAfter));
            debug.accessToken(value);
            debug.message("Access token refreshed (expires_in=" + expires + "s).");
            token = current;
            return current;
        }
    }

    private JsonObject checkedJson(Response response) throws IOException {
        JsonObject object = new JsonObject();
        if (response.body.length > 0) {
            JsonElement parsed = JsonUtil.parse(response.body);
            if (!parsed.isJsonObject()) throw new IOException("QQ official API returned a non-object response");
            object = parsed.getAsJsonObject();
        }
        if (response.status < 200 || response.status >= 300
                || JsonUtil.longValue(object, "code", 0) != 0
                || JsonUtil.longValue(object, "err_code", 0) != 0) throw failure(response.status, object);
        return object;
    }

    private ApiFailure failure(int status, JsonObject body) {
        long code = JsonUtil.longValue(body, "err_code", JsonUtil.longValue(body, "code", 0));
        String trace = JsonUtil.string(body, "trace_id", "");
        if (!trace.matches("[A-Za-z0-9_-]{1,128}")) trace = "unavailable";
        // Raw response wording can echo input; diagnostics use numeric codes and a safe trace ID only.
        return new ApiFailure(status, code, trace);
    }

    static final class ApiFailure extends IOException {
        final int status;
        final long code;
        ApiFailure(int status, long code, String trace) {
            super("QQ official API failed: HTTP " + status + ", code=" + code + ", trace=" + trace);
            this.status = status;
            this.code = code;
        }
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (Request request : pending) {
            request.result.completeExceptionally(new IllegalStateException("QQ official API closed"));
            request.disconnect();
        }
        workers.shutdownNow();
        deadlines.shutdownNow();
        token = null;
    }

    interface Exchange {
        Response execute(Request request, String method, URL url, Map<String, String> headers, byte[] body)
                throws IOException;
    }
    static final class Response {
        final int status;
        final byte[] body;
        Response(int status, byte[] body) { this.status = status; this.body = body; }
    }
    private static final class Token {
        final String value;
        final long refreshAt;
        Token(String value, long refreshAt) { this.value = value; this.refreshAt = refreshAt; }
    }

    private static final class HttpsExchange implements Exchange {
        private final QqOfficialSettings settings;
        HttpsExchange(QqOfficialSettings settings) { this.settings = settings; }

        @Override public Response execute(Request request, String method, URL url,
                                          Map<String, String> headers, byte[] body) throws IOException {
            request.ensureActive();
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
            request.connection.set(connection);
            try {
                request.ensureActive();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(settings.getConnectTimeoutSeconds() * 1000);
                connection.setReadTimeout(settings.getReadTimeoutSeconds() * 1000);
                connection.setRequestMethod(method);
                connection.setRequestProperty("User-Agent", "ShitBot-QQOfficial/1.0");
                connection.setRequestProperty("Accept", "application/json");
                for (Map.Entry<String, String> header : headers.entrySet()) {
                    connection.setRequestProperty(header.getKey(), header.getValue());
                }
                if (body != null) {
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "PUT".equals(method)
                            ? "application/octet-stream" : "application/json; charset=utf-8");
                    connection.setFixedLengthStreamingMode(body.length);
                    try (OutputStream output = connection.getOutputStream()) {
                        request.ensureActive();
                        output.write(body);
                    }
                }
                int status = connection.getResponseCode();
                InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
                return new Response(status, stream == null ? new byte[0] : readBounded(stream));
            } catch (IOException network) {
                // In particular, do not leak presigned upload URLs through exception causes.
                throw new IOException("QQ official HTTPS exchange failed (" + network.getClass().getSimpleName() + ")");
            } finally {
                request.connection.compareAndSet(connection, null);
                connection.disconnect();
            }
        }

        private byte[] readBounded(InputStream stream) throws IOException {
            try (InputStream input = stream; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (output.size() + count > MAX_RESPONSE_BYTES) throw new IOException("QQ response exceeds limit");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        }
    }
}

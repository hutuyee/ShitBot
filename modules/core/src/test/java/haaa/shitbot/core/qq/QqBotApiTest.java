package haaa.shitbot.core.qq;

import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.JsonUtil;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class QqBotApiTest {
    private QqOfficialSettings settings() {
        return QqOfficialSettings.from(new MapConfigSource()
                .put("qq-official.app-id", "123").put("qq-official.client-secret", "test-secret"), true);
    }
    private QqBotApi.Response response(int status, String json) {
        return new QqBotApi.Response(status, json.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void cachesTokensAndUsesQqBotAuthorization() throws Exception {
        AtomicInteger tokens = new AtomicInteger();
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) -> {
            if (url.getPath().equals("/app/getAppAccessToken")) {
                tokens.incrementAndGet();
                assertEquals("123", JsonUtil.string(JsonUtil.parse(body), "appId", ""));
                assertFalse(headers.containsKey("Authorization"));
                return response(200, "{\"access_token\":\"cached-token\",\"expires_in\":\"7200\"}");
            }
            assertEquals("QQBot cached-token", headers.get("Authorization"));
            return response(200, "{\"url\":\"wss://api.bot.qq.com/websocket\"}");
        })) {
            api.request("GET", "/gateway", null).get(5, TimeUnit.SECONDS);
            api.request("GET", "/gateway", null).get(5, TimeUnit.SECONDS);
            assertEquals(1, tokens.get());
        }
    }

    @Test public void refreshesOnceOnAuthenticationRejection() throws Exception {
        AtomicInteger tokens = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) -> {
            if (url.getPath().equals("/app/getAppAccessToken")) {
                return response(200, "{\"access_token\":\"token" + tokens.incrementAndGet() + "\",\"expires_in\":7200}");
            }
            if (calls.incrementAndGet() == 1) return response(401, "{}");
            assertEquals("QQBot token2", headers.get("Authorization"));
            return response(200, "{}");
        })) {
            api.request("GET", "/gateway", null).get(5, TimeUnit.SECONDS);
            assertEquals(2, tokens.get());
            assertEquals(2, calls.get());
        }
    }

    @Test public void detectsHttp200TokenErrorsWithoutExposingResponseWording() throws Exception {
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) ->
                response(200, "{\"code\":100016,\"message\":\"test-secret\"}"))) {
            try {
                api.request("GET", "/gateway", null).get(5, TimeUnit.SECONDS);
                fail("Token error must fail the request");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause().getMessage().contains("100016"));
                assertFalse(expected.getCause().getMessage().contains("test-secret"));
            }
        }
    }

    @Test public void refreshesOnAJsonAuthenticationRejection() throws Exception {
        AtomicInteger tokens = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) -> {
            if (url.getPath().equals("/app/getAppAccessToken")) {
                return response(200, "{\"access_token\":\"token" + tokens.incrementAndGet() + "\",\"expires_in\":7200}");
            }
            return calls.incrementAndGet() == 1 ? response(200, "{\"code\":11243}") : response(200, "{}");
        })) {
            api.request("GET", "/gateway", null).get(5, TimeUnit.SECONDS);
            assertEquals(2, tokens.get());
            assertEquals(2, calls.get());
        }
    }

    @Test public void neverReplaysAnAmbiguousSendFailure() throws Exception {
        AtomicInteger sends = new AtomicInteger();
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) -> {
            if (url.getPath().equals("/app/getAppAccessToken")) {
                return response(200, "{\"access_token\":\"token\",\"expires_in\":7200}");
            }
            sends.incrementAndGet();
            return response(500, "{\"err_code\":123}");
        })) {
            try {
                api.request("POST", "/v2/groups/group/messages", null).get(5, TimeUnit.SECONDS);
                fail("Server error must fail the send");
            } catch (ExecutionException expected) { assertEquals(1, sends.get()); }
        }
    }
}

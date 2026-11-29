package haaa.shitbot.core.qq;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.util.FutureUtil;
import haaa.shitbot.core.util.JsonUtil;

import java.io.IOException;
import java.util.Locale;
import java.util.Map;

/** Bounded, single-line diagnostics; never mutate payloads used by the gateway or API. */
final class QqDebugLog {
    static final QqDebugLog DISABLED = new QqDebugLog(false, null, null);
    private static final int MAX_LINE = 8192;
    private final boolean enabled;
    private final String clientSecret;
    private final PlatformBridge platform;
    private volatile String accessToken = "";

    QqDebugLog(boolean enabled, QqOfficialSettings settings, PlatformBridge platform) {
        this.enabled = enabled;
        this.clientSecret = enabled ? settings.getClientSecret() : "";
        this.platform = platform;
    }

    void accessToken(String value) {
        if (enabled) accessToken = value;
    }

    void message(String text) {
        if (enabled) platform.info("[debug] [QQ official] " + limit(redact(text), MAX_LINE));
    }

    void json(String label, JsonElement value) {
        json(label, value, accessToken);
    }

    void json(String label, JsonElement value, String requestToken) {
        if (enabled) message(label + JsonUtil.toJson(sanitize(value, 0, new int[] {256}, requestToken)));
    }

    void response(String label, byte[] bytes, String requestToken) {
        if (!enabled) return;
        if (bytes.length == 0) {
            message(label + "<empty body>");
            return;
        }
        try {
            json(label, JsonUtil.parse(bytes), requestToken);
        } catch (IOException invalid) {
            message(label + "<non-JSON body, bytes=" + bytes.length + ">");
        }
    }

    void failure(String label, Throwable error) {
        if (!enabled) return;
        Throwable cause = FutureUtil.unwrap(error);
        message(label + cause.getClass().getSimpleName()
                + (cause instanceof QqBotApi.ApiFailure ? ": " + cause.getMessage() : ""));
    }

    private JsonElement sanitize(JsonElement value, int depth, int[] remaining, String requestToken) {
        if (--remaining[0] < 0 || depth >= 12) return new JsonPrimitive("[truncated]");
        if (value == null || value.isJsonNull()) return JsonNull.INSTANCE;
        if (value.isJsonObject()) {
            JsonObject copy = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : value.getAsJsonObject().entrySet()) {
                if (remaining[0] <= 0) { copy.addProperty("_debug_truncated", true); break; }
                String key = entry.getKey();
                String field = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
                boolean secret = field.contains("token") || field.contains("secret")
                        || field.equals("authorization") || field.equals("sessionid")
                        || field.equals("filedata") || field.equals("fileinfo")
                        || field.equals("uploadid") || field.endsWith("url");
                if (secret) remaining[0]--;
                copy.add(limit(redact(key, requestToken), 256), secret ? new JsonPrimitive("[redacted]")
                        : sanitize(entry.getValue(), depth + 1, remaining, requestToken));
            }
            return copy;
        }
        if (value.isJsonArray()) {
            JsonArray copy = new JsonArray();
            for (JsonElement item : value.getAsJsonArray()) {
                if (remaining[0] <= 0) { copy.add(new JsonPrimitive("[truncated]")); break; }
                copy.add(sanitize(item, depth + 1, remaining, requestToken));
            }
            return copy;
        }
        return JsonUtil.isString(value)
                ? new JsonPrimitive(limit(redact(value.getAsString(), requestToken), 2048)) : value;
    }

    private String redact(String text) {
        return redact(text, accessToken);
    }

    private String redact(String text, String requestToken) {
        String clean = replaceSecret(replaceSecret(replaceSecret(text, clientSecret), accessToken), requestToken);
        StringBuilder line = new StringBuilder(clean.length());
        for (int i = 0; i < clean.length(); i++) {
            char character = clean.charAt(i);
            line.append(Character.isISOControl(character) ? ' ' : character);
        }
        return line.toString();
    }

    private String replaceSecret(String text, String secret) {
        if (secret.isEmpty()) return text;
        String encoded = JsonUtil.toJson(new JsonPrimitive(secret));
        return text.replace(encoded.substring(1, encoded.length() - 1), "[redacted]")
                .replace(secret, "[redacted]");
    }

    private String limit(String text, int maximum) {
        return text.length() <= maximum ? text : text.substring(0, maximum) + "...[truncated]";
    }
}

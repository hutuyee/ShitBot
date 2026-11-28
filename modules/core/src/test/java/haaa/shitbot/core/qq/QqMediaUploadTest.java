package haaa.shitbot.core.qq;

import com.google.gson.JsonElement;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.JsonUtil;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class QqMediaUploadTest {
    private QqOfficialSettings settings() {
        return QqOfficialSettings.from(new MapConfigSource().put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"), true);
    }
    private QqBotApi.Response response(String json) {
        return new QqBotApi.Response(200, json.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void smallImagesUploadLocallyWithoutSendingAnActiveMessage() throws Exception {
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) -> {
            if (url.getPath().equals("/app/getAppAccessToken")) return response("{\"access_token\":\"token\",\"expires_in\":7200}");
            assertEquals("/v2/users/user/files", url.getPath());
            JsonElement payload = JsonUtil.parse(body);
            assertEquals("AQID", JsonUtil.string(payload, "file_data", ""));
            assertEquals("image.png", JsonUtil.string(payload, "file_name", ""));
            assertFalse(JsonUtil.booleanValue(payload, "srv_send_msg", true));
            return response("{\"file_info\":\"uploaded-image\"}");
        })) {
            assertEquals("uploaded-image", api.submit(request -> QqMediaUpload.upload(request,
                    "/v2/users/user", new byte[]{1, 2, 3}, "image.png")).get(5, TimeUnit.SECONDS));
        }
    }

    @Test public void chunkedUploadsConfirmEachPartAndNeverForwardBotCredentialsToStorage() throws Exception {
        List<String> operations = new ArrayList<String>();
        try (QqBotApi api = new QqBotApi(settings(), (request, method, url, headers, body) -> {
            if (url.getPath().equals("/app/getAppAccessToken")) return response("{\"access_token\":\"token\",\"expires_in\":7200}");
            if (method.equals("PUT")) {
                assertFalse(headers.containsKey("Authorization"));
                assertFalse(headers.containsKey("X-Union-Appid"));
                operations.add(url.getPath());
                return response("");
            }
            JsonElement payload = JsonUtil.parse(body);
            if (url.getPath().endsWith("/upload_prepare")) {
                operations.add("prepare");
                assertEquals("5242880", JsonUtil.string(payload, "file_size", ""));
                return response("{\"upload_id\":\"upload\",\"block_size\":\"3145728\",\"parts\":["
                        + "{\"index\":1,\"block_size\":\"2097152\",\"presigned_url\":\"https://storage.example/part1\"},"
                        + "{\"index\":0,\"block_size\":\"3145728\",\"presigned_url\":\"https://storage.example/part0\"}]}");
            }
            if (url.getPath().endsWith("/upload_part_finish")) {
                operations.add("finish" + JsonUtil.integer(payload, "part_index", -1));
                return response("{}");
            }
            operations.add("merge");
            assertEquals("upload", JsonUtil.string(payload, "upload_id", ""));
            assertNull(JsonUtil.get(payload, "file_data"));
            return response("{\"file_info\":\"merged-image\"}");
        })) {
            assertEquals("merged-image", api.submit(request -> QqMediaUpload.upload(request,
                    "/v2/groups/group", new byte[5 * 1024 * 1024], "image.png")).get(5, TimeUnit.SECONDS));
            assertEquals(Arrays.asList("prepare", "/part0", "finish0", "/part1", "finish1", "merge"), operations);
        }
    }
}

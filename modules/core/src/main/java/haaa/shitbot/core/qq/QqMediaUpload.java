package haaa.shitbot.core.qq;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import haaa.shitbot.core.util.JsonUtil;

import java.io.IOException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;

/** Uploads local images without requiring an externally hosted image URL. */
final class QqMediaUpload {
    private static final int DIRECT_LIMIT = 4 * 1024 * 1024;
    private QqMediaUpload() { }

    static String upload(QqBotApi.Request request, String target, byte[] bytes, String fileName) throws Exception {
        String name = fileName == null || fileName.trim().isEmpty() ? "image.png" : fileName.trim();
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.length() > 128) name = name.substring(name.length() - 128);
        JsonObject upload = new JsonObject();
        upload.addProperty("file_type", 1);
        upload.addProperty("file_name", name);
        upload.addProperty("srv_send_msg", false);
        if (bytes.length <= DIRECT_LIMIT) {
            upload.addProperty("file_data", Base64.getEncoder().encodeToString(bytes));
        } else {
            upload.addProperty("upload_id", uploadParts(request, target, bytes, name));
        }
        JsonObject result = request.json("POST", target + "/files", upload);
        String info = JsonUtil.string(result, "file_info", "");
        if (info.isEmpty()) throw new IOException("QQ official image upload returned no file_info");
        return info;
    }

    private static String uploadParts(QqBotApi.Request request, String target, byte[] bytes, String name) throws Exception {
        JsonObject prepare = new JsonObject();
        prepare.addProperty("file_type", 1);
        prepare.addProperty("file_size", String.valueOf(bytes.length));
        prepare.addProperty("file_name", name);
        prepare.addProperty("md5", digest("MD5", bytes));
        prepare.addProperty("sha1", digest("SHA-1", bytes));
        prepare.addProperty("md5_10m", digest("MD5", Arrays.copyOf(bytes, Math.min(bytes.length, 10002432))));
        JsonObject response = request.json("POST", target + "/upload_prepare", prepare);
        String uploadId = JsonUtil.string(response, "upload_id", "");
        long blockSize = JsonUtil.longValue(response, "block_size", 0);
        JsonElement parts = JsonUtil.get(response, "parts");
        if (uploadId.isEmpty() || blockSize < 1 || blockSize > Integer.MAX_VALUE
                || parts == null || !parts.isJsonArray()) throw new IOException("Invalid QQ image upload preparation");
        Map<Integer, JsonElement> ordered = new TreeMap<Integer, JsonElement>();
        for (JsonElement part : parts.getAsJsonArray()) {
            int index = JsonUtil.integer(part, "index", -1);
            if (index < 0 || ordered.put(index, part) != null) throw new IOException("Invalid QQ upload part index");
        }
        int offset = 0;
        int index = 0;
        for (Map.Entry<Integer, JsonElement> entry : ordered.entrySet()) {
            if (entry.getKey().intValue() != index || offset >= bytes.length) throw new IOException("Invalid QQ upload part order");
            long advertised = JsonUtil.longValue(entry.getValue(), "block_size", blockSize);
            int size = (int) Math.min(blockSize, bytes.length - offset);
            if (advertised < size) throw new IOException("Invalid QQ upload part size");
            byte[] chunk = Arrays.copyOfRange(bytes, offset, offset + size);
            request.putPart(JsonUtil.string(entry.getValue(), "presigned_url", ""), chunk);
            JsonObject finish = new JsonObject();
            finish.addProperty("upload_id", uploadId);
            finish.addProperty("part_index", index);
            finish.addProperty("block_size", String.valueOf(size));
            finish.addProperty("md5", digest("MD5", chunk));
            request.json("POST", target + "/upload_part_finish", finish);
            offset += size;
            index++;
        }
        if (offset != bytes.length) throw new IOException("QQ image upload preparation omitted data");
        return uploadId;
    }

    private static String digest(String algorithm, byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance(algorithm).digest(bytes);
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(Character.forDigit((value >>> 4) & 15, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }
}

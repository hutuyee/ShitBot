package haaa.shitbot.core.qq;

import com.google.gson.JsonObject;
import haaa.shitbot.core.config.QqOfficialSettings;
import haaa.shitbot.core.onebot.GroupMessage;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.JsonUtil;
import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.*;

public class QqMessageCodecTest {
    private QqOfficialSettings settings(boolean direct) {
        return QqOfficialSettings.from(new MapConfigSource().put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret").put("qq-official.allow-all-groups", true)
                .put("qq-official.direct-messages", direct), true);
    }
    private JsonObject group() {
        JsonObject data = new JsonObject();
        data.addProperty("id", "message-id");
        data.addProperty("group_openid", "group");
        data.addProperty("content", "online");
        JsonObject author = new JsonObject();
        author.addProperty("id", "author-id");
        author.addProperty("member_openid", "other-member");
        author.addProperty("user_openid", "other-user");
        data.add("author", author);
        return data;
    }

    @Test public void keepsGroupAndC2cOwnershipSeparate() {
        GroupMessage group = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", group(), "bot", settings(true));
        GroupMessage direct = QqMessageCodec.decode("C2C_MESSAGE_CREATE", group(), "bot", settings(true));
        assertEquals("qqbot:123:g:group:author-id", group.getBindingId());
        assertEquals("qqbot:123:c:author-id", direct.getBindingId());
        assertEquals("author-id", group.getUserKey());
        assertEquals("author-id", direct.getUserKey());
        assertEquals("author-id", direct.getGroupKey());
        assertTrue(direct.isDirectMessage());
        assertNull(QqMessageCodec.decode("C2C_MESSAGE_CREATE", group(), "bot", settings(false)));
        assertNull(QqMessageCodec.decode("GROUP_MESSAGE_CREATE", group(), "bot", settings(true)));
    }

    @Test public void quotedContentDoesNotBecomeAnExecutableCommand() throws Exception {
        JsonObject data = group();
        data.addProperty("content", "hello");
        data.add("msg_elements", JsonUtil.parse("[{\"content\":\"bind H_aaa CODE\"}]"));
        assertEquals("hello", QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false)).getRawMessage());
    }

    @Test public void unlistedEnrollmentReachesVerificationButOnlyAuthorOwnerHasAuthority() throws IOException {
        JsonObject data = group();
        JsonObject author = data.getAsJsonObject("author");
        data.addProperty("content", "allowshitbot");
        author.addProperty("member_role", "member");
        GroupMessage member = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false);
        assertNotNull(member);
        assertFalse(member.isGroupOwner());
        author.addProperty("member_role", "admin");
        GroupMessage allowed = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false);
        assertNotNull(allowed);
        assertFalse(allowed.isGroupOwner());
        author.addProperty("member_role", "owner");
        GroupMessage owner = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false);
        assertNotNull(owner);
        assertTrue(owner.isGroupOwner());
        // A mentioned owner does not make an administrator sender the owner.
        author.addProperty("member_role", "admin");
        data.add("mentions", JsonUtil.parse("[{\"member_openid\":\"other\",\"member_role\":\"owner\"}]"));
        assertFalse(QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false).isGroupOwner());
        data.addProperty("content", "allowshitbot other-group");
        assertNull(QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false));
        data.addProperty("content", "online");
        assertNull(QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false));
        data.addProperty("content", "allowshitbot");
        GroupMessage direct = QqMessageCodec.decode("C2C_MESSAGE_CREATE", data, "bot", settings(true), id -> false);
        assertNotNull(direct);
        assertFalse(direct.isGroupOwner());
        author.remove("member_role");
        GroupMessage unknown = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(true), id -> false);
        assertNotNull(unknown);
        assertFalse(unknown.isGroupOwner());
    }

    @Test public void replySequencesAreUniqueAndQuotasAreBounded() {
        GroupMessage message = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", group(), "bot", settings(false));
        QqMessageCodec.ReplyContext context = new QqMessageCodec.ReplyContext(message, 5);
        for (int seq = 1; seq <= 5; seq++) {
            JsonObject payload = context.nextPayload(System.currentTimeMillis());
            assertEquals("message-id", JsonUtil.string(payload, "msg_id", ""));
            assertEquals(seq, JsonUtil.integer(payload, "msg_seq", 0));
        }
        try { context.nextPayload(System.currentTimeMillis()); fail("Must reject a sixth reply"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("quota")); }
        assertTrue(context.isExpired(message.getCreatedAt() + 60L * 60L * 1000L));
    }

    @Test public void recognizesOwnMentionAndSlashWithoutStrippingOtherUsersMentions() throws IOException {
        JsonObject data = group();
        data.addProperty("content", " <@!bot> /allowshitbot ");
        data.getAsJsonObject("author").addProperty("member_role", "owner");
        GroupMessage request = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false), id -> false);
        assertNotNull(request);
        assertEquals("/allowshitbot", request.getRawMessage());
        assertTrue(request.isGroupOwner());
        data.addProperty("content", "<@bot-openid> /allowshitbot");
        data.add("mentions", JsonUtil.parse("[{\"id\":\"bot-openid\",\"member_openid\":\"other\",\"is_you\":true}]"));
        assertEquals("/allowshitbot", QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false), id -> false).getRawMessage());
        data.add("mentions", JsonUtil.parse("[{\"id\":\"other\",\"member_openid\":\"bot-openid\",\"is_you\":true}]"));
        assertNull(QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false), id -> false));
        data.addProperty("content", "<@other-user> allowshitbot");
        assertNull(QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false), id -> false));
    }

    @Test public void verifiesEnrollmentFromDeliveredFullGroupEventsWithoutEnablingOtherFullMessages() {
        JsonObject data = group();
        data.addProperty("content", "allowshitbot");
        data.getAsJsonObject("author").addProperty("member_role", "admin");
        assertNotNull(QqMessageCodec.decode("GROUP_MESSAGE_CREATE", data, "bot", settings(false), id -> false));
        data.addProperty("content", "online");
        assertNull(QqMessageCodec.decode("GROUP_MESSAGE_CREATE", data, "bot", settings(false), id -> false));
        data.addProperty("content", "allowshitbot other-group");
        assertNull(QqMessageCodec.decode("GROUP_MESSAGE_CREATE", data, "bot", settings(false), id -> false));
    }

    @Test public void allOfficialMessageTypesUseOnlyAuthorId() {
        for (String type : new String[]{"GROUP_AT_MESSAGE_CREATE", "GROUP_MESSAGE_CREATE", "C2C_MESSAGE_CREATE"}) {
            JsonObject data = group();
            data.addProperty("content", "<@!bot> online");
            GroupMessage message = QqMessageCodec.decode(type, data, "bot", settings(true));
            assertNotNull(message);
            assertEquals("author-id", message.getUserKey());
            assertEquals("message-id", message.getMessageId());
            assertEquals("C2C_MESSAGE_CREATE".equals(type) ? "qqbot:123:c:author-id"
                    : "qqbot:123:g:group:author-id", message.getBindingId());
            data.getAsJsonObject("author").remove("member_openid");
            data.getAsJsonObject("author").remove("user_openid");
            assertEquals("author-id", QqMessageCodec.decode(type, data, "bot", settings(true)).getUserKey());
        }
    }

    @Test public void missingOrInvalidAuthorIdNeverFallsBackToOtherOpenIds() {
        for (String type : new String[]{"GROUP_AT_MESSAGE_CREATE", "GROUP_MESSAGE_CREATE", "C2C_MESSAGE_CREATE"}) {
            JsonObject data = group();
            data.addProperty("content", "allowshitbot");
            JsonObject author = data.getAsJsonObject("author");
            author.addProperty("member_role", "owner");
            // Valid aliases and an owner role cannot replace the required author.id.
            author.remove("id");
            assertNull(QqMessageCodec.decode(type, data, "bot", settings(true), id -> false));
            author.add("id", com.google.gson.JsonNull.INSTANCE);
            assertNull(QqMessageCodec.decode(type, data, "bot", settings(true), id -> false));
            for (String invalid : new String[]{"", " ", "invalid:id",
                    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"}) {
                author.addProperty("id", invalid);
                assertNull(QqMessageCodec.decode(type, data, "bot", settings(true), id -> false));
            }
        }
    }

    @Test public void explicitBotMentionsStillWorkWhenTheServerUsesTheFullEventName() {
        JsonObject data = group();
        data.addProperty("content", "<@!bot> online");
        GroupMessage addressed = QqMessageCodec.decode("GROUP_MESSAGE_CREATE", data, "bot", settings(false));
        assertNotNull(addressed);
        assertEquals("online", addressed.getRawMessage());
        data.addProperty("content", "online");
        assertNull(QqMessageCodec.decode("GROUP_MESSAGE_CREATE", data, "bot", settings(false)));
    }

    @Test public void blankMemberNicknameFallsBackToUsernameAndSeparatesAttachments() throws IOException {
        JsonObject data = group();
        data.addProperty("content", "<@!bot> #mc ");
        data.getAsJsonObject("author").addProperty("member_nickname", "  ");
        data.getAsJsonObject("author").addProperty("username", "Alice");
        data.add("attachments", JsonUtil.parse("[{\"content_type\":\"image/png\",\"url\":\"https://example.com/a.png\",\"filename\":\"a.png\"}]"));
        GroupMessage message = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false));
        assertNotNull(message);
        assertEquals("Alice", message.getSenderName());
        assertEquals("#mc [图片]", message.getForwardingText());

        data.getAsJsonObject("author").addProperty("username", "");
        GroupMessage fallbackId = QqMessageCodec.decode("GROUP_AT_MESSAGE_CREATE", data, "bot", settings(false));
        assertEquals("author-id", fallbackId.getSenderName());
    }
}

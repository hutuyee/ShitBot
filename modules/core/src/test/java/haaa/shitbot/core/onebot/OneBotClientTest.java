package haaa.shitbot.core.onebot;

import haaa.shitbot.core.chat.ChatPart;
import haaa.shitbot.core.config.ImageTemplate;
import haaa.shitbot.core.config.Settings;
import haaa.shitbot.core.config.SettingsFactory;
import haaa.shitbot.core.config.Translations;
import haaa.shitbot.core.platform.PlatformBridge;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.JsonUtil;
import org.junit.Test;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.Assert.*;

public class OneBotClientTest {
    private Settings settings() {
        MapConfigSource source = new MapConfigSource()
                .put("onebot.allowed-group-ids", Arrays.asList(123456L));
        Translations translations = new Translations("en_US", source, source);
        ImageTemplate template = new ImageTemplate("default", source, source);
        return SettingsFactory.create(source, translations, template, template);
    }

    @Test
    public void preservesNonSelfMentionsInCommandTextWhileStrippingOwnMention() throws Exception {
        Settings settings = settings();
        List<GroupMessage> delivered = new ArrayList<GroupMessage>();
        try (OneBotClient client = new OneBotClient(settings.getOneBot(), settings.getTranslations(), dummyPlatform())) {
            client.setGroupMessageConsumer(delivered::add);
            Method event = OneBotClient.class.getDeclaredMethod("handleGroupMessageEvent", com.google.gson.JsonElement.class);
            event.setAccessible(true);

            String selfAt = "{\"message_type\":\"group\",\"group_id\":123456,\"user_id\":234567,\"self_id\":345678,"
                    + "\"message\":[{\"type\":\"at\",\"data\":{\"qq\":\"345678\"}},{\"type\":\"text\",\"data\":{\"text\":\" online\"}}],"
                    + "\"sender\":{\"nickname\":\"Player\"}}";
            event.invoke(client, JsonUtil.parse(selfAt));
            assertEquals(1, delivered.size());
            assertEquals("online", delivered.get(0).getRawMessage().trim());

            String otherAt = "{\"message_type\":\"group\",\"group_id\":123456,\"user_id\":234567,\"self_id\":345678,"
                    + "\"message\":[{\"type\":\"at\",\"data\":{\"qq\":\"999888\",\"name\":\"OfficialBot\"}},{\"type\":\"text\",\"data\":{\"text\":\" online\"}}],"
                    + "\"sender\":{\"nickname\":\"Player\"}}";
            event.invoke(client, JsonUtil.parse(otherAt));
            assertEquals(2, delivered.size());
            assertEquals("@OfficialBot online", delivered.get(1).getRawMessage().trim());
            assertEquals("@OfficialBot online", joinParts(delivered.get(1).getForwardingParts()));

            String cqOtherAt = "{\"message_type\":\"group\",\"group_id\":123456,\"user_id\":234567,\"self_id\":345678,"
                    + "\"message\":\"[CQ:at,qq=999888,name=OfficialBot] online\","
                    + "\"sender\":{\"nickname\":\"Player\"}}";
            event.invoke(client, JsonUtil.parse(cqOtherAt));
            assertEquals(3, delivered.size());
            assertEquals("@OfficialBot online", delivered.get(2).getRawMessage().trim());
        }
    }

    private String joinParts(List<ChatPart> parts) {
        StringBuilder sb = new StringBuilder();
        for (ChatPart part : parts) {
            sb.append(part.getText());
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private PlatformBridge dummyPlatform() {
        return new PlatformBridge() {
            @Override public Path getDataDirectory() { return Paths.get("."); }
            @Override public String getPlatformName() { return "test"; }
            @Override public CompletableFuture<Map<String, List<String>>> captureOnlinePlayers() {
                return CompletableFuture.completedFuture(Collections.<String, List<String>>emptyMap());
            }
            @Override public void executeOnPlatformThread(Runnable runnable) { runnable.run(); }
            @Override public void broadcastMessage(String message) { }
            @Override public void disconnectPlayers(List<String> playerNames, String reason) { }
            @Override public void info(String message) { }
            @Override public void warn(String message) { }
            @Override public void error(String message, Throwable failure) { }
        };
    }
}

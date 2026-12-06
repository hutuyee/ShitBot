package haaa.shitbot.core.config;

import haaa.shitbot.core.bot.BotIdentity;
import haaa.shitbot.core.database.BindingRecord;
import haaa.shitbot.core.support.MapConfigSource;
import haaa.shitbot.core.util.TextUtil;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.*;

public class BotSettingsTest {
    private BindingRecord owner(String identity) {
        return new BindingRecord("H_aaa", null, identity, 0, 0);
    }

    @Test public void defaultAdmitsOnlyNumericQqBinding() {
        BotSettings settings = BotSettings.from(new MapConfigSource());
        assertTrue(settings.usesOneBot());
        assertFalse(settings.usesOfficial());
        assertTrue(settings.permits("H_aaa", Arrays.asList(owner("123456"))));
        assertFalse(settings.permits("H_aaa", Arrays.asList(owner(BotIdentity.official("123", "group", "user")))));
    }

    @Test public void eitherPlatformAndExactPlayerOverrides() {
        BotSettings settings = BotSettings.from(new MapConfigSource()
                .put("qq-official.app-id", "123").put("qq-official.client-secret", "test-secret")
                .put("bot.platform", "both").put("binding.login-platform", "either")
                .put("binding.player-platforms.H_aaa", "qq-official"));
        BindingRecord qq = owner("123456");
        BindingRecord official = owner(BotIdentity.official("123", "group", "user"));
        assertFalse(settings.permits("H_aaa", Arrays.asList(qq)));
        assertTrue(settings.permits("H_aaa", Arrays.asList(official)));
        assertTrue(settings.permits("h_AAA", Arrays.asList(qq)));
        assertTrue(settings.permits("h_AAA", Arrays.asList(official)));
        assertFalse(settings.permits("H_aaa", Collections.<BindingRecord>emptyList()));
    }

    @Test public void identityScopesNeverBecomeQqNumbers() {
        String group = BotIdentity.official("123", "group", "user");
        assertNotEquals(group, BotIdentity.official("123", "otherGroup", "user"));
        assertNotEquals(group, BotIdentity.official("456", "group", "user"));
        assertNotEquals(group, BotIdentity.official("123", null, "user"));
        assertTrue(TextUtil.isValidBindingId(group));
        assertFalse(TextUtil.isValidQqId(group));
        assertFalse(TextUtil.isValidBindingId("qqbot:123:g:../:user"));
    }

    @Test public void officialModeDefaultsToOfficialAdmission() {
        BotSettings settings = BotSettings.from(new MapConfigSource().put("bot.platform", "qq-official")
                .put("qq-official.app-id", "123").put("qq-official.client-secret", "test-secret"));
        assertEquals(BotSettings.Policy.QQ_OFFICIAL, settings.getPolicy("H_aaa"));
        assertFalse(settings.permits("H_aaa", Arrays.asList(owner("123456"))));
        assertTrue(settings.permits("H_aaa", Arrays.asList(owner(""))));
    }

    @Test(expected = IllegalArgumentException.class) public void rejectsUnknownPlatform() {
        BotSettings.from(new MapConfigSource().put("bot.platform", "anything"));
    }

    @Test public void defaultsPriorityAndCoordinationInBothMode() {
        BotSettings settings = BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));

        assertEquals(Arrays.asList(BotIdentity.ONEBOT, BotIdentity.QQ_OFFICIAL), settings.getPriority());
        assertEquals(BotSettings.CoordinationMode.PRIORITY,
                settings.getCoordination(BotSettings.Capability.GAME_TO_GROUP));
        assertEquals(BotSettings.CoordinationMode.PRIORITY,
                settings.getCoordination(BotSettings.Capability.GROUP_TO_GAME));
        assertEquals(BotSettings.CoordinationMode.PRIORITY,
                settings.getCoordination(BotSettings.Capability.SERVER_STARTUP));
        assertEquals(BotSettings.CoordinationMode.BOTH,
                settings.getCoordination(BotSettings.Capability.COMMANDS));
        assertEquals(BotSettings.BindCoordinationMode.SILENT_SECONDARY, settings.getBindCoordination());

        assertTrue(settings.allowsPlatform(BotSettings.Capability.GAME_TO_GROUP, BotIdentity.ONEBOT, p -> true));
        assertFalse(settings.allowsPlatform(BotSettings.Capability.GAME_TO_GROUP, BotIdentity.QQ_OFFICIAL, p -> true));
        assertTrue(settings.allowsPlatform(BotSettings.Capability.COMMANDS, BotIdentity.ONEBOT, p -> true));
        assertTrue(settings.allowsPlatform(BotSettings.Capability.COMMANDS, BotIdentity.QQ_OFFICIAL, p -> true));
    }

    @Test public void priorityCompletesSingleEntryAndFallsBackWhenPrimaryUnavailable() {
        BotSettings settings = BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("bot.priority", Collections.singletonList("qq-official"))
                .put("bot.coordination.commands", "priority")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));

        assertEquals(Arrays.asList(BotIdentity.QQ_OFFICIAL, BotIdentity.ONEBOT), settings.getPriority());
        assertEquals(BotIdentity.QQ_OFFICIAL, settings.selectPrimaryPlatform(p -> true));
        assertEquals(BotIdentity.ONEBOT,
                settings.selectPrimaryPlatform(BotIdentity.ONEBOT::equals));
        assertNull(settings.selectPrimaryPlatform(p -> false));

        assertTrue(settings.allowsPlatform(BotSettings.Capability.COMMANDS, BotIdentity.ONEBOT,
                BotIdentity.ONEBOT::equals));
        assertFalse(settings.allowsPlatform(BotSettings.Capability.COMMANDS, BotIdentity.QQ_OFFICIAL,
                BotIdentity.ONEBOT::equals));
    }

    @Test public void bindCoordinationSupportsSilentSecondaryPriorityAndBoth() {
        BotSettings silentSecondary = BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));
        assertTrue(silentSecondary.sharesBindCodeAcrossPlatforms());
        assertTrue(silentSecondary.allowsBind(BotIdentity.ONEBOT, p -> true));
        assertTrue(silentSecondary.allowsBind(BotIdentity.QQ_OFFICIAL, p -> true));
        assertTrue(silentSecondary.shouldReplyBind(BotIdentity.ONEBOT, p -> true));
        assertFalse(silentSecondary.shouldReplyBind(BotIdentity.QQ_OFFICIAL, p -> true));
        // When primary is disconnected, the secondary platform becomes the active responder.
        assertTrue(silentSecondary.shouldReplyBind(BotIdentity.QQ_OFFICIAL, BotIdentity.QQ_OFFICIAL::equals));

        BotSettings priorityOnly = BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("bot.coordination.bind", "priority")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));
        assertFalse(priorityOnly.sharesBindCodeAcrossPlatforms());
        assertTrue(priorityOnly.allowsBind(BotIdentity.ONEBOT, p -> true));
        assertFalse(priorityOnly.allowsBind(BotIdentity.QQ_OFFICIAL, p -> true));

        BotSettings bothReply = BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("bot.coordination.bind", "both")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));
        assertTrue(bothReply.sharesBindCodeAcrossPlatforms());
        assertTrue(bothReply.shouldReplyBind(BotIdentity.ONEBOT, p -> true));
        assertTrue(bothReply.shouldReplyBind(BotIdentity.QQ_OFFICIAL, p -> true));
    }

    @Test(expected = IllegalArgumentException.class) public void rejectsUnknownPriorityPlatform() {
        BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("bot.priority", Arrays.asList("onebot", "discord"))
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));
    }

    @Test(expected = IllegalArgumentException.class) public void rejectsInvalidBindCoordinationMode() {
        BotSettings.from(new MapConfigSource()
                .put("bot.platform", "both")
                .put("bot.coordination.bind", "invalid")
                .put("qq-official.app-id", "123")
                .put("qq-official.client-secret", "test-secret"));
    }
}

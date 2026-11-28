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
}

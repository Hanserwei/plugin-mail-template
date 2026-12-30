package io.github.hanserwei.mailtemplate.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import run.halo.app.core.extension.notification.NotificationTemplate;
import tools.jackson.databind.json.JsonMapper;

class OverrideKeyTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static NotificationTemplate legacyTemplate() {
        return JSON.readValue("""
            {
              "apiVersion": "notification.halo.run/v1alpha1",
              "kind": "NotificationTemplate",
              "metadata": {"name": "template-one-login-email-code", "version": 17},
              "spec": {
                "reasonSelector": {"reasonType": "login-email-code", "language": "zh_CN"},
                "template": {"title": "登录", "rawBody": "自定义内容", "htmlBody": "<b>登录</b>"}
              }
            }
            """, NotificationTemplate.class);
    }

    @Test
    void identifiesTheStoredLanguageWithoutChangingAnyContentOrMetadata() {
        var template = legacyTemplate();
        var before = JSON.valueToTree(template);
        assertEquals(new OverrideKey("login-email-code", "zh_CN"),
            OverrideKey.fromLegacy(template).orElseThrow());
        assertEquals(before, JSON.valueToTree(template));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "  ")
    void oldBlankLanguageMeansDefault(String language) {
        var template = legacyTemplate();
        template.getSpec().getReasonSelector().setLanguage(language);
        assertEquals("default", OverrideKey.fromLegacy(template).orElseThrow().language());
    }

    @Test
    void keepsNoncanonicalLegacySelectorsDistinct() {
        var template = legacyTemplate();
        template.getSpec().getReasonSelector().setLanguage("zh-CN");
        assertEquals("zh-CN", OverrideKey.fromLegacy(template).orElseThrow().language());
    }

    @Test
    void rejectsNameMismatchDeletionAndMissingSelector() {
        var template = legacyTemplate();
        template.getMetadata().setName("template-one-login-email-code-extra");
        assertTrue(OverrideKey.fromLegacy(template).isEmpty());
        template = legacyTemplate();
        template.getMetadata().setDeletionTimestamp(Instant.EPOCH);
        assertTrue(OverrideKey.fromLegacy(template).isEmpty());
        template = legacyTemplate();
        template.getSpec().setReasonSelector(null);
        assertTrue(OverrideKey.fromLegacy(template).isEmpty());
    }

    @Test
    void leavesForeignAndMalformedRecordsUntouched() {
        var template = legacyTemplate();
        template.getMetadata().setLabels(Map.of(OverrideKey.OWNER_LABEL, "another-plugin"));
        assertTrue(OverrideKey.fromLegacy(template).isEmpty());
        template.getMetadata().setLabels(Map.of(OverrideKey.OWNER_LABEL, OverrideKey.OWNER));
        assertTrue(OverrideKey.fromLegacy(template).isPresent());
        template.getSpec().getReasonSelector().setLanguage("zh\0CN");
        assertTrue(OverrideKey.fromLegacy(template).isEmpty());
    }

    @Test
    void fixesTheNamingFormatAndSeparatesReasonAndLanguage() {
        var key = new OverrideKey("login-email-code", "zh_CN");
        assertEquals("template-v2-2401f114ee20e0012dd2db787e0bde1a3d2736004281a1c0",
            key.resourceName());
        assertNotEquals(key.resourceName(), new OverrideKey("login-email-code", "en").resourceName());
        assertNotEquals(new OverrideKey("ab", "cd").resourceName(),
            new OverrideKey("a", "bcd").resourceName());
        assertTrue(new OverrideKey("a".repeat(253), "default").resourceName()
            .matches("template-v2-[a-f0-9]{48}"));
    }

    @Test
    void rejectsAmbiguousKeyParts() {
        assertThrows(IllegalArgumentException.class, () -> new OverrideKey("foo", " "));
        assertThrows(IllegalArgumentException.class, () -> new OverrideKey("foo\0bar", "en"));
        assertThrows(IllegalArgumentException.class, () -> new OverrideKey(null, "en"));
    }
}

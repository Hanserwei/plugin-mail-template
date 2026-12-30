package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.*;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.service.Templates.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import io.github.hanserwei.mailtemplate.contract.Requests;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ConfigMap;

class MailTemplateServiceTest extends TemplateFixture {
    private static void status(int code, Mono<?> call) {
        assertEquals(code, assertThrows(TemplateProblem.class, call::block).problem().status());
    }

    private Versioned save(String language, String title) {
        return service.updateMailTemplate(LOGIN, new Draft(language, title, null, null), null).block();
    }

    @Test
    void listsUsingOneLocaleAndOneIndexedBatchPerSubscription() {
        addReason("sudo-email-code");
        addReason("new-device-login");
        add("zh", LOGIN, "zh_CN", 4, "中文");
        add("en", LOGIN, "en", 5, "En");
        var request = service.listMailTemplates(1, 20, null);
        var page = request.block();
        assertEquals(3, page.total());
        assertEquals("zh_CN", page.items().getFirst().sourceLanguage());
        assertNull(page.items().getLast().template());
        verify(client).fetch(ConfigMap.class, "system");
        verify(client).fetch(ConfigMap.class, "system-default");
        verify(client).listAll(eq(NotificationTemplate.class), argThat(o ->
            o.toString().contains(" IN (") && o.toString().contains("sudo-email-code")), any());
        verify(client, never()).fetch(eq(NotificationTemplate.class), anyString());
        configs.get("system").putDataItem("basic", "{\"language\":\"en-US\"}");
        assertEquals("en", request.block().items().getFirst().sourceLanguage());
        verify(client, times(2)).fetch(ConfigMap.class, "system");
        configs.get("system").putDataItem("basic", "{\"language\":null}");
        assertEquals(Locale.getDefault(), settings.read().block().locale());
        status(400, service.listMailTemplates(0, 20, null));
        status(400, service.listMailTemplates(1, 101, null));
        assertTrue(service.listMailTemplates(2, 20, null).block().items().isEmpty());
    }

    @Test
    void mirrorsHaloLocaleOrderButUsesExplicitLanguageFirst() {
        add("arabic", LOGIN, "ar", 2, "ar");
        add("english", LOGIN, "en_US", 3, "en");
        add("variant", LOGIN, "en_US-POSIX", 4, "posix");
        var rows = new TemplateSet(LOGIN, List.copyOf(store.values()));
        assertEquals("default", rows.select(null, Locale.forLanguageTag("ar")).sourceLanguage());
        assertEquals("ar", rows.select("ar", Locale.US).sourceLanguage());
        assertEquals("en_US-POSIX", rows.select(null, Locale.forLanguageTag("en-US-POSIX")).sourceLanguage());
        assertEquals("en_US", rows.select("en_US-OTHER", Locale.US).sourceLanguage());
    }

    @Test
    void diffUsesOriginalContentEvenWhenEveryFallbackHasAnOverride() {
        add("old-zh", LOGIN, "zh", 2, "旧中文");
        add("new-zh", LOGIN, "zh", 3, "新中文");
        save("en", "English");
        var row = service.listMailTemplates(1, 20, null).block().items().getFirst();
        assertFalse(row.customized());
        assertEquals(List.of("en"), row.customizedLanguages());
        assertNull(row.defaultTemplate());
        var original = save("default", "自定义").detail().defaultTemplate();
        assertEquals("基础-[(${code})]", original.title());
        save("zh", "自定义中文");
        var fallback = save("zh_CN", "区域").detail().defaultTemplate();
        assertEquals("zh", fallback.language());
        assertEquals("新中文", fallback.title());
        assertEquals(original, service.getMailTemplate(LOGIN, "en").block().detail().defaultTemplate());
        store.remove("base");
        assertNull(service.getMailTemplate(LOGIN, "en").block().detail().defaultTemplate());
    }

    @Test
    void createsIndependentLanguageCopiesAndRestoresOnlyTheRequestedKey() {
        var base = get("base");
        for (var language : List.of("default", "zh_CN", "en")) {
            var saved = save(language, language);
            assertEquals("managed", saved.detail().overrideState());
            assertEquals(new OverrideKey(LOGIN, language).resourceName(), name(saved.detail().template()));
        }
        assertEquals("zh_CN", service.getMailTemplate(LOGIN, null).block().detail().sourceLanguage());
        status(409, service.restoreMailTemplate(LOGIN, null, null));
        var zh = save(null, "更新");
        status(412, service.restoreMailTemplate(LOGIN, "zh_CN", "\"old\""));
        service.restoreMailTemplate(LOGIN, "zh_CN", zh.etag()).block();
        service.restoreMailTemplate(LOGIN, "zh_CN", null).block();
        var inherited = service.getMailTemplate(LOGIN, "zh_CN").block().detail();
        assertEquals("default", inherited.sourceLanguage());
        assertEquals("none", inherited.overrideState());
        assertTrue(inherited.customized());
        assertEquals("en", service.getMailTemplate(LOGIN, "en").block().detail()
            .template().getSpec().getTemplate().getTitle());
        assertTrue(sameVersion(base, get("base")));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "zh_CN", "zh-CN"})
    void editsLegacyInPlaceWithoutClaimingOtherLanguages(String language) {
        var legacy = add(legacy(LOGIN), LOGIN, language, 2, "旧版");
        legacy.getMetadata().getAnnotations().put("keep", "original");
        var target = language == null || language.isBlank() ? "default" : language;
        var before = service.getMailTemplate(LOGIN, target).block();
        assertEquals("legacy", before.detail().overrideState());
        save("en", "English");
        var result = service.updateMailTemplate(LOGIN, new Draft(target, "新标题", "", null),
            before.etag()).block();
        assertEquals(legacy(LOGIN), name(result.detail().template()));
        assertEquals("original", annotations(result.detail().template()).get("keep"));
        assertEquals("", result.detail().template().getSpec().getTemplate().getHtmlBody());
        assertEquals("[(${code})]", result.detail().template().getSpec().getTemplate().getRawBody());
        assertNotEquals(before.etag(), result.etag());
        status(412, service.updateMailTemplate(LOGIN, new Draft(target, "过期", null, null), before.etag()));
        service.restoreMailTemplate(LOGIN, target, null).block();
        assertFalse(store.containsKey(legacy(LOGIN)));
        assertEquals(2, store.size());
    }

    @Test
    void preventsForeignOccupiedDeletingDuplicatedShadowedAndTiedWrites() {
        var key = new OverrideKey(LOGIN, "en");
        var draft = new Draft("en", "new", null, null);
        add(key.resourceName(), "other", "en", 5, "第三方占位");
        status(409, service.updateMailTemplate(LOGIN, draft, null));
        add(key.resourceName(), LOGIN, "en", 5, "无标签");
        status(409, service.restoreMailTemplate(LOGIN, "en", null));
        var own = override("en", 4);
        own.getMetadata().setDeletionTimestamp(Instant.EPOCH);
        status(409, service.updateMailTemplate(LOGIN, draft, null));
        own.getMetadata().setDeletionTimestamp(null);
        add(legacy(LOGIN), LOGIN, "en", 3, "legacy");
        status(409, service.restoreMailTemplate(LOGIN, "en", null));
        store.remove(legacy(LOGIN));
        add("later", LOGIN, "en", 4, "并列");
        assertEquals("conflict", service.getMailTemplate(LOGIN, "en").block().detail().overrideState());
        add("later", LOGIN, "en", 6, "新的基础模板");
        var shadow = service.getMailTemplate(LOGIN, "en").block().detail();
        assertEquals("shadowed", shadow.overrideState());
        assertEquals("custom-en", shadow.savedOverride().getSpec().getTemplate().getTitle());
        status(409, service.updateMailTemplate(LOGIN, draft, null));
        verify(client, never()).delete(any(NotificationTemplate.class));
    }

    @Test
    void rejectsAConcurrentEditDuringRestoreAndProtectsLastCopy() {
        var row = override("default", 2);
        beforeUpdate = t -> row.getMetadata().setVersion(4L);
        status(409, service.restoreMailTemplate(LOGIN, null, null));
        assertTrue(store.containsKey(name(row)));
        store.remove("base");
        status(409, service.restoreMailTemplate(LOGIN, "default", null));
    }

    @Test
    void masksRecoveryDataAndFreezesOrphans() {
        var old = add(legacy(LOGIN), LOGIN, "zh_CN", 5, "私有快照");
        annotations(store.get("base")).put(PENDING, JSON.writeValueAsString(old));
        store.remove(name(old));
        var detail = service.getMailTemplate(LOGIN, "zh_CN").block();
        assertEquals("recovering", detail.detail().overrideState());
        assertFalse(JSON.writeValueAsString(detail).contains("私有快照"));
        status(409, service.updateMailTemplate(LOGIN, new Draft("zh_CN", "x", null, null), null));
        annotations(store.get("base")).put(PENDING, "{");
        status(409, service.restoreMailTemplate(LOGIN, "default", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"login-email-code", "email-verification", "reset-password-by-email", "sudo-email-code"})
    void sendsOnlyRenderedDataWithoutAnySubscriptionReasonOrTemplateWrites(String reason) {
        addReason(reason);
        var template = NotificationTemplateValidatorTest.TEMPLATES.stream()
            .filter(t -> reason.equals(key(t).reasonType())).findFirst().orElseThrow();
        add("auth", reason, "default", 10, "title").setSpec(template.getSpec());
        var saved = new Simulation(new Draft(null, null, null, null), Map.of(), false, null);
        service.verifyMailTemplateSend(reason, saved).block();
        var draft = new Draft("en", "test [(${username})]", "<b th:text=\"${username}\"></b>", "");
        var request = new Simulation(draft, Map.of("username", "mock"), false, "test@example.invalid");
        service.verifyMailTemplateSend(reason, request).block();
        assertEquals(2, deliveries.size());
        assertNull(deliveries.getFirst());
        assertEquals("test@example.invalid", deliveries.getLast());
        assertEquals("test mock", messages.getLast().renderedTitle());
        assertEquals("<b>mock</b>", messages.getLast().renderedHtmlBody());
        assertTrue(messages.getFirst().renderedRawBody().contains(reason.startsWith("reset")
            ? "https://example.invalid/reset" : "DEMO-CODE"));
        status(404, service.verifyMailTemplateSend(reason,
            new Simulation(new Draft("en", null, null, null), Map.of(), false, null)));
        var cancel = new MailTemplateService(client, settings, validator, (to, data) -> Mono.never());
        StepVerifier.create(cancel.verifyMailTemplateSend(reason, request)).thenCancel().verify();
        var failure = new MailTemplateService(client, settings, validator,
            (to, data) -> data.then(Mono.error(new TemplateProblem(502, "SMTP", "SMTP"))));
        status(502, failure.verifyMailTemplateSend(reason, request));
        verify(client, never()).create(any());
        verify(client, never()).update(any());
        verify(client, never()).delete(any());
        assertTrue(mockingDetails(client).getInvocations().stream()
            .allMatch(i -> Set.of(ConfigMap.class, NotificationTemplate.class,
                run.halo.app.core.extension.notification.ReasonType.class).contains(i.getArgument(0))));
    }

    @Test
    void bundleRoundTripAndPreflightValidation() {
        save("en", "english");
        add(legacy(LOGIN), LOGIN, "default", 4, "old");
        var bundle = Requests.bundle(JSON.valueToTree(service.exportBundle().block()));
        assertEquals(2, bundle.items().size());
        store.remove(legacy(LOGIN));
        store.remove(new OverrideKey(LOGIN, "en").resourceName());
        var invalid = new Entry(LOGIN, "en", "[(${invalid})]", "", "");
        status(400, service.importBundle(new Bundle(BUNDLE_VERSION, List.of(bundle.items().getFirst(), invalid))));
        assertEquals(1, store.size());
        assertEquals(2, service.importBundle(bundle).block().imported());
        assertEquals(bundle, service.exportBundle().block());
    }

    @Test
    void duplicateDuringCreateIsNeverRetriedAsAnUpdate() {
        var duplicate = new org.springframework.web.server.ResponseStatusException(
            org.springframework.http.HttpStatus.BAD_REQUEST, "duplicate",
            new org.springframework.dao.DuplicateKeyException("key"));
        doReturn(Mono.error(duplicate)).when(client).create(any(NotificationTemplate.class));
        status(409, service.updateMailTemplate(LOGIN, new Draft("en", "new", null, null), null));
        verify(client, never()).update(any());
    }

    @Test
    void deletionCompletedByControllerIsStillASuccess() {
        var row = override("default", 3);
        doAnswer(i -> {
            var marked = i.<NotificationTemplate>getArgument(0);
            assertTrue(annotations(marked).containsKey(RESTORE));
            store.remove(name(row));
            return Mono.error(new org.springframework.dao.OptimisticLockingFailureException("gone"));
        }).when(client).delete(any(NotificationTemplate.class));
        service.restoreMailTemplate(LOGIN, "default", null).block();
        assertEquals(Set.of("base"), store.keySet());
    }

    @Test
    void absentSystemConfigUsesTheJvmLocale() {
        configs.remove("system");
        assertEquals(Locale.getDefault(), settings.read().block().locale());
    }
}

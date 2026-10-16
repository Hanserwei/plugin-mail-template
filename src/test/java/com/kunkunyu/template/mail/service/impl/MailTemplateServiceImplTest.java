package com.kunkunyu.template.mail.service.impl;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.kunkunyu.template.mail.NotificationTemplateReconciler;
import com.kunkunyu.template.mail.service.MailTemplatePatch;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import run.halo.app.core.extension.User;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.PageRequest;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.notification.NotificationCenter;
import run.halo.app.notification.NotificationReasonEmitter;

class MailTemplateServiceImplTest {
    private static final String REASON = "comment";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private ReactiveExtensionClient client;
    private NotificationReasonEmitter emitter;
    private NotificationCenter center;
    private MailTemplateLocaleProvider localeProvider;
    private MailTemplateServiceImpl service;
    private ReasonType reason;
    private List<NotificationTemplate> stored;
    private final AtomicLong creationClock = new AtomicLong();

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        emitter = mock(NotificationReasonEmitter.class);
        center = mock(NotificationCenter.class);
        localeProvider = mock(MailTemplateLocaleProvider.class);
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.ENGLISH));
        service = new MailTemplateServiceImpl(client, emitter, center,
            new NotificationTemplateValidator(), localeProvider);
        reason = new ReasonType();
        var metadata = new Metadata();
        metadata.setName(REASON);
        reason.setMetadata(metadata);
        var spec = new ReasonType.Spec();
        spec.setDisplayName("Comment");
        reason.setSpec(spec);
        stored = new CopyOnWriteArrayList<>();
        when(client.fetch(ReasonType.class, REASON)).thenReturn(Mono.just(reason));
        when(client.listAll(eq(NotificationTemplate.class), any(ListOptions.class), any(Sort.class)))
            .thenAnswer(ignored -> Flux.defer(() -> Flux.fromIterable(List.copyOf(stored))));
        when(client.fetch(eq(NotificationTemplate.class), anyString()))
            .thenAnswer(invocation -> Mono.defer(() -> Mono.justOrEmpty(stored.stream()
                .filter(item -> item.getMetadata().getName().equals(invocation.getArgument(1)))
                .findFirst())));
        when(client.create(any(NotificationTemplate.class))).thenAnswer(invocation ->
            Mono.fromSupplier(() -> {
                NotificationTemplate value = invocation.getArgument(0);
                value.getMetadata().setCreationTimestamp(nextCreationTimestamp());
                stored.add(value);
                return value;
            }));
        when(client.update(any(NotificationTemplate.class))).thenAnswer(invocation ->
            Mono.fromSupplier(() -> {
                NotificationTemplate value = invocation.getArgument(0);
                stored.removeIf(item -> item.getMetadata().getName().equals(value.getMetadata().getName()));
                stored.add(value);
                return value;
            }));
        when(client.delete(any(NotificationTemplate.class))).thenAnswer(invocation ->
            Mono.fromSupplier(() -> {
                NotificationTemplate value = invocation.getArgument(0);
                stored.remove(value);
                return value;
            }));
    }

    @Test
    void chineseLocaleSelectsCountryThenLanguageThenDefault() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.SIMPLIFIED_CHINESE));
        var country = template("z-country", "zh_CN", "Country");
        var language = template("b-language", "zh", "Language");
        var fallback = template("a-default", "default", "Default");
        stored.addAll(List.of(fallback, language, country));
        assertSame(country, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        stored.remove(country);
        assertSame(language, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        stored.remove(language);
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(fallback, detail.getTemplate());
        assertFalse(detail.isCustomized());
    }

    @Test
    void newestCreationTimestampWinsWithinSameLanguageRegardlessOfNameAndStorageOrder() {
        var older = template("a-older", "en", "Older");
        var newest = template("z-newest", "en", "Newest");
        var fallback = template("default", "default", "Newer default");
        stored.addAll(List.of(older, fallback, newest));
        assertSame(newest, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        java.util.Collections.reverse(stored);
        assertSame(newest, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        verify(client, times(2)).listAll(eq(NotificationTemplate.class),
            any(ListOptions.class), eq(Sort.unsorted()));
    }

    @Test
    void equalCreationTimestampsKeepStorageOrderInsteadOfSortingByNameOrCustomization() {
        var first = template("z-first", "en", "First");
        var custom = template("template-one-" + REASON, "en", "Custom");
        custom.getMetadata().setCreationTimestamp(first.getMetadata().getCreationTimestamp());
        stored.addAll(List.of(first, custom));
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(first, detail.getTemplate());
        assertFalse(detail.isCustomized());
        assertEquals(List.of(first, custom), detail.getTemplates());
        java.util.Collections.reverse(stored);
        detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(custom, detail.getTemplate());
        assertTrue(detail.isCustomized());
        assertEquals(List.of(custom, first), detail.getTemplates());
    }

    @Test
    void customDoesNotTakePriorityOverMatchingLanguageOrNewerTemplate() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.SIMPLIFIED_CHINESE));
        var country = template("country", "zh_CN", "Country");
        var custom = template("template-one-" + REASON, "zh", "Custom");
        stored.addAll(List.of(custom, country));
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(country, detail.getTemplate());
        assertFalse(detail.isCustomized());
        stored.remove(country);
        assertSame(custom, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        var newer = template("newer", "zh", "Newer");
        stored.add(newer);
        detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(newer, detail.getTemplate());
        assertFalse(detail.isCustomized());
    }

    @Test
    void unrelatedLanguagesDoNotProvideFallbackEvenForCustomTemplate() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.SIMPLIFIED_CHINESE));
        stored.addAll(List.of(template("english", "en", "English"),
            template("template-one-" + REASON, "fr", "Custom")));
        assertStatus(HttpStatus.NOT_FOUND, service.getMailTemplate(REASON));
        assertStatus(HttpStatus.NOT_FOUND, service.validateMailTemplate(REASON, new MailTemplatePatch()));
        assertStatus(HttpStatus.NOT_FOUND, service.updateMailTemplate(REASON, patchTitle("New")));
        when(client.fetch(User.class, "reader")).thenReturn(Mono.just(user("reader@example.com")));
        assertStatus(HttpStatus.NOT_FOUND, authenticated(service.verifyMailTemplatSend(REASON)));
        assertStatus(HttpStatus.NOT_FOUND, authenticated(service.verifyMailTemplatSend(reason)));
        assertNoWrites();
        verifyNoInteractions(emitter, center);
    }

    @Test
    void deletingAndForeignResourcesAreIgnoredDuringSelection() {
        var base = template("base", "default", "Base");
        var custom = template("template-one-" + REASON, "en", "Custom");
        var foreign = template("a-foreign", "en", "Foreign");
        foreign.getSpec().getReasonSelector().setReasonType("other");
        stored.addAll(List.of(base, foreign, custom));
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(custom, detail.getTemplate());
        assertTrue(detail.isCustomized());
        custom.getMetadata().setDeletionTimestamp(Instant.now());
        detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(base, detail.getTemplate());
        assertFalse(detail.isCustomized());
        assertEquals(List.of(base), detail.getTemplates());
    }

    @Test
    void firstEditCopiesEffectiveTemplateAndPreservesOmittedFieldsWithoutMutatingDefault() {
        var base = template("base", "default", "Original");
        base.getMetadata().setVersion(7L);
        stored.add(base);
        var patch = patchTitle("Updated");
        var result = service.updateMailTemplate(REASON, patch).block(TIMEOUT);
        assertTrue(result.isCustomized());
        assertEquals("template-one-" + REASON, result.getTemplate().getMetadata().getName());
        assertNull(result.getTemplate().getMetadata().getVersion());
        assertTrue(result.getTemplate().getMetadata().getCreationTimestamp()
            .isAfter(base.getMetadata().getCreationTimestamp()));
        assertEquals(List.of(base, result.getTemplate()), stored);
        assertEquals(stored, result.getTemplates());
        assertEquals("Updated", result.getTemplate().getSpec().getTemplate().getTitle());
        assertEquals("<p>Body</p>", result.getTemplate().getSpec().getTemplate().getHtmlBody());
        assertEquals("Raw body", result.getTemplate().getSpec().getTemplate().getRawBody());
        assertEquals("default", result.getTemplate().getSpec().getReasonSelector().getLanguage());
        assertEquals("Original", base.getSpec().getTemplate().getTitle());
        verify(client).create(any(NotificationTemplate.class));
        verify(client, never()).update(any(NotificationTemplate.class));
    }

    @Test
    void partialUpdatePreservesVersionSelectorAndOtherContentAndCanClearBody() {
        var custom = template("template-one-" + REASON, "zh", "Original");
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.SIMPLIFIED_CHINESE));
        custom.getMetadata().setVersion(8L);
        stored.add(custom);
        var patch = new MailTemplatePatch();
        patch.setHtmlBody("");
        var saved = service.updateMailTemplate(REASON, patch).block(TIMEOUT).getTemplate();
        assertEquals("", saved.getSpec().getTemplate().getHtmlBody());
        assertEquals("Raw body", saved.getSpec().getTemplate().getRawBody());
        assertEquals("Original", saved.getSpec().getTemplate().getTitle());
        assertEquals("zh", saved.getSpec().getReasonSelector().getLanguage());
        assertEquals(REASON, saved.getSpec().getReasonSelector().getReasonType());
        assertEquals(8L, saved.getMetadata().getVersion());
        assertEquals("<p>Body</p>", custom.getSpec().getTemplate().getHtmlBody());
        verify(client).update(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
    }

    @Test
    void customUpdateClearsBasePendingBeforeSavingAndPreservesUpdatedTitle() {
        var base = template("base", "default", "Base");
        var annotations = Map.of(
            NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION, "stale pending snapshot",
            NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true",
            "keep", "value");
        base.getMetadata().setAnnotations(annotations);
        var custom = template("template-one-" + REASON, "en", "Original custom");
        custom.getMetadata().setVersion(8L);
        stored.addAll(List.of(base, custom));

        var result = service.updateMailTemplate(REASON, patchTitle("Updated custom")).block(TIMEOUT);

        var updates = ArgumentCaptor.forClass(NotificationTemplate.class);
        var writes = inOrder(client);
        writes.verify(client, times(2)).update(updates.capture());
        var clearedBase = updates.getAllValues().get(0);
        var saved = updates.getAllValues().get(1);
        assertEquals("base", clearedBase.getMetadata().getName());
        assertNotSame(base.getMetadata(), clearedBase.getMetadata());
        assertEquals(Map.of("keep", "value"), clearedBase.getMetadata().getAnnotations());
        assertEquals(annotations, base.getMetadata().getAnnotations());
        assertEquals("Base", clearedBase.getSpec().getTemplate().getTitle());
        assertEquals("template-one-" + REASON, saved.getMetadata().getName());
        assertEquals("Updated custom", saved.getSpec().getTemplate().getTitle());
        assertEquals(8L, saved.getMetadata().getVersion());
        assertEquals("Original custom", custom.getSpec().getTemplate().getTitle());
        assertEquals(List.of(clearedBase, saved), stored);
        assertSame(saved, result.getTemplate());
        assertTrue(result.isCustomized());
        assertEquals("Updated custom", service.getMailTemplate(REASON).block(TIMEOUT)
            .getTemplate().getSpec().getTemplate().getTitle());
        verify(client, times(2)).update(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void changingLanguageCopiesCurrentEffectiveContentButReturnsMatchingBase() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.ENGLISH));
        var localized = template("localized", "zh", "Localized title");
        var base = template("base", "default", "Default title");
        stored.addAll(List.of(localized, base));
        assertSame(base, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        var patch = new MailTemplatePatch();
        patch.setLanguage("zh");
        var result = service.updateMailTemplate(REASON, patch).block(TIMEOUT);
        var created = ArgumentCaptor.forClass(NotificationTemplate.class);
        verify(client).create(created.capture());
        var saved = created.getValue();
        assertEquals("template-one-" + REASON, saved.getMetadata().getName());
        assertEquals("Default title", saved.getSpec().getTemplate().getTitle());
        assertEquals("zh", saved.getSpec().getReasonSelector().getLanguage());
        assertEquals("Raw body", saved.getSpec().getTemplate().getRawBody());
        assertTrue(saved.getMetadata().getCreationTimestamp()
            .isAfter(base.getMetadata().getCreationTimestamp()));
        assertEquals(List.of(localized, base, saved), stored);
        assertSame(base, result.getTemplate());
        assertFalse(result.isCustomized());
        assertEquals(stored, result.getTemplates());
        assertSame(base, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        assertEquals("default", base.getSpec().getReasonSelector().getLanguage());
        verify(client, never()).update(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void changingOnlyMatchingCustomLanguagePersistsButReturnsNotFound() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.ENGLISH));
        var custom = template("template-one-" + REASON, "en", "Original");
        custom.getMetadata().setVersion(8L);
        stored.add(custom);
        var patch = new MailTemplatePatch();
        patch.setLanguage("zh");
        assertStatus(HttpStatus.NOT_FOUND, service.updateMailTemplate(REASON, patch));
        var updated = ArgumentCaptor.forClass(NotificationTemplate.class);
        verify(client).update(updated.capture());
        var saved = updated.getValue();
        assertEquals(List.of(saved), stored);
        assertNotSame(custom, saved);
        assertEquals("zh", saved.getSpec().getReasonSelector().getLanguage());
        assertEquals("Original", saved.getSpec().getTemplate().getTitle());
        assertEquals(8L, saved.getMetadata().getVersion());
        assertEquals(custom.getMetadata().getCreationTimestamp(), saved.getMetadata().getCreationTimestamp());
        assertEquals("en", custom.getSpec().getReasonSelector().getLanguage());
        assertStatus(HttpStatus.NOT_FOUND, service.getMailTemplate(REASON));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void storageConflictsBecome409ForCreateUpdateAndRestore() {
        var base = template("base", "default", "Base");
        stored.add(base);
        when(client.create(any(NotificationTemplate.class)))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("create conflict")));
        assertStatus(HttpStatus.CONFLICT, service.updateMailTemplate(REASON, patchTitle("New")));
        assertEquals(List.of(base), stored);
        assertEquals("Base", base.getSpec().getTemplate().getTitle());

        stored.clear();
        var custom = template("template-one-" + REASON, "default", "Custom");
        stored.add(custom);
        when(client.update(any(NotificationTemplate.class)))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("update conflict")));
        assertStatus(HttpStatus.CONFLICT, service.updateMailTemplate(REASON, patchTitle("New")));
        assertEquals(List.of(custom), stored);
        assertEquals("Custom", custom.getSpec().getTemplate().getTitle());
        when(client.delete(any(NotificationTemplate.class)))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("delete conflict")));
        assertStatus(HttpStatus.CONFLICT, service.restoreMailTemplate(REASON));
        assertEquals(List.of(custom), stored);
        verify(client).create(any(NotificationTemplate.class));
        verify(client).update(any(NotificationTemplate.class));
        verify(client).delete(custom);
        verifyNoInteractions(emitter, center);
    }

    @Test
    void concurrentFirstEditsCreateOneOverrideAndReturn409WithoutLosingWinner() {
        var base = template("base", "default", "Base");
        base.getMetadata().setVersion(7L);
        stored.add(base);
        var winner = new AtomicReference<NotificationTemplate>();
        var ready = bothWritesReady();
        when(client.create(any(NotificationTemplate.class))).thenAnswer(invocation -> {
            NotificationTemplate candidate = invocation.getArgument(0);
            return ready.then(Mono.fromSupplier(() -> {
                candidate.getMetadata().setCreationTimestamp(nextCreationTimestamp());
                if (!winner.compareAndSet(null, candidate)) {
                    throw new OptimisticLockingFailureException("Override already created");
                }
                stored.add(candidate);
                return candidate;
            }));
        });
        var competing = new MailTemplateServiceImpl(client, emitter, center,
            new NotificationTemplateValidator(), localeProvider);
        assertConcurrentConflict(service.updateMailTemplate(REASON, patchTitle("First")),
            competing.updateMailTemplate(REASON, patchTitle("Second")));
        var saved = winner.get();
        assertNotNull(saved);
        assertEquals(List.of(base, saved), stored);
        assertEquals("template-one-" + REASON, saved.getMetadata().getName());
        assertTrue(List.of("First", "Second").contains(saved.getSpec().getTemplate().getTitle()));
        assertTrue(saved.getMetadata().getCreationTimestamp().isAfter(base.getMetadata().getCreationTimestamp()));
        assertEquals("Base", base.getSpec().getTemplate().getTitle());
        assertEquals(7L, base.getMetadata().getVersion());
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(saved, detail.getTemplate());
        assertTrue(detail.isCustomized());
        verify(client, times(2)).create(any(NotificationTemplate.class));
        verify(client, never()).update(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void concurrentEditsWithSameVersionUpdateOnceAndPreserveWinnerOn409() {
        var base = template("base", "default", "Base");
        var custom = template("template-one-" + REASON, "en", "Custom");
        custom.getMetadata().setVersion(8L);
        stored.addAll(List.of(base, custom));
        var version = new AtomicLong(8L);
        var ready = bothWritesReady();
        when(client.update(any(NotificationTemplate.class))).thenAnswer(invocation -> {
            NotificationTemplate candidate = invocation.getArgument(0);
            long expectedVersion = candidate.getMetadata().getVersion();
            return ready.then(Mono.fromSupplier(() -> {
                if (!version.compareAndSet(expectedVersion, expectedVersion + 1)) {
                    throw new OptimisticLockingFailureException("Stale template version");
                }
                var metadata = new Metadata();
                metadata.setName(candidate.getMetadata().getName());
                metadata.setCreationTimestamp(candidate.getMetadata().getCreationTimestamp());
                metadata.setVersion(expectedVersion + 1);
                candidate.setMetadata(metadata);
                stored.remove(custom);
                stored.add(candidate);
                return candidate;
            }));
        });
        var competing = new MailTemplateServiceImpl(client, emitter, center,
            new NotificationTemplateValidator(), localeProvider);
        assertConcurrentConflict(service.updateMailTemplate(REASON, patchTitle("First")),
            competing.updateMailTemplate(REASON, patchTitle("Second")));
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        var saved = detail.getTemplate();
        assertTrue(detail.isCustomized());
        assertEquals(List.of(base, saved), stored);
        assertEquals(9L, saved.getMetadata().getVersion());
        assertTrue(List.of("First", "Second").contains(saved.getSpec().getTemplate().getTitle()));
        assertEquals(custom.getMetadata().getCreationTimestamp(), saved.getMetadata().getCreationTimestamp());
        assertEquals("Raw body", saved.getSpec().getTemplate().getRawBody());
        assertEquals("en", saved.getSpec().getReasonSelector().getLanguage());
        assertEquals("Custom", custom.getSpec().getTemplate().getTitle());
        assertEquals(8L, custom.getMetadata().getVersion());
        assertEquals("Base", base.getSpec().getTemplate().getTitle());
        verify(client, times(2)).update(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void concurrentRestoresDeleteOnceAndPreserveMarkedBaseWhenOtherDeleteReturns409() {
        var base = template("base", "default", "Base");
        base.getMetadata().setAnnotations(Map.of(
            NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true"));
        var custom = template("template-one-" + REASON, "en", "Custom");
        custom.getMetadata().setVersion(8L);
        stored.addAll(List.of(base, custom));
        var current = new AtomicReference<>(custom);
        var ready = bothWritesReady();
        when(client.delete(any(NotificationTemplate.class))).thenAnswer(invocation -> {
            NotificationTemplate candidate = invocation.getArgument(0);
            return ready.then(Mono.fromSupplier(() -> {
                if (!current.compareAndSet(candidate, null)) {
                    throw new OptimisticLockingFailureException("Template already deleted");
                }
                stored.remove(candidate);
                return candidate;
            }));
        });
        var competing = new MailTemplateServiceImpl(client, emitter, center,
            new NotificationTemplateValidator(), localeProvider);
        assertConcurrentConflict(service.restoreMailTemplate(REASON),
            competing.restoreMailTemplate(REASON));
        assertNull(current.get());
        assertEquals(List.of(base), stored);
        assertEquals("true", base.getMetadata().getAnnotations()
            .get(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION));
        assertEquals("Base", base.getSpec().getTemplate().getTitle());
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(base, detail.getTemplate());
        assertFalse(detail.isCustomized());
        verify(client, times(2)).delete(custom);
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).update(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void terminatingOverrideReturnsConflictWithoutCreatingOrUpdating() {
        var base = template("base", "default", "Base");
        var terminating = template("template-one-" + REASON, "default", "Old");
        var deletedAt = Instant.parse("2026-01-02T00:00:00Z");
        terminating.getMetadata().setDeletionTimestamp(deletedAt);
        stored.addAll(List.of(base, terminating));
        assertStatus(HttpStatus.CONFLICT, service.updateMailTemplate(REASON, patchTitle("New")));
        assertEquals(List.of(base, terminating), stored);
        assertEquals("Old", terminating.getSpec().getTemplate().getTitle());
        assertEquals(deletedAt, terminating.getMetadata().getDeletionTimestamp());
        assertSame(base, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        assertNoWrites();
        verifyNoInteractions(emitter, center);
    }

    @Test
    void inactiveOverrideInAnotherLanguageReturnsConflictAndPreservesBothResources() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.ENGLISH));
        var base = template("base", "en", "Base");
        var inactive = template("template-one-" + REASON, "zh", "Inactive custom");
        inactive.getMetadata().setVersion(9L);
        var createdAt = inactive.getMetadata().getCreationTimestamp();
        stored.addAll(List.of(base, inactive));
        var before = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(base, before.getTemplate());
        assertFalse(before.isCustomized());
        service.validateMailTemplate(REASON, patchTitle("Draft")).block(TIMEOUT);
        assertStatus(HttpStatus.CONFLICT, service.updateMailTemplate(REASON, patchTitle("New")));
        assertEquals(List.of(base, inactive), stored);
        assertEquals("Base", base.getSpec().getTemplate().getTitle());
        assertEquals("Inactive custom", inactive.getSpec().getTemplate().getTitle());
        assertEquals("zh", inactive.getSpec().getReasonSelector().getLanguage());
        assertEquals("<p>Body</p>", inactive.getSpec().getTemplate().getHtmlBody());
        assertEquals("Raw body", inactive.getSpec().getTemplate().getRawBody());
        assertEquals(9L, inactive.getMetadata().getVersion());
        assertEquals(createdAt, inactive.getMetadata().getCreationTimestamp());
        assertNull(inactive.getMetadata().getDeletionTimestamp());
        var after = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(base, after.getTemplate());
        assertFalse(after.isCustomized());
        assertEquals(List.of(base, inactive), after.getTemplates());
        assertNoWrites();
        verifyNoInteractions(emitter, center);
    }

    @Test
    void restoreCancelsPendingMarksBaseAndDeletesOnlyOverrideIdempotently() {
        var base = template("base", "default", "Base");
        base.getMetadata().setVersion(7L);
        var originalAnnotations = Map.of(
            NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION, "pending snapshot",
            "keep", "value");
        base.getMetadata().setAnnotations(originalAnnotations);
        var custom = template("template-one-" + REASON, "default", "Custom");
        stored.addAll(List.of(base, custom));
        service.restoreMailTemplate(REASON).block(TIMEOUT);
        var updated = ArgumentCaptor.forClass(NotificationTemplate.class);
        var writes = inOrder(client);
        writes.verify(client).update(updated.capture());
        writes.verify(client).delete(custom);
        var restored = updated.getValue();
        assertNotSame(base, restored);
        assertNotSame(base.getMetadata(), restored.getMetadata());
        assertEquals(base.getMetadata().getName(), restored.getMetadata().getName());
        assertEquals(7L, restored.getMetadata().getVersion());
        assertEquals(base.getMetadata().getCreationTimestamp(), restored.getMetadata().getCreationTimestamp());
        assertEquals(Map.of(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true",
            "keep", "value"), restored.getMetadata().getAnnotations());
        assertEquals(originalAnnotations, base.getMetadata().getAnnotations());
        assertEquals("Base", restored.getSpec().getTemplate().getTitle());
        assertEquals(List.of(restored), stored);
        service.restoreMailTemplate(REASON).block(TIMEOUT);
        assertEquals(List.of(restored), stored);
        assertEquals("true", restored.getMetadata().getAnnotations()
            .get(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION));
        verify(client, times(1)).update(any(NotificationTemplate.class));
        verify(client, times(1)).delete(custom);
        verify(client, never()).create(any(NotificationTemplate.class));
        assertSame(restored, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        verifyNoInteractions(emitter, center);
    }

    @Test
    void restoreCancelsPendingOnEveryActiveBaseEvenWithoutCustom() {
        var first = template("first", "en", "First");
        var second = template("second", "zh", "Second");
        var pending = Map.of(NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION, "snapshot");
        first.getMetadata().setAnnotations(pending);
        second.getMetadata().setAnnotations(pending);
        var deleting = template("deleting", "default", "Deleting");
        deleting.getMetadata().setAnnotations(pending);
        deleting.getMetadata().setDeletionTimestamp(Instant.now());
        var foreign = template("foreign", "default", "Foreign");
        foreign.getMetadata().setAnnotations(pending);
        foreign.getSpec().getReasonSelector().setReasonType("other");
        var prefixed = template("template-one-another", "default", "Another override");
        prefixed.getMetadata().setAnnotations(pending);
        stored.addAll(List.of(first, deleting, second, foreign, prefixed));
        service.restoreMailTemplate(REASON).block(TIMEOUT);
        var updates = ArgumentCaptor.forClass(NotificationTemplate.class);
        verify(client, times(2)).update(updates.capture());
        assertEquals(List.of("first", "second"), updates.getAllValues().stream()
            .map(value -> value.getMetadata().getName()).toList());
        for (var updated : updates.getAllValues()) {
            assertEquals(Map.of(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true"),
                updated.getMetadata().getAnnotations());
            assertTrue(stored.contains(updated));
        }
        assertEquals(pending, first.getMetadata().getAnnotations());
        assertEquals(pending, second.getMetadata().getAnnotations());
        assertEquals(pending, deleting.getMetadata().getAnnotations());
        assertEquals(pending, foreign.getMetadata().getAnnotations());
        assertEquals(pending, prefixed.getMetadata().getAnnotations());
        assertTrue(stored.containsAll(List.of(deleting, foreign, prefixed)));
        service.restoreMailTemplate(REASON).block(TIMEOUT);
        verify(client, times(2)).update(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void restoreKeepsMarkerAndCancelledPendingWhenDeletingCustomConflicts() {
        var base = template("base", "default", "Base");
        base.getMetadata().setAnnotations(Map.of(
            NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION, "snapshot"));
        var custom = template("template-one-" + REASON, "default", "Custom");
        stored.addAll(List.of(base, custom));
        when(client.delete(custom))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("delete conflict")));
        assertStatus(HttpStatus.CONFLICT, service.restoreMailTemplate(REASON));
        var updated = ArgumentCaptor.forClass(NotificationTemplate.class);
        var writes = inOrder(client);
        writes.verify(client).update(updated.capture());
        writes.verify(client).delete(custom);
        var markedBase = updated.getValue();
        assertEquals(Map.of(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true"),
            markedBase.getMetadata().getAnnotations());
        assertEquals(List.of(custom, markedBase), stored);
        assertSame(custom, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        assertEquals("Custom", custom.getSpec().getTemplate().getTitle());
        verify(client, never()).create(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void restorePreservesPendingAndCustomWhenSavingBaseMarkerConflicts() {
        var base = template("base", "default", "Base");
        var annotations = Map.of(NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION, "snapshot",
            "keep", "value");
        base.getMetadata().setAnnotations(annotations);
        base.getMetadata().setVersion(7L);
        var custom = template("template-one-" + REASON, "default", "Custom");
        stored.addAll(List.of(base, custom));
        when(client.update(any(NotificationTemplate.class)))
            .thenReturn(Mono.error(new OptimisticLockingFailureException("base marker conflict")));
        assertStatus(HttpStatus.CONFLICT, service.restoreMailTemplate(REASON));
        var updated = ArgumentCaptor.forClass(NotificationTemplate.class);
        verify(client).update(updated.capture());
        assertNotSame(base, updated.getValue());
        assertNotSame(base.getMetadata(), updated.getValue().getMetadata());
        assertEquals(Map.of(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true",
            "keep", "value"), updated.getValue().getMetadata().getAnnotations());
        assertEquals(annotations, base.getMetadata().getAnnotations());
        assertEquals(7L, base.getMetadata().getVersion());
        assertEquals(List.of(base, custom), stored);
        assertSame(custom, service.getMailTemplate(REASON).block(TIMEOUT).getTemplate());
        assertEquals("Custom", custom.getSpec().getTemplate().getTitle());
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void firstCreateAfterRestoreClearsAllActiveBaseMarkersBeforeSavingCustom() {
        var base = template("base", "en", "Base");
        var localized = template("localized", "zh", "Localized");
        var annotations = Map.of(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true",
            "keep", "value");
        base.getMetadata().setAnnotations(annotations);
        localized.getMetadata().setAnnotations(annotations);
        stored.addAll(List.of(base, localized));
        var result = service.updateMailTemplate(REASON, patchTitle("New custom")).block(TIMEOUT);
        var updated = ArgumentCaptor.forClass(NotificationTemplate.class);
        var created = ArgumentCaptor.forClass(NotificationTemplate.class);
        var writes = inOrder(client);
        writes.verify(client, times(2)).update(updated.capture());
        writes.verify(client).create(created.capture());
        assertEquals(List.of("base", "localized"), updated.getAllValues().stream()
            .map(value -> value.getMetadata().getName()).toList());
        for (var cleared : updated.getAllValues()) {
            assertEquals(Map.of("keep", "value"), cleared.getMetadata().getAnnotations());
        }
        assertEquals(annotations, base.getMetadata().getAnnotations());
        assertEquals(annotations, localized.getMetadata().getAnnotations());
        var custom = created.getValue();
        assertNull(custom.getMetadata().getAnnotations());
        assertSame(custom, result.getTemplate());
        assertTrue(result.isCustomized());
        assertEquals("New custom", custom.getSpec().getTemplate().getTitle());
        assertEquals("en", custom.getSpec().getReasonSelector().getLanguage());
        assertTrue(custom.getMetadata().getCreationTimestamp()
            .isAfter(localized.getMetadata().getCreationTimestamp()));
        assertEquals(List.of(updated.getAllValues().get(0), updated.getAllValues().get(1), custom), stored);
        assertEquals(stored, result.getTemplates());
        verify(client, never()).delete(any(NotificationTemplate.class));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void restoreDoesNotDeleteTerminatingOverrideAgain() {
        var custom = template("template-one-" + REASON, "default", "Custom");
        custom.getMetadata().setDeletionTimestamp(Instant.now());
        stored.add(custom);
        service.restoreMailTemplate(REASON).block(TIMEOUT);
        service.restoreMailTemplate(REASON).block(TIMEOUT);
        verify(client, never()).delete(any(NotificationTemplate.class));
    }

    @Test
    void editAndValidateUseLocaleSelectedTemplateAndDoNotWriteOrSendOnInvalidBody() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.SIMPLIFIED_CHINESE));
        var selected = template("country", "zh_CN", "Country");
        var oversizedBody = "x".repeat(NotificationTemplateValidator.MAX_BODY_LENGTH + 1);
        selected.getSpec().getTemplate().setRawBody(oversizedBody);
        var custom = template("template-one-" + REASON, "zh", "Newer custom");
        var fallback = template("base", "default", "Newest default");
        stored.addAll(List.of(custom, fallback, selected));
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(selected, detail.getTemplate());
        assertFalse(detail.isCustomized());
        assertStatus(HttpStatus.BAD_REQUEST, service.validateMailTemplate(REASON, patchTitle("New")));
        assertStatus(HttpStatus.BAD_REQUEST, service.validateMailTemplate(REASON, new MailTemplatePatch()));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON, patchTitle("New")));
        when(client.fetch(User.class, "reader")).thenReturn(Mono.just(user("reader@example.com")));
        assertStatus(HttpStatus.BAD_REQUEST, authenticated(service.verifyMailTemplatSend(REASON)));
        assertStatus(HttpStatus.BAD_REQUEST, authenticated(service.verifyMailTemplatSend(reason)));
        assertEquals(oversizedBody, selected.getSpec().getTemplate().getRawBody());
        assertEquals("Country", selected.getSpec().getTemplate().getTitle());
        assertEquals(List.of(custom, fallback, selected), stored);
        assertNoWrites();
        verifyNoInteractions(emitter, center);
    }

    @Test
    void validDraftIsValidatedWithoutMutatingStoredContentOrSending() {
        var base = template("base", "default", "Base");
        stored.add(base);
        service.validateMailTemplate(REASON, patchTitle("Draft")).block(TIMEOUT);
        service.validateMailTemplate(REASON, new MailTemplatePatch()).block(TIMEOUT);
        assertEquals("Base", base.getSpec().getTemplate().getTitle());
        assertNoWrites();
        verifyNoInteractions(emitter, center);
    }

    @Test
    void invalidInputsAreRejectedBeforeWrites() {
        stored.add(template("base", "default", "Base"));
        assertStatus(HttpStatus.BAD_REQUEST, service.getMailTemplate(" "));
        assertStatus(HttpStatus.BAD_REQUEST, service.listMailTemplates(0, 20));
        assertStatus(HttpStatus.BAD_REQUEST, service.listMailTemplates(1, 101));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON, null));
        assertStatus(HttpStatus.BAD_REQUEST, service.validateMailTemplate(REASON, null));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON, new MailTemplatePatch()));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON, patchTitle("  ")));
        var patch = new MailTemplatePatch();
        patch.setLanguage(" ");
        assertStatus(HttpStatus.BAD_REQUEST, service.validateMailTemplate(REASON, patch));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON,
            patchTitle("x".repeat(NotificationTemplateValidator.MAX_TITLE_LENGTH + 1))));
        assertNoWrites();
    }

    @Test
    void malformedThymeleafIsRejectedBeforeSaving() {
        stored.add(template("base", "default", "Base"));
        var patch = new MailTemplatePatch();
        patch.setHtmlBody("<p th:text=\"${missing.field}\">Body</p>");
        assertStatus(HttpStatus.BAD_REQUEST, service.validateMailTemplate(REASON, patch));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON, patch));
        assertNoWrites();
    }

    @Test
    void missingOrDeletingReasonAndMissingTemplateReturnNotFound() {
        assertStatus(HttpStatus.NOT_FOUND, service.getMailTemplate(REASON));
        when(client.fetch(ReasonType.class, REASON)).thenReturn(Mono.empty());
        assertStatus(HttpStatus.NOT_FOUND, service.getMailTemplate(REASON));
        assertStatus(HttpStatus.NOT_FOUND, service.restoreMailTemplate(REASON));
        when(client.fetch(ReasonType.class, REASON)).thenReturn(Mono.just(reason));
        reason.getMetadata().setDeletionTimestamp(Instant.now());
        assertStatus(HttpStatus.NOT_FOUND, service.updateMailTemplate(REASON, patchTitle("New")));
        assertNoWrites();
    }

    @Test
    void listUsesSameSelectionAndPreservesPageMetadata() {
        var custom = template("template-one-" + REASON, "en", "Custom");
        stored.addAll(List.of(template("base", "default", "Base"), custom));
        when(client.listBy(eq(ReasonType.class), any(ListOptions.class), any(PageRequest.class)))
            .thenReturn(Mono.just(new ListResult<>(2, 20, 23, List.of(reason))));
        var page = service.listMailTemplates(2, 20).block(TIMEOUT);
        assertEquals(2, page.getPage());
        assertEquals(20, page.getSize());
        assertEquals(23, page.getTotal());
        assertSame(custom, page.getItems().getFirst().getTemplate());
        assertTrue(page.getItems().getFirst().isCustomized());
    }

    @Test
    void verifyFailsForMissingSecurityContextOrMissingCurrentUser() {
        assertStatus(HttpStatus.UNAUTHORIZED, service.verifyMailTemplatSend(REASON));
        var authentication = UsernamePasswordAuthenticationToken.authenticated("missing", "", List.of());
        when(client.fetch(User.class, "missing")).thenReturn(Mono.empty());
        assertStatus(HttpStatus.UNAUTHORIZED, service.verifyMailTemplatSend(reason)
            .contextWrite(ReactiveSecurityContextHolder.withAuthentication(authentication)));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void verifyFailsWhenCurrentUserEmailIsMissing() {
        var user = user("");
        when(client.fetch(User.class, "reader")).thenReturn(Mono.just(user));
        assertStatus(HttpStatus.BAD_REQUEST, authenticated(service.verifyMailTemplatSend(REASON)));
        verifyNoInteractions(emitter, center);
    }

    @Test
    void verifyValidatesSameCustomizedTemplateBeforeAnyNotificationSideEffect() {
        when(localeProvider.currentLocale()).thenReturn(Mono.just(Locale.SIMPLIFIED_CHINESE));
        var custom = template("template-one-" + REASON, "zh_CN", "Custom");
        custom.getSpec().getTemplate().setHtmlBody(
            "x".repeat(NotificationTemplateValidator.MAX_BODY_LENGTH + 1));
        var base = template("base", "default", "Newer base");
        stored.addAll(List.of(base, custom));
        var detail = service.getMailTemplate(REASON).block(TIMEOUT);
        assertSame(custom, detail.getTemplate());
        assertTrue(detail.isCustomized());
        when(client.fetch(User.class, "reader")).thenReturn(Mono.just(user("reader@example.com")));
        assertStatus(HttpStatus.BAD_REQUEST, authenticated(service.verifyMailTemplatSend(REASON)));
        assertStatus(HttpStatus.BAD_REQUEST, authenticated(service.verifyMailTemplatSend(reason)));
        assertStatus(HttpStatus.BAD_REQUEST, service.validateMailTemplate(REASON, new MailTemplatePatch()));
        assertStatus(HttpStatus.BAD_REQUEST, service.updateMailTemplate(REASON, patchTitle("New")));
        assertEquals("Custom", custom.getSpec().getTemplate().getTitle());
        assertEquals(List.of(base, custom), stored);
        assertNoWrites();
        verifyNoInteractions(emitter, center);
    }

    @Test
    void systemPropertiesHaveStableNamesAndImmutableCollection() {
        var properties = service.listSystemProperties();
        assertEquals(List.of("site.title", "site.subtitle", "site.logo", "site.url",
            "subscriber.displayName", "subscriber.id", "unsubscribeUrl"),
            properties.stream().map(item -> item.name()).toList());
        assertThrows(UnsupportedOperationException.class, () -> properties.clear());
    }

    private void assertNoWrites() {
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).update(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
    }

    private static Mono<Void> bothWritesReady() {
        var arrivals = new AtomicInteger();
        var ready = Sinks.<Void>one();
        // Both operations must read the old storage state before either write can commit.
        return Mono.defer(() -> {
            if (arrivals.incrementAndGet() == 2) {
                ready.tryEmitEmpty();
            }
            return ready.asMono();
        });
    }

    private static void assertConcurrentConflict(Mono<?> first, Mono<?> second) {
        var outcomes = Mono.zip(first.materialize(), second.materialize()).block(TIMEOUT);
        assertNotNull(outcomes);
        var signals = List.of(outcomes.getT1(), outcomes.getT2());
        var failures = signals.stream().filter(signal -> signal.isOnError()).toList();
        assertEquals(1, failures.size());
        assertEquals(1L, signals.stream().filter(signal -> !signal.isOnError()).count());
        var error = assertInstanceOf(ResponseStatusException.class, failures.getFirst().getThrowable());
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertInstanceOf(OptimisticLockingFailureException.class, error.getCause());
    }

    private static void assertStatus(HttpStatus expected, Mono<?> action) {
        var error = assertThrows(ResponseStatusException.class, () -> action.block(TIMEOUT));
        assertEquals(expected, error.getStatusCode());
    }

    private static Mono<Void> authenticated(Mono<Void> action) {
        return action.contextWrite(ReactiveSecurityContextHolder.withAuthentication(
            UsernamePasswordAuthenticationToken.authenticated("reader", "", List.of())));
    }

    private static User user(String email) {
        var user = new User();
        var metadata = new Metadata();
        metadata.setName("reader");
        user.setMetadata(metadata);
        var spec = new User.UserSpec();
        spec.setEmail(email);
        user.setSpec(spec);
        return user;
    }

    private static MailTemplatePatch patchTitle(String title) {
        var patch = new MailTemplatePatch();
        patch.setTitle(title);
        return patch;
    }

    private NotificationTemplate template(String name, String language, String title) {
        var template = new NotificationTemplate();
        var metadata = new Metadata();
        metadata.setName(name);
        metadata.setCreationTimestamp(nextCreationTimestamp());
        template.setMetadata(metadata);
        var selector = new NotificationTemplate.ReasonSelector();
        selector.setReasonType(REASON);
        selector.setLanguage(language);
        var content = new NotificationTemplate.Template();
        content.setTitle(title);
        content.setHtmlBody("<p>Body</p>");
        content.setRawBody("Raw body");
        var spec = new NotificationTemplate.Spec();
        spec.setReasonSelector(selector);
        spec.setTemplate(content);
        template.setSpec(spec);
        return template;
    }

    private Instant nextCreationTimestamp() {
        return Instant.parse("2026-01-01T00:00:00Z").plusSeconds(creationClock.incrementAndGet());
    }
}

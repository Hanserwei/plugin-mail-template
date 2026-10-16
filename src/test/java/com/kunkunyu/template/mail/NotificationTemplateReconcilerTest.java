package com.kunkunyu.template.mail;

import static com.kunkunyu.template.mail.NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION;
import static com.kunkunyu.template.mail.NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ExtensionClient;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.controller.Reconciler;
import tools.jackson.databind.json.JsonMapper;

class NotificationTemplateReconcilerTest {

    private static final String BASE_NAME = "base-comment-template";
    private static final String REASON_TYPE = "NewCommentOnPost";
    private static final String OVERRIDE_NAME = NotificationTemplateReconciler.PREFIX + REASON_TYPE;
    private static final Instant BASE_CREATED_AT = Instant.parse("2024-02-01T00:00:00Z");
    private static final Instant OVERRIDE_CREATED_AT = Instant.parse("2024-01-01T00:00:00Z");
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().findAndAddModules().build();

    private ExtensionClient client;
    private Map<String, NotificationTemplate> stored;
    private NotificationTemplate base;
    private NotificationTemplate override;

    @BeforeEach
    void setUp() {
        client = mock(ExtensionClient.class);
        stored = new HashMap<>();
        base = template(BASE_NAME, BASE_CREATED_AT, "base", "default");
        override = template(OVERRIDE_NAME, OVERRIDE_CREATED_AT, "override", "zh-CN");
        stored.put(BASE_NAME, base);
        stored.put(OVERRIDE_NAME, override);
        when(client.fetch(eq(NotificationTemplate.class), anyString()))
            .thenAnswer(invocation -> Optional.ofNullable(stored.get(invocation.getArgument(1))));
        when(client.list(eq(NotificationTemplate.class), any(), any())).thenAnswer(invocation -> {
            Predicate<NotificationTemplate> predicate = invocation.getArgument(1);
            Comparator<NotificationTemplate> comparator = invocation.getArgument(2);
            return stored.values().stream().filter(predicate).sorted(comparator).toList();
        });
        allowUpdates();
        allowCreation();
        // Model asynchronous deletion: the resource remains until the test removes it.
        doAnswer(invocation -> {
            NotificationTemplate deleted = invocation.getArgument(0);
            deleted.getMetadata().setDeletionTimestamp(Instant.now());
            return null;
        }).when(client).delete(any(NotificationTemplate.class));
    }

    @Test
    void persistsCompleteOverrideBeforeDeletionWithoutMutatingBase() {
        assertRequeue(reconcile());

        var savedBase = stored.get(BASE_NAME);
        assertNotSame(base, savedBase);
        assertNotSame(base.getMetadata(), savedBase.getMetadata());
        assertNotSame(base.getSpec(), savedBase.getSpec());
        assertNotSame(base.getSpec().getTemplate(), savedBase.getSpec().getTemplate());
        assertNotSame(base.getSpec().getReasonSelector(), savedBase.getSpec().getReasonSelector());
        assertFalse(base.getMetadata().getAnnotations().containsKey(PENDING_OVERRIDE_ANNOTATION));
        assertEquals(base.getSpec(), savedBase.getSpec());
        assertEquals(override, snapshot());
        assertEquals("override title", snapshot().getSpec().getTemplate().getTitle());
        assertEquals("<p>override</p>", snapshot().getSpec().getTemplate().getHtmlBody());
        assertEquals("override raw\n${subscriber.name}", snapshot().getSpec().getTemplate().getRawBody());
        assertEquals("zh-CN", snapshot().getSpec().getReasonSelector().getLanguage());
        verify(client, never()).delete(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, times(2)).fetch(NotificationTemplate.class, BASE_NAME);
        verify(client).fetch(NotificationTemplate.class, OVERRIDE_NAME);
    }

    @Test
    void doesNotDeleteWhenSnapshotCannotBePersisted() {
        var failure = new IllegalStateException("snapshot update failed");
        doThrow(failure).when(client).update(any(NotificationTemplate.class));

        assertSame(failure, assertThrows(IllegalStateException.class, this::reconcile));

        assertSame(base, stored.get(BASE_NAME));
        assertFalse(base.getMetadata().getAnnotations().containsKey(PENDING_OVERRIDE_ANNOTATION));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
    }

    @Test
    void checksDeletionOncePerReconcileAndKeepsRetryingBeyondOldPollingLimit() {
        assertRequeue(reconcile());
        var pending = pending();
        clearInvocations(client);

        assertRequeue(reconcile());
        assertNotNull(override.getMetadata().getDeletionTimestamp());
        for (int i = 0; i < 7; i++) {
            assertRequeue(reconcile());
            assertEquals(pending, pending());
        }

        verify(client, times(9)).fetch(NotificationTemplate.class, BASE_NAME);
        verify(client, times(9)).fetch(NotificationTemplate.class, OVERRIDE_NAME);
        verify(client, times(1)).delete(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).update(any(NotificationTemplate.class));
    }

    @Test
    void restoresAllContentAcrossReconcilerInstancesWithIndependentNestedObjects() {
        finishDeletion();
        var baseWithPending = stored.get(BASE_NAME);
        var pending = pending();

        assertRequeue(reconcile());

        var restored = stored.get(OVERRIDE_NAME);
        assertNotSame(override, restored);
        assertNotSame(override.getMetadata(), restored.getMetadata());
        assertNotSame(override.getSpec(), restored.getSpec());
        assertNotSame(override.getSpec().getTemplate(), restored.getSpec().getTemplate());
        assertNotSame(override.getSpec().getReasonSelector(), restored.getSpec().getReasonSelector());
        assertNotSame(override.getMetadata().getAnnotations(), restored.getMetadata().getAnnotations());
        assertNotSame(override.getMetadata().getLabels(), restored.getMetadata().getLabels());
        assertNotSame(override.getMetadata().getFinalizers(), restored.getMetadata().getFinalizers());
        assertNotSame(baseWithPending.getSpec(), restored.getSpec());
        assertEquals(override.getSpec(), restored.getSpec());
        assertEquals(override.getMetadata().getAnnotations(), restored.getMetadata().getAnnotations());
        assertEquals(override.getMetadata().getLabels(), restored.getMetadata().getLabels());
        assertEquals(override.getMetadata().getFinalizers(), restored.getMetadata().getFinalizers());
        assertTrue(restored.getMetadata().getCreationTimestamp().isAfter(BASE_CREATED_AT));
        assertEquals(pending, pending());

        restored.getSpec().getTemplate().setTitle("edited title");
        restored.getSpec().getTemplate().setHtmlBody("edited html");
        restored.getSpec().getTemplate().setRawBody("edited raw");
        restored.getSpec().getReasonSelector().setLanguage("fr-FR");
        restored.getMetadata().getAnnotations().put("keep", "edited annotation");
        restored.getMetadata().getLabels().put("owner", "edited owner");
        restored.getMetadata().getFinalizers().clear();
        assertEquals("override title", override.getSpec().getTemplate().getTitle());
        assertEquals("<p>override</p>", override.getSpec().getTemplate().getHtmlBody());
        assertEquals("override raw\n${subscriber.name}", override.getSpec().getTemplate().getRawBody());
        assertEquals("zh-CN", override.getSpec().getReasonSelector().getLanguage());
        assertEquals("override annotation", override.getMetadata().getAnnotations().get("keep"));
        assertEquals("override", override.getMetadata().getLabels().get("owner"));
        assertEquals(Set.of("example.test/retain"), override.getMetadata().getFinalizers());
        assertEquals("base title", baseWithPending.getSpec().getTemplate().getTitle());
        assertEquals("default", baseWithPending.getSpec().getReasonSelector().getLanguage());

        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
        assertNull(pending());
        assertEquals("base annotation", stored.get(BASE_NAME).getMetadata().getAnnotations().get("keep"));
        assertEquals(pending, baseWithPending.getMetadata().getAnnotations().get(PENDING_OVERRIDE_ANNOTATION));
        assertEquals(base.getSpec(), stored.get(BASE_NAME).getSpec());
        verify(client, times(1)).create(any(NotificationTemplate.class));
    }

    @Test
    void retainsSnapshotWhenDeleteFails() {
        assertRequeue(reconcile());
        var pending = pending();
        var failure = new IllegalStateException("delete failed");
        doThrow(failure).when(client).delete(any(NotificationTemplate.class));

        assertSame(failure, assertThrows(IllegalStateException.class, this::reconcile));

        assertSame(override, stored.get(OVERRIDE_NAME));
        assertEquals(pending, pending());
        verify(client, never()).create(any(NotificationTemplate.class));
    }

    @Test
    void retriesCreationFromDurableSnapshotAfterCreateFailure() {
        finishDeletion();
        var pending = pending();
        var failure = new IllegalStateException("create failed");
        doThrow(failure).when(client).create(any(NotificationTemplate.class));

        assertSame(failure, assertThrows(IllegalStateException.class, this::reconcile));
        assertFalse(stored.containsKey(OVERRIDE_NAME));
        assertEquals(pending, pending());

        allowCreation();
        assertRequeue(reconcile());
        assertEquals(override.getSpec(), stored.get(OVERRIDE_NAME).getSpec());
        assertEquals(pending, pending());
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
        assertNull(pending());
    }

    @Test
    void retriesCleanupWithoutRecreatingAnAlreadyRestoredOverride() {
        finishDeletion();
        assertRequeue(reconcile());
        var pending = pending();
        var restored = stored.get(OVERRIDE_NAME);
        var failure = new IllegalStateException("cleanup failed");
        doThrow(failure).when(client).update(any(NotificationTemplate.class));

        assertSame(failure, assertThrows(IllegalStateException.class, this::reconcile));
        assertEquals(pending, pending());
        assertSame(restored, stored.get(OVERRIDE_NAME));

        allowUpdates();
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
        assertNull(pending());
        verify(client, times(1)).create(any(NotificationTemplate.class));
        verify(client, times(1)).delete(any(NotificationTemplate.class));
    }

    @Test
    void refreshesSnapshotBeforeDeletingAnOverrideEditedBetweenReconciles() {
        assertRequeue(reconcile());
        override.getSpec().getTemplate().setTitle("latest title");
        override.getSpec().getTemplate().setHtmlBody(null);
        override.getSpec().getTemplate().setRawBody("latest raw");
        override.getSpec().getReasonSelector().setLanguage("en-US");
        override.getMetadata().getAnnotations().put("keep", "latest annotation");

        assertRequeue(reconcile());
        assertEquals(override, snapshot());
        verify(client, never()).delete(any(NotificationTemplate.class));

        assertRequeue(reconcile());
        stored.remove(OVERRIDE_NAME);
        assertRequeue(reconcile());
        assertEquals(override.getSpec(), stored.get(OVERRIDE_NAME).getSpec());
        assertEquals("latest annotation", stored.get(OVERRIDE_NAME).getMetadata().getAnnotations().get("keep"));
        assertNull(stored.get(OVERRIDE_NAME).getSpec().getTemplate().getHtmlBody());
    }

    @Test
    void waitsWithoutCreatingUntilClockIsLaterThanBase() {
        base.getMetadata().setCreationTimestamp(Instant.now().plusSeconds(3600));
        finishDeletion();
        var pending = pending();

        assertRequeue(reconcile());

        assertEquals(pending, pending());
        verify(client, never()).create(any(NotificationTemplate.class));
    }

    @Test
    void doesNotFinishUntilRestoredCreationTimestampIsStrictlyLaterThanBase() {
        finishDeletion();
        doAnswer(invocation -> {
            NotificationTemplate created = invocation.getArgument(0);
            created.getMetadata().setCreationTimestamp(BASE_CREATED_AT);
            stored.put(OVERRIDE_NAME, created);
            return null;
        }).when(client).create(any(NotificationTemplate.class));
        assertRequeue(reconcile());

        assertRequeue(reconcile());
        assertNotNull(pending());
        assertRequeue(reconcile());
        stored.remove(OVERRIDE_NAME);
        allowCreation();
        assertRequeue(reconcile());
        assertTrue(stored.get(OVERRIDE_NAME).getMetadata().getCreationTimestamp().isAfter(BASE_CREATED_AT));
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
        assertNull(pending());
    }

    @Test
    void supportsBaseWithoutAnnotationsAndPreservesNullOverrideFields() {
        base.getMetadata().setAnnotations(null);
        override.getSpec().getTemplate().setHtmlBody(null);
        override.getSpec().getTemplate().setRawBody(null);
        finishDeletion();

        assertRequeue(reconcile());

        assertNull(base.getMetadata().getAnnotations());
        assertNull(stored.get(OVERRIDE_NAME).getSpec().getTemplate().getHtmlBody());
        assertNull(stored.get(OVERRIDE_NAME).getSpec().getTemplate().getRawBody());
        assertEquals("zh-CN", stored.get(OVERRIDE_NAME).getSpec().getReasonSelector().getLanguage());
    }

    @Test
    void doesNotCreateOverrideWithoutExistingOverrideOrPendingSnapshot() {
        stored.remove(OVERRIDE_NAME);

        assertEquals(Reconciler.Result.doNotRetry(), reconcile());

        verifyNoMutations();
    }

    @Test
    void leavesNewerOverrideUntouched() {
        override.getMetadata().setCreationTimestamp(BASE_CREATED_AT.plusSeconds(1));

        assertEquals(Reconciler.Result.doNotRetry(), reconcile());

        verifyNoMutations();
    }

    @Test
    void ignoresCustomTemplatesMissingResourcesAndDeletedBases() {
        var reconciler = new NotificationTemplateReconciler(client);
        assertEquals(Reconciler.Result.doNotRetry(),
            reconciler.reconcile(new Reconciler.Request(OVERRIDE_NAME)));
        assertEquals(Reconciler.Result.doNotRetry(),
            reconciler.reconcile(new Reconciler.Request("missing")));
        base.getMetadata().setDeletionTimestamp(Instant.now());
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());

        verifyNoMutations();
    }

    @Test
    void durableRestoreMarkerDiscardsPendingAndPreventsRecreationAfterRestart() {
        finishDeletion();
        stored.get(BASE_NAME).getMetadata().getAnnotations()
            .put(RESTORE_REQUESTED_ANNOTATION, "true");
        clearInvocations(client);

        assertRequeue(reconcile());
        assertNull(pending());
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());

        assertTrue(stored.get(BASE_NAME).getMetadata().getAnnotations()
            .containsKey(RESTORE_REQUESTED_ANNOTATION));
        verify(client, never()).create(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
    }

    @Test
    void cancellationDuringCreateDeletesResidualCustomAndSurvivesRestart() {
        finishDeletion();
        doAnswer(invocation -> {
            NotificationTemplate created = invocation.getArgument(0);
            created.getMetadata().setCreationTimestamp(Instant.now());
            stored.put(OVERRIDE_NAME, created);
            var annotations = stored.get(BASE_NAME).getMetadata().getAnnotations();
            annotations.put(RESTORE_REQUESTED_ANNOTATION, "true");
            annotations.remove(PENDING_OVERRIDE_ANNOTATION);
            return null;
        }).when(client).create(any(NotificationTemplate.class));

        assertRequeue(reconcile());
        assertNotNull(stored.get(OVERRIDE_NAME).getMetadata().getDeletionTimestamp());
        assertNull(pending());
        stored.remove(OVERRIDE_NAME);
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
        assertTrue(stored.get(BASE_NAME).getMetadata().getAnnotations()
            .containsKey(RESTORE_REQUESTED_ANNOTATION));
        verify(client, times(1)).create(any(NotificationTemplate.class));
    }

    @Test
    void restartCleansCustomCreatedJustBeforeProcessStoppedDuringCancellation() {
        finishDeletion();
        var annotations = stored.get(BASE_NAME).getMetadata().getAnnotations();
        annotations.put(RESTORE_REQUESTED_ANNOTATION, "true");
        annotations.remove(PENDING_OVERRIDE_ANNOTATION);
        var residual = template(OVERRIDE_NAME, Instant.now(), "residual", "zh-CN");
        stored.put(OVERRIDE_NAME, residual);

        assertRequeue(reconcile());

        assertNotNull(residual.getMetadata().getDeletionTimestamp());
        assertNull(pending());
        verify(client, never()).create(any(NotificationTemplate.class));
    }

    @Test
    void freshBaseCancellationPreventsPendingDeletion() {
        assertRequeue(reconcile());
        var reads = new AtomicInteger();
        when(client.fetch(NotificationTemplate.class, BASE_NAME)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 2) {
                var annotations = stored.get(BASE_NAME).getMetadata().getAnnotations();
                annotations.put(RESTORE_REQUESTED_ANNOTATION, "true");
                annotations.remove(PENDING_OVERRIDE_ANNOTATION);
            }
            return Optional.of(stored.get(BASE_NAME));
        });

        assertRequeue(reconcile());

        verify(client, never()).delete(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
        assertNull(pending());
    }

    @Test
    void freshBaseCancellationPreventsCreationFromPreviouslyReadSnapshot() {
        finishDeletion();
        var reads = new AtomicInteger();
        when(client.fetch(NotificationTemplate.class, BASE_NAME)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 2) {
                var annotations = stored.get(BASE_NAME).getMetadata().getAnnotations();
                annotations.put(RESTORE_REQUESTED_ANNOTATION, "true");
                annotations.remove(PENDING_OVERRIDE_ANNOTATION);
            }
            return Optional.of(stored.get(BASE_NAME));
        });

        assertRequeue(reconcile());

        verify(client, never()).create(any(NotificationTemplate.class));
        assertNull(pending());
    }

    @Test
    void rechecksCustomVersionAndContentsBeforePendingDeletion() {
        assertRequeue(reconcile());
        var saved = template(OVERRIDE_NAME, OVERRIDE_CREATED_AT, "new save", "fr-FR");
        saved.getMetadata().setVersion(18L);
        var reads = new AtomicInteger();
        when(client.fetch(NotificationTemplate.class, OVERRIDE_NAME)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 2) {
                stored.put(OVERRIDE_NAME, saved);
            }
            return Optional.of(stored.get(OVERRIDE_NAME));
        });

        assertRequeue(reconcile());

        verify(client, never()).delete(any(NotificationTemplate.class));
        assertEquals(saved.getSpec(), snapshot().getSpec());
        assertEquals(18L, snapshot().getMetadata().getVersion());
        assertSame(saved, stored.get(OVERRIDE_NAME));
    }

    @Test
    void clearingCancellationForNewSavePreventsStaleReconcileDeletingCustom() {
        var annotations = base.getMetadata().getAnnotations();
        annotations.put(RESTORE_REQUESTED_ANNOTATION, "true");
        var saved = template(OVERRIDE_NAME, Instant.now(), "new save", "en-US");
        saved.getMetadata().setVersion(18L);
        var reads = new AtomicInteger();
        when(client.fetch(NotificationTemplate.class, BASE_NAME)).thenAnswer(invocation -> {
            if (reads.incrementAndGet() == 3) {
                annotations.remove(RESTORE_REQUESTED_ANNOTATION);
                annotations.remove(PENDING_OVERRIDE_ANNOTATION);
                stored.put(OVERRIDE_NAME, saved);
            }
            return Optional.of(stored.get(BASE_NAME));
        });

        assertRequeue(reconcile());

        verifyNoMutations();
        assertSame(saved, stored.get(OVERRIDE_NAME));
        assertNull(pending());
        assertEquals(Reconciler.Result.doNotRetry(), reconcile());
    }

    @Test
    void successfulRecoveryClearsStaleSnapshotsAcrossAllLanguagesOfReason() {
        assertRequeue(reconcile());
        var other = template("other-language-base", BASE_CREATED_AT, "other base", "en-US");
        other.getMetadata().getAnnotations().put(PENDING_OVERRIDE_ANNOTATION, pending());
        stored.put(other.getMetadata().getName(), other);
        var unrelated = template("unrelated-base", BASE_CREATED_AT, "unrelated", "default");
        unrelated.getSpec().getReasonSelector().setReasonType("UnrelatedReason");
        unrelated.getMetadata().getAnnotations().put(PENDING_OVERRIDE_ANNOTATION, pending());
        stored.put(unrelated.getMetadata().getName(), unrelated);
        assertRequeue(reconcile());
        stored.remove(OVERRIDE_NAME);
        assertRequeue(reconcile());

        assertEquals(Reconciler.Result.doNotRetry(), reconcile());

        assertNull(pending());
        assertFalse(stored.get(other.getMetadata().getName()).getMetadata().getAnnotations()
            .containsKey(PENDING_OVERRIDE_ANNOTATION));
        assertTrue(unrelated.getMetadata().getAnnotations().containsKey(PENDING_OVERRIDE_ANNOTATION));
        assertEquals(Reconciler.Result.doNotRetry(), new NotificationTemplateReconciler(client)
            .reconcile(new Reconciler.Request(other.getMetadata().getName())));
        verify(client, times(1)).create(any(NotificationTemplate.class));
    }

    private Reconciler.Result reconcile() {
        // Every invocation uses a fresh reconciler: all recovery state must live in the client.
        return new NotificationTemplateReconciler(client).reconcile(new Reconciler.Request(BASE_NAME));
    }

    private void finishDeletion() {
        assertRequeue(reconcile());
        assertRequeue(reconcile());
        assertNotNull(override.getMetadata().getDeletionTimestamp());
        stored.remove(OVERRIDE_NAME);
    }

    private String pending() {
        return stored.get(BASE_NAME).getMetadata().getAnnotations().get(PENDING_OVERRIDE_ANNOTATION);
    }

    private NotificationTemplate snapshot() {
        return JSON_MAPPER.readValue(pending(), NotificationTemplate.class);
    }

    private void allowUpdates() {
        doAnswer(invocation -> {
            NotificationTemplate updated = invocation.getArgument(0);
            stored.put(updated.getMetadata().getName(), updated);
            return null;
        }).when(client).update(any(NotificationTemplate.class));
    }

    private void allowCreation() {
        doAnswer(invocation -> {
            NotificationTemplate created = invocation.getArgument(0);
            assertFalse(stored.containsKey(created.getMetadata().getName()));
            assertNull(created.getMetadata().getVersion());
            assertNull(created.getMetadata().getCreationTimestamp());
            assertNull(created.getMetadata().getDeletionTimestamp());
            // Halo assigns this timestamp when persisting a new extension.
            created.getMetadata().setCreationTimestamp(Instant.now());
            stored.put(created.getMetadata().getName(), created);
            return null;
        }).when(client).create(any(NotificationTemplate.class));
    }

    private void verifyNoMutations() {
        verify(client, never()).update(any(NotificationTemplate.class));
        verify(client, never()).delete(any(NotificationTemplate.class));
        verify(client, never()).create(any(NotificationTemplate.class));
    }

    private static void assertRequeue(Reconciler.Result result) {
        assertTrue(result.reEnqueue());
        assertEquals(Duration.ofMillis(500), result.retryAfter());
    }

    private static NotificationTemplate template(String name, Instant createdAt,
        String content, String language) {
        var metadata = new Metadata();
        metadata.setName(name);
        metadata.setCreationTimestamp(createdAt);
        metadata.setVersion(17L);
        metadata.setAnnotations(new HashMap<>(Map.of("keep", content + " annotation")));
        metadata.setLabels(new HashMap<>(Map.of("owner", content)));
        metadata.setFinalizers(new HashSet<>(Set.of("example.test/retain")));
        var selector = new NotificationTemplate.ReasonSelector();
        selector.setReasonType(REASON_TYPE);
        selector.setLanguage(language);
        var body = new NotificationTemplate.Template();
        body.setTitle(content + " title");
        body.setHtmlBody("<p>" + content + "</p>");
        body.setRawBody(content + " raw\n${subscriber.name}");
        var spec = new NotificationTemplate.Spec();
        spec.setReasonSelector(selector);
        spec.setTemplate(body);
        var template = new NotificationTemplate();
        template.setMetadata(metadata);
        template.setSpec(spec);
        return template;
    }
}

package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.service.Templates.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.github.hanserwei.mailtemplate.contract.MailContracts.Draft;
import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.domain.Sort;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.controller.ControllerBuilder;
import run.halo.app.extension.controller.Reconciler;

class NotificationTemplateReconcilerTest extends TemplateFixture {
    private boolean step(String name) {
        // Reconstruct every time to exercise crash recovery without JVM-local state.
        return new NotificationTemplateReconciler(blocking).reconcile(new Reconciler.Request(name)).reEnqueue();
    }

    private void converge(String name) {
        for (int i = 0; i < 12; i++) {
            if (!step(name)) {
                return;
            }
        }
        fail("did not converge");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void protectsOnlyTheMatchingLanguageAcrossAPluginUpgrade(boolean legacy) {
        var original = legacy ? add(legacy(LOGIN), LOGIN, "zh_CN", 2, "旧覆盖") : override("zh_CN", 2);
        annotations(original).put("custom", "keep-me");
        var english = override("en", 3);
        var base = add("new-base", LOGIN, "zh_CN", 5, "upgrade");
        var staging = staging(key(original));
        assertTrue(step("new-base"));
        assertTrue(step("new-base"));
        assertNotNull(get(staging));
        assertNotNull(get(name(original)));
        assertTrue(newer(get(staging), base));
        assertEquals(original.getSpec(), get(staging).getSpec());
        assertTrue(step("new-base"));
        assertNull(get(name(original)));
        assertNotNull(get(staging));
        assertTrue(step(staging));
        converge("new-base");
        var current = get(name(original));
        assertEquals(original.getSpec(), current.getSpec());
        assertEquals(Map.of("custom", "keep-me"), annotations(current));
        assertTrue(newer(current, base));
        assertTrue(sameVersion(english, get(name(english))));
        assertTrue(sameVersion(base, get("new-base")));
        assertNull(get(staging));
        verify(blocking, atLeastOnce()).listAll(eq(NotificationTemplate.class), argThat(options ->
            options.toString().equals(REASON + " = " + LOGIN)), eq(Sort.unsorted()));
        verify(blocking, never()).list(eq(NotificationTemplate.class), any(), any());
    }

    @Test
    void concurrentSaveWinsBeforeRotationReservation() {
        var original = override("default", 2);
        add("later", LOGIN, "default", 9, "new");
        beforeUpdate = t -> {
            original.getMetadata().setVersion(2L);
            original.getSpec().getTemplate().setTitle("later edit");
        };
        assertTrue(step("later"));
        verify(blocking, never()).delete(any());
        beforeUpdate = t -> {};
        converge("later");
        assertEquals("later edit", get(name(original)).getSpec().getTemplate().getTitle());
    }

    @Test
    void changedStageOrNewerEditCannotBeUsedToDeleteOriginal() {
        var original = override("default", 2);
        add("later", LOGIN, "default", 9, "new");
        step("later");
        step("later");
        store.get(staging(key(original))).getSpec().getTemplate().setTitle("changed");
        assertFalse(step("later"));
        verify(blocking, never()).delete(any());
        assertNotNull(get(name(original)));
    }

    @Test
    void restoreMarkOnAnotherLanguageCancelsOldRecoveryEvenDuringCreate() {
        var row = add(legacy(LOGIN), LOGIN, "default", 2, "old");
        add("later", LOGIN, "default", 3, "new");
        var english = override("en", 4);
        var other = add("fr-base", LOGIN, "fr", 4, "fr");
        afterCreate = created -> {
            if (name(created).equals(name(row))) {
                annotations(other).put(RESTORE, "true");
                annotations(other).put(PENDING, JSON.writeValueAsString(row));
            }
        };
        converge("later");
        assertNull(get(name(row)));
        assertNull(get(staging(key(row))));
        assertFalse(annotations(get("fr-base")).containsKey(PENDING));
        assertTrue(annotations(get("fr-base")).containsKey(RESTORE));
        assertTrue(sameVersion(english, get(name(english))));
    }

    @Test
    void restartsInterruptedPerLanguageRestoreWithoutDeletingAnotherOverride() {
        var row = override("zh_CN", 2);
        var english = override("en", 3);
        store.put(name(row), mark(row, RESTORE, "true"));
        converge(name(row));
        assertNull(get(name(row)));
        assertTrue(sameVersion(english, get(name(english))));
    }

    @Test
    void leavesMissingLegacySnapshotsAndUnrelatedAnnotationsUntouched() {
        var old = add(legacy(LOGIN), LOGIN, "en", 2, "content");
        annotations(store.get("base")).put(PENDING, JSON.writeValueAsString(old));
        store.remove(name(old));
        assertFalse(step("base"));
        verify(blocking, never()).create(any());
        verify(blocking, never()).update(any());
        assertTrue(annotations(get("base")).containsKey(PENDING));
    }

    @Test
    void ignoresMalformedDeletedForeignAndTiedCandidates() {
        assertFalse(step("missing"));
        var row = override("default", 3);
        row.getMetadata().setDeletionTimestamp(Instant.EPOCH);
        assertFalse(step(name(row)));
        row.getMetadata().setDeletionTimestamp(null);
        add("later", LOGIN, "default", 3, "tie");
        assertFalse(step("later"));
        labels(row).put(OverrideKey.OWNER_LABEL, "other");
        add("later", LOGIN, "default", 4, "new");
        assertFalse(step("later"));
        row.getSpec().setReasonSelector(null);
        assertFalse(step(name(row)));
        verify(blocking, never()).delete(any());
        verify(blocking, never()).update(any());
    }

    @Test
    void rotatesBlankLegacyLanguageWithoutChangingItsSelector() {
        var original = add(legacy(LOGIN), LOGIN, " ", 2, "legacy");
        add("later", LOGIN, "default", 10, "new");
        converge("later");
        assertTrue(newer(get(name(original)), get("later")));
        assertEquals(original.getSpec(), get(name(original)).getSpec());
    }

    @Test
    void stagedCopyMustWinBeforeRetiringTheSource() {
        var row = override("default", 2);
        add("future", LOGIN, "default", 500, "future");
        converge("future");
        assertNotNull(get(name(row)));
        verify(blocking, never()).delete(any());
    }

    @Test
    void oldCancellationDoesNotBlockRotatingAnIndependentV2Template() {
        var row = override("default", 2);
        annotations(store.get("base")).put(RESTORE, "true");
        add("later", LOGIN, "default", 10, "new");
        converge("later");
        assertTrue(newer(get(name(row)), get("later")));
        assertEquals(row.getSpec(), get(name(row)).getSpec());
    }

    @Test
    void contradictoryLegacySnapshotsNeverAuthorizeDeletion() {
        var row = add(legacy(LOGIN), LOGIN, "default", 2, "old");
        var other = add("other", LOGIN, "zh_CN", 3, "other");
        annotations(store.get("base")).put(PENDING, JSON.writeValueAsString(row));
        annotations(other).put(RESTORE, "true");
        annotations(other).put(PENDING, "corrupted");
        assertFalse(step("other"));
        assertNotNull(get(name(row)));
        verify(blocking, never()).update(any());
        verify(blocking, never()).delete(any());
    }

    @Test
    void startupIndexesOwnedAndInterruptedKeysAndAdoptsLegacyOnlyOnSave() {
        var controller = new NotificationTemplateReconciler(blocking);
        var builder = mock(ControllerBuilder.class, RETURNS_SELF);
        controller.setupWith(builder);
        var query = org.mockito.ArgumentCaptor.forClass(ListOptions.class);
        verify(builder).syncAllListOptions(query.capture());
        var options = query.getValue().toCondition();
        var expected = run.halo.app.extension.index.query.Queries
            .labelEqual(OverrideKey.OWNER_LABEL, OverrideKey.OWNER)
            .or(run.halo.app.extension.index.query.Queries.labelEqual(WORK, "true"));
        assertEquals(expected, options);
        var legacy = add(legacy(LOGIN), LOGIN, "en", 2, "original");
        labels(legacy).put("preserve", "yes");
        service.getMailTemplate(LOGIN, "en").block();
        assertFalse(labels(get(name(legacy))).containsKey(OverrideKey.OWNER_LABEL));
        service.updateMailTemplate(LOGIN, new Draft(
            "en", "custom", null, null), null).block();
        assertEquals(OverrideKey.OWNER, labels(get(name(legacy))).get(OverrideKey.OWNER_LABEL));
        assertEquals("yes", labels(get(name(legacy))).get("preserve"));
        // The base arrived while disabled. The only startup request is for the managed key.
        add("installed-during-upgrade", LOGIN, "en", 15, "new base");
        converge(name(legacy));
        assertTrue(newer(get(name(legacy)), get("installed-during-upgrade")));
        assertEquals("custom", get(name(legacy)).getSpec().getTemplate().getTitle());
    }

    @Test
    void startupCanFinishManagedRotationAfterOriginalNameDisappears() {
        var managed = override("en", 3);
        add("installed-during-upgrade", LOGIN, "en", 15, "new base");
        converge(name(managed));
        assertTrue(newer(get(name(managed)), get("installed-during-upgrade")));
        assertNull(get(staging(key(managed))));
    }
}

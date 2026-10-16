package com.kunkunyu.template.mail;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ExtensionClient;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.controller.Controller;
import run.halo.app.extension.controller.ControllerBuilder;
import run.halo.app.extension.controller.Reconciler;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class NotificationTemplateReconciler implements Reconciler<Reconciler.Request> {

    public static final String PREFIX = "template-one-";

    // Restore marks every base of a reason and removes pending snapshots before custom DELETE.
    public static final String PENDING_OVERRIDE_ANNOTATION = "mail-template.halo.run/pending-override";
    // Keep this marker until an explicit custom save clears it on every base of the reason.
    public static final String RESTORE_REQUESTED_ANNOTATION =
        "mail-template.halo.run/override-restore-requested";

    private static final Duration RETRY_DELAY = Duration.ofMillis(500);
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().findAndAddModules().build();

    private final ExtensionClient client;

    @Override
    public Reconciler.Result reconcile(Reconciler.Request request) {
        var base = client.fetch(NotificationTemplate.class, request.name()).orElse(null);
        if (base == null || ExtensionUtil.isDeleted(base)
            || base.getMetadata().getName().startsWith(PREFIX)) {
            return Result.doNotRetry();
        }

        var annotations = base.getMetadata().getAnnotations();
        if (isRestoreRequested(base)) {
            return cancelRecovery(base);
        }
        var pending = annotations == null ? null : annotations.get(PENDING_OVERRIDE_ANNOTATION);
        if (pending != null) {
            return restoreOverride(base, pending);
        }

        var spec = base.getSpec();
        if (spec == null || spec.getReasonSelector() == null
            || StringUtils.isEmpty(spec.getReasonSelector().getReasonType())) {
            return Result.doNotRetry();
        }

        var override = client.fetch(NotificationTemplate.class,
            PREFIX + spec.getReasonSelector().getReasonType()).orElse(null);
        if (override == null || ExtensionUtil.isDeleted(override)
            || !isNewerThan(base, override)) {
            return Result.doNotRetry();
        }

        // Persist the entire override before a later reconcile is allowed to delete it.
        saveOverride(base, override);
        return Result.requeue(RETRY_DELAY);
    }

    private Result restoreOverride(NotificationTemplate base, String pending) {
        var snapshot = JSON_MAPPER.readValue(pending, NotificationTemplate.class);
        var override = client.fetch(NotificationTemplate.class,
            snapshot.getMetadata().getName()).orElse(null);
        if (override != null) {
            if (ExtensionUtil.isDeleted(override)) {
                return Result.requeue(RETRY_DELAY);
            }
            if (isNewerThan(override, base)) {
                if (!isRecoveryCurrent(base, pending)) {
                    return Result.requeue(RETRY_DELAY);
                }
                clearStaleSnapshots(base, override);
                return Result.doNotRetry();
            }
            if (!override.equals(snapshot)) {
                // Preserve edits made after the snapshot before attempting deletion again.
                saveOverride(base, override);
                return Result.requeue(RETRY_DELAY);
            }
            var latestOverride = client.fetch(NotificationTemplate.class,
                snapshot.getMetadata().getName()).orElse(null);
            if (latestOverride == null || ExtensionUtil.isDeleted(latestOverride)) {
                return Result.requeue(RETRY_DELAY);
            }
            if (!latestOverride.equals(snapshot)
                || !Objects.equals(latestOverride.getMetadata().getVersion(),
                    snapshot.getMetadata().getVersion())) {
                saveOverride(base, latestOverride);
                return Result.requeue(RETRY_DELAY);
            }
            if (!isRecoveryCurrent(base, pending)) {
                return Result.requeue(RETRY_DELAY);
            }
            client.delete(latestOverride);
            return Result.requeue(RETRY_DELAY);
        }

        var baseCreatedAt = base.getMetadata().getCreationTimestamp();
        if (baseCreatedAt == null || !Instant.now().isAfter(baseCreatedAt)) {
            return Result.requeue(RETRY_DELAY);
        }
        if (!isRecoveryCurrent(base, pending)) {
            return Result.requeue(RETRY_DELAY);
        }

        // Deserialization gives us independent metadata, selector and all template bodies.
        // Halo assigns the creation timestamp; copying the old one would keep it behind base.
        snapshot.getMetadata().setVersion(null);
        snapshot.getMetadata().setCreationTimestamp(null);
        snapshot.getMetadata().setDeletionTimestamp(null);
        client.create(snapshot);
        var latestBase = client.fetch(NotificationTemplate.class, base.getMetadata().getName())
            .orElse(null);
        if (latestBase != null && isRestoreRequested(latestBase)) {
            // Also handles cancellation while create was in flight. The durable marker
            // makes the same cleanup possible after a restart immediately after create.
            return cancelRecovery(latestBase);
        }
        // Keep the durable snapshot until a later fetch confirms the new override is newer.
        return Result.requeue(RETRY_DELAY);
    }

    private boolean isRecoveryCurrent(NotificationTemplate base, String pending) {
        return client.fetch(NotificationTemplate.class, base.getMetadata().getName())
            .filter(current -> !ExtensionUtil.isDeleted(current))
            .filter(current -> !isRestoreRequested(current))
            .map(current -> current.getMetadata().getAnnotations())
            .map(annotations -> pending.equals(annotations.get(PENDING_OVERRIDE_ANNOTATION)))
            .orElse(false);
    }

    private Result cancelRecovery(NotificationTemplate base) {
        var latestBase = client.fetch(NotificationTemplate.class, base.getMetadata().getName())
            .filter(current -> !ExtensionUtil.isDeleted(current) && isRestoreRequested(current))
            .orElse(null);
        if (latestBase == null) {
            return Result.requeue(RETRY_DELAY);
        }
        if (latestBase.getMetadata().getAnnotations().containsKey(PENDING_OVERRIDE_ANNOTATION)) {
            var updatedBase = copy(latestBase);
            updatedBase.getMetadata().getAnnotations().remove(PENDING_OVERRIDE_ANNOTATION);
            client.update(updatedBase);
            return Result.requeue(RETRY_DELAY);
        }
        var spec = latestBase.getSpec();
        if (spec == null || spec.getReasonSelector() == null
            || StringUtils.isEmpty(spec.getReasonSelector().getReasonType())) {
            return Result.doNotRetry();
        }
        var override = client.fetch(NotificationTemplate.class,
            PREFIX + spec.getReasonSelector().getReasonType()).orElse(null);
        if (override == null) {
            return Result.doNotRetry();
        }
        if (!ExtensionUtil.isDeleted(override)) {
            // A save may have cleared the marker since this reconcile started. Re-read
            // just before deleting and use the fetched custom version for optimistic locking.
            var stillCancelled = client.fetch(NotificationTemplate.class,
                    latestBase.getMetadata().getName())
                .filter(current -> !ExtensionUtil.isDeleted(current))
                .filter(NotificationTemplateReconciler::isRestoreRequested)
                .isPresent();
            if (stillCancelled) {
                client.delete(override);
            }
        }
        return Result.requeue(RETRY_DELAY);
    }

    private static boolean isRestoreRequested(NotificationTemplate base) {
        var annotations = base.getMetadata().getAnnotations();
        return annotations != null && annotations.containsKey(RESTORE_REQUESTED_ANNOTATION);
    }

    private void clearStaleSnapshots(NotificationTemplate base, NotificationTemplate override) {
        var reasonType = override.getSpec().getReasonSelector().getReasonType();
        var bases = client.list(NotificationTemplate.class, candidate -> {
            var spec = candidate.getSpec();
            return !candidate.getMetadata().getName().startsWith(PREFIX)
                && spec != null && spec.getReasonSelector() != null
                && reasonType.equals(spec.getReasonSelector().getReasonType());
        }, java.util.Comparator.comparing(candidate -> candidate.getMetadata().getName()));
        // Include the triggering base even if a concurrent list no longer contains it.
        clearSnapshot(base.getMetadata().getName(), override);
        for (var candidate : bases) {
            if (!candidate.getMetadata().getName().equals(base.getMetadata().getName())) {
                clearSnapshot(candidate.getMetadata().getName(), override);
            }
        }
    }

    private void clearSnapshot(String baseName, NotificationTemplate override) {
        client.fetch(NotificationTemplate.class, baseName)
            .filter(current -> !ExtensionUtil.isDeleted(current) && isNewerThan(override, current))
            .filter(current -> current.getMetadata().getAnnotations() != null
                && current.getMetadata().getAnnotations().containsKey(PENDING_OVERRIDE_ANNOTATION))
            .ifPresent(current -> {
                var updatedBase = copy(current);
                updatedBase.getMetadata().getAnnotations().remove(PENDING_OVERRIDE_ANNOTATION);
                client.update(updatedBase);
            });
    }

    private void saveOverride(NotificationTemplate base, NotificationTemplate override) {
        var latestBase = client.fetch(NotificationTemplate.class, base.getMetadata().getName())
            .filter(current -> !ExtensionUtil.isDeleted(current) && !isRestoreRequested(current))
            .orElse(null);
        if (latestBase == null) {
            return;
        }
        var expectedAnnotations = base.getMetadata().getAnnotations();
        var currentAnnotations = latestBase.getMetadata().getAnnotations();
        var expectedPending = expectedAnnotations == null ? null
            : expectedAnnotations.get(PENDING_OVERRIDE_ANNOTATION);
        var currentPending = currentAnnotations == null ? null
            : currentAnnotations.get(PENDING_OVERRIDE_ANNOTATION);
        if (!Objects.equals(expectedPending, currentPending)) {
            return;
        }
        var updatedBase = copy(latestBase);
        var annotations = updatedBase.getMetadata().getAnnotations();
        if (annotations == null) {
            annotations = new HashMap<>();
            updatedBase.getMetadata().setAnnotations(annotations);
        }
        annotations.put(PENDING_OVERRIDE_ANNOTATION, JSON_MAPPER.writeValueAsString(override));
        client.update(updatedBase);
    }

    private static NotificationTemplate copy(NotificationTemplate template) {
        return JSON_MAPPER.readValue(JSON_MAPPER.writeValueAsString(template),
            NotificationTemplate.class);
    }

    private static boolean isNewerThan(NotificationTemplate candidate, NotificationTemplate other) {
        var candidateCreatedAt = candidate.getMetadata().getCreationTimestamp();
        var otherCreatedAt = other.getMetadata().getCreationTimestamp();
        return candidateCreatedAt != null && otherCreatedAt != null
            && candidateCreatedAt.isAfter(otherCreatedAt);
    }

    @Override
    public Controller setupWith(ControllerBuilder builder) {
        return builder
            .extension(new NotificationTemplate())
            .build();
    }
}

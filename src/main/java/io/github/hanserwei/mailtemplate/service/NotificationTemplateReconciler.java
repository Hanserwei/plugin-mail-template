package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.OverrideKey.OWNER;
import static io.github.hanserwei.mailtemplate.contract.OverrideKey.OWNER_LABEL;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.service.Templates.*;

import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ExtensionClient;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.controller.Controller;
import run.halo.app.extension.controller.ControllerBuilder;
import run.halo.app.extension.controller.Reconciler;
import run.halo.app.extension.index.query.Queries;

/**
 * Halo selects the newest creation time and retains that time on update. Reserve the original
 * by version, stage a live copy, verify it, then rotate the original and retire the copy.
 * Every intermediate state is durable and holds at least one copy of the user's content.
 */
@Component
public final class NotificationTemplateReconciler implements Reconciler<Reconciler.Request> {
    private static final Result AGAIN = Result.requeue(Duration.ofMillis(500));
    private static final Result DONE = Result.doNotRetry();
    private final ExtensionClient client;

    public NotificationTemplateReconciler(ExtensionClient client) {
        this.client = client;
    }

    @Override
    public Controller setupWith(ControllerBuilder builder) {
        // Core can install a new base before this plugin starts. Recheck previously managed
        // keys and unfinished transactions, leaving unclaimed legacy resources alone.
        var managed = Queries.labelEqual(OWNER_LABEL, OWNER).or(Queries.labelEqual(WORK, "true"));
        return builder.extension(new NotificationTemplate())
            .syncAllListOptions(ListOptions.builder().fieldQuery(managed).build())
            .build();
    }

    private NotificationTemplate fetch(String name) {
        return client.fetch(NotificationTemplate.class, name).orElse(null);
    }

    private TemplateSet load(String reason) {
        return new TemplateSet(reason, client.listAll(NotificationTemplate.class,
            byReason(reason), Sort.unsorted()));
    }

    private NotificationTemplate trigger(String requested) {
        var current = fetch(requested);
        if (current != null && !ExtensionUtil.isDeleted(current)) {
            return current;
        }
        // A requeued request may refer to the original while its name is being released.
        // Resume only a verified transaction, even if the staging add event was missed.
        if (requested.startsWith("template-one-") && requested.length() > "template-one-".length()) {
            var set = load(requested.substring("template-one-".length()));
            return set.owned.stream().filter(t -> resumes(t, requested)).findFirst().orElse(null);
        }
        if (requested.matches("template-v2-[0-9a-f]{48}")) {
            var staged = fetch(requested + "-r");
            return owned(staged) && resumes(staged, requested) ? staged : null;
        }
        return null;
    }

    private static boolean resumes(NotificationTemplate row, String requested) {
        var op = rotation(row);
        return name(row).equals(staging(key(row))) && op != null && requested.equals(op.source);
    }

    @Override
    public Result reconcile(Request request) {
        try {
            var trigger = trigger(request.name());
            var k = key(trigger);
            if (k == null || ExtensionUtil.isDeleted(trigger)) {
                return DONE;
            }
            var set = load(k.reasonType());
            if (set.live.stream().noneMatch(row -> sameVersion(trigger, row))) {
                return AGAIN;
            }
            if (set.inconsistentSnapshots()) {
                return DONE;
            }
            if (set.legacyCancelled() || set.live.stream().anyMatch(t -> annotations(t).containsKey(PENDING))) {
                if (legacyWork(set)) {
                    return AGAIN;
                }
            }
            return reconcileKey(set, k);
        } catch (ConcurrencyFailureException | DataIntegrityViolationException race) {
            return AGAIN;
        }
    }

    /** Old marks live on arbitrary bases of a reason. They concern only the old single name. */
    private boolean legacyWork(TemplateSet set) {
        var legacyName = legacy(set.reason);
        var original = set.owned.stream().filter(t -> name(t).equals(legacyName)).findFirst().orElse(null);
        for (var base : set.live) {
            var raw = annotations(base).get(PENDING);
            if (raw == null || reserved(base)) {
                continue;
            }
            NotificationTemplate snapshot;
            try {
                snapshot = JSON.readValue(raw, NotificationTemplate.class);
            } catch (RuntimeException invalid) {
                continue;
            }
            if (OverrideKey.fromLegacy(snapshot).isEmpty() || !legacyName.equals(name(snapshot))
                || !valid(snapshot)) {
                continue;
            }
            // An orphaned old snapshot is not authorization to recreate a deleted template.
            if (set.legacyCancelled() || original != null && valid(original) && valid(base)
                && newer(original, base) && original.getSpec().equals(snapshot.getSpec())) {
                if (sameVersion(base, fetch(name(base))) && (!set.legacyCancelled()
                    || load(set.reason).legacyCancelled())) {
                    var updated = copy(base);
                    updated.getMetadata().getAnnotations().remove(PENDING);
                    client.update(updated);
                }
                return true;
            }
        }
        if (!set.legacyCancelled()) {
            return false;
        }
        // Cancel staging before removing the original, including a create that finished late.
        for (var row : set.owned) {
            var rotation = rotation(row);
            if (rotation != null && rotation.source.equals(legacyName) && name(row).equals(staging(key(row)))) {
                return cancelLegacy(row);
            }
        }
        return original != null && cancelLegacy(original);
    }

    private boolean cancelLegacy(NotificationTemplate row) {
        var current = fetch(name(row));
        var latest = load(key(row).reasonType());
        if (sameVersion(row, current) && !latest.inconsistentSnapshots()
            && latest.legacyCancelled() && latest.canRestore(key(row))
            && latest.owned.stream().noneMatch(t -> key(row).equals(key(t))
                && name(t).equals(key(row).resourceName()))) {
            client.delete(current);
            return true;
        }
        return false;
    }

    private Result reconcileKey(TemplateSet set, OverrideKey k) {
        var group = set.matching(k);
        var overrides = group.stream().filter(Templates::owned).toList();
        if (overrides.isEmpty() || set.blocked(k)) {
            return DONE;
        }
        if (group.stream().anyMatch(ExtensionUtil::isDeleted)) {
            return AGAIN;
        }
        if (group.stream().anyMatch(t -> !valid(t) || reserved(t) && !owned(t))) {
            return DONE;
        }
        var marked = overrides.stream().filter(t -> annotations(t).containsKey(RESTORE)).findFirst();
        if (marked.isPresent()) {
            var row = marked.get();
            if (overrides.size() == 1 && set.canRestore(k) && sameVersion(row, fetch(name(row)))) {
                client.delete(row);
            }
            return DONE;
        }
        var rotating = overrides.stream().filter(t -> annotations(t).containsKey(ROTATION)).findFirst();
        if (rotating.isPresent()) {
            var op = rotation(rotating.get());
            if (op == null || overrides.stream().anyMatch(t -> !op.equals(rotation(t)))) {
                return DONE;
            }
            return resume(k, op, overrides);
        }
        if (overrides.size() != 1) {
            return DONE;
        }
        var original = overrides.getFirst();
        if (OverrideKey.fromLegacy(original).isPresent() && set.legacyCancelled()) {
            return DONE;
        }
        var newest = group.stream().filter(t -> !owned(t))
            .max((a, b) -> a.getMetadata().getCreationTimestamp().compareTo(b.getMetadata().getCreationTimestamp()))
            .orElse(null);
        if (original.getMetadata().getFinalizers() != null && !original.getMetadata().getFinalizers().isEmpty()) {
            return DONE;
        }
        if (newest == null || !newer(newest, original) || group.stream()
            .filter(t -> !newer(newest, t)).count() != 1 || fetch(staging(k)) != null) {
            return DONE;
        }
        if (!sameVersion(original, fetch(name(original))) || !sameVersion(newest, fetch(name(newest)))) {
            return AGAIN;
        }
        var op = new Rotation(UUID.randomUUID().toString(), name(original),
            original.getMetadata().getVersion(), original.getMetadata().getCreationTimestamp(),
            fingerprint(original));
        client.update(mark(original, ROTATION, JSON.writeValueAsString(op)));
        return AGAIN;
    }

    private record Rotation(String id, String source, Long version, Instant created, String digest) {}

    private static String fingerprint(NotificationTemplate t) {
        var labels = new java.util.TreeMap<>(labels(t));
        labels.remove(OWNER_LABEL);
        labels.remove(WORK);
        var annotations = new java.util.TreeMap<>(annotations(t));
        annotations.remove(ROTATION);
        annotations.remove(RESTORE);
        return digest(List.of(t.getSpec(), labels, annotations));
    }

    private static Rotation rotation(NotificationTemplate row) {
        var raw = annotations(row).get(ROTATION);
        if (raw == null || !"true".equals(labels(row).get(WORK))) {
            return null;
        }
        try {
            var op = JSON.readValue(raw, Rotation.class);
            var k = key(row);
            return op != null && op.id != null && op.version != null && op.created != null
                && (legacy(k.reasonType()).equals(op.source) || k.resourceName().equals(op.source))
                && fingerprint(row).equals(op.digest) ? op : null;
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private Result resume(OverrideKey k, Rotation op, List<NotificationTemplate> rows) {
        var original = fetch(op.source);
        var staged = fetch(staging(k));
        if (original != null && !k.equals(key(original)) || staged != null && !k.equals(key(staged))) {
            return DONE;
        }
        if (!matches(rows, original) || !matches(rows, staged)
            || rows.size() != (original == null ? 0 : 1) + (staged == null ? 0 : 1)) {
            return AGAIN;
        }
        if (op.source.equals(legacy(k.reasonType())) && load(k.reasonType()).legacyCancelled()) {
            return AGAIN;
        }

        if (original == null) {
            if (staged == null || !newerThan(staged, op.created)) {
                return DONE;
            }
            if (sameVersion(staged, fetch(name(staged))) && canContinue(k, op)) {
                client.create(duplicate(staged, op.source));
                // A concurrent legacy restore can race the create. Re-check on this pass and
                // retain the durable work label so a restart performs the very same check.
                var fresh = load(k.reasonType());
                if (fresh.legacyCancelled()) {
                    legacyWork(fresh);
                }
            }
            return AGAIN;
        }
        if (original.getMetadata().getCreationTimestamp().equals(op.created)) {
            if (original.getMetadata().getVersion() != op.version + 1) {
                return DONE;
            }
            if (staged == null) {
                if (sameVersion(original, fetch(op.source)) && canContinue(k, op)) {
                    client.create(duplicate(original, staging(k)));
                }
                return AGAIN;
            }
            if (!newerThan(staged, op.created) || !original.getSpec().equals(staged.getSpec())) {
                return DONE;
            }
            if (!wins(staged, k)) {
                return DONE;
            }
            if (sameVersion(staged, fetch(name(staged))) && sameVersion(original, fetch(op.source))
                && canContinue(k, op)) {
                client.delete(original);
            }
            return AGAIN;
        }
        if (staged != null) {
            if (!newer(original, staged) || !original.getSpec().equals(staged.getSpec())
                || !wins(original, k)) {
                return DONE;
            }
            if (sameVersion(original, fetch(op.source)) && canContinue(k, op)) {
                client.delete(staged);
            }
            return AGAIN;
        }
        if (newerThan(original, op.created) && canContinue(k, op)) {
            client.update(mark(original, ROTATION, null));
        }
        return AGAIN;
    }

    private boolean wins(NotificationTemplate candidate, OverrideKey k) {
        return load(k.reasonType()).matching(k).stream()
            .allMatch(row -> valid(row) && (sameVersion(candidate, row) || newer(candidate, row)));
    }

    private boolean canContinue(OverrideKey k, Rotation op) {
        var fresh = load(k.reasonType());
        var group = fresh.matching(k);
        return !(op.source.equals(legacy(k.reasonType())) && fresh.legacyCancelled())
            && !fresh.blocked(k) && group.stream().noneMatch(t -> ExtensionUtil.isDeleted(t)
                || reserved(t) && (annotations(t).containsKey(RESTORE) || !op.equals(rotation(t))));
    }

    private static boolean matches(List<NotificationTemplate> rows, NotificationTemplate row) {
        return row == null || rows.stream().anyMatch(t -> sameVersion(t, row));
    }

    private static boolean newerThan(NotificationTemplate t, Instant timestamp) {
        return t.getMetadata().getCreationTimestamp().isAfter(timestamp);
    }

    private static NotificationTemplate duplicate(NotificationTemplate source, String name) {
        var copy = copy(source);
        var metadata = copy.getMetadata();
        metadata.setName(name);
        metadata.setVersion(null);
        metadata.setCreationTimestamp(null);
        metadata.setDeletionTimestamp(null);
        metadata.setGenerateName(null);
        var labels = new HashMap<>(labels(copy));
        labels.put(OWNER_LABEL, OWNER);
        metadata.setLabels(labels);
        return copy;
    }
}

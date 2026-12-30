package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.OverrideKey.OWNER;
import static io.github.hanserwei.mailtemplate.contract.OverrideKey.OWNER_LABEL;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;

import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.index.query.Queries;

final class Templates {
    static final String REASON = "spec.reasonSelector.reasonType";
    static final String PREFIX = "mail-template.halo.run/";
    static final String PENDING = PREFIX + "pending-override";
    static final String RESTORE = PREFIX + "override-restore-requested";
    static final String ROTATION = PREFIX + "rotation";
    static final String WORK = PREFIX + "reconciling";

    private Templates() {}

    static ListOptions byReason(String name) {
        return ListOptions.builder().fieldQuery(Queries.equal(REASON, name)).build();
    }

    static ListOptions byReasons(List<String> names) {
        return ListOptions.builder().fieldQuery(Queries.in(REASON, names)).build();
    }

    static String name(NotificationTemplate t) {
        return t.getMetadata().getName();
    }

    static String legacy(String reason) {
        return "template-one-" + reason;
    }

    static String staging(OverrideKey key) {
        return key.resourceName() + "-r";
    }

    static OverrideKey key(NotificationTemplate t) {
        if (t == null || t.getMetadata() == null || name(t) == null || t.getSpec() == null
            || t.getSpec().getReasonSelector() == null) {
            return null;
        }
        var selector = t.getSpec().getReasonSelector();
        var language = selector.getLanguage();
        try {
            return new OverrideKey(selector.getReasonType(),
                language == null || language.isBlank() ? "default" : language);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    static boolean owned(NotificationTemplate t) {
        var key = key(t);
        return key != null && !ExtensionUtil.isDeleted(t)
            && (OverrideKey.fromLegacy(t).isPresent()
                || (OWNER.equals(labels(t).get(OWNER_LABEL))
                    && (name(t).equals(key.resourceName())
                        && key.language().equals(t.getSpec().getReasonSelector().getLanguage())
                        || name(t).equals(staging(key)) && annotations(t).containsKey(ROTATION)
                            && "true".equals(labels(t).get(WORK)))));
    }

    static boolean reserved(NotificationTemplate t) {
        var key = key(t);
        return key != null && (name(t).equals(legacy(key.reasonType()))
            || name(t).equals(key.resourceName()) || name(t).equals(staging(key))
            || OWNER.equals(labels(t).get(OWNER_LABEL)));
    }

    static boolean valid(NotificationTemplate t) {
        return key(t) != null && t.getSpec().getTemplate() != null
            && t.getSpec().getTemplate().getTitle() != null && !t.getSpec().getTemplate().getTitle().isBlank()
            && t.getMetadata().getCreationTimestamp() != null && t.getMetadata().getVersion() != null;
    }

    static Map<String, String> annotations(NotificationTemplate t) {
        return Objects.requireNonNullElse(t.getMetadata().getAnnotations(), Map.of());
    }

    static Map<String, String> labels(NotificationTemplate t) {
        return Objects.requireNonNullElse(t.getMetadata().getLabels(), Map.of());
    }

    static NotificationTemplate copy(NotificationTemplate t) {
        return JSON.treeToValue(JSON.valueToTree(t), NotificationTemplate.class);
    }

    static NotificationTemplate publicCopy(NotificationTemplate t) {
        if (t == null) {
            return null;
        }
        var result = copy(t);
        var map = result.getMetadata().getAnnotations();
        if (map != null) {
            map.keySet().removeIf(k -> k.startsWith(PREFIX));
        }
        if (result.getMetadata().getLabels() != null) {
            result.getMetadata().getLabels().remove(WORK);
        }
        return result;
    }

    static NotificationTemplate fresh(OverrideKey key, NotificationTemplate.Template body) {
        var t = new NotificationTemplate();
        t.setMetadata(new Metadata());
        t.getMetadata().setName(key.resourceName());
        t.getMetadata().setLabels(Map.of(OWNER_LABEL, OWNER));
        var selector = new NotificationTemplate.ReasonSelector();
        selector.setReasonType(key.reasonType());
        selector.setLanguage(key.language());
        t.setSpec(new NotificationTemplate.Spec());
        t.getSpec().setReasonSelector(selector);
        t.getSpec().setTemplate(body);
        return t;
    }

    static NotificationTemplate mark(NotificationTemplate t, String field, String value) {
        var marked = copy(t);
        var labels = new HashMap<>(labels(t));
        var annotations = new HashMap<>(annotations(t));
        if (value == null) {
            annotations.remove(field);
            labels.remove(WORK);
        } else {
            annotations.put(field, value);
            labels.put(WORK, "true");
        }
        marked.getMetadata().setLabels(labels);
        marked.getMetadata().setAnnotations(annotations);
        return marked;
    }

    static String digest(Object value) {
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    static boolean sameVersion(NotificationTemplate a, NotificationTemplate b) {
        // Halo excludes metadata.version from Metadata.equals.
        return a != null && b != null && a.equals(b)
            && Objects.equals(a.getMetadata().getVersion(), b.getMetadata().getVersion());
    }

    static boolean newer(NotificationTemplate a, NotificationTemplate b) {
        return a.getMetadata().getCreationTimestamp().isAfter(b.getMetadata().getCreationTimestamp());
    }
}

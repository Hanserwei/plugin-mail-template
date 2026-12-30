package io.github.hanserwei.mailtemplate.contract;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.extension.ExtensionUtil;

/** Identity of a stored override. Language is the exact Halo selector key, not the console locale. */
public record OverrideKey(String reasonType, String language) {
    public static final String OWNER_LABEL = "mail-template.halo.run/managed-by";
    public static final String OWNER = "plugin-mail-template";

    public OverrideKey {
        requireKeyPart(reasonType, "reasonType");
        requireKeyPart(language, "language");
    }

    /** Recognize only a live legacy resource whose exact name agrees with its selector. */
    public static Optional<OverrideKey> fromLegacy(NotificationTemplate template) {
        if (template == null || template.getMetadata() == null || ExtensionUtil.isDeleted(template)
            || template.getSpec() == null) {
            return Optional.empty();
        }
        var metadata = template.getMetadata();
        var labels = metadata.getLabels();
        if (labels != null && labels.containsKey(OWNER_LABEL) && !OWNER.equals(labels.get(OWNER_LABEL))) {
            return Optional.empty();
        }
        var selector = template.getSpec().getReasonSelector();
        if (selector == null || !validKeyPart(selector.getReasonType())
            || !("template-one-" + selector.getReasonType()).equals(metadata.getName())) {
            return Optional.empty();
        }
        var language = selector.getLanguage();
        if (language == null || language.isBlank()) {
            language = "default";
        }
        return validKeyPart(language)
            ? Optional.of(new OverrideKey(selector.getReasonType(), language))
            : Optional.empty();
    }

    /** The first 24 digest bytes keep the resource name within a single DNS label. */
    public String resourceName() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(reasonType.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            var bytes = digest.digest(language.getBytes(StandardCharsets.UTF_8));
            return "template-v2-" + HexFormat.of().formatHex(bytes, 0, 24);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean validKeyPart(String value) {
        return value != null && !value.isBlank() && value.indexOf(0) < 0;
    }

    private static void requireKeyPart(String value, String field) {
        if (!validKeyPart(value)) {
            throw new IllegalArgumentException(field + " must be nonblank and contain no NUL");
        }
    }
}

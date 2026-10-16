package com.kunkunyu.template.mail.service.impl;

import com.kunkunyu.template.mail.NotificationTemplateReconciler;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import run.halo.app.core.extension.notification.NotificationTemplate;

/** Shared by reads, edits, validation, restoration and verification. */
final class MailTemplateSelection {
    private MailTemplateSelection() {
    }

    static String customizedName(String reasonTypeName) {
        return NotificationTemplateReconciler.PREFIX + reasonTypeName;
    }

    static boolean active(NotificationTemplate template, String reasonTypeName) {
        return template != null && template.getMetadata() != null
            && StringUtils.isNotBlank(template.getMetadata().getName())
            && template.getMetadata().getDeletionTimestamp() == null
            && template.getSpec() != null && template.getSpec().getReasonSelector() != null
            && reasonTypeName.equals(template.getSpec().getReasonSelector().getReasonType());
    }

    static boolean customized(NotificationTemplate template, String reasonTypeName) {
        return customizedName(reasonTypeName).equals(template.getMetadata().getName());
    }

    static NotificationTemplate select(List<NotificationTemplate> templates,
        String reasonTypeName, Locale locale) {
        if (StringUtils.isBlank(locale.getLanguage())) {
            throw new IllegalArgumentException("Locale must specify a language");
        }
        // Mirror Halo 2.26: unsorted storage order, newest per language, then locale lookup.
        Map<String, Optional<NotificationTemplate>> byLanguage = templates.stream()
            .filter(template -> active(template, reasonTypeName))
            .collect(Collectors.groupingBy(template -> StringUtils.defaultIfBlank(
                    template.getSpec().getReasonSelector().getLanguage(), "default"),
                Collectors.maxBy(Comparator.comparing(
                    template -> template.getMetadata().getCreationTimestamp()))));
        var languages = new ArrayList<String>();
        languages.add("default");
        languages.add(locale.getLanguage());
        if (StringUtils.isNotBlank(locale.getCountry())) {
            languages.add(locale.getLanguage() + "_" + locale.getCountry());
        }
        if (StringUtils.isNotBlank(locale.getVariant())) {
            languages.add(locale.getLanguage() + "_" + locale.getCountry() + "-" + locale.getVariant());
        }
        return languages.stream().sorted(Collections.reverseOrder())
            .map(language -> byLanguage.getOrDefault(language, Optional.empty()))
            .flatMap(Optional::stream).findFirst().orElse(null);
    }
}

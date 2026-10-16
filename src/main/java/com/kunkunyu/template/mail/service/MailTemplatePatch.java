package com.kunkunyu.template.mail.service;

import lombok.Data;

/**
 * Partial changes to the current effective template. Internal null fields mean omitted fields;
 * transport adapters must reject explicit JSON null, unknown keys and non-string values.
 * Empty body strings explicitly clear the corresponding content.
 */
@Data
public class MailTemplatePatch {
    private String title;
    private String htmlBody;
    private String rawBody;
    private String language;
}

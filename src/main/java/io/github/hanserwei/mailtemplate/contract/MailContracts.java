package io.github.hanserwei.mailtemplate.contract;

import java.util.List;
import java.util.Map;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;

public final class MailContracts {
    private MailContracts() {}

    public static final String BUNDLE_VERSION = "mail-template.halo.run/v1";
    public static final int MAX_ITEMS = 500;

    public record SystemProperty(String name, String type, String description) {}

    public static final List<SystemProperty> SYSTEM_PROPERTIES = List.of(
        new SystemProperty("site.title", "string", "站点标题"),
        new SystemProperty("site.subtitle", "string", "站点副标题"),
        new SystemProperty("site.logo", "string", "站点 Logo URL"),
        new SystemProperty("site.url", "string", "站点外部访问地址"),
        new SystemProperty("subscriber.displayName", "string", "订阅者显示名称"),
        new SystemProperty("subscriber.id", "string", "订阅者唯一标识符"),
        new SystemProperty("unsubscribeUrl", "string", "退订地址"));

    public record Properties(List<SystemProperty> items) {}
    public record Page(int page, int size, long total, List<Detail> items) {}
    public record Detail(ReasonType reasonType, NotificationTemplate template, boolean customized,
                         String targetLanguage, String sourceLanguage, List<String> availableLanguages,
                         String overrideState, NotificationTemplate savedOverride,
                         List<String> customizedLanguages, Draft defaultTemplate) {}
    public record Versioned(Detail detail, String etag) {}
    public record Draft(String language, String title, String htmlBody, String rawBody) {
        public boolean hasContent() {
            return title != null || htmlBody != null || rawBody != null;
        }
    }
    public record RenderRequest(String language, String title, String htmlBody, String rawBody,
                                Map<String, Object> variables, Boolean includeFooter) {}
    public record VerifyRequest(String language, String title, String htmlBody, String rawBody,
                                Map<String, Object> variables, String recipient) {}
    public record Simulation(Draft draft, Map<String, Object> variables, boolean includeFooter,
                             String recipient) {}
    public record Validation(boolean valid) {}
    public record Preview(String targetLanguage, String sourceLanguage, String sourceName,
                          Long sourceVersion, String renderedTitle, String renderedHtmlBody,
                          String renderedRawBody, List<String> warnings) {}
    public record Entry(String reasonTypeName, String language, String title, String htmlBody,
                        String rawBody) {
        public Draft draft() {
            return new Draft(language, title, htmlBody, rawBody);
        }
    }
    public record Bundle(String apiVersion, List<Entry> items) {}
    public record ImportResult(int imported) {}
}

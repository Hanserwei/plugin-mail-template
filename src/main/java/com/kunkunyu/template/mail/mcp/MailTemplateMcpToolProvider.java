package com.kunkunyu.template.mail.mcp;

import com.kunkunyu.template.mail.ListedMailTemplate;
import com.kunkunyu.template.mail.service.MailTemplatePatch;
import com.kunkunyu.template.mail.service.MailTemplateService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.mcpserver.api.McpToolAnnotations;
import run.halo.mcpserver.api.McpToolDefinition;
import run.halo.mcpserver.api.McpToolException;
import run.halo.mcpserver.api.McpToolInvocation;
import run.halo.mcpserver.api.McpToolProvider;
import run.halo.mcpserver.api.McpToolResult;

public class MailTemplateMcpToolProvider implements McpToolProvider {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> UPDATE_ARGUMENTS =
        Set.of("reasonTypeName", "language", "title", "htmlBody", "rawBody");

    private static final Map<String, Object> REASON_TYPE_OUTPUT_SCHEMA = reasonTypeOutputSchema();
    private static final Map<String, Object> NOTIFICATION_TEMPLATE_OUTPUT_SCHEMA =
        notificationTemplateOutputSchema();
    private static final Map<String, Object> LISTED_MAIL_TEMPLATE_OUTPUT_SCHEMA =
        listedMailTemplateOutputSchema();
    private static final Map<String, Object> SYSTEM_PROPERTY_OUTPUT_SCHEMA =
        systemPropertyOutputSchema();
    private static final List<Map<String, Object>> SYSTEM_PROPERTIES = List.of(
        systemProperty("site.title", "string", "站点标题"),
        systemProperty("site.subtitle", "string", "站点副标题"),
        systemProperty("site.logo", "string", "站点 Logo URL"),
        systemProperty("site.url", "string", "站点外部访问地址"),
        systemProperty("subscriber.displayName", "string", "订阅者显示名称"),
        systemProperty("subscriber.id", "string", "订阅者唯一标识符"),
        systemProperty("unsubscribeUrl", "string", "退订地址，用于取消订阅的链接")
    );

    private final MailTemplateService mailTemplateService;

    public MailTemplateMcpToolProvider(
        ReactiveExtensionClient client, MailTemplateService mailTemplateService) {
        this.mailTemplateService = mailTemplateService;
    }

    @Override
    public Flux<McpToolDefinition> tools() {
        return Flux.just(
            listSystemProperties(),
            listMailTemplates(),
            getMailTemplate(),
            updateMailTemplate(),
            restoreMailTemplate(),
            verifyMailTemplate());
    }

    private McpToolDefinition listMailTemplates() {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("page", Map.of(
            "type", "integer",
            "minimum", 1,
            "default", 1,
            "description", "Page number, starting from 1."));
        properties.put("size", Map.of(
            "type", "integer",
            "minimum", 1,
            "maximum", MAX_PAGE_SIZE,
            "default", DEFAULT_PAGE_SIZE,
            "description", "Page size."));
        return McpToolDefinition.builder()
            .name("list_mail_templates")
            .title("List mail templates")
            .description("List Halo mail templates.")
            .displayTitle("查询邮件模版")
            .displayDescription("分页查询邮件模版")
            .inputSchema(objectSchema(properties, List.of()))
            .outputSchema(objectSchema(Map.of(
                "page", Map.of("type", "integer", "minimum", 1),
                "size", Map.of("type", "integer", "minimum", 1),
                "total", Map.of("type", "integer", "minimum", 0),
                "items", Map.of(
                    "type", "array", "items", LISTED_MAIL_TEMPLATE_OUTPUT_SCHEMA)),
                List.of("page", "size", "total", "items")))
            .annotations(McpToolAnnotations.readOnly("List mail templates"))
            .permission(ignored -> Mono.just(true))
            .handler(this::listMailTemplates)
            .build();
    }

    private McpToolDefinition getMailTemplate() {
        return McpToolDefinition.builder()
            .name("get_mail_template")
            .title("Get a mail template")
            .description("Get a Halo mail template by ReasonType metadata name. ")
            .displayTitle("获取邮件模版详情")
            .displayDescription("按原因类型的资源名称获取邮件模版。")
            .inputSchema(objectSchema(
                Map.of("reasonTypeName", reasonTypeNameSchema()),
                List.of("reasonTypeName")))
            .outputSchema(LISTED_MAIL_TEMPLATE_OUTPUT_SCHEMA)
            .annotations(McpToolAnnotations.readOnly("Get a mail template"))
            .permission(ignored -> Mono.just(true))
            .handler(this::getMailTemplate)
            .build();
    }

    private McpToolDefinition updateMailTemplate() {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("reasonTypeName", reasonTypeNameSchema());
        properties.put("language", Map.of(
            "type", "string",
            "minLength", 1,
            "description", "Template language, such as default. Omitted values keep the current language; explicit null is invalid.",
            "default", "default"));
        properties.put("title", Map.of(
            "type", "string",
            "minLength", 1,
            "description", "Mail subject. Omitted values keep the current title; explicit null is invalid."));
        properties.put("htmlBody", Map.of(
            "type", "string",
            "description", "HTML body. Omitted values keep the current body; an empty string clears it; explicit null is invalid."));
        properties.put("rawBody", Map.of(
            "type", "string",
            "description", "Plain-text body. Omitted values keep the current body; an empty string clears it; explicit null is invalid."));
        return McpToolDefinition.builder()
            .name("update_mail_template")
            .title("Update a mail template")
            .description("Update a Halo mail template. Creates the customized template when it "
                + "does not exist, using the default template as the base. Omitted fields are left unchanged. "
                + "At least one patch field is required. Explicit null, unknown fields and non-string patch values are rejected.")
            .displayTitle("修改邮件模版")
            .displayDescription("修改自定义模版；至少提供一个字段；省略保持原值，空正文清空；拒绝显式 null、未知字段及非字符串。")
            .inputSchema(objectSchema(properties, List.of("reasonTypeName")))
            .outputSchema(NOTIFICATION_TEMPLATE_OUTPUT_SCHEMA)
            .annotations(new McpToolAnnotations(
                false, true, true, false, "Update a mail template"))
            .permission(ignored -> Mono.just(true))
            .handler(this::updateMailTemplate)
            .build();
    }

    private McpToolDefinition listSystemProperties() {
        return McpToolDefinition.builder()
            .name("list_system_properties")
            .title("List system properties")
            .description("List the fixed system properties available in mail templates.")
            .displayTitle("查询系统属性")
            .displayDescription("查询邮件模版可用的系统属性。")
            .inputSchema(objectSchema(Map.of(), List.of()))
            .outputSchema(objectSchema(Map.of(
                "items", Map.of("type", "array", "items", SYSTEM_PROPERTY_OUTPUT_SCHEMA)),
                List.of("items")))
            .annotations(McpToolAnnotations.readOnly("List system properties"))
            .permission(ignored -> Mono.just(true))
            .handler(invocation -> Mono.just(
                McpToolResult.success(Map.of("items", SYSTEM_PROPERTIES))))
            .build();
    }

    private McpToolDefinition restoreMailTemplate() {
        return McpToolDefinition.builder()
            .name("restore_mail_template")
            .title("Restore a mail template")
            .description("Restore the Halo mail template by ReasonType metadata name. "
                + "You MUST obtain the user's explicit confirmation immediately before calling this tool.")
            .displayTitle("还原邮件模版")
            .displayDescription("按原因类型的资源名称还原邮件模版，调用前必须获得用户明确确认。")
            .inputSchema(objectSchema(
                Map.of("reasonTypeName", reasonTypeNameSchema()),
                List.of("reasonTypeName")))
            .outputSchema(NOTIFICATION_TEMPLATE_OUTPUT_SCHEMA)
            .annotations(new McpToolAnnotations(
                false, true, true, false, "Restore a mail template"))
            .permission(ignored -> Mono.just(true))
            .handler(this::restoreMailTemplate)
            .build();
    }

    private McpToolDefinition verifyMailTemplate() {
        var properties = new LinkedHashMap<String, Object>();
        properties.put("reasonTypeName", reasonTypeNameSchema());
        return McpToolDefinition.builder()
            .name("verify_mail_template")
            .title("Verify a mail template")
            .description("Send a verification email for a Halo mail template by ReasonType metadata name.")
            .displayTitle("验证邮件模版")
            .displayDescription("按原因类型的元数据名称发送验证邮件。")
            .inputSchema(objectSchema(properties, List.of("reasonTypeName")))
            .outputSchema(objectSchema(Map.of(
                "reasonTypeName", Map.of("type", "string")),
                List.of("reasonTypeName")))
            .annotations(new McpToolAnnotations(
                false, false, false, false, "Verify a mail template"))
            .permission(ignored -> Mono.just(true))
            .handler(this::verifyMailTemplate)
            .build();
    }

    private Mono<McpToolResult> listMailTemplates(McpToolInvocation invocation) {
        return Mono.defer(() -> {
            var arguments = argumentsOf(invocation);
            var page = integer(arguments, "page", 1, 1, Integer.MAX_VALUE);
            var size = integer(arguments, "size", DEFAULT_PAGE_SIZE, 1, MAX_PAGE_SIZE);
            return mailTemplateService.listMailTemplates(page, size)
                .map(result -> McpToolResult.success(Map.of(
                    "page", result.getPage(),
                    "size", result.getSize(),
                    "total", result.getTotal(),
                    "items", result.getItems().stream()
                        .map(MailTemplateMcpToolProvider::listedMailTemplatePayload)
                        .toList())));
        }).onErrorMap(ResponseStatusException.class, MailTemplateMcpToolProvider::serviceError);
    }

    private Mono<McpToolResult> getMailTemplate(McpToolInvocation invocation) {
        return Mono.defer(() -> mailTemplateService.getMailTemplate(
                requiredString(argumentsOf(invocation), "reasonTypeName"))
            .map(mailTemplate -> McpToolResult.success(listedMailTemplatePayload(mailTemplate))))
            .onErrorMap(ResponseStatusException.class, MailTemplateMcpToolProvider::serviceError);
    }

    private Mono<McpToolResult> updateMailTemplate(McpToolInvocation invocation) {
        return Mono.defer(() -> {
            var arguments = argumentsOf(invocation);
            for (var name : arguments.keySet()) {
                if (!UPDATE_ARGUMENTS.contains(name)) {
                    throw invalid("Unknown template argument: " + name);
                }
            }
            var reasonTypeName = requiredString(arguments, "reasonTypeName");
            var language = optionalString(arguments, "language");
            var title = optionalString(arguments, "title");
            var htmlBody = optionalBody(arguments, "htmlBody");
            var rawBody = optionalBody(arguments, "rawBody");
            var patch = new MailTemplatePatch();
            patch.setLanguage(language);
            patch.setTitle(title);
            patch.setHtmlBody(htmlBody);
            patch.setRawBody(rawBody);
            return mailTemplateService.updateMailTemplate(reasonTypeName, patch)
                .map(saved -> McpToolResult.success(
                    notificationTemplatePayload(saved.getTemplate()), "MailTemplate updated"));
        }).onErrorMap(ResponseStatusException.class, MailTemplateMcpToolProvider::serviceError);
    }

    private Mono<McpToolResult> restoreMailTemplate(McpToolInvocation invocation) {
        return Mono.defer(() -> {
            var reasonTypeName = requiredString(argumentsOf(invocation), "reasonTypeName");
            return mailTemplateService.restoreMailTemplate(reasonTypeName)
                .then(Mono.defer(() -> mailTemplateService.getMailTemplate(reasonTypeName)))
                .map(restored -> McpToolResult.success(
                    notificationTemplatePayload(restored.getTemplate()), "MailTemplate restored"));
        }).onErrorMap(ResponseStatusException.class, MailTemplateMcpToolProvider::serviceError);
    }

    private Mono<McpToolResult> verifyMailTemplate(McpToolInvocation invocation) {
        return Mono.defer(() -> {
            var arguments = argumentsOf(invocation);
            var reasonTypeName = requiredString(arguments, "reasonTypeName");
            return mailTemplateService.verifyMailTemplatSend(reasonTypeName)
                .thenReturn(McpToolResult.success(Map.of(
                    "reasonTypeName", reasonTypeName
                ), "Verification mail sent"));
        }).onErrorMap(ResponseStatusException.class, MailTemplateMcpToolProvider::serviceError);
    }


    private static Map<String, Object> argumentsOf(McpToolInvocation invocation) {
        var arguments = invocation.arguments();
        return arguments == null ? Map.<String, Object>of() : arguments;
    }

    private static int integer(
        Map<String, Object> arguments,
        String name,
        int defaultValue,
        int minimum,
        int maximum) {
        var value = arguments.get(name);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Number number)
            || number.doubleValue() != number.intValue()
            || number.intValue() < minimum
            || number.intValue() > maximum) {
            throw invalid(name + " must be an integer between " + minimum + " and " + maximum);
        }
        return number.intValue();
    }


    private static String requiredString(Map<?, ?> arguments, String name) {
        var value = optionalString(arguments, name);
        if (value == null) {
            throw invalid(name + " must be a non-empty string");
        }
        return value;
    }

    private static String optionalString(Map<?, ?> arguments, String name) {
        if (!arguments.containsKey(name)) {
            return null;
        }
        var value = arguments.get(name);
        if (!(value instanceof String string) || string.isBlank()) {
            throw invalid(name + " must be a non-empty string");
        }
        return string;
    }

    private static String optionalBody(Map<?, ?> arguments, String name) {
        if (!arguments.containsKey(name)) {
            return null;
        }
        var value = arguments.get(name);
        if (!(value instanceof String string)) {
            throw invalid(name + " must be a string");
        }
        return string;
    }

    private static Map<String, Object> reasonTypePayload(ReasonType reasonType) {
        var metadata = reasonType.getMetadata();
        var spec = reasonType.getSpec();
        var result = new LinkedHashMap<String, Object>();
        result.put("name", metadata == null ? null : metadata.getName());
        result.put("displayName", spec == null ? null : spec.getDisplayName());
        result.put("description", spec == null ? null : spec.getDescription());
        result.put("properties", spec == null || spec.getProperties() == null
            ? List.of()
            : spec.getProperties().stream()
                .map(MailTemplateMcpToolProvider::propertyPayload)
                .toList());
        return result;
    }

    private static Map<String, Object> notificationTemplatePayload(
        NotificationTemplate notificationTemplate) {
        var metadata = notificationTemplate.getMetadata();
        var spec = notificationTemplate.getSpec();
        var reasonSelector = spec == null ? null : spec.getReasonSelector();
        var template = spec == null ? null : spec.getTemplate();

        var result = new LinkedHashMap<String, Object>();
        result.put("name", metadata == null ? null : metadata.getName());
        result.put("reasonSelector",
            reasonSelector == null ? null : reasonSelectorPayload(reasonSelector));
        result.put("template", template == null ? null : templatePayload(template));
        return result;
    }

    private static Map<String, Object> listedMailTemplatePayload(ListedMailTemplate mailTemplate) {
        var reasonType = mailTemplate.getReasonType();
        var template = mailTemplate.getTemplate();
        var result = new LinkedHashMap<String, Object>();
        result.put("reasonType", reasonType == null ? null : reasonTypePayload(reasonType));
        result.put("template", template == null ? null : notificationTemplatePayload(template));
        return result;
    }

    private static Map<String, Object> reasonSelectorPayload(
        NotificationTemplate.ReasonSelector reasonSelector) {
        var result = new LinkedHashMap<String, Object>();
        result.put("reasonType", reasonSelector.getReasonType());
        result.put("language", reasonSelector.getLanguage());
        return result;
    }

    private static Map<String, Object> templatePayload(NotificationTemplate.Template template) {
        var result = new LinkedHashMap<String, Object>();
        result.put("title", template.getTitle());
        result.put("htmlBody", template.getHtmlBody());
        result.put("rawBody", template.getRawBody());
        return result;
    }

    private static Map<String, Object> propertyPayload(ReasonType.ReasonProperty reasonProperty) {
        var result = new LinkedHashMap<String, Object>();
        result.put("name", reasonProperty.getName());
        result.put("description", reasonProperty.getDescription());
        result.put("optional", reasonProperty.isOptional());
        result.put("type", reasonProperty.getType());
        return result;
    }

    private static McpToolException invalid(String message) {
        return new McpToolException("INVALID_ARGUMENT", message);
    }

    private static McpToolException serviceError(ResponseStatusException error) {
        var code = switch (error.getStatusCode().value()) {
            case 400 -> "INVALID_ARGUMENT";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            default -> null;
        };
        if (code == null) {
            throw error;
        }
        return new McpToolException(code,
            error.getReason() == null ? error.getMessage() : error.getReason(), error);
    }

    private static Map<String, Object> reasonTypeNameSchema() {
        return Map.of(
            "type", "string",
            "minLength", 1,
            "description", "Metadata name of the ReasonType.");
    }

    private static Map<String, Object> reasonTypeOutputSchema() {
        var propertiesSchema = objectSchema(Map.of(
                "name", Map.of("type", "string", "minLength", 1),
                "type", Map.of("type", "string", "minLength", 1, "description", "Attribute value type, such as string, number, boolean, or object."),
                "description", Map.of(
                    "type", List.of("string", "null"),
                    "description", "Human-readable description of the attribute. Absent values are null."),
                "optional", Map.of("type", "boolean", "default", false, "description", "Whether the attribute may be absent from a reason.")),
            List.of("name", "description", "optional", "type"));

        return objectSchema(Map.of(
                "name", Map.of("type", "string", "description", "Metadata name"),
                "displayName", Map.of("type", "string", "minLength", 1),
                "description", Map.of("type", "string", "minLength", 1),
                "properties", Map.of("type", "array", "items", propertiesSchema)),
            List.of("name", "displayName", "description", "properties"));
    }

    private static Map<String, Object> notificationTemplateOutputSchema() {
        var reasonSelectorSchema = nullableObjectSchema(Map.of(
                "reasonType", Map.of("type", "string", "minLength", 1, "description", "ReasonType metadata.name this template applies to."),
                "language", Map.of("type", "string", "minLength", 1, "default", "default", "description", "Language tag this template applies to, or default for the fallback template.")),
            List.of("reasonType", "language"));
        var templateSchema = nullableObjectSchema(Map.of(
                "htmlBody", Map.of(
                    "type", List.of("string", "null"),
                    "description", "HTML body rendered for notification channels that support HTML."),
                "rawBody", Map.of(
                    "type", List.of("string", "null"),
                    "description", "Plain text or source body rendered for notification channels that do not use HTML."),
                "title", Map.of("type", "string", "minLength", 1, "description", "Rendered notification title.")),
            List.of("htmlBody", "rawBody", "title"));
        return objectSchema(Map.of(
                "name", Map.of("type", "string", "description", "Metadata name"),
                "reasonSelector", reasonSelectorSchema,
                "template", templateSchema),
            List.of("name", "reasonSelector", "template"));
    }

    private static Map<String, Object> systemProperty(String name, String type, String description) {
        var result = new LinkedHashMap<String, Object>();
        result.put("name", name);
        result.put("type", type);
        result.put("description", description);
        return result;
    }

    private static Map<String, Object> systemPropertyOutputSchema() {
        return objectSchema(Map.of(
                "name", Map.of("type", "string"),
                "type", Map.of("type", "string"),
                "description", Map.of("type", "string")),
            List.of("name", "type", "description"));
    }

    private static Map<String, Object> listedMailTemplateOutputSchema() {
        return objectSchema(Map.of(
                "reasonType", REASON_TYPE_OUTPUT_SCHEMA,
                "template", NOTIFICATION_TEMPLATE_OUTPUT_SCHEMA),
            List.of("reasonType", "template"));
    }

    private static Map<String, Object> nullableObjectSchema(
        Map<String, Object> properties, List<String> required) {
        return Map.of(
            "type", List.of("object", "null"),
            "properties", properties,
            "required", required,
            "additionalProperties", false);
    }

    private static Map<String, Object> nullableStringSchema() {
        return Map.of("type", List.of("string", "null"));
    }

    private static Map<String, Object> objectSchema(
        Map<String, Object> properties, List<String> required) {
        return Map.of(
            "type", "object",
            "properties", properties,
            "required", required,
            "additionalProperties", false);
    }
}

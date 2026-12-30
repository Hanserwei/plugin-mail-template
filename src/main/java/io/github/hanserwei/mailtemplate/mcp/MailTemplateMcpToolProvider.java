package io.github.hanserwei.mailtemplate.mcp;

import static io.github.hanserwei.mailtemplate.contract.Requests.*;
import static io.github.hanserwei.mailtemplate.mcp.MailPermissions.Permission.*;

import io.github.hanserwei.mailtemplate.contract.MailContracts.Versioned;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import io.github.hanserwei.mailtemplate.mcp.MailPermissions.Permission;
import io.github.hanserwei.mailtemplate.service.MailTemplateService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.mcpserver.api.McpToolAnnotations;
import run.halo.mcpserver.api.McpToolDefinition;
import run.halo.mcpserver.api.McpToolException;
import run.halo.mcpserver.api.McpToolProvider;
import run.halo.mcpserver.api.McpToolResult;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

public final class MailTemplateMcpToolProvider implements McpToolProvider {
    private static final Map<String, Object> TEXT = Map.of("type", "string", "minLength", 1);
    private static final Map<String, Object> BODY = Map.of("type", "string");
    private static final Map<String, Object> DRAFT = Map.of("title", TEXT, "htmlBody", BODY,
        "rawBody", BODY, "language", TEXT);
    private static final Map<String, Object> VARIABLES = Map.of("type", "object");
    private final MailTemplateService service;
    private final MailPermissions permissions;

    MailTemplateMcpToolProvider(MailTemplateService service, MailPermissions permissions) {
        this.service = service;
        this.permissions = permissions;
    }

    @Override
    public Flux<McpToolDefinition> tools() {
        var preview = new LinkedHashMap<>(DRAFT);
        preview.put("variables", VARIABLES);
        preview.put("includeFooter", Map.of("type", "boolean"));
        var verify = new LinkedHashMap<>(DRAFT);
        verify.put("variables", VARIABLES);
        verify.put("recipient", TEXT);
        var update = new LinkedHashMap<>(DRAFT);
        update.put("ifMatch", TEXT);

        return Flux.just(
            tool("list_system_properties", "List system variables", VIEW, false, Map.of(),
                (name, args) -> Mono.just(service.listSystemProperties())),
            tool("list_mail_templates", "List mail templates", VIEW, false, Map.of(
                "page", Map.of("type", "integer", "minimum", 1),
                "size", Map.of("type", "integer", "minimum", 1, "maximum", 100), "language", TEXT),
                (name, args) -> service.listMailTemplates(integer(args, "page", 1),
                    integer(args, "size", 20), string(args, "language"))),
            tool("get_mail_template", "Get template and ETag", VIEW, true, Map.of("language", TEXT),
                (name, args) -> service.getMailTemplate(name, string(args, "language"))),
            tool("update_mail_template", "Save a language override", MANAGE, true, update,
                (name, args) -> {
                    var etag = string(args, "ifMatch");
                    args.remove("ifMatch");
                    return service.updateMailTemplate(name, draft(args), etag);
                }),
            tool("restore_mail_template", "Remove one language override", MANAGE, true,
                Map.of("language", TEXT, "ifMatch", TEXT),
                (name, args) -> service.restoreMailTemplate(name, string(args, "language"),
                    string(args, "ifMatch")).thenReturn(Map.of("restored", true))),
            tool("validate_mail_template", "Validate a draft without saving", MANAGE, true, DRAFT,
                (name, args) -> service.validateMailTemplate(name, draft(args))),
            tool("preview_mail_template", "Render a draft with sample variables", MANAGE, true,
                preview, (name, args) -> service.previewMailTemplate(name, simulation(args, false, null))),
            tool("verify_mail_template", "Send one test email using a saved template or draft",
                VERIFY, true, verify, (name, args) ->
                    service.verifyMailTemplateSend(name, simulation(args, true, null))
                        .thenReturn(Map.of("reasonTypeName", name))));
    }

    private McpToolDefinition tool(String name, String title, Permission permission, boolean single,
                                   Map<String, Object> properties,
                                   BiFunction<String, ObjectNode, Mono<?>> execute) {
        var inputs = new LinkedHashMap<>(properties);
        if (single) {
            inputs.put("reasonTypeName", TEXT);
        }
        boolean send = permission == VERIFY;
        boolean mutates = name.equals("restore_mail_template") || name.equals("update_mail_template");
        return McpToolDefinition.builder().name(name).title(title).description(title)
            .inputSchema(Map.of("type", "object", "properties", inputs, "additionalProperties", false,
                "required", single ? List.of("reasonTypeName") : List.of()))
            .outputSchema(Map.of("type", "object", "properties", Map.of(),
                "additionalProperties", true))
            .annotations(new McpToolAnnotations(!mutates && !send, mutates, !send, send, title))
            .permission(invocation -> permissions.allowed(permission))
            .handler(invocation -> permissions.allowed(permission).flatMap(allowed -> {
                if (!allowed) {
                    throw new McpToolException("FORBIDDEN", "没有该邮件模板操作的权限");
                }
                var args = JSON.valueToTree(invocation.arguments()).asObject();
                fields(args, inputs.keySet().toArray(String[]::new));
                var reason = single ? required(args, "reasonTypeName") : null;
                args.remove("reasonTypeName");
                return execute.apply(reason, args).map(MailTemplateMcpToolProvider::success);
            }).onErrorMap(TemplateProblem.class, e -> {
                var p = e.problem();
                var location = p.field() == null ? "" : " (%s %d,%d)".formatted(
                    p.field(), p.line(), p.column());
                return new McpToolException(p.code(), p.title() + location);
            })).build();
    }

    private static McpToolResult success(Object result) {
        var payload = JSON.convertValue(result instanceof Versioned v ? v.detail() : result,
            new TypeReference<Map<String, Object>>() {});
        if (result instanceof Versioned v) {
            payload.put("etag", v.etag());
        }
        return McpToolResult.success(payload);
    }

    private static int integer(JsonNode args, String name, int fallback) {
        if (!args.has(name)) {
            return fallback;
        }
        var value = args.get(name);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw TemplateProblem.bad(name + " 必须是整数");
        }
        return value.asInt();
    }
}

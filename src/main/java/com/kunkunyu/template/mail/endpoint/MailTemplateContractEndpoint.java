package com.kunkunyu.template.mail.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.kunkunyu.template.mail.ListedMailTemplate;
import com.kunkunyu.template.mail.service.MailTemplatePatch;
import com.kunkunyu.template.mail.service.MailTemplateService;
import com.kunkunyu.template.mail.service.MailTemplateSystemProperty;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;

@Component
@RequiredArgsConstructor
public class MailTemplateContractEndpoint implements CustomEndpoint {

    private final MailTemplateService mailTemplateService;

    private static final Set<String> PATCH_FIELDS =
        Set.of("title", "htmlBody", "rawBody", "language");

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        final var tag = "console.api.mail-template.halo.run/v1alpha1/MailTemplate";
        return SpringdocRouteBuilder.route()
            .GET("mailtemplates", this::list, builder -> builder
                .operationId("ListMailTemplates")
                .tag(tag)
                .description("分页查询邮件模板；每项包含原因类型、当前有效模板及是否自定义。")
                .parameter(parameterBuilder().name("page").in(ParameterIn.QUERY)
                    .description("页码，从 1 开始，默认 1。")
                    .implementation(Integer.class))
                .parameter(parameterBuilder().name("size").in(ParameterIn.QUERY)
                    .description("每页条数，1 到 100，默认 20。")
                    .implementation(Integer.class))
                .response(responseBuilder().responseCode("200")
                    .description("邮件模板分页结果。")
                    .implementation(MailTemplatePage.class))
                .response(responseBuilder().responseCode("400").description("分页参数无效。"))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少查看权限。")))
            .GET("mailtemplates/{reasonTypeName}", this::get, builder -> builder
                .operationId("GetMailTemplate")
                .tag(tag)
                .description("按原因类型资源名称获取当前有效邮件模板。")
                .parameter(reasonTypeParameter())
                .response(responseBuilder().responseCode("200")
                    .description("原因类型、有效模板和自定义状态。")
                    .implementation(ListedMailTemplate.class))
                .response(responseBuilder().responseCode("400").description("原因类型名称无效。"))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少查看权限。"))
                .response(responseBuilder().responseCode("404")
                    .description("原因类型或有效模板不存在。")))
            .PUT("mailtemplates/{reasonTypeName}", this::update, builder -> builder
                .operationId("UpdateMailTemplate")
                .tag(tag)
                .description("修改自定义模板；首次修改基于当前有效默认模板创建覆盖。"
                    + "至少提供一个字段；省略字段保留原值，空正文清空对应内容，显式 null 返回 400。")
                .parameter(reasonTypeParameter())
                .requestBody(patchRequestBody())
                .response(responseBuilder().responseCode("200")
                    .description("更新后的原因类型、有效模板和自定义状态。")
                    .implementation(ListedMailTemplate.class))
                .response(responseBuilder().responseCode("400")
                    .description("请求体或模板内容无效。"))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少管理权限。"))
                .response(responseBuilder().responseCode("404")
                    .description("原因类型或基础模板不存在。"))
                .response(responseBuilder().responseCode("409")
                    .description("模板并发修改冲突。")))
            .DELETE("mailtemplates/{reasonTypeName}", this::restore, builder -> builder
                .operationId("RestoreMailTemplate")
                .tag(tag)
                .description("删除该原因类型的自定义覆盖，恢复默认模板。")
                .parameter(reasonTypeParameter())
                .response(responseBuilder().responseCode("204")
                    .description("已恢复默认模板，无响应体。"))
                .response(responseBuilder().responseCode("400").description("原因类型名称无效。"))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少管理权限。"))
                .response(responseBuilder().responseCode("404")
                    .description("原因类型或基础模板不存在。"))
                .response(responseBuilder().responseCode("409")
                    .description("模板并发修改冲突。")))
            .POST("mailtemplates/{reasonTypeName}/validate", this::validate, builder -> builder
                .operationId("ValidateMailTemplate")
                .tag(tag)
                .description("将请求字段应用到当前有效模板后验证内容；不保存，也不发送邮件。")
                .parameter(reasonTypeParameter())
                .requestBody(patchRequestBody())
                .response(responseBuilder().responseCode("200")
                    .description("模板内容有效。")
                    .implementation(ValidationResult.class))
                .response(responseBuilder().responseCode("400")
                    .description("请求体或模板内容无效。"))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少管理权限。"))
                .response(responseBuilder().responseCode("404")
                    .description("原因类型或有效模板不存在。")))
            .POST("mailtemplates/{reasonTypeName}/verify-send", this::verifySend, builder -> builder
                .operationId("VerifySendMailTemplate")
                .tag(tag)
                .description("使用当前有效模板向当前登录用户发送验证邮件。无需请求体。")
                .parameter(reasonTypeParameter())
                .response(responseBuilder().responseCode("200")
                    .description("已发送验证邮件，无响应体。"))
                .response(responseBuilder().responseCode("400")
                    .description("模板内容或当前用户邮件设置无效。"))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少验证发送权限。"))
                .response(responseBuilder().responseCode("404")
                    .description("原因类型或有效模板不存在。")))
            .GET("system-properties", this::systemProperties, builder -> builder
                .operationId("ListMailTemplateSystemProperties")
                .tag(tag)
                .description("查询邮件模板可使用的系统属性名称、类型和说明。")
                .response(responseBuilder().responseCode("200")
                    .description("可用系统属性。")
                    .implementation(SystemProperties.class))
                .response(responseBuilder().responseCode("401").description("未登录。"))
                .response(responseBuilder().responseCode("403").description("缺少查看权限。")))
            .build();
    }

    private Mono<ServerResponse> list(ServerRequest request) {
        return Mono.defer(() -> mailTemplateService.listMailTemplates(
                integerQuery(request, "page", 1), integerQuery(request, "size", 20)))
            .flatMap(result -> ServerResponse.ok().bodyValue(new MailTemplatePage(
                result.getPage(), result.getSize(), result.getTotal(), result.getItems())));
    }

    private Mono<ServerResponse> get(ServerRequest request) {
        return mailTemplateService.getMailTemplate(request.pathVariable("reasonTypeName"))
            .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> update(ServerRequest request) {
        return readPatch(request)
            .flatMap(patch -> mailTemplateService.updateMailTemplate(
                request.pathVariable("reasonTypeName"), patch))
            .flatMap(result -> ServerResponse.ok().bodyValue(result));
    }

    private Mono<ServerResponse> restore(ServerRequest request) {
        return mailTemplateService.restoreMailTemplate(request.pathVariable("reasonTypeName"))
            .then(ServerResponse.noContent().build());
    }

    private Mono<ServerResponse> validate(ServerRequest request) {
        return readPatch(request)
            .flatMap(patch -> mailTemplateService.validateMailTemplate(
                request.pathVariable("reasonTypeName"), patch))
            .then(ServerResponse.ok().bodyValue(new ValidationResult(true)));
    }

    private Mono<ServerResponse> verifySend(ServerRequest request) {
        return mailTemplateService.verifyMailTemplatSend(request.pathVariable("reasonTypeName"))
            .then(ServerResponse.ok().build());
    }

    private Mono<ServerResponse> systemProperties(ServerRequest request) {
        return ServerResponse.ok().bodyValue(
            new SystemProperties(mailTemplateService.listSystemProperties()));
    }

    private static Mono<MailTemplatePatch> readPatch(ServerRequest request) {
        return request.bodyToMono(JsonNode.class)
            .switchIfEmpty(Mono.error(new ServerWebInputException("Request body is required")))
            .map(body -> {
                if (!body.isObject()) {
                    throw new ServerWebInputException("Request body must be an object");
                }
                var fields = body.fieldNames();
                while (fields.hasNext()) {
                    var name = fields.next();
                    if (!PATCH_FIELDS.contains(name)) {
                        throw new ServerWebInputException("Unknown template field: " + name);
                    }
                }
                var patch = new MailTemplatePatch();
                patch.setTitle(patchString(body, "title"));
                patch.setHtmlBody(patchString(body, "htmlBody"));
                patch.setRawBody(patchString(body, "rawBody"));
                patch.setLanguage(patchString(body, "language"));
                return patch;
            });
    }

    private static String patchString(JsonNode body, String name) {
        var value = body.get(name);
        if (value == null) {
            return null;
        }
        if (!value.isTextual()) {
            throw new ServerWebInputException(name + " must be a string");
        }
        return value.textValue();
    }

    private static int integerQuery(ServerRequest request, String name, int defaultValue) {
        var value = request.queryParam(name);
        if (value.isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.get());
        } catch (NumberFormatException error) {
            throw new ServerWebInputException(name + " must be an integer", null, error);
        }
    }

    private static org.springdoc.core.fn.builders.parameter.Builder reasonTypeParameter() {
        return parameterBuilder().name("reasonTypeName").in(ParameterIn.PATH)
            .required(true)
            .description("ReasonType 的 metadata.name。")
            .implementation(String.class);
    }

    private static org.springdoc.core.fn.builders.requestbody.Builder patchRequestBody() {
        return requestBodyBuilder().required(true)
            .description("仅接受 title/htmlBody/rawBody/language，字段值必须为字符串；"
                + "显式 null、未知字段及其他类型返回 400。省略字段保持原值，"
                + "htmlBody/rawBody 允许空字符串。PUT 至少提供一个字段，validate 允许空对象。")
            .implementation(MailTemplateRequest.class);
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion("console.api.mail-template.halo.run/v1alpha1");
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    public record MailTemplateRequest(
        @Schema(description = "邮件标题；省略保持原值，显式 null 无效。", minLength = 1)
        String title,
        @Schema(description = "HTML 正文；省略保持原值，空字符串清空，显式 null 无效。")
        String htmlBody,
        @Schema(description = "纯文本正文；省略保持原值，空字符串清空，显式 null 无效。")
        String rawBody,
        @Schema(description = "模板语言，例如 default；省略保持原值，显式 null 无效。",
            minLength = 1)
        String language) {
    }

    public record MailTemplatePage(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1") int page,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1", maximum = "100") int size,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0") long total,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<ListedMailTemplate> items) {
    }

    public record ValidationResult(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, allowableValues = "true") boolean valid) {
    }

    public record SystemProperties(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<MailTemplateSystemProperty> items) {
    }
}

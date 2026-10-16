package com.kunkunyu.template.mail.endpoint;

import com.kunkunyu.template.mail.service.MailTemplateService;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;

@Slf4j
@Component
@RequiredArgsConstructor
public class MailTemplateEndpoint implements CustomEndpoint {

    private final MailTemplateService mailTemplateService;



    @Override
    public RouterFunction<ServerResponse> endpoint() {
        final var tag = "api.mail.template.kunkunyu.com/v1alpha1/MailTemplate";
        return SpringdocRouteBuilder.route()
            .POST("mailtemplates/{reasonTypeName}/verify-send", this::verifySend,
                builder -> builder.operationId("VerifySend")
                    .tag(tag)
                    .description("兼容入口：使用当前有效模板向当前登录用户发送验证邮件，无需请求体。")
                    .parameter(parameterBuilder().name("reasonTypeName")
                        .in(ParameterIn.PATH)
                        .required(true)
                        .description("ReasonType 的 metadata.name。")
                        .implementation(String.class))
                    .response(responseBuilder().responseCode("200")
                        .description("已发送验证邮件，无响应体。"))
                    .response(responseBuilder().responseCode("400")
                        .description("模板内容或当前用户邮件设置无效。"))
                    .response(responseBuilder().responseCode("401").description("未登录。"))
                    .response(responseBuilder().responseCode("403")
                        .description("缺少验证发送权限。"))
                    .response(responseBuilder().responseCode("404")
                        .description("原因类型或有效模板不存在。"))
            ).build();
    }

    private Mono<ServerResponse> verifySend(ServerRequest request) {
        var reasonTypeName = request.pathVariable("reasonTypeName");
        return mailTemplateService.verifyMailTemplatSend(reasonTypeName)
            .then(ServerResponse.ok().build());
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion("api.mail.template.kunkunyu.com/v1alpha1");
    }
}

package io.github.hanserwei.mailtemplate.endpoint;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.*;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.bad;
import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;

import io.github.hanserwei.mailtemplate.contract.Requests;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import io.github.hanserwei.mailtemplate.service.MailTemplateService;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.util.Set;
import org.springdoc.webflux.core.fn.SpringdocRouteBuilder;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

@Component
public final class MailTemplateContractEndpoint implements CustomEndpoint {
    private static final String API = "console.api.mail-template.halo.run/v1alpha1";
    private static final String TAG = API + "/MailTemplate";
    private static final String ITEM = "mailtemplates/{reasonTypeName}";
    private final MailTemplateService service;

    public MailTemplateContractEndpoint(MailTemplateService service) {
        this.service = service;
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion(API);
    }

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        return SpringdocRouteBuilder.route()
            .GET("mailtemplates", this::list, op -> op.tag(TAG).operationId("ListMailTemplates")
                .parameter(query("page", Integer.class)).parameter(query("size", Integer.class))
                .parameter(query("language", String.class)).response(ok(Page.class)))
            .GET(ITEM, this::get, op -> op.tag(TAG).operationId("GetMailTemplate")
                .parameter(reason()).parameter(query("language", String.class)).response(ok(Detail.class)))
            .PUT(ITEM, this::update, op -> op.tag(TAG).operationId("UpdateMailTemplate")
                .parameter(reason()).parameter(ifMatch()).requestBody(body(Draft.class, true))
                .response(ok(Detail.class)))
            .DELETE(ITEM, this::restore, op -> op.tag(TAG).operationId("RestoreMailTemplate")
                .parameter(reason()).parameter(query("language", String.class)).parameter(ifMatch())
                .response(responseBuilder().responseCode("204").description("已还原")))
            .POST(ITEM + "/validate", this::validate, op -> op.tag(TAG).operationId("ValidateMailTemplate")
                .parameter(reason()).requestBody(body(Draft.class, true)).response(ok(Validation.class)))
            .POST(ITEM + "/preview", this::preview, op -> op.tag(TAG).operationId("PreviewMailTemplate")
                .parameter(reason()).requestBody(body(RenderRequest.class, true)).response(ok(Preview.class)))
            .POST(ITEM + "/verify-send", this::verifyMailTemplateSend, op -> op.tag(TAG)
                .operationId("VerifySendMailTemplate").parameter(reason())
                .parameter(query("language", String.class)).requestBody(body(VerifyRequest.class, false))
                .response(responseBuilder().responseCode("200").description("已提交到 SMTP")))
            .GET("system-properties", req -> json(service.listSystemProperties()), op -> op.tag(TAG)
                .operationId("ListMailTemplateSystemProperties").response(ok(Properties.class)))
            .GET("mailtemplatebundles", req -> service.exportBundle().flatMap(bundle ->
                ServerResponse.ok().cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"mail-templates.json\"")
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(bundle)),
                op -> op.tag(TAG).operationId("ExportMailTemplates").response(ok(Bundle.class)))
            .POST("mailtemplatebundles", this::importBundle, op -> op.tag(TAG)
                .operationId("ImportMailTemplates").requestBody(body(Bundle.class, true))
                .response(ok(ImportResult.class)))
            .build().filter((req, next) -> Mono.defer(() -> next.handle(req))
                .onErrorMap(DataBufferLimitException.class, e -> TemplateProblem.tooLarge())
                .onErrorMap(JacksonException.class, e -> bad("JSON 格式无效"))
                .onErrorMap(IllegalArgumentException.class, e -> bad("参数无效"))
                .onErrorResume(TemplateProblem.class, e -> ServerResponse.status(e.getStatusCode())
                    .cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .bodyValue(e.problem())));
    }

    private Mono<ServerResponse> list(ServerRequest req) {
        queries(req, "page", "size", "language");
        return service.listMailTemplates(Integer.parseInt(req.queryParam("page").orElse("1")),
            Integer.parseInt(req.queryParam("size").orElse("20")), language(req))
            .flatMap(MailTemplateContractEndpoint::json);
    }

    private Mono<ServerResponse> get(ServerRequest req) {
        queries(req, "language");
        return service.getMailTemplate(name(req), language(req)).flatMap(MailTemplateContractEndpoint::detail);
    }

    private Mono<ServerResponse> update(ServerRequest req) {
        queries(req);
        return read(req, true, 4_194_304).flatMap(node ->
            service.updateMailTemplate(name(req), Requests.draft(node), match(req)))
            .flatMap(MailTemplateContractEndpoint::detail);
    }

    private Mono<ServerResponse> restore(ServerRequest req) {
        queries(req, "language");
        return service.restoreMailTemplate(name(req), language(req), match(req))
            .then(ServerResponse.noContent().build());
    }

    private Mono<ServerResponse> validate(ServerRequest req) {
        queries(req);
        return read(req, true, 4_194_304)
            .flatMap(node -> service.validateMailTemplate(name(req), Requests.draft(node)))
            .flatMap(MailTemplateContractEndpoint::json);
    }

    private Mono<ServerResponse> preview(ServerRequest req) {
        queries(req);
        return read(req, true, 4_194_304).flatMap(node ->
            service.previewMailTemplate(name(req), Requests.simulation(node, false, null)))
            .flatMap(MailTemplateContractEndpoint::json);
    }

    private Mono<ServerResponse> verifyMailTemplateSend(ServerRequest req) {
        queries(req, "language");
        return read(req, false, 4_194_304).flatMap(node ->
            service.verifyMailTemplateSend(name(req), Requests.simulation(node, true, language(req))))
            .then(ServerResponse.ok().cacheControl(CacheControl.noStore()).build());
    }

    private Mono<ServerResponse> importBundle(ServerRequest req) {
        queries(req);
        return read(req, true, 8_388_608).map(Requests::bundle).flatMap(service::importBundle)
            .flatMap(MailTemplateContractEndpoint::json);
    }

    private static Mono<JsonNode> read(ServerRequest req, boolean required, int limit) {
        return DataBufferUtils.join(req.bodyToFlux(DataBuffer.class), limit).map(buffer -> {
            try {
                if (buffer.readableByteCount() > limit) {
                    throw TemplateProblem.tooLarge();
                }
                var bytes = new byte[buffer.readableByteCount()];
                buffer.read(bytes);
                if (bytes.length == 0 && !required) {
                    return (JsonNode) JSON.createObjectNode();
                }
                if (!req.headers().contentType().map(MediaType.APPLICATION_JSON::isCompatibleWith)
                    .orElse(false)) {
                    throw bad("请求体必须使用 application/json");
                }
                return JSON.readTree(bytes);
            } finally {
                DataBufferUtils.release(buffer);
            }
        }).switchIfEmpty(required ? Mono.error(bad("缺少请求体")) : Mono.just(JSON.createObjectNode()));
    }

    private static String name(ServerRequest req) {
        return req.pathVariable("reasonTypeName");
    }

    private static String match(ServerRequest req) {
        return req.headers().firstHeader(HttpHeaders.IF_MATCH);
    }

    private static String language(ServerRequest req) {
        return req.queryParam("language").orElse(null);
    }

    private static void queries(ServerRequest req, String... allowed) {
        var names = Set.of(allowed);
        req.queryParams().forEach((key, values) -> {
            if (!names.contains(key) || values.size() != 1 || values.getFirst() == null
                || values.getFirst().isBlank()) {
                throw bad("查询参数无效");
            }
        });
    }

    private static Mono<ServerResponse> detail(Versioned versioned) {
        return ServerResponse.ok().cacheControl(CacheControl.noStore()).eTag(versioned.etag())
            .contentType(MediaType.APPLICATION_JSON).bodyValue(versioned.detail());
    }

    private static Mono<ServerResponse> json(Object data) {
        return ServerResponse.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.APPLICATION_JSON).bodyValue(data);
    }

    private static org.springdoc.core.fn.builders.parameter.Builder reason() {
        return parameterBuilder().in(ParameterIn.PATH).name("reasonTypeName")
            .required(true).implementation(String.class);
    }

    private static org.springdoc.core.fn.builders.parameter.Builder ifMatch() {
        return parameterBuilder().in(ParameterIn.HEADER).name(HttpHeaders.IF_MATCH).implementation(String.class);
    }

    private static org.springdoc.core.fn.builders.parameter.Builder query(String name, Class<?> type) {
        return parameterBuilder().in(ParameterIn.QUERY).name(name).implementation(type);
    }

    private static org.springdoc.core.fn.builders.requestbody.Builder body(Class<?> type, boolean required) {
        return requestBodyBuilder().required(required).implementation(type);
    }

    private static org.springdoc.core.fn.builders.apiresponse.Builder ok(Class<?> type) {
        return responseBuilder().responseCode("200").implementation(type);
    }
}

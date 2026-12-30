package io.github.hanserwei.mailtemplate.endpoint;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.SYSTEM_PROPERTIES;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static org.junit.jupiter.api.Assertions.*;

import io.github.hanserwei.mailtemplate.service.TemplateFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import tools.jackson.databind.JsonNode;

class MailTemplateContractEndpointTest extends TemplateFixture {
    private static final String ITEM = "/mailtemplates/" + LOGIN;
    private WebTestClient http;

    @BeforeEach
    void bind() {
        var endpoint = new MailTemplateContractEndpoint(service);
        assertEquals("console.api.mail-template.halo.run/v1alpha1", endpoint.groupVersion().toString());
        http = WebTestClient.bindToRouterFunction(endpoint.endpoint()).build();
    }

    private static JsonNode body(WebTestClient.ResponseSpec response) {
        return JSON.readTree(response.expectBody().returnResult().getResponseBody());
    }

    private WebTestClient.ResponseSpec post(String path, String json) {
        return http.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange();
    }

    @Test
    void listGetAndPropertiesExposeOnlyPublicContract() {
        var page = body(http.get().uri("/mailtemplates").exchange().expectStatus().isOk());
        assertEquals(1, page.get("page").asInt());
        assertEquals(20, page.get("size").asInt());
        assertEquals(1, page.get("total").asInt());
        assertEquals(LOGIN, page.at("/items/0/reasonType/metadata/name").asString());
        assertFalse(page.at("/items/0/customized").asBoolean());
        var detail = body(http.get().uri(ITEM + "?language=en").exchange().expectStatus().isOk()
            .expectHeader().exists("ETag"));
        assertEquals("en", detail.get("targetLanguage").asString());
        assertEquals("default", detail.get("sourceLanguage").asString());
        var properties = body(http.get().uri("/system-properties").exchange().expectStatus().isOk());
        assertEquals(JSON.valueToTree(SYSTEM_PROPERTIES), properties.get("items"));
        http.get().uri("/mailtemplates/missing").exchange().expectStatus().isNotFound();
    }

    @ParameterizedTest
    @ValueSource(strings = {"?page=0", "?page=a", "?size=101", "?size=-2", "?language=", "?page=1&page=2"})
    void rejectsInvalidPaginationAndQueries(String query) {
        http.get().uri("/mailtemplates" + query).exchange().expectStatus().isBadRequest();
    }

    @Test
    void conditionalSaveAndRestoreWithLanguageAndEtag() {
        var etag = http.get().uri(ITEM + "?language=en").exchange().expectBody().returnResult()
            .getResponseHeaders().getETag();
        var put = http.put().uri(ITEM).header("If-Match", etag).contentType(MediaType.APPLICATION_JSON)
            .bodyValue("{\"language\":\"en\",\"title\":\"Updated\",\"htmlBody\":\"\"}").exchange()
            .expectStatus().isOk().expectBody().returnResult();
        var after = put.getResponseHeaders().getETag();
        assertNotEquals(etag, after);
        var saved = JSON.readTree(put.getResponseBody());
        assertEquals("Updated", saved.at("/template/spec/template/title").asString());
        assertEquals("", saved.at("/template/spec/template/htmlBody").asString());
        assertTrue(saved.get("customized").asBoolean());
        assertEquals("en", saved.at("/customizedLanguages/0").asString());
        assertEquals("default", saved.at("/defaultTemplate/language").asString());
        assertEquals("基础-[(${code})]", saved.at("/defaultTemplate/title").asString());
        assertFalse(saved.at("/defaultTemplate").has("metadata"));
        http.delete().uri(ITEM + "?language=en").header("If-Match", etag).exchange()
            .expectStatus().isEqualTo(412);
        http.delete().uri(ITEM + "?language=en").header("If-Match", after).exchange()
            .expectStatus().isNoContent().expectBody().isEmpty();
        http.delete().uri(ITEM).exchange().expectStatus().isNoContent().expectBody().isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"title\":null}", "{\"language\":42}", "{\"rawBody\":false}",
        "[]", "{\"unknown\":1}", "{\"title\":\" \"}", "{\"title\":\"a\",\"title\":\"b\"}",
        "{\"language\":\"zh-CN\"}", "{", "null", "{}{}"})
    void rejectsInvalidPuts(String json) {
        http.put().uri(ITEM).contentType(MediaType.APPLICATION_JSON).bodyValue(json)
            .exchange().expectStatus().isBadRequest().expectHeader()
            .contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void validateReturnsFieldAndOriginalOneBasedCoordinates() {
        assertTrue(body(post(ITEM + "/validate", "{}").expectStatus().isOk()).get("valid").asBoolean());
        for (var field : new String[]{"title", "rawBody", "htmlBody"}) {
            var text = field.equals("title") ? "[(${missing})]" : "ok\n [(${missing})]";
            var input = JSON.createObjectNode().put(field, text);
            var error = body(post(ITEM + "/validate", input.toString()).expectStatus().isBadRequest()
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
            assertEquals(field, error.get("field").asString());
            assertEquals(field.equals("title") ? 1 : 2, error.get("line").asInt());
            assertEquals(field.equals("title") ? 5 : 6, error.get("column").asInt());
            assertFalse(error.toString().contains("missing"));
        }
        post(ITEM + "/validate", "{\"variables\":{}}").expectStatus().isBadRequest();
        http.post().uri(ITEM + "/validate").exchange().expectStatus().isBadRequest();
    }

    @Test
    void previewRendersInMemoryWithOptionalSimulatedFooter() {
        var output = body(post(ITEM + "/preview", """
            {"language":"zh_CN","title":"[(${site.title})]","variables":{"code":"abc"},
             "includeFooter":true,"rawBody":"test [(${code})]"}
            """).expectStatus().isOk().expectHeader().valueEquals("Cache-Control", "no-store"));
        assertEquals("站点", output.get("renderedTitle").asString());
        assertEquals("test abc", output.get("renderedRawBody").asString());
        assertTrue(output.get("renderedHtmlBody").asString().contains("<b>abc</b>"));
        assertTrue(output.get("renderedHtmlBody").asString().contains("example.invalid/unsubscribe"));
        assertEquals("LANGUAGE_FALLBACK", output.at("/warnings/0").asString());
        var saved = body(post(ITEM + "/preview", "{}").expectStatus().isOk());
        assertEquals("基础-DEMO-CODE", saved.get("renderedTitle").asString());
        assertEquals("<b>DEMO-CODE</b>", saved.get("renderedHtmlBody").asString());
        assertTrue(deliveries.isEmpty());
        post(ITEM + "/preview", "{\"variables\":{\"site\":{}}}").expectStatus().isBadRequest();
        post(ITEM + "/preview", "{\"recipient\":\"other\"}").expectStatus().isBadRequest();
        post(ITEM + "/preview", "{\"title\":\"[(${unknown})]\"}").expectStatus().isEqualTo(422)
            .expectHeader().valueEquals("Cache-Control", "no-store");
    }

    @Test
    void verifySendIsBodylessOrUsesExplicitDraftRecipientAndVariables() {
        http.post().uri(ITEM + "/verify-send").exchange().expectStatus().isOk().expectBody().isEmpty();
        assertNull(deliveries.getFirst());
        post(ITEM + "/verify-send?language=default", """
            {"recipient":"test@example.invalid","title":"[(${code})]","variables":{"code":"hello"}}
            """).expectStatus().isOk().expectBody().isEmpty();
        assertEquals("test@example.invalid", deliveries.getLast());
        assertEquals("hello", messages.getLast().renderedTitle());
        post(ITEM + "/verify-send?language=en", "{\"language\":\"zh_CN\"}").expectStatus().isBadRequest();
        post(ITEM + "/verify-send", "{\"bcc\":\"bad\"}").expectStatus().isBadRequest();
        http.post().uri(ITEM + "/verify-send?language=fr").exchange().expectStatus().isNotFound();
        assertEquals(2, deliveries.size());
    }

    @Test
    void importsAndDownloadsPortableJsonAndRejectsDuplicates() {
        var item = """
            {"reasonTypeName":"login-email-code","language":"en","title":"Hi","htmlBody":"","rawBody":"Hi"}
            """;
        var bundle = "{\"apiVersion\":\"mail-template.halo.run/v1\",\"items\":[%s]}";
        post("/mailtemplatebundles", bundle.formatted(item + "," + item)).expectStatus().isBadRequest();
        post("/mailtemplatebundles", "{\"items\":[]}").expectStatus().isBadRequest();
        var result = body(post("/mailtemplatebundles", bundle.formatted(item)).expectStatus().isOk());
        assertEquals(1, result.get("imported").asInt());
        var exported = body(http.get().uri("/mailtemplatebundles").exchange().expectStatus().isOk()
            .expectHeader().exists("Content-Disposition"));
        assertEquals(JSON.readTree(bundle.formatted(item)), exported);
    }
}

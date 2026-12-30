package io.github.hanserwei.mailtemplate.contract;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import run.halo.app.core.extension.Role;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

class ConsoleContractTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final YAMLMapper YAML = YAMLMapper.builder().build();
    private static final String GROUP = "console.api.mail-template.halo.run";
    private static final String ITEM = "/mailtemplates/{reasonTypeName}";

    private static InputStream resource(String path) {
        var stream = ConsoleContractTest.class.getResourceAsStream("/" + path);
        assertNotNull(stream, path);
        return stream;
    }

    @Test
    void preservesPluginIdentityAndPackagesTheEsmBundle() {
        var plugin = YAML.readTree(resource("plugin.yaml"));
        assertEquals("plugin-mail-template", plugin.at("/metadata/name").asString());
        assertEquals(OverrideKey.OWNER, plugin.at("/metadata/name").asString());
        assertEquals(">=2.28.0", plugin.at("/spec/requires").asString());
        assertFalse(plugin.at("/spec/enabled").asBoolean());
        var manifest = JSON.readTree(resource("ui/ui-plugin.json"));
        assertEquals("esm", manifest.required("format").asString());
        for (var part : Set.of("entry", "style")) {
            var path = manifest.required(part).asString();
            assertTrue(path.startsWith("./"));
            assertNotNull(getClass().getResource("/ui/" + path.substring(2)), path);
        }
    }

    @Test
    void keepsTheThreeOriginalRolesAndRestrictsEachToItsOwnOperations() {
        try (var roles = YAML.readerFor(JsonNode.class)
            .<JsonNode>readValues(resource("extensions/role-template.yaml"))) {
            var byName = roles.readAll().stream()
                .collect(Collectors.toMap(role -> role.at("/metadata/name").asString(), role -> role));
            assertEquals(3, byName.size());
            checkRole(byName, "view", """
                [{"resources":["mailtemplates","system-properties","mailtemplatebundles"],"verbs":["get","list"]}]
                """);
            checkRole(byName, "manage", """
                [{"resources":["mailtemplates"],"verbs":["update","delete"]},
                 {"resources":["mailtemplates/validate","mailtemplates/preview","mailtemplatebundles"],"verbs":["create"]}]
                """);
            checkRole(byName, "verify", """
                [{"resources":["mailtemplates/verify-send"],"verbs":["create"]}]
                """);
        }
    }

    private static void checkRole(Map<String, JsonNode> roles, String permission, String rules) {
        var role = roles.get("mail-template-role-" + permission);
        assertNotNull(role);
        assertEquals("Role", role.required("kind").asString());
        assertEquals("true", role.at("/metadata/labels").required(Role.TEMPLATE_LABEL_NAME).asString());
        var annotations = role.at("/metadata/annotations");
        assertFalse(annotations.required(Role.DESCRIPTION_ANNO).asString().isBlank());
        assertEquals(JSON.createArrayNode().add("plugin:mail-template:" + permission),
            JSON.readTree(annotations.required(Role.UI_PERMISSIONS_ANNO).asString()));
        if (permission.equals("view")) {
            assertFalse(annotations.has(Role.ROLE_DEPENDENCIES_ANNO));
        } else {
            assertEquals(JSON.createArrayNode().add("mail-template-role-view"),
                JSON.readTree(annotations.required(Role.ROLE_DEPENDENCIES_ANNO).asString()));
        }
        var expected = JSON.readTree(rules);
        expected.forEach(rule -> rule.asObject().putArray("apiGroups").add(GROUP));
        assertEquals(expected, role.required("rules"));
    }

    @ParameterizedTest
    @CsvSource({
        "get,  /mailtemplates,                             ListMailTemplates,                 view",
        "get,  /mailtemplates/{reasonTypeName},            GetMailTemplate,                   view",
        "put,  /mailtemplates/{reasonTypeName},            UpdateMailTemplate,                manage",
        "delete,/mailtemplates/{reasonTypeName},           RestoreMailTemplate,               manage",
        "post, /mailtemplates/{reasonTypeName}/validate,   ValidateMailTemplate,              manage",
        "post, /mailtemplates/{reasonTypeName}/preview,    PreviewMailTemplate,               manage",
        "post, /mailtemplates/{reasonTypeName}/verify-send,VerifySendMailTemplate,            verify",
        "get,  /mailtemplatebundles,                       ExportMailTemplates,               view",
        "post, /mailtemplatebundles,                       ImportMailTemplates,               manage",
        "get,  /system-properties,                         ListMailTemplateSystemProperties,  view"
    })
    void preservesOperationsAndUiPermissions(String method, String path, String id, String permission) {
        var api = YAML.readTree(resource("console-api.yaml"));
        assertEquals("/apis/" + GROUP + "/v1alpha1", api.at("/servers/0/url").asString());
        var operation = api.required("paths").required(path).required(method);
        assertEquals(id, operation.required("operationId").asString());
        assertEquals("plugin:mail-template:" + permission,
            operation.required("x-halo-ui-permission").asString());
    }

    @Test
    void preservesFlatDraftsAndMakesVerificationBodyOptional() {
        var api = YAML.readTree(resource("console-api.yaml"));
        var paths = api.required("paths");
        var preview = paths.required(ITEM + "/preview").required("post");
        assertEquals("#/components/schemas/RenderRequest",
            preview.at("/requestBody/content/application~1json/schema/$ref").asString());
        assertTrue(api.at("/components/schemas/RenderRequest/properties").has("variables"));
        assertTrue(api.at("/components/schemas/Preview/properties").has("renderedHtmlBody"));
        var draft = api.at("/components/schemas/Draft");
        assertFalse(draft.required("additionalProperties").asBoolean());
        assertEquals(Set.of("title", "htmlBody", "rawBody", "language"),
            Set.copyOf(draft.required("properties").propertyNames()));
        var verify = paths.required(ITEM + "/verify-send").required("post");
        assertFalse(verify.required("requestBody").required("required").asBoolean());
        assertTrue(api.at("/components/schemas/VerifyRequest/properties").has("recipient"));
        assertTrue(verify.required("responses").has("200"));
    }
}

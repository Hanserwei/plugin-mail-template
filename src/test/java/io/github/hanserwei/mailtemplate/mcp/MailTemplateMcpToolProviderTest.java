package io.github.hanserwei.mailtemplate.mcp;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.SYSTEM_PROPERTIES;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import io.github.hanserwei.mailtemplate.service.TemplateFixture;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;
import run.halo.app.core.extension.Role;
import run.halo.app.core.extension.User;
import run.halo.app.core.user.service.RoleService;
import run.halo.app.extension.Metadata;
import run.halo.mcpserver.api.McpToolDefinition;
import run.halo.mcpserver.api.McpToolException;
import run.halo.mcpserver.api.McpToolInvocation;

class MailTemplateMcpToolProviderTest extends TemplateFixture {
    private final RoleService roles = mock(RoleService.class);
    private final User user = new User();
    private final Context caller = ReactiveSecurityContextHolder.withAuthentication(
        UsernamePasswordAuthenticationToken.authenticated("owner", "",
            AuthorityUtils.createAuthorityList("ROLE_super-role")));
    private Map<String, McpToolDefinition> tools;

    @BeforeEach
    void setup() {
        user.setMetadata(new Metadata());
        user.getMetadata().setName("owner");
        when(client.fetch(User.class, "owner")).thenReturn(Mono.just(user));
        when(roles.getRolesByUsername("owner")).thenReturn(Flux.just("assigned"));
        var provider = new McpToolConfiguration().mailTemplateMcpToolProvider(service, client, roles);
        tools = provider.tools().collectMap(McpToolDefinition::name).block();
        assertEquals(8, tools.size());
    }

    private Role grant(String suffix) {
        var role = new Role();
        role.setMetadata(new Metadata());
        role.getMetadata().setName("mail-template-role-" + suffix);
        role.getMetadata().setAnnotations(Map.of(Role.UI_PERMISSIONS_ANNO,
            "[\"plugin:mail-template:" + suffix + "\"]"));
        when(roles.listPermissions(Set.of("assigned"))).thenReturn(Flux.just(role));
        return role;
    }

    @ParameterizedTest
    @CsvSource({"list_system_properties,view", "list_mail_templates,view", "get_mail_template,view",
        "update_mail_template,manage", "restore_mail_template,manage", "validate_mail_template,manage",
        "preview_mail_template,manage", "verify_mail_template,verify"})
    void checksAllToolsAgainstTheLiveOwnerEvenWithSyntheticSuperRole(String name, String required) {
        var tool = tools.get(name);
        var request = new McpToolInvocation(name, Map.of());
        assertEquals("object", tool.inputSchema().get("type"));
        assertEquals(false, tool.inputSchema().get("additionalProperties"));
        assertFalse(tool.permission().check(request).block());
        for (var suffix : Set.of("view", "manage", "verify")) {
            grant(suffix);
            assertEquals(suffix.equals(required), tool.permission().check(request).contextWrite(caller).block());
        }
        var role = grant(required);
        assertTrue(tool.permission().check(request).contextWrite(caller).block());
        role.getMetadata().setAnnotations(Map.of(Role.UI_PERMISSIONS_ANNO, "[\"plugin:mail-template:*\"]"));
        assertFalse(tool.permission().check(request).contextWrite(caller).block());
        grant(required).getMetadata().setName("unrelated");
        assertFalse(tool.permission().check(request).contextWrite(caller).block());
        grant(required);
        user.getSpec().setDisabled(true);
        assertFalse(tool.permission().check(request).contextWrite(caller).block());
        user.getSpec().setDisabled(false);
        when(roles.getRolesByUsername("owner")).thenReturn(Flux.empty());
        var denied = assertThrows(McpToolException.class,
            () -> tool.handler().execute(request).contextWrite(caller).block());
        assertEquals("FORBIDDEN", denied.code());
        assertTrue(deliveries.isEmpty());
    }

    @Test
    void missingOwnerLookupFailuresAndAnonymousUsersFailClosed() {
        var tool = tools.get("verify_mail_template");
        var check = tool.permission().check(new McpToolInvocation(tool.name(), Map.of()));
        grant("verify");
        when(roles.listPermissions(Set.of("assigned"))).thenReturn(Flux.error(new IllegalStateException()));
        assertFalse(check.contextWrite(caller).block());
        when(client.fetch(User.class, "owner")).thenReturn(Mono.empty());
        assertFalse(check.contextWrite(caller).block());
        assertFalse(check.contextWrite(ReactiveSecurityContextHolder.withAuthentication(
            UsernamePasswordAuthenticationToken.authenticated("anonymousUser", "",
                AuthorityUtils.createAuthorityList("ROLE_super-role")))).block());
        assertFalse(check.contextWrite(ReactiveSecurityContextHolder.withAuthentication(
            UsernamePasswordAuthenticationToken.unauthenticated("owner", ""))).block());
    }

    private Map<String, Object> execute(String name, Map<String, Object> args) {
        return tools.get(name).handler().execute(new McpToolInvocation(name, args))
            .contextWrite(caller).block().structuredContent();
    }

    @Test
    void handlersUseTheSameContractsForVariablesDraftsEditsAndTestMail() {
        grant("view");
        assertEquals(JSON.valueToTree(SYSTEM_PROPERTIES),
            JSON.valueToTree(execute("list_system_properties", Map.of()).get("items")));
        assertEquals(1, execute("list_mail_templates", Map.of()).get("page"));
        var item = Map.<String, Object>of("reasonTypeName", LOGIN);
        assertNotNull(execute("get_mail_template", item).get("etag"));
        grant("manage");
        assertEquals(true, execute("validate_mail_template", item).get("valid"));
        var sample = Map.<String, Object>of("reasonTypeName", LOGIN, "title", "[(${code})]",
            "variables", Map.of("code", "sample"));
        assertEquals("sample", execute("preview_mail_template", sample).get("renderedTitle"));
        assertEquals("managed", execute("update_mail_template", Map.of("reasonTypeName", LOGIN,
            "title", "replacement")).get("overrideState"));
        assertEquals(true, execute("restore_mail_template", item).get("restored"));
        grant("verify");
        execute("verify_mail_template", sample);
        assertEquals("sample", messages.getFirst().renderedTitle());
        var error = assertThrows(McpToolException.class,
            () -> execute("verify_mail_template", Map.of("reasonTypeName", LOGIN, "cc", "x")));
        assertEquals("INVALID_ARGUMENT", error.code());
        assertEquals(1, messages.size());
    }

    @Test
    void conditionalConfigurationStartsWithoutTheOptionalApi() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setClassLoader(new ClassLoader(getClass().getClassLoader()) {
                @Override
                public Class<?> loadClass(String name) throws ClassNotFoundException {
                    if (name.startsWith("run.halo.mcpserver.api.")) {
                        throw new ClassNotFoundException(name);
                    }
                    return super.loadClass(name);
                }
            });
            context.register(McpToolConfiguration.class);
            context.refresh();
            assertFalse(context.containsBean("mailTemplateMcpToolProvider"));
        }
    }
}

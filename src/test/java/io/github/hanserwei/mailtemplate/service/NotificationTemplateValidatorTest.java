package io.github.hanserwei.mailtemplate.service;

import static org.junit.jupiter.api.Assertions.*;

import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;
import tools.jackson.dataformat.yaml.YAMLMapper;

class NotificationTemplateValidatorTest {
    private static final NotificationTemplateValidator VALIDATOR = new NotificationTemplateValidator();
    static final SiteSettings.Site SITE = new SiteSettings.Site(Locale.CHINA,
        Map.of("title", "测试站", "url", "https://example.invalid", "subtitle", "", "logo", ""));
    static final Map<String, ReasonType> REASONS = read("reason-types", ReasonType.class).stream()
        .collect(Collectors.toMap(t -> t.getMetadata().getName(), Function.identity()));
    static final List<NotificationTemplate> TEMPLATES = read("notification-templates", NotificationTemplate.class);

    private static <T> List<T> read(String name, Class<T> type) {
        var input = NotificationTemplateValidatorTest.class
            .getResourceAsStream("/halo-2.28.1/" + name + ".yaml");
        try (var rows = YAMLMapper.builder().build().readerFor(type).<T>readValues(input)) {
            return rows.readAll();
        }
    }

    @AfterAll
    static void shutdown() {
        VALIDATOR.destroy();
    }

    @Test
    void rendersAllEightCoreTemplates() {
        assertEquals(8, TEMPLATES.size());
        for (var template : TEMPLATES) {
            var reason = REASONS.get(Templates.key(template).reasonType());
            var rendered = VALIDATOR.render(reason, SITE, template.getSpec().getTemplate(),
                Map.of(), true, 422).block();
            assertFalse(rendered.title().contains("${"));
            assertFalse(rendered.rawBody().contains("${"));
            assertFalse(rendered.htmlBody().contains("th:"), rendered.htmlBody());
            assertTrue(rendered.htmlBody().contains("https://example.invalid/unsubscribe"));
            if (reason.getMetadata().getName().equals("login-email-code")) {
                assertEquals("登录验证码-测试站", rendered.title());
                assertTrue(rendered.htmlBody().contains("<b>DEMO-CODE</b>"));
                assertTrue(rendered.rawBody().contains("DEMO-CODE"));
            }
        }
    }

    private NotificationTemplateValidator.Rendered render(String title, String html, String raw,
                                                         Map<String, Object> variables) {
        var content = new NotificationTemplate.Template();
        content.setTitle(title);
        content.setHtmlBody(html);
        content.setRawBody(raw);
        return VALIDATOR.render(REASONS.get("login-email-code"), SITE, content, variables,
            false, 422).block();
    }

    @Test
    void treatsSampleValuesAsDataAndEscapesHtml() {
        var result = render("[(${code})]", "<p th:text=\"${code}\"></p>", null,
            Map.of("code", "<b>[(${site.title})]</b>"));
        assertEquals("<b>[(${site.title})]</b>", result.title());
        assertEquals("<p>&lt;b&gt;[(${site.title})]&lt;/b&gt;</p>", result.htmlBody());
        assertEquals("", result.rawBody());
    }

    @Test
    void pointsIntoOriginalSourceEvenOnMultilineAttributes() {
        var error = assertThrows(TemplateProblem.class, () ->
            render("ok", "<p\n th:text=\"${bad}\"></p>", "", Map.of()));
        assertEquals("htmlBody", error.problem().field());
        assertEquals(2, error.problem().line());
        assertEquals(13, error.problem().column());
        error = assertThrows(TemplateProblem.class, () ->
            render("ok", "", "abc\n  [(${bad})]", Map.of()));
        assertEquals("rawBody", error.problem().field());
        assertEquals(2, error.problem().line());
        assertEquals(7, error.problem().column());
    }

    @ParameterizedTest
    @ValueSource(strings = {"<p th:insert=\"fragment\"></p>", "<p th:utext=\"${code}\"></p>",
        "<p th:text=\"${code.toString()}\"></p>", "<p data-th-text=\"${@bean}\"></p>",
        "[[${T(String)}]]", "[[${__code__}]]", "[[${site.class}]]", "[[${code}", "<script></script>"})
    void rejectsUnsupportedInstructions(String html) {
        var error = assertThrows(TemplateProblem.class, () -> render("ok", html, "", Map.of()));
        assertEquals(422, error.problem().status());
        assertEquals("htmlBody", error.problem().field());
    }

    @Test
    void limitsFieldsAndProtectsSystemProperties() {
        assertEquals(400, assertThrows(TemplateProblem.class,
            () -> render("x", "", "", Map.of("site", "x"))).problem().status());
        assertEquals(400, assertThrows(TemplateProblem.class,
            () -> render("x".repeat(10001), "", "", Map.of())).problem().status());
        assertEquals(400, assertThrows(TemplateProblem.class,
            () -> render("x", "x".repeat(524289), "", Map.of())).problem().status());
        assertThrows(TemplateProblem.class, () -> render("[(${code})]", "", "",
            Map.of("code", "a\nb")));
    }
}

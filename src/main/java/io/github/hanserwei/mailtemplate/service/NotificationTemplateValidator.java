package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.tooLarge;

import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.thymeleaf.exceptions.TemplateEngineException;
import org.thymeleaf.exceptions.TemplateProcessingException;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.StringTemplateResolver;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;

@Component
public final class NotificationTemplateValidator implements DisposableBean {
    public record Rendered(String title, String htmlBody, String rawBody) {}

    private static final String FOOTER = """
        <div class="footer" style="font-size: 12px; color: #666;">
        <a th:href="${site.url}" th:text="${site.title}"></a>
        <p class="unsubscribe">
        &mdash;<br />请勿直接回复此邮件，
        <a th:href="|${site.url}/uc/notifications|">查看通知</a>
        或
        <a th:href="${unsubscribeUrl}">取消订阅</a>。
        </p>
        </div>
        """;
    private final SpringTemplateEngine engine = new SpringTemplateEngine();
    private final Scheduler workers = Schedulers.newBoundedElastic(4, 16, "mail-render");

    public NotificationTemplateValidator() {
        var resolver = new StringTemplateResolver();
        resolver.setCacheable(false);
        engine.setTemplateResolver(resolver);
    }

    public Mono<Rendered> render(ReasonType reason, SiteSettings.Site site,
                                 NotificationTemplate.Template content, Map<String, Object> variables,
                                 boolean footer, int invalidStatus) {
        return Mono.fromCallable(() -> {
            var model = SampleModel.create(reason, site, variables);
            var title = process("title", content.getTitle(), model, invalidStatus);
            if (title.isBlank() || title.contains("\r") || title.contains("\n")) {
                throw new TemplateProblem(invalidStatus, "INVALID_TITLE", "标题不能为空或包含换行",
                    "title", 1, 1);
            }
            var html = process("htmlBody", content.getHtmlBody(), model, invalidStatus);
            var raw = process("rawBody", content.getRawBody(), model, invalidStatus);
            if (footer && !html.isBlank()) {
                html += "\n" + process("htmlBody", FOOTER, model, invalidStatus);
            }
            return new Rendered(title, html, raw);
        }).subscribeOn(workers).timeout(Duration.ofSeconds(5))
            .onErrorMap(e -> e instanceof TimeoutException || e instanceof RejectedExecutionException,
                e -> new TemplateProblem(503, "RENDER_UNAVAILABLE", "模板渲染繁忙或超时"));
    }

    private String process(String field, String content, Map<String, Object> model, int status) {
        var input = Objects.toString(content, "");
        int limit = field.equals("title") ? 10_000 : 524_288;
        if (input.length() > limit) {
            var prefix = input.substring(0, limit);
            int line = 1 + (int) prefix.chars().filter(ch -> ch == '\n').count();
            throw new TemplateProblem(400, "FIELD_TOO_LONG", "模板字段超过长度限制", field, line,
                limit - prefix.lastIndexOf('\n'));
        }
        if (input.isEmpty()) {
            return "";
        }
        var markup = new SafeMarkup(field, input, status, model);
        if (field.equals("title")) {
            int newline = input.indexOf('\n');
            int cr = input.indexOf('\r');
            if (newline >= 0 || cr >= 0) {
                throw markup.invalid(cr < 0 ? newline : newline < 0 ? cr : Math.min(cr, newline));
            }
        }
        try {
            var result = engine.process(markup.compile(), markup.context());
            if (result.length() > limit * 2) {
                throw tooLarge();
            }
            return result;
        } catch (TemplateEngineException e) {
            int line = 1;
            int column = 1;
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof TemplateProcessingException error && error.hasLineAndCol()) {
                    line = error.getLine();
                    column = error.getCol();
                }
            }
            throw new TemplateProblem(status, "RENDER_FAILED", "无法渲染模板", field, line, column);
        }
    }

    @Override
    public void destroy() {
        workers.dispose();
    }
}

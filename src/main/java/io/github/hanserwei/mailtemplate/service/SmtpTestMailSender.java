package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.bad;

import io.github.hanserwei.mailtemplate.contract.MailContracts.Preview;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.notification.NotifierDescriptor;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import run.halo.app.notification.ReactiveNotifier;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

/** Dedicated SMTP adapter for Halo 2.28. Never enters a notification or subscription queue. */
@Component
public final class SmtpTestMailSender implements TestMailSender, DisposableBean {
    private static final String DESCRIPTOR = "default-email-notifier";
    private static final String EXTENSION = "halo-email-notifier";
    private static final String NOTIFIER = "run.halo.app.notification.EmailNotifier";
    private static final long INTERVAL = Duration.ofSeconds(10).toNanos();
    private final ReactiveExtensionClient client;
    private final ExtensionGetter extensions;
    private final Scheduler workers = Schedulers.newBoundedElastic(4, 4, "mail-test");
    private final Semaphore permits = new Semaphore(4);
    private final Map<String, Long> recent = new HashMap<>();

    public SmtpTestMailSender(ReactiveExtensionClient client, ExtensionGetter extensions) {
        this.client = client;
        this.extensions = extensions;
    }

    @Override
    public Mono<Void> send(String recipient, Mono<Preview> rendered) {
        return Caller.name().switchIfEmpty(Mono.error(
            () -> new TemplateProblem(401, "UNAUTHORIZED", "请先登录")))
            .flatMap(name -> address(name, recipient).flatMap(to -> {
                acquire(name);
                return rendered.flatMap(message -> configuration().flatMap(config ->
                    address(name, recipient).flatMap(latest -> {
                        if (!to.equals(latest)) {
                            throw TemplateProblem.conflict();
                        }
                        return deliver(config, to, message);
                    })));
            }));
    }

    private synchronized void acquire(String name) {
        long now = System.nanoTime();
        recent.values().removeIf(time -> now - time >= INTERVAL);
        if (recent.putIfAbsent(name, now) != null) {
            throw busy();
        }
    }

    private Mono<String> address(String name, String recipient) {
        return Caller.active(client, name)
            .switchIfEmpty(Mono.error(() -> new TemplateProblem(403, "FORBIDDEN", "用户不可用")))
            .map(user -> {
                if (recipient == null && !user.getSpec().isEmailVerified()) {
                    throw bad("请先验证邮箱");
                }
                return singleAddress(recipient == null ? user.getSpec().getEmail() : recipient);
            });
    }

    static String singleAddress(String address) {
        if (address != null && address.length() <= 254 && address.indexOf('@') > 0
            && !address.matches("(?s).*[\\p{Cntrl},;<>].*")) {
            try {
                var mail = new InternetAddress(address, true);
                mail.validate();
                if (!mail.isGroup() && address.equals(mail.getAddress())) {
                    return address;
                }
            } catch (AddressException ignored) {
                // Do not echo input or Jakarta Mail's message.
            }
        }
        throw bad("请指定单个有效邮箱");
    }

    private Mono<SenderConfig> configuration() {
        return client.fetch(NotifierDescriptor.class, DESCRIPTOR)
            .filter(d -> !ExtensionUtil.isDeleted(d) && d.getSpec() != null
                && EXTENSION.equals(d.getSpec().getNotifierExtName()))
            .flatMap(d -> extensions.getEnabledExtensions(ReactiveNotifier.class)
                .filter(n -> NOTIFIER.equals(n.getClass().getName())).next())
            .flatMap(n -> client.fetch(Secret.class, "notifier-setting-secret"))
            .filter(s -> !ExtensionUtil.isDeleted(s))
            .mapNotNull(Secret::getStringData)
            .mapNotNull(data -> data.get(DESCRIPTOR + ".json"))
            .map(SenderConfig::parse)
            .switchIfEmpty(Mono.error(SmtpTestMailSender::unavailable))
            .onErrorMap(e -> unavailable());
    }

    private record SenderConfig(String host, int port, String username, String password, String sender,
                                String displayName, String encryption) {
        static SenderConfig parse(String raw) {
            var node = JSON.readTree(raw).path("sender");
            if (!node.path("enable").isBoolean() || !node.path("enable").asBoolean()) {
                throw unavailable();
            }
            var config = JSON.treeToValue(node, SenderConfig.class);
            if (config.host == null || config.host.isBlank() || config.port < 1 || config.port > 65535
                || config.username == null || config.username.isBlank() || config.password == null
                || config.password.isBlank() || !Set.of("TLS", "SSL", "NONE").contains(config.encryption)) {
                throw unavailable();
            }
            var from = singleAddress(config.sender == null || config.sender.isBlank()
                ? config.username : config.sender);
            var display = config.displayName == null || config.displayName.isBlank()
                ? config.username : config.displayName;
            if (display.contains("\n") || display.contains("\r")) {
                throw unavailable();
            }
            return new SenderConfig(config.host, config.port, config.username, config.password,
                from, display, config.encryption);
        }

        @Override
        public String toString() {
            return "SenderConfig[redacted]";
        }
    }

    private Mono<Void> deliver(SenderConfig config, String to, Preview preview) {
        return Mono.fromCallable(() -> {
            if (!permits.tryAcquire()) {
                throw busy();
            }
            try {
                var mail = new JavaMailSenderImpl();
                mail.setHost(config.host);
                mail.setPort(config.port);
                mail.setUsername(config.username);
                mail.setPassword(config.password);
                var props = mail.getJavaMailProperties();
                props.setProperty("mail.smtp.auth", "true");
                props.setProperty("mail.smtp.connectiontimeout", "5000");
                props.setProperty("mail.smtp.timeout", "10000");
                props.setProperty("mail.smtp.writetimeout", "10000");
                props.setProperty("mail.smtp.ssl.checkserveridentity", "true");
                props.setProperty("mail.smtp.ssl.enable", String.valueOf(config.encryption.equals("SSL")));
                var tls = String.valueOf(config.encryption.equals("TLS"));
                props.setProperty("mail.smtp.starttls.enable", tls);
                props.setProperty("mail.smtp.starttls.required", tls);
                var message = mail.createMimeMessage();
                var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
                helper.setFrom(config.sender, config.displayName);
                helper.setTo(to);
                helper.setSubject("[模板测试] " + preview.renderedTitle());
                helper.setText("仅为样例\n" + preview.renderedRawBody(),
                    "<p>仅为样例</p>" + preview.renderedHtmlBody());
                mail.send(message);
                return true;
            } catch (Exception error) {
                for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                    if (cause instanceof SocketTimeoutException) {
                        throw timedOut();
                    }
                }
                throw new TemplateProblem(502, "SMTP_FAILED", "测试邮件投递失败");
            } finally {
                // Downstream timeout/cancel does not imply a blocking send has stopped.
                permits.release();
            }
        }).subscribeOn(workers).timeout(Duration.ofSeconds(25))
            .onErrorMap(TimeoutException.class, e -> timedOut())
            .onErrorMap(RejectedExecutionException.class, e -> busy()).then();
    }

    private static TemplateProblem busy() {
        return new TemplateProblem(429, "RATE_LIMITED", "试发过于频繁，请稍后再试");
    }

    private static TemplateProblem timedOut() {
        return new TemplateProblem(504, "SMTP_TIMEOUT", "投递超时，结果未知");
    }

    private static TemplateProblem unavailable() {
        return new TemplateProblem(503, "SMTP_UNAVAILABLE", "邮件渠道未启用或配置不可用");
    }

    @Override
    public void destroy() {
        workers.dispose();
    }
}

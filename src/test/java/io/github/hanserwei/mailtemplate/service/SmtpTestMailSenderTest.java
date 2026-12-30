package io.github.hanserwei.mailtemplate.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import io.github.hanserwei.mailtemplate.contract.MailContracts.Draft;
import io.github.hanserwei.mailtemplate.contract.MailContracts.Simulation;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.scheduler.VirtualTimeScheduler;
import reactor.util.context.Context;
import run.halo.app.core.extension.User;
import run.halo.app.core.extension.notification.NotifierDescriptor;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.Secret;
import run.halo.app.notification.EmailNotifier;
import run.halo.app.notification.ReactiveNotifier;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

class SmtpTestMailSenderTest extends TemplateFixture {
    private final ExtensionGetter extensions = mock(ExtensionGetter.class);
    private final SmtpTestMailSender smtp = new SmtpTestMailSender(client, extensions);
    private final MailTemplateService mail = new MailTemplateService(client, settings, validator, smtp);
    private final Context auth = ReactiveSecurityContextHolder.withAuthentication(
        UsernamePasswordAuthenticationToken.authenticated("owner", "", List.of()));
    private final User user = new User();
    private final Secret config = new Secret();
    private GreenMail server;

    @BeforeEach
    void setupMail() {
        user.setMetadata(new Metadata());
        user.getMetadata().setName("owner");
        user.getSpec().setEmail("owner@example.invalid");
        user.getSpec().setEmailVerified(true);
        when(client.fetch(User.class, "owner")).thenReturn(Mono.just(user));
        var descriptor = new NotifierDescriptor();
        descriptor.setSpec(new NotifierDescriptor.Spec());
        descriptor.getSpec().setNotifierExtName("halo-email-notifier");
        when(client.fetch(NotifierDescriptor.class, "default-email-notifier")).thenReturn(Mono.just(descriptor));
        when(extensions.getEnabledExtensions(ReactiveNotifier.class)).thenReturn(Flux.just(new EmailNotifier()));
        when(client.fetch(Secret.class, "notifier-setting-secret")).thenReturn(Mono.just(config));
    }

    private void localServer(String password) {
        server = new GreenMail(new ServerSetup(0, "127.0.0.1", "smtp"));
        server.setUser("sender@example.invalid", "sender@example.invalid", "test-secret");
        server.start();
        configure(server.getSmtp().getPort(), password);
    }

    private void configure(int port, String password) {
        config.setStringData(Map.of("default-email-notifier.json", """
            {"sender":{"enable":true,"host":"127.0.0.1","port":"%d","encryption":"NONE",
              "username":"sender@example.invalid","password":"%s"}}
            """.formatted(port, password)));
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
        smtp.destroy();
    }

    private Mono<Void> send(String recipient) {
        var draft = new Draft(null, "Draft [(${code})]", null, null);
        return mail.verifyMailTemplateSend(LOGIN, new Simulation(draft, Map.of("code", "SAMPLE"),
            false, recipient));
    }

    private void verifyError(Mono<Void> request, int status) {
        var error = assertThrows(TemplateProblem.class, () -> request.block(Duration.ofSeconds(10)));
        assertEquals(status, error.problem().status());
        assertFalse(error.toString().contains("test-secret"));
        assertNull(error.getCause());
    }

    private static String content(Part part) throws Exception {
        if (part.getContent() instanceof Multipart multipart) {
            var result = new StringBuilder();
            for (int i = 0; i < multipart.getCount(); i++) {
                result.append(content(multipart.getBodyPart(i)));
            }
            return result.toString();
        }
        return part.getContent().toString();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void capturesExactlyOneUtf8MimeMailAndThrottlesImmediateRepeat(boolean custom) throws Exception {
        localServer("test-secret");
        var recipient = custom ? "demo@example.invalid" : null;
        send(recipient).contextWrite(auth).block(Duration.ofSeconds(10));
        verifyError(send(recipient).contextWrite(auth), 429);
        assertTrue(server.waitForIncomingEmail(2000, 1));
        assertEquals(1, server.getReceivedMessages().length);
        var message = server.getReceivedMessages()[0];
        assertEquals("[模板测试] Draft SAMPLE", message.getSubject());
        assertEquals(1, message.getAllRecipients().length);
        assertEquals(custom ? recipient : "owner@example.invalid",
            ((InternetAddress) message.getAllRecipients()[0]).getAddress());
        var text = content(message);
        assertTrue(text.contains("仅为样例"));
        assertTrue(text.contains("<b>SAMPLE</b>"));
        assertFalse(text.contains("test-secret"));
        verify(client, times(3)).fetch(User.class, "owner");
        verify(client, never()).create(any());
        verify(client, never()).update(any());
        verify(client, never()).delete(any());
    }

    @Test
    void rejectsMissingContextUnverifiedEmailAndMultipleRecipientsBeforeRendering() {
        verifyError(send(null), 401);
        user.getSpec().setEmailVerified(false);
        verifyError(send(null).contextWrite(auth), 400);
        verifyError(send("a@example.invalid,b@example.invalid").contextWrite(auth), 400);
        verifyError(send("a@example.invalid\nBcc: b@example.invalid").contextWrite(auth), 400);
        verifyNoInteractions(extensions);
    }

    @Test
    void disabledChannelNeverReadsTheSecret() {
        when(extensions.getEnabledExtensions(ReactiveNotifier.class)).thenReturn(Flux.empty());
        verifyError(send(null).contextWrite(auth), 503);
        verify(client, never()).fetch(eq(Secret.class), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"sender\":{\"enable\":false}}", "not-json",
        "{\"sender\":{\"enable\":true,\"port\":-1,\"password\":\"test-secret\"}}"})
    void unavailableConfigurationIsRedacted(String data) {
        config.setStringData(Map.of("default-email-notifier.json", data));
        verifyError(send(null).contextWrite(auth), 503);
    }

    @Test
    void smtpRejectionIsReportedAndNeverRetried() {
        localServer("wrong");
        verifyError(send(null).contextWrite(auth), 502);
        assertEquals(0, server.getReceivedMessages().length);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void timeoutOrCancellationDuringSmtpDoesNotFallBackToNotifications(boolean cancel) throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            listener.setSoTimeout(5000);
            configure(listener.getLocalPort(), "local-only");
            var clock = VirtualTimeScheduler.getOrSet();
            try {
                var result = send(null).contextWrite(auth).toFuture();
                // Hold the greeting until downstream has cancelled or the request deadline passes.
                try (var connection = listener.accept()) {
                    assertFalse(result.isDone());
                    if (cancel) {
                        assertTrue(result.cancel(true));
                    } else {
                        clock.advanceTimeBy(Duration.ofSeconds(26));
                        var error = assertThrows(java.util.concurrent.ExecutionException.class,
                            () -> result.get(1, java.util.concurrent.TimeUnit.SECONDS));
                        assertEquals(504, assertInstanceOf(TemplateProblem.class, error.getCause())
                            .problem().status());
                    }
                }
                verify(client, never()).delete(any());
                verify(client, never()).create(any());
                verify(client, never()).update(any());
            } finally {
                VirtualTimeScheduler.reset();
            }
        }
    }
}

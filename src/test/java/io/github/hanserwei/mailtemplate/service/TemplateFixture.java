package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.service.Templates.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import io.github.hanserwei.mailtemplate.contract.MailContracts.Preview;
import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ExtensionClient;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.PageRequest;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.ExternalUrlSupplier;

/** Small versioned store. The blocking controller and reactive service see independent copies. */
public abstract class TemplateFixture {
    protected static final String LOGIN = "login-email-code";
    protected final ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
    final ExtensionClient blocking = mock(ExtensionClient.class);
    final Map<String, NotificationTemplate> store = new LinkedHashMap<>();
    final Map<String, ReasonType> reasons = new LinkedHashMap<>();
    final Map<String, ConfigMap> configs = new HashMap<>();
    protected final List<String> deliveries = new ArrayList<>();
    protected final List<Preview> messages = new ArrayList<>();
    final NotificationTemplateValidator validator = new NotificationTemplateValidator();
    final SiteSettings settings = new SiteSettings(client, mock(ExternalUrlSupplier.class));
    protected final MailTemplateService service = new MailTemplateService(client, settings, validator,
        (recipient, render) -> render.doOnNext(result -> {
            deliveries.add(recipient);
            messages.add(result);
        }).then());

    Consumer<NotificationTemplate> afterCreate = t -> {};
    Consumer<NotificationTemplate> beforeUpdate = t -> {};
    private long time = 100;

    protected TemplateFixture() {
        configs.put("system-default", new ConfigMap().putDataItem("basic",
            "{\"language\":\"zh-CN\",\"title\":\"站点\"}"));
        configs.put("system", new ConfigMap().putDataItem("basic", "{\"subtitle\":\"Halo\"}"));
        when(client.fetch(eq(ConfigMap.class), anyString())).thenAnswer(i ->
            Mono.justOrEmpty(configs.get(i.<String>getArgument(1))));
        when(client.fetch(eq(ReasonType.class), anyString())).thenAnswer(i ->
            Mono.justOrEmpty(reasons.get(i.<String>getArgument(1))));
        when(client.listBy(eq(ReasonType.class), any(), any())).thenAnswer(i -> {
            PageRequest page = i.getArgument(2);
            int size = page.getPageSize();
            int number = page.getPageNumber();
            return Mono.just(new ListResult<>(number, size, reasons.size(),
                reasons.values().stream().skip((long) (number - 1) * size).limit(size).toList()));
        });
        when(client.fetch(eq(NotificationTemplate.class), anyString())).thenAnswer(i ->
            Mono.justOrEmpty(get(i.getArgument(1))));
        when(client.listAll(eq(NotificationTemplate.class), any(), eq(Sort.unsorted())))
            .thenAnswer(i -> Flux.fromIterable(list(i.getArgument(1))));
        when(client.create(any(NotificationTemplate.class))).thenAnswer(i ->
            Mono.fromCallable(() -> create(i.getArgument(0))));
        when(client.update(any(NotificationTemplate.class))).thenAnswer(i ->
            Mono.fromCallable(() -> update(i.getArgument(0))));
        when(client.delete(any(NotificationTemplate.class))).thenAnswer(i ->
            Mono.fromCallable(() -> delete(i.getArgument(0))));

        when(blocking.fetch(eq(NotificationTemplate.class), anyString())).thenAnswer(i ->
            Optional.ofNullable(get(i.getArgument(1))));
        when(blocking.listAll(eq(NotificationTemplate.class), any(), eq(Sort.unsorted())))
            .thenAnswer(i -> list(i.getArgument(1)));
        doAnswer(i -> create(i.getArgument(0))).when(blocking).create(any(NotificationTemplate.class));
        doAnswer(i -> update(i.getArgument(0))).when(blocking).update(any(NotificationTemplate.class));
        doAnswer(i -> delete(i.getArgument(0))).when(blocking).delete(any(NotificationTemplate.class));
        addReason(LOGIN);
        add("base", LOGIN, "default", 1, "基础-[(${code})]");
    }

    @AfterEach
    void destroyValidator() {
        validator.destroy();
    }

    void addReason(String name) {
        var reason = JSON.treeToValue(JSON.valueToTree(
            NotificationTemplateValidatorTest.REASONS.get(name)), ReasonType.class);
        reason.getMetadata().setVersion(1L);
        reasons.put(name, reason);
    }

    NotificationTemplate get(String name) {
        return store.containsKey(name) ? copy(store.get(name)) : null;
    }

    private List<NotificationTemplate> list(ListOptions options) {
        var query = options.toString();
        assertTrue(query.startsWith(REASON + " = ") || query.startsWith(REASON + " IN ("), query);
        return store.values().stream().filter(t -> query.contains(key(t).reasonType()))
            .map(Templates::copy).toList();
    }

    NotificationTemplate add(String name, String reason, String language, long time, String title) {
        var body = new NotificationTemplate.Template();
        body.setTitle(title);
        body.setHtmlBody("<b th:text=\"${code}\"></b>");
        body.setRawBody("[(${code})]");
        var row = fresh(new OverrideKey(reason,
            language == null || language.isBlank() ? "default" : language), body);
        row.getSpec().getReasonSelector().setLanguage(language);
        row.getMetadata().setName(name);
        row.getMetadata().setCreationTimestamp(Instant.ofEpochSecond(time));
        row.getMetadata().setVersion(1L);
        row.getMetadata().setAnnotations(new HashMap<>());
        row.getMetadata().setLabels(new HashMap<>());
        store.put(name, row);
        return row;
    }

    NotificationTemplate override(String language, long time) {
        var name = new OverrideKey(LOGIN, language).resourceName();
        var row = add(name, LOGIN, language, time, "custom-" + language);
        row.getMetadata().getLabels().put(OverrideKey.OWNER_LABEL, OverrideKey.OWNER);
        return row;
    }

    private NotificationTemplate create(NotificationTemplate row) {
        assertNull(row.getMetadata().getVersion());
        assertNull(row.getMetadata().getCreationTimestamp());
        if (store.containsKey(name(row))) {
            throw new DuplicateKeyException("exists");
        }
        var result = copy(row);
        result.getMetadata().setVersion(1L);
        result.getMetadata().setCreationTimestamp(Instant.ofEpochSecond(++time));
        store.put(name(row), result);
        afterCreate.accept(result);
        return copy(result);
    }

    private NotificationTemplate update(NotificationTemplate row) {
        beforeUpdate.accept(row);
        checkVersion(row);
        var result = copy(row);
        result.getMetadata().setVersion(row.getMetadata().getVersion() + 1);
        store.put(name(row), result);
        return copy(result);
    }

    private NotificationTemplate delete(NotificationTemplate row) {
        checkVersion(row);
        return store.remove(name(row));
    }

    private void checkVersion(NotificationTemplate row) {
        var previous = get(name(row));
        if (previous == null || !previous.getMetadata().getVersion().equals(row.getMetadata().getVersion())) {
            throw new OptimisticLockingFailureException("stale");
        }
        assertEquals(previous.getMetadata().getCreationTimestamp(), row.getMetadata().getCreationTimestamp());
    }
}

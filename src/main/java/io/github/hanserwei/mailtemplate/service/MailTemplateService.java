package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.*;
import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.*;
import static io.github.hanserwei.mailtemplate.service.Templates.*;

import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import io.github.hanserwei.mailtemplate.contract.Requests;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.extension.ReactiveExtensionClient;

@Service
public final class MailTemplateService {
    private static final Sort ORDER = Sort.by(Sort.Order.desc("metadata.creationTimestamp"),
        Sort.Order.desc("metadata.name"));
    private final ReactiveExtensionClient client;
    private final SiteSettings settings;
    private final NotificationTemplateValidator validator;
    private final TestMailSender sender;

    public MailTemplateService(ReactiveExtensionClient client, SiteSettings settings,
                               NotificationTemplateValidator validator, TestMailSender sender) {
        this.client = client;
        this.settings = settings;
        this.validator = validator;
        this.sender = sender;
    }

    public Properties listSystemProperties() {
        return new Properties(SYSTEM_PROPERTIES);
    }

    private Mono<Map<String, List<NotificationTemplate>>> batch(List<ReasonType> reasons) {
        if (reasons.isEmpty()) {
            return Mono.just(Map.of());
        }
        var names = reasons.stream().map(r -> r.getMetadata().getName()).toList();
        return client.listAll(NotificationTemplate.class, byReasons(names), Sort.unsorted())
            .filter(t -> key(t) != null)
            .collect(Collectors.groupingBy(t -> key(t).reasonType()));
    }

    public Mono<Page> listMailTemplates(int page, int size, String language) {
        return Mono.defer(() -> {
            if (page < 1 || size < 1 || size > 100) {
                throw bad("page 必须为正数，size 的范围为 1 到 100");
            }
            TemplateSet.checkLanguage(language);
            var options = ListOptions.builder().fieldQuery(ExtensionUtil.notDeleting()).build();
            return client.listBy(ReasonType.class, options, PageRequestImpl.of(page, size, ORDER))
                .flatMap(result -> Mono.zip(settings.read(), batch(result.getItems()), (site, grouped) -> {
                    var items = result.getItems().stream().map(reason -> {
                        var name = reason.getMetadata().getName();
                        return new TemplateSet(name, grouped.getOrDefault(name, List.of()))
                            .select(language, site.locale()).view(reason, null).detail();
                    }).toList();
                    return new Page(page, size, result.getTotal(), items);
                }));
        });
    }

    private Mono<TemplateSet> templates(String name) {
        return client.listAll(NotificationTemplate.class, byReason(name), Sort.unsorted())
            .collectList().map(rows -> new TemplateSet(name, rows));
    }

    private record Context(ReasonType type, TemplateSet set, SiteSettings.Site site) {
        TemplateSet.Selection select(String language) {
            return set.select(language, site.locale());
        }
    }

    private Mono<Context> read(String name, Mono<SiteSettings.Site> site) {
        return Mono.defer(() -> {
            if (name == null || name.isBlank() || name.indexOf(0) >= 0) {
                throw bad("通知类型名称无效");
            }
            return client.fetch(ReasonType.class, name).filter(t -> !ExtensionUtil.isDeleted(t))
                .switchIfEmpty(Mono.error(TemplateProblem::missing))
                .flatMap(reason -> Mono.zip(templates(name), site,
                    (rows, settings) -> new Context(reason, rows, settings)));
        });
    }

    public Mono<Versioned> getMailTemplate(String name, String language) {
        return read(name, settings.read()).map(context -> {
            var selection = context.select(language);
            if (selection.source() == null) {
                throw missing();
            }
            return context.set.detail(context.type, selection);
        });
    }

    private static NotificationTemplate.Template merge(TemplateSet.Selection selection, Draft draft) {
        selection.usable();
        var source = selection.source().getSpec().getTemplate();
        var body = new NotificationTemplate.Template();
        body.setTitle(draft.title() == null ? source.getTitle() : draft.title());
        body.setHtmlBody(draft.htmlBody() == null ? source.getHtmlBody() : draft.htmlBody());
        body.setRawBody(draft.rawBody() == null ? source.getRawBody() : draft.rawBody());
        return body;
    }

    private Mono<Preview> render(String name, Simulation request, boolean sending, int status) {
        return read(name, settings.read()).flatMap(context -> {
            var selection = context.select(request.draft().language());
            var content = merge(selection, request.draft());
            var fallback = !selection.target().language().equals(selection.sourceLanguage());
            if (sending && fallback && !request.draft().hasContent()) {
                throw missing();
            }
            var metadata = selection.source().getMetadata();
            return validator.render(context.type, context.site, content, request.variables(),
                    !sending && request.includeFooter(), status)
                .map(result -> new Preview(selection.target().language(), selection.sourceLanguage(),
                    metadata.getName(), metadata.getVersion(), result.title(), result.htmlBody(),
                    result.rawBody(), fallback ? List.of("LANGUAGE_FALLBACK") : List.of()));
        });
    }

    public Mono<Validation> validateMailTemplate(String name, Draft draft) {
        return render(name, new Simulation(draft, Map.of(), false, null), false, 400)
            .thenReturn(new Validation(true));
    }

    public Mono<Preview> previewMailTemplate(String name, Simulation request) {
        return render(name, request, false, 422);
    }

    public Mono<Void> verifyMailTemplateSend(String name, Simulation request) {
        // The adapter checks the caller and rate limit before subscribing to the read-only render.
        return sender.send(request.recipient(), Mono.defer(() -> render(name, request, true, 422)));
    }

    private record Change(OverrideKey target, String etag, SiteSettings.Site site,
                          NotificationTemplate.Template body) {}

    private Mono<Change> prepare(Context context, Draft draft, String etag) {
        var selection = context.select(draft.language());
        selection.precondition(context.type, etag);
        selection.writable();
        var body = merge(selection, draft);
        return validator.render(context.type, context.site, body, Map.of(), false, 400)
            .thenReturn(new Change(selection.target(), selection.etag(context.type), context.site, body));
    }

    public Mono<Versioned> updateMailTemplate(String name, Draft draft, String etag) {
        if (draft.language() == null && !draft.hasContent()) {
            return Mono.error(bad("请至少提供一个字段"));
        }
        return read(name, settings.read()).flatMap(ctx -> prepare(ctx, draft, etag))
            .flatMap(this::write).onErrorMap(MailTemplateService::concurrent, e -> conflict());
    }

    private Mono<Versioned> write(Change change) {
        var key = change.target;
        var name = key.reasonType();
        var site = Mono.just(change.site);
        return read(name, site).flatMap(current -> {
            var selection = current.select(key.language());
            if (!selection.etag(current.type).equals(change.etag)) {
                throw conflict();
            }
            selection.writable();
            if (selection.own() != null) {
                var update = copy(selection.own());
                // An explicit save adopts a verified legacy name in place. This also lets
                // startup discover the key by ownership label after a later Halo upgrade.
                var labels = new HashMap<>(labels(update));
                labels.put(OverrideKey.OWNER_LABEL, OverrideKey.OWNER);
                update.getMetadata().setLabels(labels);
                update.getSpec().setTemplate(change.body);
                return client.update(update);
            }
            // A foreign selector or a terminating resource can occupy the deterministic name.
            return client.fetch(NotificationTemplate.class, key.resourceName())
                .flatMap(occupied -> Mono.<NotificationTemplate>error(conflict()))
                .switchIfEmpty(Mono.defer(() -> client.create(fresh(key, change.body))));
        }).flatMap(saved -> read(name, site).map(current -> {
            var selection = current.select(key.language());
            if (!sameVersion(saved, selection.source()) || !change.body.equals(
                selection.source().getSpec().getTemplate()) || !owned(selection.source())) {
                throw conflict();
            }
            selection.usable();
            return current.set.detail(current.type, selection);
        }));
    }

    public Mono<Void> restoreMailTemplate(String name, String language, String etag) {
        return read(name, settings.read()).flatMap(ctx -> {
            var keys = ctx.set.owned.stream().map(Templates::key).distinct().toList();
            if (language == null && keys.size() > 1) {
                throw conflict();
            }
            var selection = ctx.select(language == null && keys.size() == 1
                ? keys.getFirst().language() : language);
            selection.precondition(ctx.type, etag);
            if (selection.state().equals("conflict") || selection.state().equals("recovering")) {
                throw conflict();
            }
            var own = selection.own();
            if (own == null) {
                return Mono.empty();
            }
            if (!ctx.set.canRestore(selection.target())) {
                throw conflict();
            }
            // CAS the intent on this language's own resource. A competing rotation/save uses
            // the same metadata.version and cannot start after this mark has been committed.
            return client.update(mark(own, RESTORE, "true"))
                .flatMap(marked -> templates(name).flatMap(latest -> {
                    if (!latest.canRestore(selection.target())) {
                        throw conflict();
                    }
                    return client.fetch(NotificationTemplate.class, name(marked))
                        .filter(t -> !ExtensionUtil.isDeleted(t))
                        .flatMap(row -> sameVersion(marked, row)
                            ? client.delete(row).then() : Mono.<Void>error(conflict()))
                        // The reconciler can have submitted the same marked delete first.
                        // awaitRemoval below rejects a live, different version.
                        .onErrorResume(ConcurrencyFailureException.class, race -> Mono.empty());
                }))
                .then(awaitRemoval(name(own)))
                .then(Mono.defer(() -> templates(name))).doOnNext(after -> {
                    var selected = after.select(selection.target().language(), ctx.site.locale());
                    if (selected.source() == null || selected.own() != null) {
                        throw conflict();
                    }
                }).then();
        }).onErrorMap(MailTemplateService::concurrent, e -> conflict());
    }

    private Mono<Void> awaitRemoval(String name) {
        return Mono.defer(() -> client.fetch(NotificationTemplate.class, name)
                .map(t -> {
                    if (!ExtensionUtil.isDeleted(t)) {
                        throw conflict();
                    }
                    return false;
                }).defaultIfEmpty(true))
            .repeatWhen(repeats -> repeats.delayElements(Duration.ofMillis(100)))
            .filter(Boolean::booleanValue).next()
            .timeout(Duration.ofSeconds(5), Mono.error(conflict())).then();
    }

    private static boolean concurrent(Throwable error) {
        // Halo wraps a duplicate create in an application-only exception with the DAO cause.
        return error instanceof ConcurrencyFailureException || error instanceof DataIntegrityViolationException
            || error.getCause() instanceof DataIntegrityViolationException;
    }

    public Mono<Bundle> exportBundle() {
        var options = ListOptions.builder().fieldQuery(ExtensionUtil.notDeleting()).build();
        return client.listBy(ReasonType.class, options, PageRequestImpl.of(1, 100, ORDER))
            .expand(page -> page.hasNext() ? client.listBy(ReasonType.class, options,
                PageRequestImpl.of(page.getPage() + 1, 100, ORDER)) : Mono.empty())
            .concatMap(page -> batch(page.getItems()))
            .flatMapIterable(Map::values).flatMapIterable(rows -> rows)
            .filter(Templates::owned)
            .map(t -> {
                if (!valid(t) || annotations(t).containsKey(ROTATION)
                    || annotations(t).containsKey(RESTORE)) {
                    throw conflict();
                }
                var key = key(t);
                var content = t.getSpec().getTemplate();
                return new Entry(key.reasonType(), key.language(), content.getTitle(),
                    Objects.toString(content.getHtmlBody(), ""), Objects.toString(content.getRawBody(), ""));
            })
            .take(MAX_ITEMS + 1L).collectSortedList(Comparator.comparing(Entry::reasonTypeName)
                .thenComparing(Entry::language))
            .map(entries -> {
                var bundle = new Bundle(BUNDLE_VERSION, entries);
                if (entries.size() > MAX_ITEMS || Requests.JSON.writeValueAsBytes(bundle).length > 8_388_608) {
                    throw tooLarge();
                }
                return bundle;
            });
    }

    public Mono<ImportResult> importBundle(Bundle bundle) {
        return settings.read().flatMap(site -> Flux.fromIterable(bundle.items())
            .concatMap(entry -> read(entry.reasonTypeName(), Mono.just(site))
                .flatMap(context -> prepare(context, entry.draft(), null)))
            // Validate the entire bundle before the first write. Halo CAS is per resource.
            // More specific targets must be written before their fallback source, otherwise
            // importing default would invalidate our own preflight version of en or zh_CN.
            .sort(Comparator.comparingInt((Change change) -> {
                var language = change.target.language();
                return language.equals("default") ? 0 : language.length();
            }).reversed()).concatMap(this::write)
            .count().map(count -> new ImportResult(count.intValue())))
            .onErrorMap(MailTemplateService::concurrent, e -> conflict());
    }
}

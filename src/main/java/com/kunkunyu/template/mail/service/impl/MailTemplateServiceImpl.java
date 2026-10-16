package com.kunkunyu.template.mail.service.impl;

import static run.halo.app.extension.index.query.Queries.and;
import static run.halo.app.extension.index.query.Queries.equal;
import static run.halo.app.extension.index.query.Queries.isNull;

import com.kunkunyu.template.mail.ListedMailTemplate;
import com.kunkunyu.template.mail.NotificationTemplateReconciler;
import com.kunkunyu.template.mail.service.MailTemplatePatch;
import com.kunkunyu.template.mail.service.MailTemplateSystemProperty;
import java.util.List;
import java.util.HashMap;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.PageRequestImpl;
import com.kunkunyu.template.mail.service.MailTemplateService;
import java.security.Principal;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.User;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.Reason;
import run.halo.app.core.extension.notification.ReasonType;
import run.halo.app.core.extension.notification.Subscription;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.GroupVersion;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.notification.NotificationCenter;
import run.halo.app.notification.NotificationReasonEmitter;
import run.halo.app.notification.UserIdentity;

@Service
@RequiredArgsConstructor
public class MailTemplateServiceImpl implements MailTemplateService {

    private final ReactiveExtensionClient client;

    private final NotificationReasonEmitter notificationReasonEmitter;

    private final NotificationCenter notificationCenter;

    private final NotificationTemplateValidator notificationTemplateValidator;

    private final MailTemplateLocaleProvider localeProvider;

    private static final List<MailTemplateSystemProperty> SYSTEM_PROPERTIES = List.of(
        new MailTemplateSystemProperty("site.title", "string", "站点标题"),
        new MailTemplateSystemProperty("site.subtitle", "string", "站点副标题"),
        new MailTemplateSystemProperty("site.logo", "string", "站点 Logo URL"),
        new MailTemplateSystemProperty("site.url", "string", "站点外部访问地址"),
        new MailTemplateSystemProperty("subscriber.displayName", "string", "订阅者显示名称"),
        new MailTemplateSystemProperty("subscriber.id", "string", "订阅者唯一标识符"),
        new MailTemplateSystemProperty("unsubscribeUrl", "string", "退订地址"));

    @Override
    public List<MailTemplateSystemProperty> listSystemProperties() {
        return SYSTEM_PROPERTIES;
    }

    @Override
    public Mono<ListResult<ListedMailTemplate>> listMailTemplates(int page, int size) {
        return Mono.defer(() -> {
            if (page < 1 || size < 1 || size > 100) {
                return Mono.error(new ServerWebInputException("page must be >= 1; size must be 1..100"));
            }
            var options = ListOptions.builder().fieldQuery(ExtensionUtil.notDeleting()).build();
            var pageable = PageRequestImpl.of(page, size, Sort.by(
                Sort.Order.desc("metadata.creationTimestamp"), Sort.Order.desc("metadata.name")));
            return client.listBy(ReasonType.class, options, pageable)
                .flatMap(result -> reactor.core.publisher.Flux.fromIterable(result.getItems())
                    .concatMap(this::toListed)
                    .collectList()
                    .map(items -> new ListResult<>(result.getPage(), result.getSize(),
                        result.getTotal(), items)));
        });
    }

    @Override
    public Mono<ListedMailTemplate> getMailTemplate(String reasonTypeName) {
        return requireReasonType(reasonTypeName).flatMap(this::toListed)
            .flatMap(detail -> detail.getTemplate() == null
                ? Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "MailTemplate not found"))
                : Mono.just(detail));
    }

    private Mono<ReasonType> requireReasonType(String name) {
        return Mono.defer(() -> {
            if (StringUtils.isBlank(name)) {
                return Mono.error(new ServerWebInputException("reasonTypeName is required"));
            }
            return client.fetch(ReasonType.class, name)
                .filter(reason -> reason.getMetadata() != null
                    && reason.getMetadata().getDeletionTimestamp() == null)
                .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "ReasonType not found")));
        });
    }

    private Mono<ListedMailTemplate> toListed(ReasonType reasonType) {
        var name = reasonType.getMetadata().getName();
        return Mono.zip(templates(name), localeProvider.currentLocale()).map(values -> {
            var templates = values.getT1();
            var selected = MailTemplateSelection.select(templates, name, values.getT2());
            return new ListedMailTemplate().setReasonType(reasonType).setTemplates(templates)
                .setTemplate(selected)
                .setCustomized(selected != null && MailTemplateSelection.customized(selected, name));
        });
    }

    private Mono<List<NotificationTemplate>> templates(String name) {
        var options = ListOptions.builder().fieldQuery(and(
            equal("spec.reasonSelector.reasonType", name),
            isNull("metadata.deletionTimestamp"))).build();
        return client.listAll(NotificationTemplate.class, options, Sort.unsorted())
            .filter(template -> MailTemplateSelection.active(template, name)).collectList();
    }

    private Mono<ListedMailTemplate> requireEffective(String name) {
        return getMailTemplate(name).flatMap(detail -> detail.getTemplate() == null
            ? Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "MailTemplate not found"))
            : Mono.just(detail));
    }

    @Override
    public Mono<ListedMailTemplate> updateMailTemplate(String name, MailTemplatePatch patch) {
        return Mono.defer(() -> {
            checkPatch(patch, true);
            return requireEffective(name).flatMap(detail -> {
                var candidate = patched(detail.getTemplate(), patch);
                return validate(candidate, detail.getReasonType()).then(Mono.defer(() -> {
                    if (detail.isCustomized()) {
                        return setRestoreRequested(name, false)
                            .then(Mono.defer(() -> client.update(candidate)));
                    }
                    // A terminating override still owns its resource name; never resurrect it.
                    return client.fetch(NotificationTemplate.class,
                            MailTemplateSelection.customizedName(name))
                        .flatMap(existing -> Mono.<NotificationTemplate>error(
                            new ResponseStatusException(HttpStatus.CONFLICT,
                                "Customized template already exists or is being deleted")))
                        .switchIfEmpty(Mono.defer(() -> {
                            var metadata = new Metadata();
                            metadata.setName(MailTemplateSelection.customizedName(name));
                            candidate.setMetadata(metadata);
                            return setRestoreRequested(name, false)
                                .then(Mono.defer(() -> client.create(candidate)));
                        }));
                })).flatMap(saved -> getMailTemplate(name));
            });
        }).onErrorMap(ConcurrencyFailureException.class, MailTemplateServiceImpl::writeConflict);
    }

    @Override
    public Mono<Void> validateMailTemplate(String name, MailTemplatePatch patch) {
        return Mono.defer(() -> {
            checkPatch(patch, false);
            return requireEffective(name).flatMap(detail ->
                validate(patched(detail.getTemplate(), patch), detail.getReasonType()));
        });
    }

    @Override
    public Mono<Void> restoreMailTemplate(String name) {
        return requireReasonType(name).then(setRestoreRequested(name, true))
            .then(Mono.defer(() -> client.fetch(NotificationTemplate.class,
                MailTemplateSelection.customizedName(name))))
            .filter(template -> MailTemplateSelection.active(template, name))
            .flatMap(client::delete).then()
            .onErrorMap(ConcurrencyFailureException.class, MailTemplateServiceImpl::writeConflict);
    }

    private Mono<Void> setRestoreRequested(String name, boolean requested) {
        return templates(name).flatMapMany(reactor.core.publisher.Flux::fromIterable)
            .filter(template -> !template.getMetadata().getName()
                .startsWith(NotificationTemplateReconciler.PREFIX))
            .concatMap(base -> {
                var existing = base.getMetadata().getAnnotations();
                var annotations = existing == null ? new HashMap<String, String>()
                    : new HashMap<>(existing);
                if (requested) {
                    annotations.put(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION, "true");
                    annotations.remove(NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION);
                } else {
                    annotations.remove(NotificationTemplateReconciler.RESTORE_REQUESTED_ANNOTATION);
                    annotations.remove(NotificationTemplateReconciler.PENDING_OVERRIDE_ANNOTATION);
                }
                if (annotations.equals(existing == null ? java.util.Map.of() : existing)) {
                    return Mono.just(base);
                }
                var updated = new NotificationTemplate();
                BeanUtils.copyProperties(base, updated);
                var metadata = new Metadata();
                BeanUtils.copyProperties(base.getMetadata(), metadata);
                metadata.setAnnotations(annotations);
                updated.setMetadata(metadata);
                return client.update(updated);
            }).then();
    }

    private static ResponseStatusException writeConflict(ConcurrencyFailureException error) {
        return new ResponseStatusException(HttpStatus.CONFLICT,
            "Template was modified concurrently; reload before retrying", error);
    }

    private static void checkPatch(MailTemplatePatch patch, boolean requireChanges) {
        if (patch == null) {
            throw new ServerWebInputException("Template patch is required");
        }
        if (requireChanges && patch.getTitle() == null && patch.getLanguage() == null
            && patch.getHtmlBody() == null && patch.getRawBody() == null) {
            throw new ServerWebInputException("At least one template field is required");
        }
        if (patch.getLanguage() != null && StringUtils.isBlank(patch.getLanguage())) {
            throw new ServerWebInputException("language must not be blank");
        }
        if (patch.getTitle() != null && StringUtils.isBlank(patch.getTitle())) {
            throw new ServerWebInputException("title must not be blank");
        }
    }

    private static NotificationTemplate patched(NotificationTemplate source, MailTemplatePatch patch) {
        if (source.getSpec() == null || source.getSpec().getTemplate() == null
            || source.getSpec().getReasonSelector() == null) {
            throw new ServerWebInputException("Template content and selector are required");
        }
        var result = new NotificationTemplate();
        BeanUtils.copyProperties(source, result);
        var spec = new NotificationTemplate.Spec();
        BeanUtils.copyProperties(source.getSpec(), spec);
        var selector = new NotificationTemplate.ReasonSelector();
        BeanUtils.copyProperties(source.getSpec().getReasonSelector(), selector);
        var content = new NotificationTemplate.Template();
        BeanUtils.copyProperties(source.getSpec().getTemplate(), content);
        if (patch.getLanguage() != null) {
            selector.setLanguage(patch.getLanguage());
        }
        if (patch.getTitle() != null) {
            content.setTitle(patch.getTitle());
        }
        if (patch.getHtmlBody() != null) {
            content.setHtmlBody(patch.getHtmlBody());
        }
        if (patch.getRawBody() != null) {
            content.setRawBody(patch.getRawBody());
        }
        spec.setReasonSelector(selector);
        spec.setTemplate(content);
        result.setSpec(spec);
        return result;
    }

    private Mono<Void> validate(NotificationTemplate template, ReasonType reasonType) {
        return Mono.<Void>fromRunnable(() -> notificationTemplateValidator.validate(
                template.getSpec() == null ? null : template.getSpec().getTemplate(), reasonType))
            .subscribeOn(Schedulers.boundedElastic())
            .onErrorMap(TemplateValidationException.class,
                error -> new ServerWebInputException(error.getMessage(), null, error));
    }

    @Override
    public Mono<Void> verifyMailTemplatSend(String reasonTypeName) {
        return requireReasonType(reasonTypeName).flatMap(this::verifyMailTemplatSend);
    }


    @Override
    public Mono<Void> verifyMailTemplatSend(ReasonType reasonType) {
        return Mono.defer(() -> {
            if (reasonType == null || reasonType.getMetadata() == null) {
                return Mono.error(new ServerWebInputException("ReasonType is required"));
            }
            return requireReasonType(reasonType.getMetadata().getName())
                .flatMap(current -> getCurrentUser().flatMap(user -> sendVerifyNotification(current,
                    user.getMetadata().getName(), user.getSpec().getEmail())));
        });
    }


    public Mono<Void> sendVerifyNotification(ReasonType reasonType, String username, String email) {
        return Mono.defer(() -> {
            if (reasonType == null || reasonType.getMetadata() == null
                || StringUtils.isBlank(username) || StringUtils.isBlank(email)) {
                return Mono.error(new ServerWebInputException("ReasonType, user and email are required"));
            }
            return requireEffective(reasonType.getMetadata().getName())
                .flatMap(detail -> validate(detail.getTemplate(), detail.getReasonType())
                    .then(Mono.defer(() -> emitVerifyNotification(detail.getReasonType(), username, email))));
        });
    }

    private Mono<Void> emitVerifyNotification(ReasonType reasonType, String username, String email) {
        String reasonTypeName = reasonType.getMetadata().getName();
        var subscribeNotification = subscribeVerifyNotification(email,reasonTypeName);
        var interestReasonSubject = createInterestReason(email,reasonTypeName).getSubject();
        var unsubscrNotification = unsubscribeVerifyNotification(email,reasonTypeName);

        var attributes = notificationTemplateValidator.createReasonAttributes(reasonType);

        var reasonSubject = Reason.Subject.builder()
            .apiVersion(interestReasonSubject.getApiVersion())
            .kind(interestReasonSubject.getKind())
            .name(interestReasonSubject.getName())
            .title("验证模板："+reasonType.getSpec().getDisplayName())
            .build();

        var emitReasonMono = notificationReasonEmitter.emit(reasonTypeName,
            builder -> {
                builder.attributes(attributes)
                    .author(UserIdentity.of(username))
                    .subject(reasonSubject);
            });

        return Mono.usingWhen(subscribeNotification.thenReturn(Boolean.TRUE),
            ignored -> emitReasonMono,
            ignored -> unsubscrNotification,
            (ignored, error) -> unsubscrNotification,
            ignored -> unsubscrNotification);
    }


    Mono<Void> subscribeVerifyNotification(String email, String reasonType) {
        var subscriber = new Subscription.Subscriber();
        subscriber.setName(UserIdentity.anonymousWithEmail(email).name());
        var interestReason = createInterestReason(email,reasonType);
        return notificationCenter.subscribe(subscriber, interestReason).then();
    }

    Mono<Void> unsubscribeVerifyNotification(String email, String reasonType) {
        var subscriber = new Subscription.Subscriber();
        subscriber.setName(UserIdentity.anonymousWithEmail(email).name());
        var interestReason = createInterestReason(email,reasonType);
        return notificationCenter.unsubscribe(subscriber, interestReason).then();
    }


    Subscription.InterestReason createInterestReason(String email, String reasonType) {
        var interestReason = new Subscription.InterestReason();
        interestReason.setReasonType(reasonType);
        interestReason.setSubject(Subscription.ReasonSubject.builder()
            .apiVersion(new GroupVersion(User.GROUP, User.KIND).toString())
            .kind(User.KIND)
            .name(UserIdentity.anonymousWithEmail(email).name())
            .build());
        return interestReason;
    }

    Mono<User> getCurrentUser() {
        return ReactiveSecurityContextHolder.getContext()
            .mapNotNull(SecurityContext::getAuthentication)
            .filter(authentication -> authentication.isAuthenticated()
                && !(authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken))
            .map(Principal::getName)
            .flatMap(username -> client.fetch(User.class, username))
            .filter(user -> user.getMetadata() != null
                && user.getMetadata().getDeletionTimestamp() == null)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                "Current user is missing")))
            .flatMap(user -> {
                var email = user.getSpec() == null ? null : user.getSpec().getEmail();
                if (StringUtils.isBlank(email)) {
                    return Mono.error(new ServerWebInputException(
                        "Your email is missing, please set it in your profile."));
                }
                return Mono.just(user);
            });
    }
}

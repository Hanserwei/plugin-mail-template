package com.kunkunyu.template.mail.service;

import com.kunkunyu.template.mail.ListedMailTemplate;
import java.util.List;
import run.halo.app.extension.ListResult;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.notification.ReasonType;

public interface MailTemplateService {

    Mono<ListResult<ListedMailTemplate>> listMailTemplates(int page, int size);

    Mono<ListedMailTemplate> getMailTemplate(String reasonTypeName);

    Mono<ListedMailTemplate> updateMailTemplate(String reasonTypeName, MailTemplatePatch patch);

    Mono<Void> restoreMailTemplate(String reasonTypeName);

    Mono<Void> validateMailTemplate(String reasonTypeName, MailTemplatePatch patch);

    List<MailTemplateSystemProperty> listSystemProperties();

    Mono<Void> verifyMailTemplatSend(String reasonTypeName);

    Mono<Void> verifyMailTemplatSend(ReasonType reasonType);
}

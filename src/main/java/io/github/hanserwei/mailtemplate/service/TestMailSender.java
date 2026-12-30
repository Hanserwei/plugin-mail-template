package io.github.hanserwei.mailtemplate.service;

import io.github.hanserwei.mailtemplate.contract.MailContracts.Preview;
import reactor.core.publisher.Mono;

@FunctionalInterface
public interface TestMailSender {
    Mono<Void> send(String recipient, Mono<Preview> rendered);
}

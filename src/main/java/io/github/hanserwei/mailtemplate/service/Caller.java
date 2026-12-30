package io.github.hanserwei.mailtemplate.service;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.User;
import run.halo.app.extension.ExtensionUtil;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.AnonymousUserConst;

public final class Caller {
    private Caller() {}

    public static Mono<String> name() {
        return ReactiveSecurityContextHolder.getContext()
            .mapNotNull(SecurityContext::getAuthentication)
            .filter(Authentication::isAuthenticated)
            .filter(auth -> !(auth instanceof AnonymousAuthenticationToken))
            .mapNotNull(Authentication::getName)
            .filter(name -> !name.isBlank() && !AnonymousUserConst.isAnonymousUser(name));
    }

    public static Mono<User> active(ReactiveExtensionClient client, String name) {
        return client.fetch(User.class, name)
            .filter(user -> user.getMetadata() != null && name.equals(user.getMetadata().getName())
                && !ExtensionUtil.isDeleted(user) && user.getSpec() != null
                && !Boolean.TRUE.equals(user.getSpec().getDisabled()));
    }
}

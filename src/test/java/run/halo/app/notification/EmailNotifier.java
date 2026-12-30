package run.halo.app.notification;

import reactor.core.publisher.Mono;

/** Only mirrors the enabled extension identity. Invoking the real notifier would be a test failure. */
public final class EmailNotifier implements ReactiveNotifier {
    @Override
    public Mono<Void> notify(NotificationContext context) {
        throw new AssertionError("Verification must not enter Halo's notification pipeline");
    }
}

package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.ExternalUrlSupplier;
import run.halo.app.infra.SystemSetting;
import tools.jackson.databind.JsonNode;

@Component
public final class SiteSettings {
    public record Site(Locale locale, Map<String, String> properties) {}

    private final ReactiveExtensionClient client;
    private final ExternalUrlSupplier external;

    public SiteSettings(ReactiveExtensionClient client, ExternalUrlSupplier external) {
        this.client = client;
        this.external = external;
    }

    public Mono<Site> read() {
        return Mono.defer(() -> Mono.zip(
                client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG_DEFAULT)
                    .defaultIfEmpty(new ConfigMap()),
                client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG),
                (defaults, overrides) -> merge(basic(defaults), basic(overrides)))
            .switchIfEmpty(Mono.fromSupplier(() -> merge(JSON.createObjectNode(), JSON.createObjectNode()))));
    }

    private static JsonNode basic(ConfigMap config) {
        var data = config.getData();
        var value = data == null ? null : data.get(SystemSetting.Basic.GROUP);
        return value == null ? JSON.createObjectNode() : JSON.readTree(value);
    }

    private Site merge(JsonNode defaults, JsonNode overrides) {
        // All public Basic fields used here are scalar. Explicit null replaces the default.
        var merged = JSON.createObjectNode();
        if (defaults.isObject()) {
            merged.setAll(defaults.asObject());
        }
        if (overrides.isObject()) {
            merged.setAll(overrides.asObject());
        } else {
            merged.removeAll();
        }
        var basic = JSON.treeToValue(merged, SystemSetting.Basic.class);
        var locale = basic.useSystemLocale().filter(l -> !l.getLanguage().isBlank())
            .orElseGet(Locale::getDefault);
        return new Site(locale, Map.of("title", Objects.toString(basic.getTitle(), ""),
            "subtitle", Objects.toString(basic.getSubtitle(), ""),
            "logo", Objects.toString(basic.getLogo(), ""),
            "url", Objects.toString(external.getRaw(), "").replaceFirst("/$", "")));
    }
}

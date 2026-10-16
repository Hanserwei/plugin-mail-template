package com.kunkunyu.template.mail.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.SystemSetting;
import run.halo.app.infra.utils.JsonUtils;

/** Resolves the mail template locale using Halo's system basic settings. */
@Component
@RequiredArgsConstructor
@SuppressWarnings("removal")
public class MailTemplateLocaleProvider {

    private final ReactiveExtensionClient client;

    public Mono<Locale> currentLocale() {
        return Mono.defer(() -> {
            var defaults = client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG_DEFAULT)
                .defaultIfEmpty(new ConfigMap());
            var overrides = client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG);
            // Halo requires the system resource; only system-default is optional.
            return Mono.zip(defaults, overrides)
                .flatMap(configs -> Mono.fromCallable(() ->
                    mergeBasic(configs.getT1(), configs.getT2())))
                .defaultIfEmpty(new SystemSetting.Basic())
                .map(basic -> basic.useSystemLocale().orElseGet(Locale::getDefault));
        });
    }

    private SystemSetting.Basic mergeBasic(ConfigMap defaults, ConfigMap overrides)
        throws JsonProcessingException {
        Map<String, String> defaultData = defaults.getData() == null ? Map.of() : defaults.getData();
        Map<String, String> overrideData = overrides.getData() == null ? Map.of() : overrides.getData();
        var group = SystemSetting.Basic.GROUP;
        String json;
        if (defaultData.containsKey(group) && overrideData.containsKey(group)) {
            var mapper = JsonUtils.mapper();
            var merged = deepMerge(mapper.readTree(defaultData.get(group)),
                mapper.readTree(overrideData.get(group)));
            json = mapper.writeValueAsString(merged);
        } else {
            json = overrideData.containsKey(group) ? overrideData.get(group) : defaultData.get(group);
        }
        var basic = SystemSetting.get(Collections.singletonMap(group, json),
            group, SystemSetting.Basic.class);
        return basic == null ? new SystemSetting.Basic() : basic;
    }

    // Match core deepMerge: objects merge recursively; every other value replaces,
    // including explicit JSON null. An absent language field therefore inherits.
    private JsonNode deepMerge(JsonNode mainNode, JsonNode updateNode) {
        if (!mainNode.isObject() || !updateNode.isObject()) {
            return updateNode;
        }
        var mainObject = (ObjectNode) mainNode;
        updateNode.properties().forEach(entry -> {
            var key = entry.getKey();
            var value = entry.getValue();
            mainObject.set(key, mainObject.has(key) ? deepMerge(mainObject.get(key), value) : value);
        });
        return mainObject;
    }
}

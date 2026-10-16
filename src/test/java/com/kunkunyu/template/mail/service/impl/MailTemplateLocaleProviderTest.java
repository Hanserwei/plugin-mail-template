package com.kunkunyu.template.mail.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ConfigMap;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.infra.SystemSetting;

class MailTemplateLocaleProviderTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private ReactiveExtensionClient client;
    private MailTemplateLocaleProvider provider;

    @BeforeEach
    void setUp() {
        client = mock(ReactiveExtensionClient.class);
        provider = new MailTemplateLocaleProvider(client);
    }

    @Test
    void canBeInjectedWithOnlyTheSharedExtensionClient() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ReactiveExtensionClient.class, () -> client);
            context.register(MailTemplateLocaleProvider.class);
            context.refresh();
            stub(basic("{\"language\":\"zh-CN\"}"), config(Map.of()));

            assertEquals(Locale.SIMPLIFIED_CHINESE,
                context.getBean(MailTemplateLocaleProvider.class).currentLocale().block(TIMEOUT));
        }
    }

    @Test
    void inheritsDefaultLanguageWhenSystemHasNoBasicGroup() {
        stub(basic("{\"language\":\"zh-CN\"}"), config(Map.of("other", "{}")));

        assertEquals(Locale.SIMPLIFIED_CHINESE, provider.currentLocale().block(TIMEOUT));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"title\":\"Custom site\"}"})
    void inheritsLanguageWhenBasicOverridesOnlyOtherFields(String overrideJson) {
        stub(basic("{\"language\":\"zh-CN\",\"title\":\"Default site\"}"), basic(overrideJson));

        assertEquals(Locale.SIMPLIFIED_CHINESE, provider.currentLocale().block(TIMEOUT));
    }

    @Test
    void explicitSystemLanguageOverridesDefaultLanguage() {
        stub(basic("{\"language\":\"zh-CN\"}"), basic("{\"language\":\"en-US\"}"));

        assertEquals(Locale.US, provider.currentLocale().block(TIMEOUT));
    }

    @Test
    void usesSystemLanguageWithoutDefaultResource() {
        stub(null, basic("{\"language\":\"ja-JP\"}"));

        assertEquals(Locale.JAPAN, provider.currentLocale().block(TIMEOUT));
    }

    @Test
    void objectOverridesNullDefaultBasicGroup() {
        stub(basic("null"), basic("{\"language\":\"en-US\"}"));

        assertEquals(Locale.US, provider.currentLocale().block(TIMEOUT));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"language\":null}",
        "{\"language\":\"\"}",
        "{\"language\":\" \\t\\n\"}",
        "null"
    })
    void explicitEmptyValuesReplaceDefaultLanguageAndFallBackToJvm(String overrideJson) {
        stub(basic("{\"language\":\"zh-CN\"}"), basic(overrideJson));

        assertEquals(Locale.getDefault(), provider.currentLocale().block(TIMEOUT));
    }

    @ParameterizedTest
    @MethodSource("missingLanguageConfigs")
    void fallsBackToJvmWhenMergedBasicHasNoLanguage(ConfigMap defaults, ConfigMap overrides) {
        stub(defaults, overrides);

        assertEquals(Locale.getDefault(), provider.currentLocale().block(TIMEOUT));
    }

    static Stream<Arguments> missingLanguageConfigs() {
        return Stream.of(
            Arguments.of(null, null),
            Arguments.of(null, config(Map.of())),
            Arguments.of(config(null), config(null)),
            Arguments.of(config(Map.of()), config(Map.of())),
            Arguments.of(basic("{}"), basic("{\"title\":\"Custom site\"}")),
            Arguments.of(basic("{\"language\":null}"), config(Map.of())),
            Arguments.of(basic("{\"language\":\"\"}"), config(Map.of())),
            Arguments.of(basic("{\"language\":\" \\t\"}"), config(Map.of())),
            Arguments.of(basic("null"), config(Map.of()))
        );
    }

    @Test
    void missingSystemResourceFallsBackToJvmEvenWhenDefaultsContainLanguage() {
        stub(basic("{\"language\":\"zh-CN\"}"), null);

        assertEquals(Locale.getDefault(), provider.currentLocale().block(TIMEOUT));
    }

    @Test
    void nullSystemDataStillInheritsDefaultLanguage() {
        stub(basic("{\"language\":\"zh-CN\"}"), config(null));

        assertEquals(Locale.SIMPLIFIED_CHINESE, provider.currentLocale().block(TIMEOUT));
    }

    @ParameterizedTest
    @ValueSource(strings = {" en-US ", "_", "und"})
    void delegatesNonblankTagsWithoutTrimmingOrReplacingRootLocale(String language) {
        stub(basic("{\"language\":\"zh-CN\"}"), basic("{\"language\":\"" + language + "\"}"));

        assertEquals(Locale.forLanguageTag(language), provider.currentLocale().block(TIMEOUT));
    }

    @Test
    void readsLatestConfigurationOnEachSubscription() {
        stub(null, basic("{\"language\":\"en-US\"}"));
        var locale = provider.currentLocale();
        assertEquals(Locale.US, locale.block(TIMEOUT));

        stub(null, basic("{\"language\":\"ja-JP\"}"));
        assertEquals(Locale.JAPAN, locale.block(TIMEOUT));
    }

    @Test
    void clientFailuresPropagateInsteadOfFallingBack() {
        var failure = new IllegalStateException("Unable to read system settings");
        when(client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG_DEFAULT))
            .thenReturn(Mono.just(config(Map.of())));
        when(client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG)).thenReturn(Mono.error(failure));

        assertSame(failure, assertThrows(IllegalStateException.class,
            () -> provider.currentLocale().block(TIMEOUT)));
    }

    private void stub(ConfigMap defaults, ConfigMap overrides) {
        when(client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG_DEFAULT))
            .thenReturn(Mono.justOrEmpty(defaults));
        when(client.fetch(ConfigMap.class, SystemSetting.SYSTEM_CONFIG))
            .thenReturn(Mono.justOrEmpty(overrides));
    }

    private static ConfigMap basic(String json) {
        return config(Map.of(SystemSetting.Basic.GROUP, json));
    }

    private static ConfigMap config(Map<String, String> data) {
        var config = new ConfigMap();
        config.setData(data);
        return config;
    }
}

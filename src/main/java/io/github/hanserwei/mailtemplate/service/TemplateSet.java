package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.*;
import static io.github.hanserwei.mailtemplate.contract.Requests.JSON;
import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.*;
import static io.github.hanserwei.mailtemplate.service.Templates.*;

import io.github.hanserwei.mailtemplate.contract.OverrideKey;
import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import run.halo.app.core.extension.notification.NotificationTemplate;
import run.halo.app.core.extension.notification.ReasonType;
import run.halo.app.extension.ExtensionUtil;

/** A single indexed read. Preserve Halo's encounter order when timestamps tie. */
final class TemplateSet {
    private static final Pattern LANGUAGE = Pattern.compile(
        "default|[a-z]{2,8}(?:_(?:[A-Z]{2}|[0-9]{3})?(?:-[a-zA-Z0-9_]+)?)?");

    final String reason;
    final List<NotificationTemplate> all;
    final List<NotificationTemplate> live;
    final List<NotificationTemplate> owned;
    private final Map<String, NotificationTemplate> winners = new LinkedHashMap<>();
    private final List<String> languages;
    private final Map<OverrideKey, NotificationTemplate> pending = new LinkedHashMap<>();
    private boolean brokenSnapshot;

    TemplateSet(String reason, List<NotificationTemplate> templates) {
        this.reason = reason;
        this.all = templates.stream()
            .filter(t -> key(t) != null && reason.equals(key(t).reasonType())).toList();
        live = all.stream().filter(t -> !ExtensionUtil.isDeleted(t)).toList();
        owned = live.stream().filter(Templates::owned).toList();
        for (var t : live) {
            var k = key(t);
            if (valid(t)) {
                winners.merge(k.language(), t, (a, b) -> newer(b, a) ? b : a);
            }
            var raw = annotations(t).get(PENDING);
            if (raw != null) {
                inspect(raw);
            }
        }
        languages = live.stream().map(t -> key(t).language()).distinct().sorted().toList();
    }

    private void inspect(String raw) {
        try {
            var snapshot = JSON.readValue(raw, NotificationTemplate.class);
            var k = OverrideKey.fromLegacy(snapshot).orElseThrow();
            if (!reason.equals(k.reasonType()) || !valid(snapshot)) {
                brokenSnapshot = true;
                return;
            }
            var previous = pending.putIfAbsent(k, snapshot);
            brokenSnapshot |= previous != null && !sameVersion(previous, snapshot);
            brokenSnapshot |= pending.size() > 1;
        } catch (RuntimeException invalid) {
            brokenSnapshot = true;
        }
    }

    boolean legacyCancelled() {
        return live.stream().anyMatch(t -> !reserved(t) && annotations(t).containsKey(RESTORE));
    }

    boolean inconsistentSnapshots() {
        return brokenSnapshot;
    }

    boolean blocked(OverrideKey k) {
        return brokenSnapshot || pending.containsKey(k) && !legacyCancelled();
    }

    List<NotificationTemplate> matching(OverrideKey k) {
        return all.stream().filter(t -> k.equals(key(t))).toList();
    }

    private static List<String> implicit(Locale locale) {
        var keys = new ArrayList<>(List.of("default", locale.getLanguage()));
        var region = locale.getLanguage() + "_" + locale.getCountry();
        if (!locale.getCountry().isBlank()) {
            keys.add(region);
        }
        if (!locale.getVariant().isBlank()) {
            keys.add(region + "-" + locale.getVariant());
        }
        keys.sort(Comparator.reverseOrder());
        return keys;
    }

    private static List<String> explicit(String language) {
        var keys = new ArrayList<String>();
        keys.add(language);
        int country = language.indexOf('_');
        if (country > 0) {
            int variant = language.indexOf('-', country);
            if (variant > country + 1) {
                keys.add(language.substring(0, variant));
            }
            keys.add(language.substring(0, country));
        }
        if (!"default".equals(language)) {
            keys.add("default");
        }
        return keys;
    }

    static void checkLanguage(String language) {
        if (language != null && (language.isBlank() || language.length() > 128
            || language.indexOf(0) >= 0)) {
            throw bad("语言键无效");
        }
    }

    Selection select(String language, Locale locale) {
        checkLanguage(language);
        var search = language == null ? implicit(locale) : explicit(language);
        var source = search.stream().map(winners::get).filter(Objects::nonNull).findFirst().orElse(null);
        var target = new OverrideKey(reason, language != null ? language
            : source != null ? key(source).language() : "default");
        var own = owned.stream().filter(t -> key(t).equals(target)).findFirst().orElse(null);
        var state = state(target, own);
        if (source != null && !key(source).equals(target)) {
            var inherited = state(key(source), owned.stream()
                .filter(t -> key(t).equals(key(source))).findFirst().orElse(null));
            if (inherited.equals("conflict") || inherited.equals("recovering")) {
                state = inherited;
            }
        }
        var customized = owned.stream().map(t -> key(t).language()).distinct().sorted().toList();
        return new Selection(target, source, own, state, languages, customized);
    }

    private String state(OverrideKey k, NotificationTemplate own) {
        var group = matching(k);
        if (group.stream().anyMatch(ExtensionUtil::isDeleted) || blocked(k)
            || group.stream().anyMatch(t -> owned(t) && (annotations(t).containsKey(RESTORE)
                || annotations(t).containsKey(ROTATION)
                || OverrideKey.fromLegacy(t).isPresent() && legacyCancelled()))) {
            return "recovering";
        }
        var winner = winners.get(k.language());
        if (group.stream().anyMatch(t -> !valid(t) || reserved(t) && !owned(t))
            || group.stream().filter(Templates::owned).count() > 1
            || winner != null && group.stream().filter(t -> Objects.equals(
                t.getMetadata().getCreationTimestamp(), winner.getMetadata().getCreationTimestamp()))
                .count() > 1) {
            return "conflict";
        }
        if (own == null) {
            return "none";
        }
        if (own != winner) {
            return "shadowed";
        }
        return OverrideKey.fromLegacy(own).isPresent() ? "legacy" : "managed";
    }

    // Compare against the newest non-plugin template in the first matching language.
    // Even a "default" language record can itself have an override.
    private NotificationTemplate baseline(OverrideKey target) {
        for (var language : explicit(target.language())) {
            var base = live.stream().filter(t -> valid(t) && !reserved(t)
                    && language.equals(key(t).language()))
                .reduce((a, b) -> newer(b, a) ? b : a);
            if (base.isPresent()) {
                return base.get();
            }
        }
        return null;
    }

    boolean canRestore(OverrideKey k) {
        return baseline(k) != null;
    }

    Versioned detail(ReasonType type, Selection selection) {
        var base = baseline(selection.target());
        if (base == null) {
            return selection.view(type, null);
        }
        var body = base.getSpec().getTemplate();
        return selection.view(type, new Draft(key(base).language(), body.getTitle(),
            body.getHtmlBody(), body.getRawBody()));
    }

    record Selection(OverrideKey target, NotificationTemplate source, NotificationTemplate own,
                     String state, List<String> languages, List<String> customizedLanguages) {
        String sourceLanguage() {
            return source == null ? null : key(source).language();
        }

        void usable() {
            if (state.equals("conflict") || state.equals("recovering") || state.equals("shadowed")) {
                throw conflict();
            }
            if (source == null) {
                throw missing();
            }
        }

        void writable() {
            usable();
            if (own == null && (!LANGUAGE.matcher(target.language()).matches()
                || target.language().endsWith("_"))) {
                throw bad("新覆盖必须使用 Halo 语言键，例如 zh_CN 或 en");
            }
        }

        Versioned view(ReasonType type, Draft defaultTemplate) {
            var detail = new Detail(type, publicCopy(source), owned(source), target.language(),
                sourceLanguage(), languages, state, own == source ? null : publicCopy(own),
                customizedLanguages, defaultTemplate);
            return new Versioned(detail, etag(type));
        }

        String etag(ReasonType type) {
            var identity = List.of(target, String.valueOf(type.getMetadata().getVersion()),
                identity(source), identity(own), state);
            return "\"" + digest(identity) + "\"";
        }

        private static String identity(NotificationTemplate template) {
            if (template == null) {
                return "";
            }
            var meta = template.getMetadata();
            return meta.getName() + "/" + meta.getVersion() + "/" + meta.getCreationTimestamp();
        }

        void precondition(ReasonType type, String etag) {
            if (etag != null && !("*".equals(etag) ? source != null : etag.equals(etag(type)))) {
                throw new TemplateProblem(412, "PRECONDITION_FAILED", "模板已更改，请重新读取");
            }
        }
    }
}

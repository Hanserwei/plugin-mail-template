package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.bad;
import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.tooLarge;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import run.halo.app.core.extension.notification.ReasonType;

final class SampleModel {
    private static final Set<String> RESERVED = Set.of("site", "subscriber", "unsubscribeUrl");

    private SampleModel() {}

    static Map<String, Object> create(ReasonType type, SiteSettings.Site site,
                                      Map<String, Object> variables) {
        var model = new HashMap<String, Object>();
        if (type.getSpec() != null && type.getSpec().getProperties() != null) {
            for (var property : type.getSpec().getProperties()) {
                model.put(property.getName(), sample(property.getName(), property.getType()));
            }
        }
        checkValue(variables, 0);
        variables.forEach((key, value) -> {
            if (RESERVED.contains(key) || !model.containsKey(key)) {
                throw bad("模拟变量必须是通知类型声明的非系统属性");
            }
            model.put(key, value);
        });
        model.put("site", site.properties());
        model.put("subscriber", Map.of("displayName", "模板预览用户",
            "id", "anonymousUser#preview@example.invalid"));
        model.put("unsubscribeUrl", "https://example.invalid/unsubscribe");
        return model;
    }

    private static void checkValue(Object value, int depth) {
        if (depth > 6 || value instanceof String text && text.length() > 16384) {
            throw tooLarge();
        }
        if (value instanceof Map<?, ?> map) {
            if (map.size() > 100) {
                throw tooLarge();
            }
            map.forEach((key, item) -> {
                if (!(key instanceof String s) || !s.matches("[A-Za-z_][A-Za-z_0-9]{0,127}")) {
                    throw bad("模拟变量名称无效");
                }
                checkValue(item, depth + 1);
            });
        } else if (value instanceof List<?> list) {
            if (list.size() > 100) {
                throw tooLarge();
            }
            list.forEach(item -> checkValue(item, depth + 1));
        } else if (value != null && !(value instanceof String || value instanceof Number
            || value instanceof Boolean)) {
            throw bad("模拟变量仅支持 JSON 值");
        }
    }

    private static Object sample(String name, String type) {
        return switch (name) {
            case "code" -> "DEMO-CODE";
            case "link" -> "https://example.invalid/reset";
            case "username", "principalName" -> "preview";
            case "expirationAtMinutes" -> "5";
            case "ipAddress" -> "192.0.2.1";
            case "loginTime" -> "2026-01-01 12:00";
            default -> switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
                case "number", "integer", "int", "long", "double", "float" -> 123;
                case "boolean", "bool" -> false;
                case "array", "list" -> List.of("示例");
                case "object", "map" -> Map.of();
                case "date", "instant", "datetime" -> "2026-01-01";
                case "email" -> "preview@example.invalid";
                case "url" -> "https://example.invalid/";
                default -> name.endsWith("Url") ? "https://example.invalid/" + name : name;
            };
        };
    }
}

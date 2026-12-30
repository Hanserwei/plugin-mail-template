package io.github.hanserwei.mailtemplate.contract;

import static io.github.hanserwei.mailtemplate.contract.MailContracts.*;
import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.bad;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared strict decoding for HTTP and MCP. Omitted strings inherit, explicit null never does. */
public final class Requests {
    public static final JsonMapper JSON = JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
        .build();

    private Requests() {}

    public static void fields(JsonNode node, String... allowed) {
        if (!node.isObject() || !Set.of(allowed).containsAll(node.propertyNames())) {
            throw bad("请求必须为对象且只能包含声明的字段");
        }
    }

    public static String string(JsonNode node, String name) {
        var value = node.get(name);
        if (value == null) {
            return null;
        }
        if (name.equals("title") && value.isString() && value.asString().isBlank()) {
            throw new TemplateProblem(400, "INVALID_TITLE", "标题不能为空", "title", 1, 1);
        }
        if (!value.isString() || (!name.endsWith("Body") && value.asString().isBlank())) {
            throw bad(name + " 必须是有效字符串");
        }
        return value.asString();
    }

    public static String required(JsonNode node, String name) {
        var result = string(node, name);
        if (result == null) {
            throw bad("缺少 " + name);
        }
        return result;
    }

    public static Draft draft(JsonNode node) {
        fields(node, "language", "title", "htmlBody", "rawBody");
        return content(node, null);
    }

    private static Draft content(JsonNode node, String language) {
        if (node.has("language")) {
            if (language != null && !language.equals(string(node, "language"))) {
                throw bad("语言参数不一致");
            }
            language = string(node, "language");
        }
        return new Draft(language, string(node, "title"), string(node, "htmlBody"),
            string(node, "rawBody"));
    }

    public static Simulation simulation(JsonNode node, boolean sending, String language) {
        fields(node, "language", "title", "htmlBody", "rawBody", "variables",
            sending ? "recipient" : "includeFooter");
        var variables = node.get("variables");
        if (variables != null && !variables.isObject()) {
            throw bad("variables 必须为对象");
        }
        if (node.has("includeFooter") && !node.get("includeFooter").isBoolean()) {
            throw bad("includeFooter 必须为布尔值");
        }
        return new Simulation(content(node, language), variables == null ? Map.of()
            : JSON.convertValue(variables, new TypeReference<Map<String, Object>>() {}),
            node.path("includeFooter").asBoolean(false), string(node, "recipient"));
    }

    public static Bundle bundle(JsonNode node) {
        fields(node, "apiVersion", "items");
        var items = node.path("items");
        if (!BUNDLE_VERSION.equals(required(node, "apiVersion")) || !items.isArray()
            || items.size() > MAX_ITEMS) {
            throw bad("不支持的备份版本或条目数量");
        }
        var entries = new ArrayList<Entry>();
        var keys = new HashSet<OverrideKey>();
        for (var item : items) {
            fields(item, "reasonTypeName", "language", "title", "htmlBody", "rawBody");
            var key = new OverrideKey(required(item, "reasonTypeName"), required(item, "language"));
            if (!keys.add(key)) {
                throw bad("备份中存在重复的通知类型和语言");
            }
            entries.add(new Entry(key.reasonType(), key.language(), required(item, "title"),
                required(item, "htmlBody"), required(item, "rawBody")));
        }
        return new Bundle(BUNDLE_VERSION, entries);
    }
}

package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.tooLarge;

import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.regex.Pattern;

/** A small value grammar. Never passes expression text or property names to Spring EL. */
final class TemplateExpression {
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]*");
    private static final Set<String> HTML_FIELDS = Set.of("content", "commentContent", "quoteContent");

    private final String text;
    private final Map<String, Object> model;
    private final IntFunction<RuntimeException> invalid;
    private final boolean richText;
    private int offset;
    private int depth;

    TemplateExpression(String text, Map<String, Object> model, boolean richText,
                       IntFunction<RuntimeException> invalid) {
        if (text.length() > 4096) {
            throw tooLarge();
        }
        this.text = text;
        this.model = model;
        this.invalid = invalid;
        this.richText = richText;
    }

    Object parse() {
        Object result;
        if (take("|")) {
            var literal = new StringBuilder();
            while (offset < text.length() && text.charAt(offset) != '|') {
                if (text.startsWith("${", offset)) {
                    literal.append(Objects.toString(variable(), ""));
                } else {
                    char c = text.charAt(offset++);
                    if ("#*@~{}\\$".indexOf(c) >= 0) {
                        throw invalid.apply(offset - 1);
                    }
                    literal.append(c);
                }
                limit(literal.length());
            }
            require("|");
            result = literal.toString();
        } else {
            result = variable();
        }
        space();
        if (offset != text.length()) {
            throw invalid.apply(offset);
        }
        return result;
    }

    private Object variable() {
        require("${");
        var value = conditional();
        require("}");
        return value;
    }

    private Object conditional() {
        if (++depth > 12) {
            throw tooLarge();
        }
        Object result = sum();
        if (take("!=")) {
            result = !Objects.equals(result, sum());
        } else if (take("==")) {
            result = Objects.equals(result, sum());
        }
        if (take("?")) {
            var yes = conditional();
            require(":");
            var no = conditional();
            result = Boolean.TRUE.equals(result) ? yes : no;
        }
        depth--;
        return result;
    }

    private Object sum() {
        Object result = atom();
        while (take("+")) {
            var right = atom();
            result = String.valueOf(result) + right;
            limit(result.toString().length());
        }
        return result;
    }

    private Object atom() {
        if (take("'")) {
            int end = text.indexOf('\'', offset);
            if (end < 0) {
                throw invalid.apply(offset);
            }
            var value = text.substring(offset, end);
            offset = end + 1;
            return value;
        }
        space();
        int start = offset;
        var name = identifier();
        if (name.equals("true") || name.equals("false")) {
            return Boolean.valueOf(name);
        }
        if (name.equals("null")) {
            return null;
        }
        if (!model.containsKey(name)
            || richText && !HTML_FIELDS.contains(name) && !(model.get(name) instanceof Boolean)) {
            throw invalid.apply(start);
        }
        Object value = model.get(name);
        while (take(".")) {
            int position = offset;
            var property = identifier();
            if (!(value instanceof Map<?, ?> map) || !map.containsKey(property)) {
                throw invalid.apply(position);
            }
            value = map.get(property);
        }
        return value;
    }

    private String identifier() {
        space();
        var matcher = IDENTIFIER.matcher(text).region(offset, text.length());
        if (!matcher.lookingAt()) {
            throw invalid.apply(offset);
        }
        offset = matcher.end();
        return matcher.group();
    }

    private void require(String token) {
        if (!take(token)) {
            throw invalid.apply(offset);
        }
    }

    private boolean take(String token) {
        space();
        if (!text.startsWith(token, offset)) {
            return false;
        }
        offset += token.length();
        return true;
    }

    private void space() {
        while (offset < text.length() && Character.isWhitespace(text.charAt(offset))) {
            offset++;
        }
    }

    private static void limit(int size) {
        if (size > 65536) {
            throw tooLarge();
        }
    }
}

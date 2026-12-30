package io.github.hanserwei.mailtemplate.service;

import static io.github.hanserwei.mailtemplate.contract.TemplateProblem.tooLarge;

import io.github.hanserwei.mailtemplate.contract.TemplateProblem;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.attoparser.AbstractMarkupHandler;
import org.attoparser.MarkupParser;
import org.attoparser.ParseException;
import org.attoparser.config.ParseConfiguration;
import org.jsoup.Jsoup;
import org.jsoup.safety.Safelist;
import org.springframework.web.util.HtmlUtils;
import org.thymeleaf.context.Context;

/**
 * Parse with the same HTML tokenizer as Thymeleaf. Only emit known processors and generated
 * variable references. User expressions, samples and raw HTML values never become engine code.
 */
final class SafeMarkup extends AbstractMarkupHandler {
    private static final MarkupParser PARSER = new MarkupParser(ParseConfiguration.htmlConfiguration());
    private static final Pattern ELEMENT = Pattern.compile("[a-zA-Z][a-zA-Z0-9-]*");
    private static final Pattern ATTRIBUTE = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]*");
    private static final Set<String> PROCESSORS = Set.of("text", "utext", "if", "unless",
        "href", "src", "alt", "title");
    private static final Set<String> UNSAFE = Set.of("script", "iframe", "object", "embed",
        "form", "base", "svg", "math", "template");
    private static final Pattern DECLARATION = Pattern.compile("<!(?!--|doctype\\s+html\\s*>)|<\\?",
        Pattern.CASE_INSENSITIVE);
    private final String field;
    private final String input;
    private final int status;
    private final int[] lines;
    private final Map<String, Object> model;
    private final Map<String, Object> values = new HashMap<>();
    private final StringBuilder markup = new StringBuilder();
    private int depth;
    private int valueLength;

    SafeMarkup(String field, String input, int status, Map<String, Object> model) {
        this.field = field;
        this.input = input;
        this.status = status;
        this.model = model;
        lines = java.util.stream.IntStream.range(0, input.length())
            .filter(i -> input.charAt(i) == '\n').toArray();
    }

    String compile() {
        try {
            var unsupported = DECLARATION.matcher(input);
            if (unsupported.find()) {
                throw invalid(unsupported.start());
            }
            PARSER.parse(input.toCharArray(), this);
            return markup.toString();
        } catch (ParseException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                if (cause instanceof TemplateProblem problem) {
                    throw problem;
                }
            }
            throw invalid(e.getLine() == null ? 1 : e.getLine(), e.getCol() == null ? 1 : e.getCol());
        }
    }

    Context context() {
        return new Context(Locale.getDefault(), values);
    }

    TemplateProblem invalid(int offset) {
        int found = Arrays.binarySearch(lines, offset);
        int row = found >= 0 ? found : -found - 1;
        return invalid(row + 1, offset - (row == 0 ? -1 : lines[row - 1]));
    }

    private TemplateProblem invalid(int line, int column) {
        return new TemplateProblem(status, "TEMPLATE_EXPRESSION_INVALID",
            "模板语法或变量不受支持", field, Math.max(1, line), Math.max(1, column));
    }

    private String bind(String expression, int start, boolean rich, boolean url) {
        for (var token : List.of("__", "&", "\\")) {
            int index = expression.indexOf(token);
            if (index >= 0) {
                throw invalid(start + index);
            }
        }
        var value = new TemplateExpression(expression, model, rich,
            offset -> invalid(start + offset)).parse();
        if (rich && value != null) {
            value = Jsoup.clean(value.toString(), Safelist.basic());
        }
        if (url && value != null) {
            checkUrl(value.toString(), start);
        }
        var key = "v" + values.size();
        valueLength += value == null ? 0 : value.toString().length();
        if (values.size() >= 4096 || valueLength > 1_048_576) {
            throw tooLarge();
        }
        values.put(key, value);
        return "${" + key + "}";
    }

    private void checkUrl(String url, int start) {
        var normalized = url.strip().toLowerCase(Locale.ROOT);
        if (normalized.contains(":") && !(normalized.startsWith("https://")
            || normalized.startsWith("http://") || normalized.startsWith("mailto:"))) {
            throw invalid(start);
        }
    }

    @Override
    public void handleText(char[] buffer, int off, int len, int line, int col) {
        int end = off + len;
        int start = off;
        for (int i = off; i < end - 1; i++) {
            if (buffer[i] != '[' || (buffer[i + 1] != '(' && buffer[i + 1] != '[')) {
                continue;
            }
            boolean raw = buffer[i + 1] == '(';
            String close = raw ? ")]" : "]]";
            int finish = input.indexOf(close, i + 2);
            if (finish < 0 || finish + 2 > end) {
                throw invalid(i);
            }
            markup.append(buffer, start, i + 2 - start)
                .append(bind(input.substring(i + 2, finish), i + 2,
                    raw && field.equals("htmlBody"), false)).append(close);
            i = finish + 1;
            start = finish + 2;
        }
        markup.append(buffer, start, end - start);
    }

    private String tag(char[] buffer, int off, int len) {
        var name = new String(buffer, off, len);
        if (!ELEMENT.matcher(name).matches() || UNSAFE.contains(name.toLowerCase(Locale.ROOT))) {
            throw invalid(off);
        }
        return name;
    }

    @Override
    public void handleOpenElementStart(char[] buffer, int off, int len, int line, int col) {
        if (++depth > 100) {
            throw tooLarge();
        }
        markup.append('<').append(tag(buffer, off, len));
    }

    @Override
    public void handleOpenElementEnd(char[] buffer, int off, int len, int line, int col) {
        markup.append('>');
    }

    @Override
    public void handleStandaloneElementStart(char[] b, int off, int len, boolean min, int line, int col) {
        markup.append('<').append(tag(b, off, len));
    }

    @Override
    public void handleStandaloneElementEnd(char[] b, int off, int len, boolean min, int line, int col) {
        markup.append(min ? "/>" : ">");
    }

    @Override
    public void handleCloseElementStart(char[] buffer, int off, int len, int line, int col) {
        depth--;
        markup.append("</").append(tag(buffer, off, len)).append('>');
    }

    @Override
    public void handleUnmatchedCloseElementStart(char[] b, int off, int len, int line, int col) {
        throw invalid(off);
    }

    @Override
    public void handleDocType(char[] b, int key, int keySize, int keyLine, int keyCol,
                              int tag, int tagSize, int tagLine, int tagCol,
                              int type, int typeSize, int typeLine, int typeCol,
                              int pub, int pubSize, int pubLine, int pubCol,
                              int sys, int sysSize, int sysLine, int sysCol,
                              int inner, int innerSize, int innerLine, int innerCol,
                              int outer, int outerSize, int line, int col) {
        markup.append(b, outer, outerSize);
    }

    @Override
    public void handleComment(char[] b, int off, int len, int outer, int size, int line, int col) {
        var text = new String(b, off, len);
        if (text.contains("[[") || text.contains("[(") || text.contains("/*")) {
            throw invalid(off);
        }
        markup.append(b, outer, size);
    }

    @Override
    public void handleAttribute(char[] b, int off, int len, int line, int col, int op, int opLen,
                                int opLine, int opCol, int start, int size, int outer, int outerSize,
                                int valueLine, int valueCol) {
        var name = new String(b, off, len).toLowerCase(Locale.ROOT);
        var value = new String(b, start, size);
        if (name.startsWith("th:") || name.startsWith("data-th-")) {
            var processor = name.substring(name.startsWith("th:") ? 3 : 8);
            if (!PROCESSORS.contains(processor) || size == 0) {
                throw invalid(off);
            }
            var variable = bind(value, start, processor.equals("utext"),
                processor.equals("href") || processor.equals("src"));
            markup.append(" th:").append(processor).append("=\"").append(variable).append('"');
        } else {
            if (!ATTRIBUTE.matcher(name).matches() || name.startsWith("on")
                || value.contains("[[") || value.contains("[(")) {
                throw invalid(off);
            }
            var decoded = HtmlUtils.htmlUnescape(value);
            if (name.equals("href") || name.equals("src")) {
                checkUrl(decoded, start);
            }
            markup.append(' ').append(name);
            if (opLen > 0) {
                markup.append("=\"").append(HtmlUtils.htmlEscape(decoded, "UTF-8")).append('"');
            }
        }
    }
}

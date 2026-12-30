package io.github.hanserwei.mailtemplate.contract;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class TemplateProblem extends ResponseStatusException {
    private final String code;
    private final String field;
    private final Integer line;
    private final Integer column;

    public TemplateProblem(int status, String code, String message) {
        this(status, code, message, null, null, null);
    }

    public TemplateProblem(int status, String code, String message,
                           String field, Integer line, Integer column) {
        super(HttpStatus.valueOf(status), message);
        this.code = code;
        this.field = field;
        this.line = line;
        this.column = column;
    }

    public record Problem(int status, String code, String title, String field, Integer line,
                          Integer column) {}

    public Problem problem() {
        return new Problem(getStatusCode().value(), code, getReason(), field, line, column);
    }

    public static TemplateProblem bad(String message) {
        return new TemplateProblem(400, "INVALID_ARGUMENT", message);
    }

    public static TemplateProblem conflict() {
        return new TemplateProblem(409, "CONFLICT", "模板版本、归属或恢复状态已变化，请重新读取");
    }

    public static TemplateProblem missing() {
        return new TemplateProblem(404, "NOT_FOUND", "通知类型或模板不存在");
    }

    public static TemplateProblem tooLarge() {
        return new TemplateProblem(413, "TOO_LARGE", "请求或渲染结果超过限制");
    }
}

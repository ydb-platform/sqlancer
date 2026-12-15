package sqlancer.ydb.ast;

import java.util.List;

/**
 * A node printed from a template: every <code>%s</code> in the template is replaced by the next argument. Function
 * calls of the catalog (gen/YDBFunction), CAST, IF, COALESCE, CASE, LIKE and the other forms whose syntax is not a
 * plain operator are such nodes.
 */
public class YDBCall implements YDBExpression {

    private final String template;
    private final List<YDBExpression> args;

    public YDBCall(String template, List<YDBExpression> args) {
        if (countPlaceholders(template) != args.size()) {
            throw new IllegalArgumentException(template + " with " + args.size() + " arguments");
        }
        this.template = template;
        this.args = args;
    }

    public YDBCall(String template, YDBExpression... args) {
        this(template, List.of(args));
    }

    public String getTemplate() {
        return template;
    }

    public List<YDBExpression> getArgs() {
        return args;
    }

    public static int countPlaceholders(String template) {
        int count = 0;
        for (int i = template.indexOf("%s"); i >= 0; i = template.indexOf("%s", i + 2)) {
            count++;
        }
        return count;
    }

}
